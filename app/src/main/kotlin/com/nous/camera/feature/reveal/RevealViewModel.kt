package com.nous.camera.feature.reveal

import android.net.Uri
import android.os.Build
import com.nous.camera.core.media.ProcessingDiagnosticExporter
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nous.camera.core.designsystem.components.CompareMode
import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.pipeline.PhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.ProcessingStage
import com.nous.camera.core.model.repository.MediaLoader
import com.nous.camera.core.model.repository.MediaSaver
import com.nous.camera.core.model.repository.PhotoRepository
import com.nous.camera.core.model.repository.PreferencesRepository
import com.nous.camera.engine.RawAwarePhotoEnhancementOrchestrator
import com.nous.camera.engine.raw.RawBurstCaptureController
import com.nous.camera.engine.raw.RawCapturePayloadStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel da Sala de Revelação responsável pelo pipeline em 4 estágios,
 * dial Vernier em tempo real, exportação com EXIF e registro no Rolo NOUS.
 */
class RevealViewModel(
    private val sourceUriString: String,
    val isImported: Boolean,
    private val rawCapturePayloadStore: RawCapturePayloadStore,
    private val mediaLoader: MediaLoader,
    private val mediaSaver: MediaSaver,
    private val orchestrator: PhotoEnhancementOrchestrator,
    private val photoRepository: PhotoRepository,
    private val preferencesRepository: PreferencesRepository,
    private val diagnosticExporter: ProcessingDiagnosticExporter,
    private val recordDiagnostic: suspend (Uri, Boolean, com.nous.camera.core.model.EnhancementResult, RawBurstCaptureController.RawCapturePayload?) -> Unit = { _, _, _, _ -> },
    private val persistTestResult: (suspend (Uri, com.nous.camera.core.model.EnhancementResult, RawBurstCaptureController.RawCapturePayload?) -> Unit)? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow<RevealUiState>(
        RevealUiState.Processing(previewOriginal = null, stage = ProcessingStage.ANALYZING),
    )
    val uiState: StateFlow<RevealUiState> = _uiState.asStateFlow()

    private var enhanceJob: Job? = null
    private val rawCapturePayload: RawBurstCaptureController.RawCapturePayload? =
        if (isImported) null else rawCapturePayloadStore.take(sourceUriString)

    init {
        startEnhancement()
    }

    fun onIntensityChange(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        _uiState.update { current ->
            if (current is RevealUiState.Loaded) {
                current.copy(intensityPercent = clamped)
            } else {
                current
            }
        }
    }

    fun onCompareModeChange(mode: CompareMode) {
        _uiState.update { current ->
            if (current is RevealUiState.Loaded) {
                current.copy(compareMode = mode)
            } else {
                current
            }
        }
    }

    fun onSplitFractionChange(fraction: Float) {
        val clamped = fraction.coerceIn(0.05f, 0.95f)
        _uiState.update { current ->
            if (current is RevealUiState.Loaded) {
                current.copy(splitFraction = clamped)
            } else {
                current
            }
        }
    }

    fun onSavePhoto() {
        val loadedState = _uiState.value as? RevealUiState.Loaded ?: return
        if (loadedState.isSaving) return

        _uiState.update { current ->
            if (current is RevealUiState.Loaded) {
                current.copy(isSaving = true, snackbarEvent = null)
            } else {
                current
            }
        }

        viewModelScope.launch {
            try {
                val prefs = preferencesRepository.preferences.first()
                val sourceUri = Uri.parse(sourceUriString)
                val alpha = loadedState.intensityPercent / 100f

                val blendedNative = withContext(Dispatchers.Default) {
                    orchestrator.blendForExport(
                        original = loadedState.result.nativeOriginal,
                        enhanced = loadedState.result.nativeEnhanced,
                        alpha = alpha,
                    )
                }

                val savedUris = try {
                    mediaSaver.saveToGallery(
                        sourceUri = sourceUri,
                        nativeOriginal = loadedState.result.nativeOriginal,
                        nativeFinal = blendedNative,
                        savePolicy = prefs.savePolicy,
                    )
                } finally {
                    if (blendedNative !== loadedState.result.nativeOriginal &&
                        blendedNative !== loadedState.result.nativeEnhanced &&
                        !blendedNative.isRecycled
                    ) {
                        blendedNative.recycle()
                    }
                }

                val diagnosis = loadedState.result.diagnosis
                val plan = loadedState.result.plan
                val qualityReport = loadedState.result.qualityReport

                val record = PhotoRecord(
                    mediaStoreUri = savedUris.enhancedUri,
                    originalCopyUri = savedUris.originalUri,
                    createdAtEpochMs = System.currentTimeMillis(),
                    sceneProfile = plan.sceneProfile,
                    summaryLabel = plan.summaryLabel,
                    appliedOperations = plan.operations.filter { op ->
                        alpha > 0f && qualityReport.operationOutcomes[op.type]?.let { it == "executed" || it.startsWith("fallback:") } == true
                    }.map { it.type.displayTitle },
                    skippedOperations = plan.skipped.map { it.type.displayTitle },
                    appliedIntensityPercent = loadedState.intensityPercent,
                    hasPortrait = diagnosis.hasPortrait,
                    isLowLight = diagnosis.sceneProfile == SceneProfile.LOW_LIGHT ||
                        diagnosis.sceneProfile == SceneProfile.PORTRAIT_LOW_LIGHT ||
                        diagnosis.sceneProfile == SceneProfile.LOW_KEY_NIGHT,
                    isImported = isImported,
                    processingDurationMs = qualityReport.totalProcessingMs,
                    structuralSimilarity = qualityReport.structuralSimilarity,
                    activeAccelerator = qualityReport.activeAccelerator,
                )
                photoRepository.insert(record)

                _uiState.update { current ->
                    if (current is RevealUiState.Loaded) {
                        current.copy(
                            isSaving = false,
                            hasSaved = true,
                            snackbarEvent = RevealSnackbarEvent(
                                message = "Foto salva em Imagens/NOUS",
                                actionLabel = "Ver no Rolo",
                                isError = false,
                            ),
                        )
                    } else {
                        current
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _uiState.update { current ->
                    if (current is RevealUiState.Loaded) {
                        current.copy(
                            isSaving = false,
                            snackbarEvent = RevealSnackbarEvent(
                                message = error.message ?: "Não foi possível salvar a foto na galeria.",
                                actionLabel = null,
                                isError = true,
                            ),
                        )
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun onProcessingLogCopied() {
        _uiState.update { current ->
            if (current is RevealUiState.Loaded) current.copy(
                snackbarEvent = RevealSnackbarEvent("Log de processamento copiado"),
            ) else current
        }
    }

    fun onExportDiagnostic() {
        val loaded = _uiState.value as? RevealUiState.Loaded ?: return
        if (loaded.isExportingDiagnostic) return
        _uiState.update { current ->
            if (current is RevealUiState.Loaded) current.copy(isExportingDiagnostic = true, snackbarEvent = null)
            else current
        }
        viewModelScope.launch {
            try {
                val sourceUri = Uri.parse(sourceUriString)
                val processed = withContext(Dispatchers.Default) {
                    orchestrator.blendForExport(
                        original = loaded.result.nativeOriginal,
                        enhanced = loaded.result.nativeEnhanced,
                        alpha = loaded.intensityPercent / 100f,
                    )
                }
                val uri = try {
                    diagnosticExporter.export(
                        sourceUri = sourceUri,
                        processed = processed,
                        processingLog = loaded.result.processingLog,
                        intensityPercent = loaded.intensityPercent,
                    )
                } finally {
                    if (processed !== loaded.result.nativeOriginal &&
                        processed !== loaded.result.nativeEnhanced && !processed.isRecycled
                    ) processed.recycle()
                }
                _uiState.update { current ->
                    if (current is RevealUiState.Loaded) current.copy(
                        isExportingDiagnostic = false,
                        snackbarEvent = RevealSnackbarEvent("Pacote salvo em Download/NOUS"),
                    ) else current
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _uiState.update { current ->
                    if (current is RevealUiState.Loaded) current.copy(
                        isExportingDiagnostic = false,
                        snackbarEvent = RevealSnackbarEvent(
                            error.message ?: "Não foi possível exportar o pacote de diagnóstico.",
                            isError = true,
                        ),
                    ) else current
                }
            }
        }
    }

    fun onConsumeSnackbar() {
        _uiState.update { current ->
            if (current is RevealUiState.Loaded && current.snackbarEvent != null) {
                current.copy(snackbarEvent = null)
            } else {
                current
            }
        }
    }

    fun onRetry() {
        startEnhancement()
    }

    private fun startEnhancement() {
        enhanceJob?.cancel()
        _uiState.value = RevealUiState.Processing(
            previewOriginal = null,
            stage = ProcessingStage.ANALYZING,
        )

        enhanceJob = viewModelScope.launch {
            try {
                val buffers = mediaLoader.loadPhoto(Uri.parse(sourceUriString))
                _uiState.value = RevealUiState.Processing(
                    previewOriginal = buffers.previewBitmap,
                    stage = ProcessingStage.ANALYZING,
                )

                val prefs = preferencesRepository.preferences.first()
                val onStageChanged: (ProcessingStage) -> Unit = { stage ->
                    _uiState.update { current ->
                        if (current is RevealUiState.Processing) {
                            current.copy(stage = stage)
                        } else {
                            current
                        }
                    }
                }
                val result = if (
                    rawCapturePayload != null && orchestrator is RawAwarePhotoEnhancementOrchestrator
                ) {
                    orchestrator.enhanceWithRaw(
                        nativeOriginal = buffers.nativeBitmap,
                        previewOriginal = buffers.previewBitmap,
                        rawCapturePayload = rawCapturePayload,
                        onStageChanged = onStageChanged,
                    )
                } else {
                    orchestrator.enhance(
                        nativeOriginal = buffers.nativeBitmap,
                        previewOriginal = buffers.previewBitmap,
                        onStageChanged = onStageChanged,
                    )
                }

                runCatching {
                    preferencesRepository.recordHardwareRun(
                        deviceModel = Build.MODEL.orEmpty(),
                        accelerator = result.qualityReport.activeAccelerator,
                        processingMs = result.qualityReport.totalProcessingMs,
                    )
                }

                // A guided sample is only complete when its durable artifacts have been committed.
                persistTestResult?.invoke(Uri.parse(sourceUriString), result, rawCapturePayload)
                try {
                    if (persistTestResult == null) recordDiagnostic(Uri.parse(sourceUriString), isImported, result, rawCapturePayload)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Diagnostics must not prevent normal photography.
                }

                _uiState.value = RevealUiState.Loaded(
                    result = result,
                    intensityPercent = if (persistTestResult != null) 100 else prefs.defaultIntensity.percent.coerceIn(0, 100),
                    rawCapturePayload = rawCapturePayload,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _uiState.value = RevealUiState.Error(
                    title = "Não foi possível revelar a foto",
                    message = error.message
                        ?: "O arquivo selecionado parece incompleto ou em formato não suportado.",
                )
            }
        }
    }
}
