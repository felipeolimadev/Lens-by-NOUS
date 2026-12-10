package com.nous.camera.engine.router

import android.graphics.Bitmap
import com.nous.camera.core.model.AdaptivePhotoRecipe
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.pipeline.EnhancementRouter
import com.nous.camera.core.model.pipeline.RouterOutput
import android.os.SystemClock
import com.nous.camera.engine.decision.PointAndShootPolicy
import kotlin.math.max
import kotlin.math.roundToInt

// Legacy dependencies remain injectable while experimental runners are isolated from Auto.
class DefaultEnhancementRouter(
    private val zeroDceRunner: LiteRtZeroDceRunner,
    private val vdsrRunner: LiteRtVdsrDetailRunner,
    private val onnxIatExposureRunner: OnnxIatExposureRunner,
    private val onnxAdaptive3dLutRunner: OnnxAdaptive3dLutRunner,
    private val onnxTextureSynthesisRunner: OnnxTextureSynthesisRunner,
    private val onnxCodeFormerRunner: OnnxCodeFormerRunner,
    private val onnxDepthEstimatorRunner: OnnxDepthEstimatorRunner,
    private val onnxFaceIdentityValidator: OnnxFaceIdentityValidator,
    private val onnxNightEnhancerRunner: OnnxNightEnhancerRunner,
) : EnhancementRouter {

    private val native = NativeResolutionProcessor()
    private val recipeRenderer = AdaptivePhotoRetouchProcessor()

    override suspend fun process(nativeBitmap: Bitmap, diagnosis: ImageDiagnosis, plan: EnhancementPlan): RouterOutput {
        val start = SystemClock.elapsedRealtime()
        val width = nativeBitmap.width
        val height = nativeBitmap.height
        val outcomes = plan.skipped.associate { it.type to "skipped" }.toMutableMap()
        val models = mutableListOf<String>()
        val executors = mutableListOf<String>()
        var current = nativeBitmap
        var pixels: IntArray? = null

        fun buffer(): IntArray = pixels ?: IntArray(width * height).also {
            current.getPixels(it, 0, width, 0, 0, width, height)
            pixels = it
        }
        fun replace(next: Bitmap) {
            if (current !== nativeBitmap && current !== next && !current.isRecycled) current.recycle()
            current = next
            pixels = null
        }
        fun flush() {
            val pending = pixels ?: return
            replace(Bitmap.createBitmap(pending, width, height, Bitmap.Config.ARGB_8888))
        }
        suspend fun tone(strength: Float, over: Boolean): String {
            flush()
            val scale = minOf(1f, 512f / max(width, height))
            val pw = (width * scale).roundToInt().coerceAtLeast(1)
            val ph = (height * scale).roundToInt().coerceAtLeast(1)
            val proxy = Bitmap.createScaledBitmap(current, pw, ph, true)
            val argb = IntArray(pw * ph)
            try { proxy.getPixels(argb, 0, pw, 0, 0, pw, ph) }
            finally { if (proxy !== current) proxy.recycle() }
            val maps = zeroDceRunner.estimateCurveMaps(argb, pw, ph, strength, over)
            native.applyZeroDceCurveMaps(buffer(), width, height, maps)
            executors += maps.activeAccelerator
            val neural = maps.activeAccelerator.contains("LiteRT", ignoreCase = true)
            if (neural) models += "Zero-DCE"
            return if (neural) "executed" else "fallback:analytical_curve"
        }
        try {
            for (op in plan.operations) {
                val status = when (op.type) {
                    OperationType.RAW_HDR_MERGE -> if (diagnosis.hasRawBurst) "executed" else "skipped"
                    OperationType.NIGHT_RESTORATION -> {
                        flush()
                        val result = try { onnxNightEnhancerRunner.enhance(
                            current, op.strength, NightEnhancementProtection(
                                isIntentionalLowKeyNight = diagnosis.isIntentionalLowKeyNight,
                                noiseEstimate = diagnosis.residualNoiseLevel,
                                skyMask = diagnosis.skyMask, skinMask = diagnosis.skinMask,
                            ),
                        ) } finally {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                onnxNightEnhancerRunner.invalidateLoadedModel()
                            }
                        }
                        if (result != null) {
                            replace(result)
                            models += "HVI-CIDNet"
                            executors += "ONNX HVI-CIDNet"
                            "executed"
                        } else if (!diagnosis.isIntentionalLowKeyNight) {
                            tone(op.strength.coerceAtMost(0.35f), false)
                            "fallback:night_tonal_curve"
                        } else "skipped"
                    }
                    OperationType.EXPOSURE_AND_CCM_RECOVERY ->
                        tone(op.strength, PointAndShootPolicy.shouldReduceExposure(diagnosis))
                    OperationType.PORTRAIT_RELIGHT_AND_FILL -> {
                        if (diagnosis.faces.isEmpty() && diagnosis.subjectMask == null) "skipped"
                        else {
                            native.applyPortraitSelectiveFill(buffer(), width, height, diagnosis.faces,
                                op.strength.coerceAtMost(0.55f), diagnosis.subjectMask)
                            executors += "Kotlin selective fill"
                            "executed"
                        }
                    }
                    OperationType.ADAPTIVE_PHOTO_RETOUCH -> {
                        val recipe = diagnosis.adaptivePhotoRecipe
                        if (recipe != null) {
                            recipeRenderer.apply(buffer(), width, height, naturalRecipe(recipe), op.strength)
                            models += "AdaptivePhotoNet"
                            executors += "Kotlin parametric renderer"
                            "executed"
                        } else {
                            native.applyTonalSCurveAndPresence(buffer(), width, height, op.strength)
                            executors += "Kotlin tonal contrast"
                            "fallback:tonal_contrast"
                        }
                    }
                    OperationType.RESIDUAL_DENOISE -> {
                        PointAndShootChromaDenoise.apply(buffer(), width, height, op.strength)
                        executors += "Kotlin chroma denoise"
                        "fallback:chroma_denoise"
                    }
                    else -> "skipped:experimental"
                }
                outcomes[op.type] = status
            }
            flush()
            // Never hand the input bitmap to callers as an owned result.
            if (current === nativeBitmap) current = nativeBitmap.copy(Bitmap.Config.ARGB_8888, false)
            return RouterOutput(current, executors.distinct().joinToString(" + ").ifEmpty { "Original" },
                SystemClock.elapsedRealtime() - start, models.distinct(), outcomes.toMap())
        } catch (error: Throwable) {
            if (current !== nativeBitmap && !current.isRecycled) current.recycle()
            throw error
        }
    }

    private fun naturalRecipe(recipe: AdaptivePhotoRecipe): AdaptivePhotoRecipe {
        val p = recipe.parameters.toMutableList()
        // Avoid aesthetic changes to the scene's white balance, split toning and vignette.
        p[0] = p[0].coerceIn(-0.35f, 0.35f)
        p[1] = 0f; p[2] = 0f
        p[3] = p[3].coerceIn(-0.25f, 0.25f)
        p[4] = p[4].coerceIn(-0.25f, 0.25f)
        p[5] = p[5].coerceIn(-0.25f, 0.25f)
        for (i in 6..10) {
            val neutral = (i - 6) / 4f
            p[i] = p[i].coerceIn((neutral - 0.08f).coerceAtLeast(0f), (neutral + 0.08f).coerceAtMost(1f))
            if (i > 6) p[i] = max(p[i], p[i - 1])
        }
        p[11] = 0f; p[12] = 0f
        p[13] = p[13].coerceIn(-0.10f, 0.10f)
        p[14] = p[14].coerceIn(-0.10f, 0.10f)
        p[15] = 0f; p[16] = 0f
        return recipe.copy(parameters = p)
    }
}
