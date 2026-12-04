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
}
