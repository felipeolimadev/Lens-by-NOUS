package com.nous.camera.core.model

import android.graphics.Bitmap
import com.nous.camera.core.model.pipeline.OperationExecution

/**
 * Resultado completo de uma sessão de revelação pronto para exibição em 60fps e exportação.
 */
data class EnhancementResult(
    val diagnosis: ImageDiagnosis,
    val plan: EnhancementPlan,
    val qualityReport: QualityReport,
    val originalPreview: Bitmap,
    val enhancedPreview: Bitmap,
    val nativeOriginal: Bitmap,
    val nativeEnhanced: Bitmap,
    val executionTrace: List<OperationExecution> = emptyList(),
)
