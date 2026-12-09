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
 * Máscara contínua de sujeito vs fundo normalizada para separar assunto sem halos.
 */
data class SubjectMask(
    val width: Int,
    val height: Int,
    val alpha: FloatArray,
    val subjectLuminance: Float,
    val backgroundLuminance: Float,
    val coverageRatio: Float,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SubjectMask) return false
        return width == other.width &&
            height == other.height &&
            alpha.contentEquals(other.alpha) &&
            subjectLuminance == other.subjectLuminance &&
            backgroundLuminance == other.backgroundLuminance &&
            coverageRatio == other.coverageRatio
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + alpha.contentHashCode()
        result = 31 * result + subjectLuminance.hashCode()
        result = 31 * result + backgroundLuminance.hashCode()
        result = 31 * result + coverageRatio.hashCode()
        return result
    }
}

/**
 * Interpreted output from AdaptivePhotoNet. The neural model predicts these
 * adjustments from a 224x224 preview; the native-resolution renderer applies them.
 */
data class AdaptivePhotoRecipe(
    val styleId: Int,
    val parameters: List<Float>,
    val sceneProbabilities: List<Float>,
) {
    init {
        require(styleId in 0..5)
        require(parameters.size == PARAMETER_COUNT)
        require(sceneProbabilities.size == SCENE_COUNT)
        require(parameters.all(Float::isFinite) && sceneProbabilities.all(Float::isFinite))
    }

    operator fun get(index: Int): Float = parameters[index]

    companion object {
        const val PARAMETER_COUNT = 21
        const val SCENE_COUNT = 10
    }
}

/**
 * Leitura leve de cena gerada no visor em baixa resolução (~4 fps).
 */
data class LiveSceneHint(
    val profile: SceneProfile,
    val label: String,
    val meanLuminance: Float,
    val hasFace: Boolean,
    val highlightClipRatio: Float,
    val faceBoxes: List<NormalizedRect> = emptyList(),
)

/**
 * Diagnóstico completo de exposição, contraste, nitidez, ruído, cor e rostos.
 */
enum class FaceDetectionStatus { NOT_RUN, UNAVAILABLE, FAILED, NO_FACES, DETECTED, NO_VALID_REGIONS }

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
    val midtoneStdDev: Float = 0.22f,
    val subjectMask: SubjectMask? = null,
    val adaptivePhotoRecipe: AdaptivePhotoRecipe? = null,
    val adaptivePhotoNetStatus: String = "not_attempted",
    val adaptivePhotoNetDurationMs: Long = 0L,
    val adaptivePhotoNetFailure: String? = null,
    // Máscaras semânticas normalizadas [0f, 1f] na resolução do proxy (width * height).
    val skinMask: FloatArray = floatArrayOf(),
    val skyMask: FloatArray = floatArrayOf(),
    val backgroundMask: FloatArray = floatArrayOf(),
    // Mapa de profundidade monocular normalizado [0f, 1f] (integração PH-05).
    val depthMapWidth: Int = 0,
    val depthMapHeight: Int = 0,
    val depthMap: FloatArray = floatArrayOf(),
    val subjectDepthMedian: Float = 0f,
    val backgroundDepthMedian: Float = 0f,
    val depthSeparationScore: Float = 0f,
    // Métricas de textura facial agregadas sobre as regioes faciais detectadas.
    val faceSharpnessScore: Float = 0f,
    val faceNoiseEstimate: Float = 0f,
    /** True when the image-level metrics indicate an actual low-light scene. */
    val isNightScene: Boolean = false,
    /** Confidence from 0f to 1f that the scene was captured in low light. */
    val nightConfidence: Float = 0f,
    /** Noise estimate used for conditional night denoising, defaults to [noiseEstimate]. */
    val residualNoiseLevel: Float = noiseEstimate,
    /** ISO reported by capture metadata, 0 means unavailable for imported images. */
    val sensorGainIso: Int = 0,
    /** Whether this diagnosis was produced from an active RAW burst pipeline. */
    val hasRawBurst: Boolean = false,
    val faceDetectionStatus: FaceDetectionStatus = FaceDetectionStatus.NOT_RUN,
) {
    val hasPortrait: Boolean get() = faces.isNotEmpty()
    val minFaceLuminance: Float? get() = faces.minOfOrNull { it.faceLuminance }

    /// Maiscara de sujeito como FloatArray (disponivel via subjectMask.legacy alpha).
    val subjectMaskAlpha: FloatArray
        get() = subjectMask?.alpha ?: floatArrayOf()

    fun hasSubjectMask(): Boolean = subjectMask != null && subjectMask.alpha.isNotEmpty()
    fun hasSkinMask(): Boolean = skinMask.isNotEmpty()
    fun hasSkyMask(): Boolean = skyMask.isNotEmpty()
    fun hasBackgroundMask(): Boolean = backgroundMask.isNotEmpty()
    fun hasDepthMap(): Boolean = depthMap.isNotEmpty()
}
