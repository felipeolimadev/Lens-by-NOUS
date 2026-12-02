package com.nous.camera.core.model

/**
 * Retângulo normalizado em coordenadas [0f, 1f] independente de APIs Android,
 * garantindo testes unitários puros na JVM para o motor de decisão.
 */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

/**
 * Métricas fotométricas e cromáticas coletadas em uma região facial detectada.
 */
data class FaceRegion(
    val boundsNormalized: NormalizedRect,
    val faceLuminance: Float,
    val skinChromaA: Float,
    val skinChromaB: Float,
)

/**
 * Leitura leve de cena gerada no visor em baixa resolução (~4 fps).
 */
data class LiveSceneHint(
    val profile: SceneProfile,
    val label: String,
    val meanLuminance: Float,
    val hasFace: Boolean,
    val highlightClipRatio: Float,
)

/**
 * Diagnóstico completo de exposição, contraste, nitidez, ruído, cor e rostos.
 */
data class ImageDiagnosis(
    val width: Int,
    val height: Int,
    val meanLuminance: Float,
    val p05Luminance: Float,
    val p95Luminance: Float,
    val shadowClipRatio: Float,
    val highlightClipRatio: Float,
    val contrastSpan: Float,
    val sharpnessScore: Float,
    val noiseEstimate: Float,
    val labMeanA: Float,
    val labMeanB: Float,
    val saturationMean: Float,
    val faces: List<FaceRegion>,
    val backgroundLuminance: Float,
    val isIntentionalLowKeyNight: Boolean,
    val sceneProfile: SceneProfile,
    val analysisDurationMs: Long,
) {
    val hasPortrait: Boolean get() = faces.isNotEmpty()
    val minFaceLuminance: Float? get() = faces.minOfOrNull { it.faceLuminance }
}
