package com.nous.camera.feature.camera

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nous.camera.core.model.LiveSceneHint
import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.pipeline.ImageAnalyzer
import com.nous.camera.core.model.repository.PhotoRepository
import com.nous.camera.core.model.repository.PreferencesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ViewModel do visor óptico responsável por permissão, controles de câmera,
 * leitura leve de cena (~4 fps) e estado seguro de disparo.
 */
class CameraViewModel(
    private val imageAnalyzer: ImageAnalyzer,
    photoRepository: PhotoRepository,
    preferencesRepository: PreferencesRepository,
    private val createTempCaptureFile: () -> Pair<File, Uri>,
) : ViewModel() {

    private val _uiState = MutableStateFlow<CameraUiState>(CameraUiState.Initializing)
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    val latestPhoto: StateFlow<PhotoRecord?> = photoRepository.observeLatestPhoto()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = null,
        )

    val showFramingGrid: StateFlow<Boolean> = preferencesRepository.preferences
        .map { it.showFramingGrid }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = true,
        )

    @Volatile
    private var lastReadySnapshot = CameraUiState.Ready()
    private val stateLock = Any()
    private val isAnalyzingLiveFrame = AtomicBoolean(false)
    private var focusHideJob: Job? = null

    fun createCaptureFile(): Pair<File, Uri> = createTempCaptureFile()

    fun onPermissionResult(granted: Boolean, shouldShowRationale: Boolean) {
        if (granted) {
            _uiState.update { current ->
                when (current) {
                    is CameraUiState.Ready,
                    is CameraUiState.Capturing -> current
                    else -> lastReadySnapshot
                }
            }
        } else {
            focusHideJob?.cancel()
            _uiState.value = if (shouldShowRationale) {
                CameraUiState.PermissionPriming
            } else {
                CameraUiState.PermissionDenied
            }
        }
    }

    fun onCycleFlashMode() {
        _uiState.update { current ->
            if (current !is CameraUiState.Ready) return@update current
            val nextFlash = when (current.flashMode) {
                CameraFlashMode.AUTO -> CameraFlashMode.ON
                CameraFlashMode.ON -> CameraFlashMode.OFF
                CameraFlashMode.OFF -> CameraFlashMode.AUTO
            }
            val updated = current.copy(flashMode = nextFlash, captureErrorMessage = null)
            lastReadySnapshot = updated
            updated
        }
    }

    fun onToggleCameraLens() {
        focusHideJob?.cancel()
        _uiState.update { current ->
            if (current !is CameraUiState.Ready) return@update current
            val nextLens = when (current.lensFacing) {
                CameraLensFacing.BACK -> CameraLensFacing.FRONT
                CameraLensFacing.FRONT -> CameraLensFacing.BACK
            }
            val updated = current.copy(
                lensFacing = nextLens,
                focusReticle = null,
                exposureBiasIndex = 0,
                captureErrorMessage = null,
            )
            lastReadySnapshot = updated
            updated
        }
    }

    fun onLiveFrameAnalyzed(
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
    ) {
        val hint = imageAnalyzer.analyzeLiveFrame(
            lumaBytes = lumaBytes,
            width = width,
            height = height,
            rotationDegrees = rotationDegrees,
        )
        updateLiveSceneHint(hint)
    }

    fun onLiveFrameAnalyzed(
        nv21Bytes: ByteArray,
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
        isFrontCamera: Boolean,
    ) {
        if (!isAnalyzingLiveFrame.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val hint = imageAnalyzer.analyzeLiveFrameWithFaces(
                    nv21Bytes = nv21Bytes,
                    lumaBytes = lumaBytes,
                    width = width,
                    height = height,
                    rotationDegrees = rotationDegrees,
                    isFrontCamera = isFrontCamera,
                )
                updateLiveSceneHint(hint)
            } finally {
                isAnalyzingLiveFrame.set(false)
            }
        }
    }

    private fun updateLiveSceneHint(hint: LiveSceneHint) {
        synchronized(stateLock) {
            _uiState.update { current ->
                when (current) {
                    is CameraUiState.Ready -> {
                        val updated = current.copy(liveSceneHint = hint)
                        lastReadySnapshot = updated
                        updated
                    }
                    is CameraUiState.Capturing -> current.copy(liveSceneHint = hint)
                    else -> current
                }
            }
        }
    }

    fun onFocusTriggered(normalizedX: Float, normalizedY: Float) {
        val clampedX = normalizedX.coerceIn(0f, 1f)
        val clampedY = normalizedY.coerceIn(0f, 1f)
        _uiState.update { current ->
            if (current !is CameraUiState.Ready) return@update current
            val updated = current.copy(
                focusReticle = FocusReticleState(
                    normalizedX = clampedX,
                    normalizedY = clampedY,
                    isVisible = true,
                ),
                captureErrorMessage = null,
            )
            lastReadySnapshot = updated
            updated
        }
        scheduleFocusReticleTimeout()
    }

    fun onExposureBiasChange(index: Int) {
        _uiState.update { current ->
            if (current !is CameraUiState.Ready) return@update current
            val clamped = index.coerceIn(current.exposureRange.first, current.exposureRange.last)
            val updated = current.copy(exposureBiasIndex = clamped)
            lastReadySnapshot = updated
            updated
        }
        scheduleFocusReticleTimeout()
    }

    fun onExposureCapabilitiesUpdated(
        minIndex: Int,
        maxIndex: Int,
        stepEv: Float,
    ) {
        if (maxIndex <= minIndex) return
        val newRange = minIndex..maxIndex
        val validStep = if (stepEv > 0f) stepEv else CameraUiState.DEFAULT_EXPOSURE_STEP_EV
        _uiState.update { current ->
            if (current !is CameraUiState.Ready) return@update current
            val updated = current.copy(
                exposureRange = newRange,
                exposureStepEv = validStep,
                exposureBiasIndex = current.exposureBiasIndex.coerceIn(newRange.first, newRange.last),
            )
            lastReadySnapshot = updated
            updated
        }
    }

    fun onCaptureStarted() {
        _uiState.update { current ->
            if (current !is CameraUiState.Ready) return@update current
            lastReadySnapshot = current.copy(captureErrorMessage = null)
            CameraUiState.Capturing(
                flashMode = current.flashMode,
                lensFacing = current.lensFacing,
                liveSceneHint = current.liveSceneHint,
                focusReticle = current.focusReticle,
                exposureBiasIndex = current.exposureBiasIndex,
                exposureRange = current.exposureRange,
                exposureStepEv = current.exposureStepEv,
                autoCaptureJobId = current.autoCaptureJobId,
                latestCaptureUri = current.latestCaptureUri,
                latestCaptureSourceUri = current.latestCaptureSourceUri,
                autoSaveStatus = current.autoSaveStatus,
                autoSaveErrorMessage = current.autoSaveErrorMessage,
                rebindGeneration = current.rebindGeneration,
            )
        }
    }

    /** Returns to the live visor as soon as the JPEG is durable in the capture cache. */
    fun onJpegCaptureSaved(uri: String) {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Capturing -> {
                    val updated = CameraUiState.Ready(
                        flashMode = current.flashMode,
                        lensFacing = current.lensFacing,
                        liveSceneHint = current.liveSceneHint,
                        focusReticle = current.focusReticle,
                        exposureBiasIndex = current.exposureBiasIndex,
                        exposureRange = current.exposureRange,
                        exposureStepEv = current.exposureStepEv,
                        latestCaptureUri = uri,
                        latestCaptureSourceUri = uri,
                        autoCaptureJobId = current.autoCaptureJobId,
                        autoSaveStatus = AutoSaveStatus.SAVING,
                        rebindGeneration = current.rebindGeneration,
                    )
                    lastReadySnapshot = updated
                    updated
                }
                is CameraUiState.Ready -> current.copy(
                    latestCaptureUri = uri,
                    autoSaveStatus = AutoSaveStatus.SAVING,
                    autoSaveErrorMessage = null,
                ).also { lastReadySnapshot = it }
                else -> current
            }
        }
    }

    fun onAutoCaptureSaved(savedUri: String, revealUri: String? = savedUri) {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Ready -> current.copy(
                    latestCaptureUri = savedUri,
                    latestCaptureSourceUri = revealUri ?: savedUri,
                    autoSaveStatus = AutoSaveStatus.SAVED,
                    autoSaveErrorMessage = null,
                ).also { lastReadySnapshot = it }
                is CameraUiState.Capturing -> current.copy(
                    latestCaptureUri = savedUri,
                    latestCaptureSourceUri = revealUri ?: savedUri,
                    autoSaveStatus = AutoSaveStatus.SAVED,
                    autoSaveErrorMessage = null,
                )
                else -> current
            }
        }
    }

    fun onAutoCaptureSourceRetained(sourceUri: String, thumbnailUri: String?) {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Ready -> current.copy(
                    latestCaptureUri = thumbnailUri ?: current.latestCaptureUri ?: sourceUri,
                    latestCaptureSourceUri = sourceUri,
                ).also { lastReadySnapshot = it }
                is CameraUiState.Capturing -> current.copy(
                    latestCaptureUri = thumbnailUri ?: current.latestCaptureUri ?: sourceUri,
                    latestCaptureSourceUri = sourceUri,
                )
                else -> current
            }
        }
    }

    fun onAutoCaptureJobQueued(id: String) {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Ready -> current.copy(autoCaptureJobId = id)
                    .also { lastReadySnapshot = it }
                is CameraUiState.Capturing -> current.copy(autoCaptureJobId = id)
                else -> current
            }
        }
    }

    fun onAutoCaptureFailed(message: String) {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Ready -> current.copy(
                    autoSaveStatus = AutoSaveStatus.FAILED,
                    autoSaveErrorMessage = message,
                ).also { lastReadySnapshot = it }
                is CameraUiState.Capturing -> current.copy(
                    autoSaveStatus = AutoSaveStatus.FAILED,
                    autoSaveErrorMessage = message,
                )
                else -> current
            }
        }
    }

    fun onAutoCaptureRetryStarted() {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Ready -> current.copy(
                    autoSaveStatus = AutoSaveStatus.SAVING,
                    autoSaveErrorMessage = null,
                ).also { lastReadySnapshot = it }
                is CameraUiState.Capturing -> current.copy(
                    autoSaveStatus = AutoSaveStatus.SAVING,
                    autoSaveErrorMessage = null,
                )
                else -> current
            }
        }
    }

    fun onDismissAutoCaptureError() {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Ready -> current.copy(
                    autoSaveStatus = AutoSaveStatus.IDLE,
                    autoSaveErrorMessage = null,
                ).also { lastReadySnapshot = it }
                is CameraUiState.Capturing -> current.copy(
                    autoSaveStatus = AutoSaveStatus.IDLE,
                    autoSaveErrorMessage = null,
                )
                else -> current
            }
        }
    }

    fun onCaptureFailed(message: String) {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Capturing -> {
                    val updated = CameraUiState.Ready(
                        flashMode = current.flashMode,
                        lensFacing = current.lensFacing,
                        liveSceneHint = current.liveSceneHint,
                        focusReticle = current.focusReticle,
                        exposureBiasIndex = current.exposureBiasIndex,
                        exposureRange = current.exposureRange,
                        exposureStepEv = current.exposureStepEv,
                        captureErrorMessage = message,
                        latestCaptureUri = current.latestCaptureUri,
                        latestCaptureSourceUri = current.latestCaptureSourceUri,
                        autoCaptureJobId = current.autoCaptureJobId,
                        autoSaveStatus = current.autoSaveStatus,
                        autoSaveErrorMessage = current.autoSaveErrorMessage,
                        rebindGeneration = current.rebindGeneration,
                    )
                    lastReadySnapshot = updated
                    updated
                }
                is CameraUiState.Ready -> {
                    val updated = current.copy(captureErrorMessage = message)
                    lastReadySnapshot = updated
                    updated
                }
                else -> current
            }
        }
    }

    fun onCaptureReset(rebindCamera: Boolean = false) {
        _uiState.update { current ->
            when (current) {
                is CameraUiState.Capturing -> {
                    val updated = CameraUiState.Ready(
                        flashMode = current.flashMode,
                        lensFacing = current.lensFacing,
                        liveSceneHint = current.liveSceneHint,
                        focusReticle = current.focusReticle,
                        exposureBiasIndex = current.exposureBiasIndex,
                        exposureRange = current.exposureRange,
                        exposureStepEv = current.exposureStepEv,
                        captureErrorMessage = null,
                        latestCaptureUri = current.latestCaptureUri,
                        latestCaptureSourceUri = current.latestCaptureSourceUri,
                        autoCaptureJobId = current.autoCaptureJobId,
                        autoSaveStatus = current.autoSaveStatus,
                        autoSaveErrorMessage = current.autoSaveErrorMessage,
                        rebindGeneration = if (rebindCamera) {
                            current.rebindGeneration + 1
                        } else {
                            current.rebindGeneration
                        },
                    )
                    lastReadySnapshot = updated
                    updated
                }
                is CameraUiState.Ready -> current.copy(captureErrorMessage = null)
                else -> current
            }
        }
    }

    fun onDismissCaptureError() {
        _uiState.update { current ->
            if (current is CameraUiState.Ready) {
                val updated = current.copy(captureErrorMessage = null)
                lastReadySnapshot = updated
                updated
            } else {
                current
            }
        }
    }

    fun onHardwareError(message: String) {
        focusHideJob?.cancel()
        _uiState.value = CameraUiState.HardwareError(message = message)
    }

    fun onRetryCamera() {
        focusHideJob?.cancel()
        val updated = lastReadySnapshot.copy(
            captureErrorMessage = null,
            rebindGeneration = lastReadySnapshot.rebindGeneration + 1,
        )
        lastReadySnapshot = updated
        _uiState.value = updated
    }

    private fun scheduleFocusReticleTimeout() {
        focusHideJob?.cancel()
        focusHideJob = viewModelScope.launch {
            delay(FOCUS_RETICLE_TIMEOUT_MS)
            _uiState.update { current ->
                if (current is CameraUiState.Ready && current.focusReticle != null) {
                    val updated = current.copy(focusReticle = null)
                    lastReadySnapshot = updated
                    updated
                } else {
                    current
                }
            }
        }
    }

    override fun onCleared() {
        focusHideJob?.cancel()
        super.onCleared()
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val FOCUS_RETICLE_TIMEOUT_MS = 3_200L
    }
}
