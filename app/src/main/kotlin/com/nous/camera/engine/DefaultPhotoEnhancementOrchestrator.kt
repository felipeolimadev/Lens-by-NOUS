package com.nous.camera.engine

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.EnhancementResult
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.core.model.pipeline.PhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.ProcessingStage
import com.nous.camera.core.model.pipeline.QualityValidator
import com.nous.camera.engine.decision.DecisionEngine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * End-to-end 4-stage computational photography orchestrator connecting
 * [ImageAnalyzer] -> [DecisionEngine] -> [EnhancementRouter] -> [QualityValidator].
 */
class DefaultPhotoEnhancementOrchestrator(
    private val imageAnalyzer: ImageAnalyzer,
    private val decisionEngine: DecisionEngine,
    private val enhancementRouter: EnhancementRouter,
    private val qualityValidator: QualityValidator,
) : PhotoEnhancementOrchestrator {

    override suspend fun enhance(
        nativeOriginal: Bitmap,
        previewOriginal: Bitmap,
        onStageChanged: (ProcessingStage) -> Unit,
    ): EnhancementResult = withContext(Dispatchers.Default) {
        val totalStartMs = SystemClock.elapsedRealtime()

        onStageChanged(ProcessingStage.ANALYZING)
        val analyzedDiagnosis = imageAnalyzer.analyze(previewOriginal).copy(
            width = nativeOriginal.width,
            height = nativeOriginal.height,
        )

        val plan = decisionEngine.createPlan(analyzedDiagnosis)

        onStageChanged(ProcessingStage.ENHANCING)
        val routerOutput = enhancementRouter.process(
            nativeBitmap = nativeOriginal,
            diagnosis = analyzedDiagnosis,
            plan = plan,
        )

        onStageChanged(ProcessingStage.VALIDATING)
        val elapsedBeforeValidation = (SystemClock.elapsedRealtime() - totalStartMs).coerceAtLeast(1L)
        val validation = qualityValidator.validate(
            originalBitmap = nativeOriginal,
            candidateBitmap = routerOutput.enhancedBitmap,
            diagnosis = analyzedDiagnosis,
            plan = plan,
            activeAccelerator = routerOutput.activeAccelerator,
            totalProcessingMs = elapsedBeforeValidation,
        )

        val enhancedPreview = if (plan.isAlreadyBalanced || plan.operations.isEmpty()) {
            previewOriginal.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            Bitmap.createScaledBitmap(
                validation.validatedBitmap,
                previewOriginal.width.coerceAtLeast(1),
                previewOriginal.height.coerceAtLeast(1),
                true,
            )
        }

        EnhancementResult(
            diagnosis = analyzedDiagnosis,
            plan = plan,
            qualityReport = validation.report,
            originalPreview = previewOriginal,
            enhancedPreview = enhancedPreview,
            nativeOriginal = nativeOriginal,
            nativeEnhanced = validation.validatedBitmap,
        )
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
