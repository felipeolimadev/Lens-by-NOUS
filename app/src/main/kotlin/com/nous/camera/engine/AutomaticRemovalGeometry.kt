package com.nous.camera.engine

import com.nous.camera.core.model.ImageDiagnosis
import kotlin.math.max
import kotlin.math.roundToInt

/** Resolves the analyzer-proxy dimensions used by semantic masks independently of source size. */
internal object AutomaticRemovalGeometry {
    fun resolveMaskSize(
        diagnosis: ImageDiagnosis,
        previewWidth: Int,
        previewHeight: Int,
        proxyMaxSide: Int = ANALYZER_PROXY_MAX_SIDE,
    ): Pair<Int, Int>? {
        if (previewWidth <= 0 || previewHeight <= 0 || proxyMaxSide <= 0) return null
        diagnosis.subjectMask?.let { mask ->
            if (mask.width > 0 && mask.height > 0 && mask.alpha.size == mask.width * mask.height) {
                return mask.width to mask.height
            }
        }
        if (diagnosis.backgroundMask.isEmpty()) return null
        val scale = minOf(1f, proxyMaxSide.toFloat() / max(previewWidth, previewHeight))
        val width = (previewWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (previewHeight * scale).roundToInt().coerceAtLeast(1)
        return if (diagnosis.backgroundMask.size == width * height) width to height else null
    }

    private const val ANALYZER_PROXY_MAX_SIDE = 512
}
