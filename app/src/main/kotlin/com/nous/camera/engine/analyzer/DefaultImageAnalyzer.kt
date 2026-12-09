package com.nous.camera.engine.analyzer

import android.graphics.Bitmap
import android.os.SystemClock
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SubjectMask
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.engine.router.AdaptivePhotoNetRunner
import com.nous.camera.engine.router.OnnxDepthEstimatorRunner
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
    private val depthEstimatorRunner: OnnxDepthEstimatorRunner? = null,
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
            val lumaMap = FloatArray(pw * ph) { i -> PurePixelMetrics.rec709Luminance(argb[i]) }

            // Level B
            val faceOutput = faceAnalyzer.detectAndMeasure(
                proxyBitmap = proxyBitmap,
                proxyArgb = argb,
                width = pw,
                height = ph,
                fallbackMeanLuminance = metrics.meanLuminance,
            )
            // Use cheap geometry for known faces; neural saliency is only useful for a plausible backlit subject without a detected face.
            val useNeuralMask = SubjectInferencePolicy.shouldRunNeural(
                faceOutput.faces.size, metrics.p05Luminance, metrics.p95Luminance, metrics.meanLuminance,
            )
            val subjectMaskResult = try { subjectSegmenter.segmentSubject(
                proxyArgb = argb,
                width = pw,
                height = ph,
                faces = faceOutput.faces,
                allowNeural = useNeuralMask,
            ) } finally {
                if (useNeuralMask) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    subjectSegmenter.releaseSession()
                }
            }

            // --- Mascaras semanticas multiclasse (PH-03) ---
            val skinMask = buildSkinMask(argb, pw, ph, faceOutput.faces)
            val skyMask = buildSkyMask(argb, pw, ph)
            val backgroundMask = buildBackgroundMask(subjectMaskResult, skinMask, skyMask, pw, ph)

            // --- Mapa de profundidade monocular (PH-05) ---
            // Depth estimation is reserved for an explicit portrait mode.
            val depthMapResult: com.nous.camera.core.model.DepthMap? = null
            val depthMapWidth = depthMapResult?.width ?: 0
            val depthMapHeight = depthMapResult?.height ?: 0
            val depthMap = depthMapResult?.normalizedDepth ?: floatArrayOf()
            val subjectDepthMedian = depthMapResult?.subjectDepthMedian ?: 0f
            val backgroundDepthMedian = depthMapResult?.backgroundDepthMedian ?: 0f
            val depthSeparationScore = depthMapResult?.depthSeparationScore ?: 0f

            // Level C
            val faces = faceOutput.faces
            val bgLuma = subjectMaskResult?.backgroundLuminance ?: faceOutput.backgroundLuminance
            val minFace = faces.minOfOrNull { it.faceLuminance }

            val isBacklitFace = minFace != null &&
                (bgLuma - minFace) > 0.22f &&
                minFace < 0.38f
            val isBacklitSubject = subjectMaskResult != null &&
                (subjectMaskResult.backgroundLuminance - subjectMaskResult.subjectLuminance) > 0.22f &&
                subjectMaskResult.subjectLuminance < 0.38f
            val isBacklitPortrait = isBacklitFace || isBacklitSubject

            val nightResult = NightSceneHeuristics.classify(
                meanLuminance = metrics.meanLuminance,
                p05Luminance = metrics.p05Luminance,
                p95Luminance = metrics.p95Luminance,
                shadowClipRatio = metrics.shadowClipRatio,
                noiseEstimate = metrics.noiseEstimate,
            )

            val isIntentionalLowKeyNight = metrics.meanLuminance < 0.22f &&
                metrics.shadowClipRatio > 0.35f &&
                metrics.p95Luminance > 0.78f &&
                faces.all { it.faceLuminance >= 0.42f }

            val sceneProfile = classifySceneProfile(
                metrics = metrics,
                faces = faces,
                isBacklitPortrait = isBacklitPortrait,
                isIntentionalLowKeyNight = isIntentionalLowKeyNight,
                isNightScene = nightResult.isNight,
            )

            // Conditional natural retouch inference; skip when another tonal route is better.
            val needsRecipe = !isIntentionalLowKeyNight && !nightResult.isNight && !isBacklitPortrait &&
                metrics.meanLuminance in 0.36f..0.74f && metrics.contrastSpan < 0.44f && metrics.midtoneStdDev < 0.17f && metrics.noiseEstimate < 0.020f
            val adaptiveInference = if (needsRecipe) adaptivePhotoNetRunner?.estimateRecipeWithTrace(
                bitmap = proxyBitmap,
                portrait = faces.isNotEmpty(),
            ) else null

            // --- Metricas de textura facial (Laplaciano local + MAD local) ---
            val (faceSharpness, faceNoise) = computeFaceTextureMetrics(lumaMap, pw, ph, faces)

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
                faceDetectionStatus = faceOutput.status,
                backgroundLuminance = bgLuma,
                isIntentionalLowKeyNight = isIntentionalLowKeyNight,
                sceneProfile = sceneProfile,
                analysisDurationMs = durationMs,
                midtoneStdDev = metrics.midtoneStdDev,
                subjectMask = subjectMaskResult,
                adaptivePhotoRecipe = adaptiveInference?.recipe,
                adaptivePhotoNetStatus = adaptiveInference?.status ?: if (needsRecipe) "not_configured" else "not_needed",
                adaptivePhotoNetDurationMs = adaptiveInference?.durationMs ?: 0L,
                adaptivePhotoNetFailure = adaptiveInference?.failure,
                skinMask = skinMask,
                skyMask = skyMask,
                backgroundMask = backgroundMask,
                depthMapWidth = depthMapWidth,
                depthMapHeight = depthMapHeight,
                depthMap = depthMap,
                subjectDepthMedian = subjectDepthMedian,
                backgroundDepthMedian = backgroundDepthMedian,
                depthSeparationScore = depthSeparationScore,
                faceSharpnessScore = faceSharpness,
                faceNoiseEstimate = faceNoise,
                isNightScene = nightResult.isNight,
                nightConfidence = nightResult.confidence,
                residualNoiseLevel = metrics.noiseEstimate,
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
        depthEstimatorRunner?.close()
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
        isNightScene: Boolean,
    ): SceneProfile {
        val minFace = faces.minOfOrNull { it.faceLuminance }
        return when {
            isIntentionalLowKeyNight -> SceneProfile.LOW_KEY_NIGHT
            isBacklitPortrait -> SceneProfile.BACKLIT_PORTRAIT
            minFace != null && minFace < 0.38f && metrics.meanLuminance < 0.40f ->
                SceneProfile.PORTRAIT_LOW_LIGHT
            isNightScene -> if (faces.isNotEmpty()) SceneProfile.PORTRAIT_LOW_LIGHT else SceneProfile.LOW_LIGHT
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

    // --- Mascara de pele: CIELAB + reforco em regioes faciais ---
    private fun buildSkinMask(
        argb: IntArray,
        width: Int,
        height: Int,
        faces: List<FaceRegion>,
    ): FloatArray {
        val mask = FloatArray(width * height)
        for (i in 0 until width * height) {
            val px = argb[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val lab = PurePixelMetrics.rgbToLab(r, g, b)
            // Setao de pele em CIELAB: L* moderado, a* avermelhado, b* amarelado
            val isSkin = lab.l > 25f && lab.l < 85f &&
                lab.a > 6f && lab.a < 35f &&
                lab.b > 6f && lab.b < 35f &&
                lab.a > lab.b - 5f
            mask[i] = if (isSkin) 1f else 0f
        }
        // Reforca dentro das regioes faciais detectadas pelo ML Kit
        for (face in faces) {
            val rect = face.boundsNormalized
            val x0 = (rect.left * (width - 1)).roundToInt().coerceIn(0, width - 1)
            val x1 = (rect.right * (width - 1)).roundToInt().coerceIn(0, width - 1)
            val y0 = (rect.top * (height - 1)).roundToInt().coerceIn(0, height - 1)
            val y1 = (rect.bottom * (height - 1)).roundToInt().coerceIn(0, height - 1)
            for (y in y0..y1) {
                val row = y * width
                for (x in x0..x1) {
                    mask[row + x] = 1f
                }
            }
        }
        return mask
    }

    // --- Mascara de ceu: dominancia azul (CIELAB) + posicao vertical superior ---
    private fun buildSkyMask(argb: IntArray, width: Int, height: Int): FloatArray {
        val mask = FloatArray(width * height)
        val skyBottom = (height * 0.72f).roundToInt()
        for (y in 0 until height) {
            val row = y * width
            val ny = y.toFloat() / height
            for (x in 0 until width) {
                val px = argb[row + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val lab = PurePixelMetrics.rgbToLab(r, g, b)
                // Ceu: mais azul que amarelo, claridade moderada, regiao superior
                val isSky = lab.b < lab.a - 5f &&
                    lab.l > 30f &&
                    ny < 0.72f &&
                    b > r + 15f
                mask[row + x] = if (isSky) 1f else 0f
            }
        }
        return mask
    }

    // --- Mascara de fundo: inverso da mascara de sujeito (ou aproximacao sem pele/ceu) ---
    private fun buildBackgroundMask(
        subjectMask: SubjectMask?,
        skinMask: FloatArray,
        skyMask: FloatArray,
        width: Int,
        height: Int,
    ): FloatArray {
        val total = width * height
        val mask = FloatArray(total)
        if (subjectMask != null && subjectMask.alpha.size == total) {
            for (i in 0 until total) {
                mask[i] = (1f - subjectMask.alpha[i]).coerceIn(0f, 1f)
            }
        } else {
            for (i in 0 until total) {
                val fg = max(skinMask[i], skyMask[i])
                mask[i] = (1f - fg).coerceIn(0f, 1f)
            }
        }
        return mask
    }

    // --- Metricas de textura facial: Laplaciano local (nitidez) + MAD local (ruido) ---
    private fun computeFaceTextureMetrics(
        lumaMap: FloatArray,
        width: Int,
        height: Int,
        faces: List<FaceRegion>,
    ): Pair<Float, Float> {
        if (faces.isEmpty()) return Pair(0f, 0f)

        var totalSharpness = 0f
        var totalNoise = 0f
        var count = 0

        for (face in faces) {
            val rect = face.boundsNormalized
            val x0 = (rect.left * (width - 1)).roundToInt().coerceIn(0, width - 1)
            val x1 = (rect.right * (width - 1)).roundToInt().coerceIn(0, width - 1)
            val y0 = (rect.top * (height - 1)).roundToInt().coerceIn(0, height - 1)
            val y1 = (rect.bottom * (height - 1)).roundToInt().coerceIn(0, height - 1)

            val fw = x1 - x0 + 1
            val fh = y1 - y0 + 1
            if (fw < 3 || fh < 3) continue

            // Extrair regiao facial para luma map local
            val faceLuma = FloatArray(fw * fh)
            var idx = 0
            for (y in y0..y1) {
                val srcRow = y * width
                for (x in x0..x1) {
                    faceLuma[idx++] = lumaMap[srcRow + x]
                }
            }

            var faceMean = 0f
            for (v in faceLuma) faceMean += v
            faceMean /= faceLuma.size

            val sharpness = PurePixelMetrics.computeNormalizedLaplacianVariance(faceLuma, fw, fh, faceMean)
            val noise = PurePixelMetrics.computeDarkFlatBlockNoiseMad(faceLuma, fw, fh)

            totalSharpness += sharpness
            totalNoise += noise
            count++
        }

        return if (count > 0) {
            Pair(totalSharpness / count, totalNoise / count)
        } else {
            Pair(0f, 0f)
        }
    }

    companion object {
        private const val PROXY_MAX_SIDE_PX = 512
    }
}
