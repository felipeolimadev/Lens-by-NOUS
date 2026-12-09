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
            val total = width * height
            val origPixels = IntArray(total)
            val enhPixels = IntArray(total)
            alignedOrig.getPixels(origPixels, 0, width, 0, 0, width, height)
            enhanced.getPixels(enhPixels, 0, width, 0, 0, width, height)

            val outPixels = IntArray(total)
            for (i in 0 until total) {
                val op = origPixels[i]
                val ep = enhPixels[i]
                val a = ep ushr 24
                val or = (op ushr 16) and 0xFF
                val og = (op ushr 8) and 0xFF
                val ob = op and 0xFF

                val er = (ep ushr 16) and 0xFF
                val eg = (ep ushr 8) and 0xFF
                val eb = ep and 0xFF

                val r = (or + clampedAlpha * (er - or)).roundToInt().coerceIn(0, 255)
                val g = (og + clampedAlpha * (eg - og)).roundToInt().coerceIn(0, 255)
                val b = (ob + clampedAlpha * (eb - ob)).roundToInt().coerceIn(0, 255)
                outPixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }

            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(outPixels, 0, width, 0, 0, width, height)
            }
        } finally {
            if (alignedOrig !== original && !alignedOrig.isRecycled) {
                alignedOrig.recycle()
            }
        }
    }
}
