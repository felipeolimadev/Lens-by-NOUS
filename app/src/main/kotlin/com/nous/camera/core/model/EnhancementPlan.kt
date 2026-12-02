package com.nous.camera.core.model

/**
 * Etapas atômicas possíveis no pipeline de revelação computacional.
 */
enum class OperationType(val displayTitle: String) {
    ADAPTIVE_PHOTO_RETOUCH("Revelação AdaptivePhotoNet"),
    EXPOSURE_CURVE_RECOVERY("Curva tonal e exposição"),
    PORTRAIT_SELECTIVE_FILL("Preenchimento facial"),
    WHITE_BALANCE_NEUTRALIZATION("Balanço de branco"),
    LOCAL_CONTRAST_LAB_CLAHE("Contraste local LAB"),
    TONAL_S_CURVE_AND_PRESENCE("Curva óptica e presença"),
    SELECTIVE_COLOR_VIBRANCE("Vibrância seletiva e cor"),
    SHADOW_CHROMA_DENOISE("Redução de ruído cromático"),
    OPTICAL_MICRO_SHARPEN("Micro-nitidez óptica"),
}

data class PlannedOperation(
    val type: OperationType,
    val strength: Float,
    val rationale: String,
)

data class SkippedOperation(
    val type: OperationType,
    val reason: String,
)

/**
 * Plano auditável gerado pelo DecisionEngine a partir de [ImageDiagnosis].
 */
data class EnhancementPlan(
    val sceneProfile: SceneProfile,
    val summaryLabel: String,
    val isAlreadyBalanced: Boolean,
    val operations: List<PlannedOperation>,
    val skipped: List<SkippedOperation>,
)
