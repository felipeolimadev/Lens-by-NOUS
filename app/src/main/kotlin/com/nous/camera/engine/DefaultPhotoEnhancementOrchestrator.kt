package com.nous.camera.engine

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementResult
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.pipeline.QualityValidationOutput
import com.nous.camera.engine.quality.SafeTonalCurve
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import com.nous.camera.core.model.ProcessingLogFormatter
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.core.model.pipeline.PhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.ProcessingStage
import com.nous.camera.core.model.pipeline.QualityValidator
import com.nous.camera.engine.decision.DecisionEngine
import com.nous.camera.engine.decision.PointAndShootPolicy
import com.nous.camera.engine.raw.RawBurstBitmapProcessor
import com.nous.camera.engine.raw.RawBurstCaptureController
import com.nous.camera.engine.raw.RawBurstProcessingContract
import com.nous.camera.engine.raw.RawCaptureSupport
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * End-to-end 4-stage computational photography orchestrator connecting
 * [ImageAnalyzer] -> [DecisionEngine] -> [EnhancementRouter] -> [QualityValidator].
 */
interface RawAwarePhotoEnhancementOrchestrator {
    suspend fun enhanceWithRaw(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        rawCapturePayload: RawBurstCaptureController.RawCapturePayload,
        onStageChanged: (ProcessingStage) -> Unit = {},
    ): EnhancementResult
}

class DefaultPhotoEnhancementOrchestrator(
    private val imageAnalyzer: ImageAnalyzer,
    private val decisionEngine: DecisionEngine,
    private val enhancementRouter: EnhancementRouter,
    private val qualityValidator: QualityValidator,
    private val rawBurstProcessor: RawBurstBitmapProcessor? = null,
) : PhotoEnhancementOrchestrator, RawAwarePhotoEnhancementOrchestrator {

    override suspend fun enhance(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit,
    ): EnhancementResult = enhanceInternal(nativeOriginal, previewOriginal, onStageChanged, null)

    override suspend fun enhanceWithRaw(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        rawCapturePayload: RawBurstCaptureController.RawCapturePayload,
        onStageChanged: (ProcessingStage) -> Unit,
    ): EnhancementResult = enhanceInternal(nativeOriginal, previewOriginal, onStageChanged, rawCapturePayload)

    suspend fun enhanceForBenchmark(nativeOriginal: Bitmap, previewOriginal: Bitmap): EnhancementResult =
        enhanceInternal(nativeOriginal, previewOriginal, {}, null, collectCandidate = true)

    private suspend fun enhanceInternal(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit,
        rawCapturePayload: RawBurstCaptureController.RawCapturePayload?,
        collectCandidate: Boolean = false,
    ): EnhancementResult = withContext(Dispatchers.Default) {
        val totalStartMs = SystemClock.elapsedRealtime()

        onStageChanged(ProcessingStage.ANALYZING)
        val jpegDiagnosis = imageAnalyzer.analyze(previewOriginal).copy(
            width = nativeOriginal.width,
            height = nativeOriginal.height,
            hasRawBurst = false,
        )

        var ownedRawBitmap: Bitmap? = null
        var ownedRawPreview: Bitmap? = null
        var routerOutput: com.nous.camera.core.model.pipeline.RouterOutput? = null
        var validation: com.nous.camera.core.model.pipeline.QualityValidationOutput? = null
        try {
            val rawResult = if (
                rawCapturePayload != null &&
                rawBurstProcessor != null &&
                RawCaptureSupport.isSceneEligible(jpegDiagnosis.sceneProfile) &&
                RawBurstProcessingContract.isEligible(
                    payload = rawCapturePayload,
                    jpegUri = rawCapturePayload.jpegUri,
                    jpegWidth = nativeOriginal.width,
                    jpegHeight = nativeOriginal.height,
                )
            ) {
                runCatching {
                    rawBurstProcessor.process(
                        jpegUri = rawCapturePayload.jpegUri,
                        jpegBitmap = nativeOriginal,
                        payload = rawCapturePayload,
                    )
                }.getOrNull()
            } else {
                null
            }

            val analyzedDiagnosis = if (rawResult != null) {
                ownedRawBitmap = rawResult.bitmap
                val rawPreview = Bitmap.createScaledBitmap(
                    rawResult.bitmap,
                    previewOriginal.width.coerceAtLeast(1),
                    previewOriginal.height.coerceAtLeast(1),
                    true,
                )
                ownedRawPreview = rawPreview.takeIf { it !== rawResult.bitmap }
                val rawDiagnosis = imageAnalyzer.analyze(rawPreview).copy(
                    width = nativeOriginal.width,
                    height = nativeOriginal.height,
                    hasRawBurst = true,
                )
                if (RawCaptureSupport.isSceneEligible(rawDiagnosis.sceneProfile)) {
                    rawDiagnosis
                } else {
                    ownedRawBitmap.recycle()
                    ownedRawBitmap = null
                    jpegDiagnosis
                }
            } else {
                jpegDiagnosis
            }

            ownedRawPreview?.recycle()
            ownedRawPreview = null

            val plan = PointAndShootPolicy.refine(analyzedDiagnosis, decisionEngine.createPlan(analyzedDiagnosis))

            onStageChanged(ProcessingStage.ENHANCING)
            val currentRouterOutput = enhancementRouter.process(
                nativeBitmap = ownedRawBitmap ?: nativeOriginal,
                diagnosis = analyzedDiagnosis,
                plan = plan,
            )
            routerOutput = currentRouterOutput

            onStageChanged(ProcessingStage.VALIDATING)
            val elapsedBeforeValidation = (SystemClock.elapsedRealtime() - totalStartMs).coerceAtLeast(1L)
            val activeAccelerator = listOfNotNull(
                rawResult?.acceleratorLabel?.takeIf { analyzedDiagnosis.hasRawBurst },
                currentRouterOutput.activeAccelerator,
            ).joinToString(" + ")
            val benchmarkCandidate = if (collectCandidate) encodeBenchmarkCandidate(currentRouterOutput.enhancedBitmap) else null
            val candidates = mutableSetOf<Bitmap>()
            fun rememberBitmap(bitmap: Bitmap): Bitmap = bitmap.also { candidates.add(it) }
            fun release(bitmap: Bitmap?) {
                if (bitmap != null && bitmap !== nativeOriginal && bitmap !== ownedRawBitmap &&
                    bitmap !== currentRouterOutput.enhancedBitmap && !bitmap.isRecycled) bitmap.recycle()
                candidates.remove(bitmap)
            }
            var latestReport: com.nous.camera.core.model.QualityReport? = null
            var accepted: QualityValidationOutput? = null
            var safetyAlpha = 0f
            var fallbackSelected = false
            val trialNotes = mutableListOf<String>()
            suspend fun evaluate(bitmap: Bitmap, label: String, candidatePlan: com.nous.camera.core.model.EnhancementPlan,
                accelerator: String): QualityValidationOutput {
                coroutineContext.ensureActive()
                rememberBitmap(bitmap)
                val checked = qualityValidator.validate(nativeOriginal, bitmap, analyzedDiagnosis, candidatePlan,
                    accelerator, (SystemClock.elapsedRealtime() - totalStartMs).coerceAtLeast(1L))
                rememberBitmap(checked.validatedBitmap)
                latestReport = checked.report
                trialNotes += "trial.$label.passed=${checked.report.passed}"
                trialNotes += checked.report.adjustmentNotes.map { "trial.$label: $it" }
                return checked
            }
            fun passes(output: QualityValidationOutput): Boolean = output.report.passed &&
                output.report.recommendedAlpha.isFinite() && output.report.recommendedAlpha >= 0.999f
            val candidateBitmap = currentRouterOutput.enhancedBitmap
            val exposureTypes = setOf(OperationType.EXPOSURE_AND_CCM_RECOVERY, OperationType.NIGHT_RESTORATION)
            val fallbackOperation = plan.operations.firstOrNull { it.type in exposureTypes }
            val finalBitmap: Bitmap
            try {
                val first = evaluate(candidateBitmap, "neural_1.0", plan, activeAccelerator)
                if (passes(first)) {
                    accepted = first
                    safetyAlpha = 1f
                } else {
                    // Use the original router output after its deterministic guards, never feed
                    // a previously attenuated trial into the next one.
                    val source = first.validatedBitmap
                    for (alpha in listOf(0.75f, 0.50f, 0.25f, 0.125f)) {
                        val trial = blendForExport(nativeOriginal, source, alpha)
                        val checked = evaluate(trial, "blend_$alpha", plan, activeAccelerator)
                        if (passes(checked)) {
                            accepted = checked
                            safetyAlpha = alpha
                            if (checked.validatedBitmap !== trial) release(trial)
                            break
                        }
                        release(checked.validatedBitmap)
                        release(trial)
                    }
                }
                // If the neural candidate cannot pass, try a bounded, non-generative,
                // hue-preserving tonal correction. Never run this on intentional low-key
                // scenes, selective portrait-only plans, or RAW-derived input.
                if (accepted == null && fallbackOperation != null && !analyzedDiagnosis.hasRawBurst &&
                    !analyzedDiagnosis.isIntentionalLowKeyNight &&
                    (analyzedDiagnosis.meanLuminance < 0.36f || analyzedDiagnosis.meanLuminance > 0.74f)) {
                    val fallbackPlan = plan.copy(operations = listOf(fallbackOperation))
                    for (strength in listOf(0.65f, 0.35f, 0.18f)) {
                        val trial = makeTonalFallback(nativeOriginal, strength, analyzedDiagnosis.meanLuminance < 0.36f)
                        val checked = evaluate(trial, "tonal_$strength", fallbackPlan, "Validated photometric curve")
                        if (passes(checked)) {
                            accepted = checked
                            safetyAlpha = strength
                            fallbackSelected = true
                            if (checked.validatedBitmap !== trial) release(trial)
                            break
                        }
                        release(checked.validatedBitmap)
                        release(trial)
                    }
                }
                finalBitmap = accepted?.validatedBitmap ?: nativeOriginal.copy(Bitmap.Config.ARGB_8888, false)
                val reverted = accepted == null
                val outcomeMap = currentRouterOutput.operationOutcomes.mapValues { (type, status) ->
                    when {
                        fallbackSelected && type == fallbackOperation?.type -> "fallback:validated_photometric_curve"
                        fallbackSelected || reverted -> if (status == "executed" || status.startsWith("fallback:")) "reverted:quality_gate" else status
                        else -> status
                    }
                }
                val report = checkNotNull(latestReport).copy(
                    passed = !reverted,
                    recommendedAlpha = safetyAlpha,
                    adjustmentNotes = trialNotes + when {
                        reverted -> listOf("Nenhuma correcao validada; original preservado.")
                        fallbackSelected -> listOf("Candidato neural rejeitado; curva fotometrica validada aplicada. Intensidade indica forca da curva.")
                        safetyAlpha < 0.999f -> listOf("Maior intensidade aprovada na grade de tentativas: $safetyAlpha.")
                        else -> emptyList()
                    },
                    operationOutcomes = outcomeMap,
                    outputMeanRgbDelta = sampledRgbDelta(nativeOriginal, finalBitmap),
                )
                validation = QualityValidationOutput(finalBitmap, report)
            } finally {
                val keep = validation?.validatedBitmap
                (candidates + candidateBitmap).forEach { bitmap ->
                    if (bitmap !== keep && bitmap !== nativeOriginal && bitmap !== ownedRawBitmap && !bitmap.isRecycled) bitmap.recycle()
                }
            }
            val currentValidation = checkNotNull(validation)

            val enhancedPreview = if (plan.isAlreadyBalanced || plan.operations.isEmpty()) {
                previewOriginal.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                Bitmap.createScaledBitmap(
                    currentValidation.validatedBitmap,
                    previewOriginal.width.coerceAtLeast(1),
                    previewOriginal.height.coerceAtLeast(1),
                    true,
                )
            }

            EnhancementResult(
                diagnosis = analyzedDiagnosis,
                plan = plan,
                qualityReport = currentValidation.report,
                originalPreview = previewOriginal,
                enhancedPreview = enhancedPreview,
                nativeOriginal = nativeOriginal,
                nativeEnhanced = currentValidation.validatedBitmap,
                benchmarkCandidateJpeg = benchmarkCandidate,
                processingLog = ProcessingLogFormatter.format(
                    diagnosis = analyzedDiagnosis,
                    plan = plan,
                    quality = currentValidation.report,
                    routerAccelerator = currentRouterOutput.activeAccelerator,
                    routerDurationMs = currentRouterOutput.durationMs,
                    executedModels = currentRouterOutput.executedModels,
                ),
            )
        } finally {
            ownedRawPreview?.let { if (!it.isRecycled) it.recycle() }
            ownedRawBitmap?.let { bitmap ->
                if (
                    bitmap !== routerOutput?.enhancedBitmap &&
                    bitmap !== validation?.validatedBitmap &&
                    !bitmap.isRecycled
                ) {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun encodeBenchmarkCandidate(bitmap: Bitmap): ByteArray? {
        val scale = minOf(1f, 1024f / maxOf(bitmap.width, bitmap.height))
        val preview = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
        return try {
            ByteArrayOutputStream().use { out ->
                if (preview.compress(Bitmap.CompressFormat.JPEG, 92, out)) out.toByteArray() else null
            }
        } finally { if (preview !== bitmap) preview.recycle() }
    }

    private suspend fun makeTonalFallback(original: Bitmap, strength: Float, brighten: Boolean): Bitmap {
        val out = Bitmap.createBitmap(original.width, original.height, Bitmap.Config.ARGB_8888)
        try {
            val row = IntArray(original.width)
            for (y in 0 until original.height) {
                coroutineContext.ensureActive()
                original.getPixels(row, 0, original.width, 0, y, original.width, 1)
                for (x in row.indices) row[x] = SafeTonalCurve.correctPixel(row[x], strength, brighten)
                out.setPixels(row, 0, original.width, 0, y, original.width, 1)
            }
            return out
        } catch (e: Throwable) { out.recycle(); throw e }
    }

    // Sample native pixels, not a smoothed preview. A near-zero delta is not evidence of improvement.
    private fun sampledRgbDelta(original: Bitmap, final: Bitmap): Float {
        if (original.width != final.width || original.height != final.height) return 0f
        var sum = 0L
        var samples = 0
        val stepX = (original.width / 64).coerceAtLeast(1)
        val stepY = (original.height / 64).coerceAtLeast(1)
        for (y in 0 until original.height step stepY) {
            for (x in 0 until original.width step stepX) {
                val a = original.getPixel(x, y)
                val b = final.getPixel(x, y)
                for (shift in intArrayOf(16, 8, 0)) {
                    sum += abs(((a ushr shift) and 255) - ((b ushr shift) and 255))
                    samples++
                }
            }
        }
        return if (samples == 0) 0f else sum.toFloat() / samples
    }

    override fun blendForExport(
        original: Bitmap,
        enhanced: Bitmap,
        alpha: Float,
    ): Bitmap {
        val clampedAlpha = alpha.coerceIn(0f, 1.2f)
        if (clampedAlpha <= 0.001f) {
            return original.copy(Bitmap.Config.ARGB_8888, false)
        }
        if (abs(clampedAlpha - 1f) <= 0.001f) {
            return enhanced.copy(Bitmap.Config.ARGB_8888, false)
        }

        val width = enhanced.width
        val height = enhanced.height
        val alignedOrig = if (original.width == width && original.height == height) {
            original
        } else {
            Bitmap.createScaledBitmap(original, width, height, true)
        }

        return try {
            val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val origRow = IntArray(width)
            val enhRow = IntArray(width)
            try {
                for (y in 0 until height) {
                    alignedOrig.getPixels(origRow, 0, width, 0, y, width, 1)
                    enhanced.getPixels(enhRow, 0, width, 0, y, width, 1)
                    for (x in 0 until width) {
                        val op = origRow[x]
                        val ep = enhRow[x]
                        fun blendChannel(shift: Int): Int {
                            val a = (op ushr shift) and 255
                            val b = (ep ushr shift) and 255
                            return (a + clampedAlpha * (b - a)).roundToInt().coerceIn(0, 255)
                        }
                        enhRow[x] = (ep and -0x1000000) or (blendChannel(16) shl 16) or
                            (blendChannel(8) shl 8) or blendChannel(0)
                    }
                    out.setPixels(enhRow, 0, width, 0, y, width, 1)
                }
                out
            } catch (error: Throwable) {
                out.recycle()
                throw error
            }
        } finally {
            if (alignedOrig !== original && !alignedOrig.isRecycled) {
                alignedOrig.recycle()
            }
        }
    }
}
