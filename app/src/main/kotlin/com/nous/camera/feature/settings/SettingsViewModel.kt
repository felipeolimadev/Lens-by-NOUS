package com.nous.camera.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nous.camera.core.model.AppPreferences
import com.nous.camera.core.model.HardwareTelemetry
import com.nous.camera.core.model.IntensityPreset
import com.nous.camera.core.model.ModelInstallState
import com.nous.camera.core.model.NeuralModelId
import com.nous.camera.core.model.NeuralModelItemState
import com.nous.camera.core.model.NousModelCatalog
import com.nous.camera.core.model.SavePolicy
import com.nous.camera.core.model.ThemeMode
import com.nous.camera.core.model.repository.ModelDownloadRepository
import com.nous.camera.core.model.repository.PreferencesRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel de preferências e telemetria honesta de hardware local.
 */
class SettingsViewModel(
    private val preferencesRepository: PreferencesRepository,
    private val deviceModel: String,
    private val modelDownloadRepository: ModelDownloadRepository? = null,
    private val collectDeviceDiagnostics: (suspend (List<NeuralModelItemState>, HardwareTelemetry, Boolean) -> String)? = null,
    private val clearDiagnosticHistory: () -> Unit = {},
) : ViewModel() {

    val modelsState: StateFlow<List<NeuralModelItemState>> =
        modelDownloadRepository?.modelsState
            ?: MutableStateFlow(
                NousModelCatalog.entries.map { spec ->
                    NeuralModelItemState(spec, ModelInstallState.NotInstalled)
                },
            ).asStateFlow()

    init {
        modelDownloadRepository?.refreshDiskState()
    }

    private val defaultPreferences = AppPreferences(
        hardwareTelemetry = HardwareTelemetry(
            deviceModel = deviceModel,
            activeAccelerator = null,
            lastProcessingMs = null,
        ),
    )

    val preferences: StateFlow<AppPreferences> = preferencesRepository.preferences
        .map { prefs ->
            if (prefs.hardwareTelemetry.deviceModel.isBlank()) {
                prefs.copy(
                    hardwareTelemetry = prefs.hardwareTelemetry.copy(deviceModel = deviceModel),
                )
            } else {
                prefs
            }
        }
        .catch { emit(defaultPreferences) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = defaultPreferences,
        )

    val uiState: StateFlow<SettingsUiState> = preferences
        .map<AppPreferences, SettingsUiState> { SettingsUiState.Ready(it) }
        .catch { error ->
            emit(
                SettingsUiState.Error(
                    error.localizedMessage ?: "Não foi possível ler as preferências locais.",
                ),
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = SettingsUiState.Ready(defaultPreferences),
        )

    data class DiagnosticState(val running: Boolean = false, val report: String? = null, val message: String? = null)
    private val _diagnostics = MutableStateFlow(DiagnosticState())
    val diagnostics = _diagnostics.asStateFlow()
    private var diagnosticJob: kotlinx.coroutines.Job? = null

    fun runDiagnostics(benchmark: Boolean) {
        if (_diagnostics.value.running) return
        val collect = collectDeviceDiagnostics ?: return
        _diagnostics.value = DiagnosticState(running = true)
        diagnosticJob = viewModelScope.launch {
            try {
                val report = collect(modelsState.value, preferences.value.hardwareTelemetry, benchmark)
                _diagnostics.value = DiagnosticState(report = report)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                _diagnostics.value = DiagnosticState(message = "Diagnóstico cancelado.")
                throw cancelled
            } catch (error: Exception) {
                _diagnostics.value = DiagnosticState(message = "Falha no diagnóstico: " + error.javaClass.simpleName)
            }
        }
    }

    fun cancelDiagnostics() { diagnosticJob?.cancel() }
    fun clearDiagnostics() {
        if (_diagnostics.value.running) return
        clearDiagnosticHistory()
        _diagnostics.value = DiagnosticState(message = "Histórico de diagnósticos apagado.")
    }

    fun onThemeModeChange(mode: ThemeMode) {
        viewModelScope.launch {
            preferencesRepository.setThemeMode(mode)
        }
    }

    fun onSavePolicyChange(policy: SavePolicy) {
        viewModelScope.launch {
            preferencesRepository.setSavePolicy(policy)
        }
    }

    fun onDefaultIntensityChange(preset: IntensityPreset) {
        viewModelScope.launch {
            preferencesRepository.setDefaultIntensity(preset)
        }
    }

    fun onShowFramingGridChange(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setShowFramingGrid(enabled)
        }
    }

    fun onDownloadModel(id: NeuralModelId) {
        viewModelScope.launch {
            modelDownloadRepository?.downloadModel(id)
        }
    }

    fun onDownloadEssentialPack() {
        viewModelScope.launch {
            modelDownloadRepository?.downloadUnifiedPipelinePack()
        }
    }

    fun onDeleteModel(id: NeuralModelId) {
        viewModelScope.launch {
            modelDownloadRepository?.deleteModel(id)
        }
    }
}
