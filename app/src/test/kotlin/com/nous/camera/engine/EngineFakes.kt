package com.nous.camera.engine

import android.graphics.Bitmap
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.core.model.pipeline.RouterOutput
import com.nous.camera.engine.router.OnnxDepthEstimatorRunner

/**
 * Deterministic test double for [ImageAnalyzer] avoiding Mockito on CameraX/Bitmap types.
 */
class FakeImageAnalyzer(
    var diagnosisToReturn: ImageDiagnosis = defaultBalancedDiagnosis(),
    var liveHintToReturn: LiveSceneHint = LiveSceneHint(
        profile = SceneProfile.BALANCED,
        label = SceneProfile.BALANCED.displayLabel,
        meanLuminance = 0.52f,
        hasFace = false,
        highlightClipRatio = 0f,
    ),
    var depthEstimatorRunner: OnnxDepthEstimatorRunner? = null,
) : ImageAnalyzer {

    var analyzeCallCount: Int = 0
        private set
    var liveFrameCallCount: Int = 0
        private set

    override suspend fun analyze(bitmap: Bitmap): ImageDiagnosis {
        analyzeCallCount++
        return diagnosisToReturn.copy(width = bitmap.width, height = bitmap.height)
    }

    override fun analyzeLiveFrame(
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
    ): LiveSceneHint {
        liveFrameCallCount++
        return liveHintToReturn
    }

    companion object {
        fun defaultBalancedDiagnosis(): ImageDiagnosis = ImageDiagnosis(
            width = 4000,
            height = 3000,
            meanLuminance = 0.52f,
            p05Luminance = 0.14f,
            p95Luminance = 0.84f,
            shadowClipRatio = 0.02f,
            highlightClipRatio = 0.01f,
            contrastSpan = 0.70f,
            sharpnessScore = 0.020f,
            noiseEstimate = 0.005f,
            labMeanA = 1.2f,
            labMeanB = 2.0f,
            saturationMean = 0.34f,
            faces = emptyList(),
            backgroundLuminance = 0.52f,
            isIntentionalLowKeyNight = false,
            sceneProfile = SceneProfile.BALANCED,
            analysisDurationMs = 12L,
        )
    }
}

/**
 * Deterministic test double for [EnhancementRouter] recording invoked plans.
 */
class FakeEnhancementRouter(
    var acceleratorLabel: String = "Fake-CPU-Deterministic",
    var durationMs: Long = 18L,
    private val transform: ((Bitmap, EnhancementPlan) -> Bitmap)? = null,
) : EnhancementRouter {

    val recordedPlans = mutableListOf<EnhancementPlan>()

    override suspend fun process(
        nativeBitmap: Bitmap,
        diagnosis: ImageDiagnosis,
        plan: EnhancementPlan,
    ): RouterOutput {
        recordedPlans += plan
        val out = transform?.invoke(nativeBitmap, plan) ?: nativeBitmap
        return RouterOutput(
            enhancedBitmap = out,
            activeAccelerator = acceleratorLabel,
            durationMs = durationMs,
        )
    }
}
