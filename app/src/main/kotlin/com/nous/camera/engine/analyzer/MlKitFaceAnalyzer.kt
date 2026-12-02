package com.nous.camera.engine.analyzer

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.NormalizedRect
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.suspendCancellableCoroutine

data class FaceAnalysisOutput(
    val faces: List<FaceRegion>,
    val backgroundLuminance: Float,
)

/**
 * Level-B semantic face detector powered by offline bundled Google ML Kit Face Detection.
 * Extracts normalized bounds and central skin-patch luminance and CIE a*b* chroma.
 */
class MlKitFaceAnalyzer(
    accurateMode: Boolean = true,
) : AutoCloseable {

    private val detector: FaceDetector? by lazy {
        runCatching {
            val mode = if (accurateMode) {
                FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE
            } else {
                FaceDetectorOptions.PERFORMANCE_MODE_FAST
            }
            val options = FaceDetectorOptions.Builder()
                .setPerformanceMode(mode)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
                .setMinFaceSize(0.08f)
                .build()
            FaceDetection.getClient(options)
        }.getOrNull()
    }

    suspend fun detectAndMeasure(
        proxyBitmap: Bitmap,
        proxyArgb: IntArray,
        width: Int,
        height: Int,
        fallbackMeanLuminance: Float,
    ): FaceAnalysisOutput {
        val activeDetector = detector ?: return FaceAnalysisOutput(
            faces = emptyList(),
            backgroundLuminance = fallbackMeanLuminance,
        )

        val detectedFaces = runCatching {
            awaitFaces(activeDetector, InputImage.fromBitmap(proxyBitmap, 0))
        }.getOrDefault(emptyList())

        if (detectedFaces.isEmpty()) {
            return FaceAnalysisOutput(
                faces = emptyList(),
                backgroundLuminance = fallbackMeanLuminance,
            )
        }

        val regions = detectedFaces.mapNotNull { face ->
            measureFaceRegion(face, proxyArgb, width, height)
        }

        if (regions.isEmpty()) {
            return FaceAnalysisOutput(
                faces = emptyList(),
                backgroundLuminance = fallbackMeanLuminance,
            )
        }

        val backgroundLuminance = computeBackgroundLuminance(
            proxyArgb = proxyArgb,
            width = width,
            height = height,
            faces = regions,
            fallbackMeanLuminance = fallbackMeanLuminance,
        )

        return FaceAnalysisOutput(
            faces = regions,
            backgroundLuminance = backgroundLuminance,
        )
    }

    override fun close() {
        runCatching { detector?.close() }
    }

    private suspend fun awaitFaces(
        faceDetector: FaceDetector,
        inputImage: InputImage,
    ): List<Face> = suspendCancellableCoroutine { continuation ->
        faceDetector.process(inputImage)
            .addOnSuccessListener { faces ->
                if (continuation.isActive) {
                    continuation.resume(faces ?: emptyList())
                }
            }
            .addOnFailureListener {
                if (continuation.isActive) {
                    continuation.resume(emptyList())
                }
            }
    }

    private fun measureFaceRegion(
        face: Face,
        proxyArgb: IntArray,
        width: Int,
        height: Int,
    ): FaceRegion? {
        val box = face.boundingBox
        val left = box.left.coerceIn(0, width - 1)
        val top = box.top.coerceIn(0, height - 1)
        val right = box.right.coerceIn(left + 1, width)
        val bottom = box.bottom.coerceIn(top + 1, height)

        val boxW = right - left
        val boxH = bottom - top
        if (boxW < 4 || boxH < 4) return null

        // Sample the central 50% patch to isolate facial skin from hair and background.
        val patchLeft = (left + boxW * 0.25f).toInt().coerceIn(left, right - 1)
        val patchRight = (right - boxW * 0.25f).toInt().coerceIn(patchLeft + 1, right)
        val patchTop = (top + boxH * 0.25f).toInt().coerceIn(top, bottom - 1)
        val patchBottom = (bottom - boxH * 0.25f).toInt().coerceIn(patchTop + 1, bottom)

        var sumY = 0.0
        var sumA = 0.0
        var sumB = 0.0
        var count = 0

        for (y in patchTop until patchBottom) {
            val rowOffset = y * width
            for (x in patchLeft until patchRight) {
                val argb = proxyArgb[rowOffset + x]
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                sumY += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
                val lab = PurePixelMetrics.rgbToLab(r, g, b)
                sumA += lab.a
                sumB += lab.b
                count++
            }
        }

        if (count == 0) return null

        val normalized = NormalizedRect(
            left = (left.toFloat() / width).coerceIn(0f, 1f),
            top = (top.toFloat() / height).coerceIn(0f, 1f),
            right = (right.toFloat() / width).coerceIn(0f, 1f),
            bottom = (bottom.toFloat() / height).coerceIn(0f, 1f),
        )

        return FaceRegion(
            boundsNormalized = normalized,
            faceLuminance = (sumY / count).toFloat().coerceIn(0f, 1f),
            skinChromaA = (sumA / count).toFloat(),
            skinChromaB = (sumB / count).toFloat(),
        )
    }

    private fun computeBackgroundLuminance(
        proxyArgb: IntArray,
        width: Int,
        height: Int,
        faces: List<FaceRegion>,
        fallbackMeanLuminance: Float,
    ): Float {
        val facePixelBounds = faces.map { f ->
            intArrayOf(
                max(0, (f.boundsNormalized.left * width).toInt()),
                max(0, (f.boundsNormalized.top * height).toInt()),
                min(width, (f.boundsNormalized.right * width).toInt()),
                min(height, (f.boundsNormalized.bottom * height).toInt()),
            )
        }

        var sumY = 0.0
        var count = 0
        val stride = 2
        var y = 0
        while (y < height) {
            val rowOffset = y * width
            var x = 0
            while (x < width) {
                val insideAnyFace = facePixelBounds.any { b ->
                    x in b[0] until b[2] && y in b[1] until b[3]
                }
                if (!insideAnyFace) {
                    sumY += PurePixelMetrics.rec709Luminance(proxyArgb[rowOffset + x])
                    count++
                }
                x += stride
            }
            y += stride
        }

        return if (count == 0) fallbackMeanLuminance else (sumY / count).toFloat().coerceIn(0f, 1f)
    }
}
