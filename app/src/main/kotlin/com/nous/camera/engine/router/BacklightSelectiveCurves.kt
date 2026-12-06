package com.nous.camera.engine.router

import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.SubjectMask
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Conservative local tone curve for backlit subjects. It only lifts the dark
 * side of a soft face/subject mask, keeping bright background pixels intact.
 * The implementation is pure Kotlin so its halo and highlight limits are
 * testable without Android or an inference runtime.
 */
object BacklightSelectiveCurves {
    fun apply(
        argb: IntArray,
        width: Int,
        height: Int,
        faces: List<FaceRegion>,
        subjectMask: SubjectMask?,
        strength: Float,
    ): IntArray {
        require(width > 0 && height > 0)
        require(argb.size == width * height)
        val output = argb.copyOf()
        val clampedStrength = strength.coerceIn(0f, 1f)
        if (clampedStrength <= 0f) return output

        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                val faceWeight = faces.maxOfOrNull { featheredFaceWeight(x, y, width, height, it) } ?: 0f
                val subjectWeight = subjectMask?.let { sampleMask(it, x, y, width, height) } ?: 0f
                val localWeight = maxOf(faceWeight, subjectWeight)
                if (localWeight <= 0.001f) continue

                val source = argb[index]
                val r = (source ushr 16) and 0xFF
                val g = (source ushr 8) and 0xFF
                val b = source and 0xFF
                val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                // A soft shoulder prevents local fill from flattening highlights.
                val shadowWeight = ((0.78f - luma) / 0.78f).coerceIn(0f, 1f)
                val shoulder = ((0.96f - luma) / 0.24f).coerceIn(0f, 1f)
                val gain = 1f + clampedStrength * localWeight * shadowWeight * shoulder * 0.62f
                output[index] = argbWithGain(source, gain)
            }
        }
        return output
    }

    private fun featheredFaceWeight(x: Int, y: Int, width: Int, height: Int, face: FaceRegion): Float {
        val bounds = face.boundsNormalized
        val cx = bounds.centerX * width
        val cy = bounds.centerY * height
        val rx = (bounds.width * width * 0.72f).coerceAtLeast(4f)
        val ry = (bounds.height * height * 0.78f).coerceAtLeast(4f)
        val distance = hypot((x - cx) / rx, (y - cy) / ry)
        if (distance >= 1f) return 0f
        val t = ((distance - 0.35f) / 0.65f).coerceIn(0f, 1f)
        return 1f - t * t * (3f - 2f * t)
    }

    private fun sampleMask(mask: SubjectMask, x: Int, y: Int, width: Int, height: Int): Float {
        if (mask.alpha.size != mask.width * mask.height || mask.width <= 0 || mask.height <= 0) return 0f
        val sourceX = ((x + 0.5f) * mask.width / width).toInt().coerceIn(0, mask.width - 1)
        val sourceY = ((y + 0.5f) * mask.height / height).toInt().coerceIn(0, mask.height - 1)
        return mask.alpha[sourceY * mask.width + sourceX].coerceIn(0f, 1f)
    }

    private fun argbWithGain(source: Int, gain: Float): Int {
        val alpha = (source ushr 24) and 0xFF
        val r = (((source ushr 16) and 0xFF) * gain).roundToInt().coerceIn(0, 255)
        val g = (((source ushr 8) and 0xFF) * gain).roundToInt().coerceIn(0, 255)
        val b = ((source and 0xFF) * gain).roundToInt().coerceIn(0, 255)
        return (alpha shl 24) or (r shl 16) or (g shl 8) or b
    }
}
