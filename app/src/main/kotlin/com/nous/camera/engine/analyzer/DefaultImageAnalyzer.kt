package com.nous.camera.engine.analyzer

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.engine.router.AdaptivePhotoNetRunner
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 3-level computational photography analyzer implementing [ImageAnalyzer]:
 * Level A: pure math metrics on <= 512px proxy (<15ms).
 * Level B: offline ML Kit face detection + skin chroma sampling + subject segmentation.
 * Level C: backlit portrait and intentional low-key night classification.
 */
class DefaultImageAnalyzer(
    private val faceAnalyzer: MlKitFaceAnalyzer = MlKitFaceAnalyzer(),
    private val subjectSegmenter: LiteRtSubjectSegmenter = LiteRtSubjectSegmenter(),
    private val adaptivePhotoNetRunner: AdaptivePhotoNetRunner? = null,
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
            val subjectMask = subjectSegmenter.segmentSubject(
                proxyArgb = argb,
                width = pw,
                height = ph,
                faces = faceOutput.faces,
            )

            // Level C
            val faces = faceOutput.faces
            val bgLuma = subjectMask?.backgroundLuminance ?: faceOutput.backgroundLuminance
            val minFace = faces.minOfOrNull { it.faceLuminance }

            val isBacklitFace = minFace != null &&
                (bgLuma - minFace) > 0.22f &&
                minFace < 0.38f
            val isBacklitSubject = subjectMask != null &&
                (subjectMask.backgroundLuminance - subjectMask.subjectLuminance) > 0.22f &&
                subjectMask.subjectLuminance < 0.38f
            val isBacklitPortrait = isBacklitFace || isBacklitSubject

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

            val adaptiveRecipe = if (isIntentionalLowKeyNight) {
                null
            } else {
                adaptivePhotoNetRunner?.estimateRecipe(
                    bitmap = proxyBitmap,
                    portrait = faces.isNotEmpty(),
                )
            }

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
                midtoneStdDev = metrics.midtoneStdDev,
                subjectMask = subjectMask,
                adaptivePhotoRecipe = adaptiveRecipe,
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

    override suspend fun analyzeLiveFrameWithFaces(
        nv21Bytes: ByteArray,
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
        isFrontCamera: Boolean,
    ): LiveSceneHint = withContext(Dispatchers.Default) {
        val live = PurePixelMetrics.analyzeLumaBytes(lumaBytes, width, height)
        val faceBoxes = faceAnalyzer.detectLiveFaceBoxes(
            nv21Bytes = nv21Bytes,
            width = width,
            height = height,
            rotationDegrees = rotationDegrees,
            isFrontCamera = isFrontCamera,
        )

        val faceLuma = if (faceBoxes.isNotEmpty()) {
            estimateFaceLuma(
                lumaBytes = lumaBytes,
                width = width,
                height = height,
                rotationDegrees = rotationDegrees,
                isFrontCamera = isFrontCamera,
                faceBox = faceBoxes[0],
                fallbackLuma = live.meanLuminance,
            )
        } else {
            live.meanLuminance
        }

        val profile = when {
            faceBoxes.isNotEmpty() && (live.meanLuminance - faceLuma) > 0.20f && faceLuma < 0.38f ->
                SceneProfile.BACKLIT_PORTRAIT
            faceBoxes.isNotEmpty() && faceLuma < 0.36f && live.meanLuminance < 0.40f ->
                SceneProfile.PORTRAIT_LOW_LIGHT
            live.isIntentionalLowKeyNight -> SceneProfile.LOW_KEY_NIGHT
            live.meanLuminance < 0.34f || live.shadowClipRatio > 0.22f -> SceneProfile.LOW_LIGHT
            live.highlightClipRatio >= 0.05f || live.meanLuminance > 0.76f -> SceneProfile.OVEREXPOSED
            live.contrastSpan < 0.32f -> SceneProfile.FLAT_CONTRAST
            else -> SceneProfile.BALANCED
        }

        LiveSceneHint(
            profile = profile,
            label = profile.displayLabel,
            meanLuminance = live.meanLuminance,
            hasFace = faceBoxes.isNotEmpty(),
            highlightClipRatio = live.highlightClipRatio,
            faceBoxes = faceBoxes,
        )
    }

    override fun close() {
        faceAnalyzer.close()
        subjectSegmenter.close()
    }

    private fun estimateFaceLuma(
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
        isFrontCamera: Boolean,
        faceBox: NormalizedRect,
        fallbackLuma: Float,
    ): Float {
        if (width <= 0 || height <= 0 || lumaBytes.size < width * height) {
            return fallbackLuma
        }

        val unmirroredLeft = if (isFrontCamera) (1f - faceBox.right).coerceIn(0f, 1f) else faceBox.left
        val unmirroredRight = if (isFrontCamera) (1f - faceBox.left).coerceIn(0f, 1f) else faceBox.right
        val boxW = (unmirroredRight - unmirroredLeft).coerceAtLeast(0f)
        val boxH = (faceBox.bottom - faceBox.top).coerceAtLeast(0f)
        if (boxW <= 0f || boxH <= 0f) return fallbackLuma

        val patchLeft = (unmirroredLeft + boxW * 0.20f).coerceIn(0f, 1f)
        val patchRight = (unmirroredRight - boxW * 0.20f).coerceIn(patchLeft, 1f)
        val patchTop = (faceBox.top + boxH * 0.20f).coerceIn(0f, 1f)
        val patchBottom = (faceBox.bottom - boxH * 0.20f).coerceIn(patchTop, 1f)

        val normalizedRot = ((rotationDegrees % 360) + 360) % 360
        val gridSteps = 8
        var sumY = 0.0
        var count = 0

        for (gy in 0 until gridSteps) {
            val v = patchTop + (patchBottom - patchTop) * ((gy + 0.5f) / gridSteps.toFloat())
            for (gx in 0 until gridSteps) {
                val u = patchLeft + (patchRight - patchLeft) * ((gx + 0.5f) / gridSteps.toFloat())
                val (sxNorm, syNorm) = when (normalizedRot) {
                    90 -> v to (1f - u)
                    180 -> (1f - u) to (1f - v)
                    270 -> (1f - v) to u
                    else -> u to v
                }
                val sx = (sxNorm * (width - 1)).roundToInt().coerceIn(0, width - 1)
                val sy = (syNorm * (height - 1)).roundToInt().coerceIn(0, height - 1)
                val yByte = lumaBytes[sy * width + sx].toInt() and 0xFF
                sumY += yByte / 255.0
                count++
            }
        }

        return if (count == 0) fallbackLuma else (sumY / count).toFloat().coerceIn(0f, 1f)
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
