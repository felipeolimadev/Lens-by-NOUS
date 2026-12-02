package com.nous.camera.feature.settings

import com.nous.camera.core.model.AppPreferences

/**
 * Estado da tela de Calibração e Hardware Local.
 */
sealed interface SettingsUiState {
    data object Loading : SettingsUiState
    data class Ready(val preferences: AppPreferences) : SettingsUiState
    data class Error(val message: String) : SettingsUiState
}
