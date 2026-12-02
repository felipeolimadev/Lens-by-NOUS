package com.nous.camera.engine.analyzer

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 3-level computational photography analyzer implementing [ImageAnalyzer]:
 * Level A: pure math metrics on <= 512px proxy (<15ms).
 * Level B: offline ML Kit face detection + skin chroma sampling.
 * Level C: backlit portrait and intentional low-key night classification.
 */
class DefaultImageAnalyzer(
    private val faceAnalyzer: MlKitFaceAnalyzer = MlKitFaceAnalyzer(),
) : ImageAnalyzer, AutoCloseable {

    override suspend fun analyze(bitmap: Bitmap): ImageDiagnosis = withContext(Dispatchers.Default) {
        val startMs = SystemClock.elapsedRealtime()
        val maxSide = max(bitmap.width, bitmap.height)
        val shouldScale = maxSide > PROXY_MAX_SIDE_PX
        val proxyBitmap = if (shouldScale) {
            val scale = PROXY_MAX_SIDE_PX.toFloat() / maxSide.toFloat()
            val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        } else {
            bitmap
        }

        try {
            val pw = proxyBitmap.width
            val ph = proxyBitmap.height
            val argb = IntArray(pw * ph)
            proxyBitmap.getPixels(argb, 0, pw, 0, 0, pw, ph)

            // Level A
            val metrics = PurePixelMetrics.analyzePixels(argb, pw, ph)

            // Level B
            val faceOutput = faceAnalyzer.detectAndMeasure(
                proxyBitmap = proxyBitmap,
                proxyArgb = argb,
                width = pw,
                height = ph,
                fallbackMeanLuminance = metrics.meanLuminance,
            )

            // Level C
            val faces = faceOutput.faces
            val bgLuma = faceOutput.backgroundLuminance
            val minFace = faces.minOfOrNull { it.faceLuminance }

            val isBacklitPortrait = minFace != null &&
                (bgLuma - minFace) > 0.22f &&
                minFace < 0.38f

            val isIntentionalLowKeyNight = metrics.meanLuminance < 0.22f &&
                metrics.shadowClipRatio > 0.35f &&
                metrics.p95Luminance > 0.78f &&
                faces.all { it.faceLuminance >= 0.42f }

            val sceneProfile = classifySceneProfile(
                metrics = metrics,
                faces = faces,
                isBacklitPortrait = isBacklitPortrait,
                isIntentionalLowKeyNight = isIntentionalLowKeyNight,
            )

            val durationMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)

            ImageDiagnosis(
                width = bitmap.width,
                height = bitmap.height,
                meanLuminance = metrics.meanLuminance,
                p05Luminance = metrics.p05Luminance,
                p95Luminance = metrics.p95Luminance,
                shadowClipRatio = metrics.shadowClipRatio,
                highlightClipRatio = metrics.highlightClipRatio,
                contrastSpan = metrics.contrastSpan,
                sharpnessScore = metrics.sharpnessScore,
                noiseEstimate = metrics.noiseEstimate,
                labMeanA = metrics.labMeanA,
                labMeanB = metrics.labMeanB,
                saturationMean = metrics.saturationMean,
                faces = faces,
                backgroundLuminance = bgLuma,
                isIntentionalLowKeyNight = isIntentionalLowKeyNight,
                sceneProfile = sceneProfile,
                analysisDurationMs = durationMs,
            )
        } finally {
            if (shouldScale && proxyBitmap !== bitmap && !proxyBitmap.isRecycled) {
                proxyBitmap.recycle()
            }
        }
    }

    override fun analyzeLiveFrame(
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
    ): LiveSceneHint {
        val live = PurePixelMetrics.analyzeLumaBytes(lumaBytes, width, height)
        val profile = when {
            live.isIntentionalLowKeyNight -> SceneProfile.LOW_KEY_NIGHT
            live.meanLuminance < 0.34f || live.shadowClipRatio > 0.22f -> SceneProfile.LOW_LIGHT
            live.highlightClipRatio >= 0.05f || live.meanLuminance > 0.76f -> SceneProfile.OVEREXPOSED
            live.contrastSpan < 0.32f -> SceneProfile.FLAT_CONTRAST
            else -> SceneProfile.BALANCED
        }
        return LiveSceneHint(
            profile = profile,
            label = profile.displayLabel,
            meanLuminance = live.meanLuminance,
            hasFace = false,
            highlightClipRatio = live.highlightClipRatio,
        )
    }

    override fun close() {
        faceAnalyzer.close()
    }

    private fun classifySceneProfile(
        metrics: PixelMetricsResult,
        faces: List<FaceRegion>,
        isBacklitPortrait: Boolean,
        isIntentionalLowKeyNight: Boolean,
    ): SceneProfile {
        val minFace = faces.minOfOrNull { it.faceLuminance }
        return when {
            isIntentionalLowKeyNight -> SceneProfile.LOW_KEY_NIGHT
            isBacklitPortrait -> SceneProfile.BACKLIT_PORTRAIT
            minFace != null && minFace < 0.38f && metrics.meanLuminance < 0.40f ->
                SceneProfile.PORTRAIT_LOW_LIGHT
            metrics.meanLuminance < 0.36f || metrics.shadowClipRatio > 0.20f ->
                SceneProfile.LOW_LIGHT
            metrics.highlightClipRatio >= 0.05f || metrics.meanLuminance > 0.76f ->
                SceneProfile.OVEREXPOSED
            metrics.contrastSpan < 0.34f -> SceneProfile.FLAT_CONTRAST
            abs(metrics.labMeanA) >= 7f || abs(metrics.labMeanB) >= 9f ->
                SceneProfile.WARM_COOL_CAST
            else -> SceneProfile.BALANCED
        }
    }

    companion object {
        private const val PROXY_MAX_SIDE_PX = 512
    }
}
