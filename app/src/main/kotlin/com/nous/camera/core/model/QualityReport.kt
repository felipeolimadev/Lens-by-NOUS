package com.nous.camera.core.model

/**
 * Relatório de preservação óptica emitido pelo QualityGate após o processamento.
 */
data class QualityReport(
    val passed: Boolean,
    val structuralSimilarity: Float,
    val highlightClipDelta: Float,
    val skinHueLocked: Boolean,
    val recommendedAlpha: Float,
    val adjustmentNotes: List<String>,
    val totalProcessingMs: Long,
    val activeAccelerator: String,
    val operationOutcomes: Map<OperationType, String> = emptyMap(),
    val outputMeanRgbDelta: Float? = null,
)
