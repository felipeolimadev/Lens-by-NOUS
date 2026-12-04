package com.nous.camera.core.model

/**
 * Etapas fotográficas completas do pipeline NOUS Photonic 2.0.
 * Representa todas as operações atômicas de revelação computacional,
 * da recuperação de exposição à proteção final de altas-luzes e tom de pele.
 */
enum class OperationType(val displayTitle: String) {
    EXPOSURE_AND_CCM_RECOVERY("Exposicao e matriz de cor"),
    ADAPTIVE_PHOTO_RETOUCH("Revelacao parametrica base"),
    MASKED_3D_LUT_GRADING("Gradacao 3D LUT por mascara"),
    PORTRAIT_RELIGHT_AND_FILL("Preenchimento e reluzimento retrato"),
    GENERATIVE_TEXTURE_SYNTHESIS("Síntese de textura e limpeza"),
    FACE_DETAIL_RESTORATION("Restauracao de detalhes faciais"),
    FREQUENCY_SEPARATION_FUSION("Fusao por separacao de frequencias"),
    OPTICAL_DEPTH_BOKEH("Desfoque optico por profundidade"),
    HIGHLIGHT_AND_SKIN_GUARD("Protecao altas luzes e tom de pele"),
    RAW_HDR_MERGE("Fusao de burst RAW"),
    NEURAL_AWB("Balanco de branco neural"),
    RESIDUAL_DENOISE("Reducao de ruido residual"),
    NIGHT_RESTORATION("Restauracao noturna"),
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
 * O audit trail cobre 100% de [OperationType.entries] em todos os ramos:
 * cada tipo aparece exatamente uma vez, em [operations] ou em [skipped].
 */
data class EnhancementPlan(
    val sceneProfile: SceneProfile,
    val summaryLabel: String,
    val isAlreadyBalanced: Boolean,
    val operations: List<PlannedOperation>,
    val skipped: List<SkippedOperation>,
)
