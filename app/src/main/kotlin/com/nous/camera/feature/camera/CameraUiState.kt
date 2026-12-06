package com.nous.camera.feature.camera

import com.nous.camera.core.model.LiveSceneHint

/**
 * Modos de flash suportados pelo visor do NOUS-Camera.
 */
enum class CameraFlashMode(val label: String) {
    AUTO("Auto"),
    ON("Ligado"),
    OFF("Desligado"),
}

/**
 * Lentes selecionáveis no visor.
 */
enum class CameraLensFacing(val label: String) {
    BACK("Câmera traseira"),
    FRONT("Câmera frontal"),
}

enum class AutoSaveStatus {
    IDLE,
    SAVING,
    SAVED,
    FAILED,
}

/**
 * Posição normalizada [0f, 1f] do retículo de foco e medição no visor.
 */
data class FocusReticleState(
    val normalizedX: Float,
    val normalizedY: Float,
    val isVisible: Boolean = true,
)

/**
 * Estado selado da tela do visor óptico (CameraScreen).
 */
sealed interface CameraUiState {
    data object Initializing : CameraUiState

    data object PermissionPriming : CameraUiState

    data object PermissionDenied : CameraUiState

    data class Ready(
        val flashMode: CameraFlashMode = CameraFlashMode.AUTO,
        val lensFacing: CameraLensFacing = CameraLensFacing.BACK,
        val liveSceneHint: LiveSceneHint? = null,
        val focusReticle: FocusReticleState? = null,
        val exposureBiasIndex: Int = 0,
        val exposureRange: IntRange = DEFAULT_EXPOSURE_RANGE,
        val exposureStepEv: Float = DEFAULT_EXPOSURE_STEP_EV,
        val captureErrorMessage: String? = null,
        val latestCaptureUri: String? = null,
        val latestCaptureSourceUri: String? = null,
        val autoCaptureJobId: String? = null,
        val autoSaveStatus: AutoSaveStatus = AutoSaveStatus.IDLE,
        val autoSaveErrorMessage: String? = null,
        val rebindGeneration: Int = 0,
    ) : CameraUiState

    data class Capturing(
        val flashMode: CameraFlashMode = CameraFlashMode.AUTO,
        val lensFacing: CameraLensFacing = CameraLensFacing.BACK,
        val liveSceneHint: LiveSceneHint? = null,
        val focusReticle: FocusReticleState? = null,
        val exposureBiasIndex: Int = 0,
        val exposureRange: IntRange = DEFAULT_EXPOSURE_RANGE,
        val exposureStepEv: Float = DEFAULT_EXPOSURE_STEP_EV,
        val autoCaptureJobId: String? = null,
        val latestCaptureUri: String? = null,
        val latestCaptureSourceUri: String? = null,
        val autoSaveStatus: AutoSaveStatus = AutoSaveStatus.IDLE,
        val autoSaveErrorMessage: String? = null,
        val rebindGeneration: Int = 0,
    ) : CameraUiState

    data class HardwareError(
        val message: String,
    ) : CameraUiState

    companion object {
        val DEFAULT_EXPOSURE_RANGE: IntRange = -4..4
        const val DEFAULT_EXPOSURE_STEP_EV: Float = 0.5f
    }
}
