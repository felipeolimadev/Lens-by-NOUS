package com.nous.camera.feature.reveal

import android.graphics.Bitmap
import com.nous.camera.core.designsystem.components.CompareMode
import com.nous.camera.core.model.EnhancementResult
import com.nous.camera.core.model.pipeline.ProcessingStage
import com.nous.camera.engine.raw.RawBurstCaptureController

/**
 * Evento único de feedback exibido em Snackbar não bloqueante após salvamento ou falha.
 */
data class RevealSnackbarEvent(
    val message: String,
    val actionLabel: String? = null,
    val isError: Boolean = false,
)

/**
 * Estado selado da Sala de Revelação (RevealScreen).
 */
sealed interface RevealUiState {
    data class Processing(
        val previewOriginal: Bitmap? = null,
        val stage: ProcessingStage = ProcessingStage.ANALYZING,
    ) : RevealUiState

    data class Loaded(
        val result: EnhancementResult,
        val intensityPercent: Int = 100,
        val compareMode: CompareMode = CompareMode.SPLIT,
        val splitFraction: Float = 0.5f,
        val isSaving: Boolean = false,
        val isExportingDiagnostic: Boolean = false,
        val hasSaved: Boolean = false,
        val snackbarEvent: RevealSnackbarEvent? = null,
        val rawCapturePayload: RawBurstCaptureController.RawCapturePayload? = null,
    ) : RevealUiState

    data class Error(
        val title: String,
        val message: String,
    ) : RevealUiState
}
