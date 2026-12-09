package com.nous.camera.engine

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementResult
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

    private suspend fun enhanceInternal(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit,
        rawCapturePayload: RawBurstCaptureController.RawCapturePayload?,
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
            val firstValidation = qualityValidator.validate(
                originalBitmap = nativeOriginal,
                candidateBitmap = currentRouterOutput.enhancedBitmap,
                diagnosis = analyzedDiagnosis,
                plan = plan,
                activeAccelerator = activeAccelerator,
                totalProcessingMs = elapsedBeforeValidation,
            )
            // The safe candidate, not the unchecked result, is used by preview and export.
            val recommendation = firstValidation.report.recommendedAlpha
            val rejected = !recommendation.isFinite() || recommendation <= 0f
            val safetyAlpha = if (rejected) 0f else recommendation.coerceIn(0f, if (firstValidation.report.passed) 1f else 0.5f)
            val reduced = !rejected && safetyAlpha < 0.999f
            val safeBitmap = when {
                rejected -> nativeOriginal.copy(Bitmap.Config.ARGB_8888, false)
                reduced -> blendForExport(nativeOriginal, firstValidation.validatedBitmap, safetyAlpha)
                else -> firstValidation.validatedBitmap
            }
            val secondValidation = if (reduced) qualityValidator.validate(
                originalBitmap = nativeOriginal,
                candidateBitmap = safeBitmap,
                diagnosis = analyzedDiagnosis,
                plan = plan,
                activeAccelerator = activeAccelerator,
                totalProcessingMs = firstValidation.report.totalProcessingMs,
            ) else null
            val secondRejected = secondValidation != null && (!secondValidation.report.passed ||
                !secondValidation.report.recommendedAlpha.isFinite() || secondValidation.report.recommendedAlpha < 0.999f)
            val reverted = rejected || secondRejected
            val finalBitmap = when {
                secondRejected -> nativeOriginal.copy(Bitmap.Config.ARGB_8888, false)
                secondValidation != null -> secondValidation.validatedBitmap
                else -> safeBitmap
            }
            val outcomeMap = currentRouterOutput.operationOutcomes.mapValues { (_, status) ->
                if (reverted && (status == "executed" || status.startsWith("fallback:"))) "reverted:quality_gate" else status
            }
            val report = (secondValidation?.report ?: firstValidation.report).copy(
                passed = !reverted,
                recommendedAlpha = if (reverted) 0f else safetyAlpha,
                adjustmentNotes = firstValidation.report.adjustmentNotes + when {
                    reverted -> listOf("Candidato rejeitado pelo QualityGate; original preservado.")
                    reduced -> listOf("Intensidade de seguranca aplicada aos pixels antes da exportacao.")
                    else -> emptyList()
                },
                operationOutcomes = outcomeMap,
                outputMeanRgbDelta = sampledRgbDelta(nativeOriginal, finalBitmap),
            )
            val currentValidation = com.nous.camera.core.model.pipeline.QualityValidationOutput(finalBitmap, report)
            validation = currentValidation
            listOf(firstValidation.validatedBitmap, currentRouterOutput.enhancedBitmap, safeBitmap, secondValidation?.validatedBitmap)
                .filterNotNull().distinct().forEach { bitmap ->
                    if (bitmap !== finalBitmap && bitmap !== nativeOriginal && bitmap !== ownedRawBitmap && !bitmap.isRecycled) bitmap.recycle()
                }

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
