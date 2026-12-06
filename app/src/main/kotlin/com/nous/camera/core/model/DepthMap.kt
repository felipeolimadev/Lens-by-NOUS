package com.nous.camera.core.model

/**
 * Mapa de profundidade monocular normalizado [0f, 1f] produzido pelo
 * Depth Anything V2 (PH-05). Usado para mascara de cena e ajuste seletivo
 * de profundidade no pipeline NOUS Photonic 2.0.
 */
data class DepthMap(
    val width: Int,
    val height: Int,
    val normalizedDepth: FloatArray,
    val subjectDepthMedian: Float,
    val backgroundDepthMedian: Float,
    val depthSeparationScore: Float,
) {
    init {
        require(width > 0) { "largura deve ser positiva" }
        require(height > 0) { "altura deve ser positiva" }
        require(normalizedDepth.size == width * height) {
            "normalizedDepth deve conter width * height elementos"
        }
        require(java.lang.Float.isFinite(subjectDepthMedian)) { "subjectDepthMedian deve ser finito" }
        require(java.lang.Float.isFinite(backgroundDepthMedian)) { "backgroundDepthMedian deve ser finito" }
        require(java.lang.Float.isFinite(depthSeparationScore)) { "depthSeparationScore deve ser finito" }
    }

    val totalPixels: Int get() = width * height

    /**
     * Retorna o valor de profundidade em [0f, 1f] para a coordenada (x, y).
     */
    fun depthAt(x: Int, y: Int): Float {
        require(x in 0 until width) { "x fora do intervalo" }
        require(y in 0 until height) { "y fora do intervalo" }
        return normalizedDepth[y * width + x]
    }

    /** Resamples a proxy depth map for native-resolution consumers. */
    fun resizedTo(targetWidth: Int, targetHeight: Int): DepthMap {
        require(targetWidth > 0 && targetHeight > 0)
        if (targetWidth == width && targetHeight == height) return this
        val output = FloatArray(targetWidth * targetHeight)
        for (y in 0 until targetHeight) {
            val sourceY = ((y + 0.5f) * height / targetHeight - 0.5f).coerceIn(0f, (height - 1).toFloat())
            val y0 = sourceY.toInt()
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val fy = sourceY - y0
            for (x in 0 until targetWidth) {
                val sourceX = ((x + 0.5f) * width / targetWidth - 0.5f).coerceIn(0f, (width - 1).toFloat())
                val x0 = sourceX.toInt()
                val x1 = (x0 + 1).coerceAtMost(width - 1)
                val fx = sourceX - x0
                val top = normalizedDepth[y0 * width + x0] * (1f - fx) +
                    normalizedDepth[y0 * width + x1] * fx
                val bottom = normalizedDepth[y1 * width + x0] * (1f - fx) +
                    normalizedDepth[y1 * width + x1] * fx
                output[y * targetWidth + x] = top * (1f - fy) + bottom * fy
            }
        }
        return copy(width = targetWidth, height = targetHeight, normalizedDepth = output)
    }
}
