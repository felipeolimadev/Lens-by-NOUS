package com.nous.camera.core.model

import android.graphics.Bitmap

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
    val processingLog: String = "",
    /** Only collected by opt-in benchmark runs; bounded JPEG of unchecked router output. */
    val benchmarkCandidateJpeg: ByteArray? = null,
)
