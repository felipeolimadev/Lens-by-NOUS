package com.nous.camera.core.datastore

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nous.camera.core.model.AppPreferences
import com.nous.camera.core.model.HardwareTelemetry
import com.nous.camera.core.model.IntensityPreset
import com.nous.camera.core.model.SavePolicy
import com.nous.camera.core.model.ThemeMode
import com.nous.camera.core.model.repository.PreferencesRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.nousCameraPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "nous_camera_prefs",
)

/**
 * Implementacao de [PreferencesRepository] usando Preferences DataStore.
 * Nao preenche valores simulados de acelerador ou latencia antes de uma revelacao real.
 */
class DataStorePreferencesRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
) : PreferencesRepository {

    constructor(context: Context) : this(context.applicationContext.nousCameraPreferencesDataStore)

    override val preferences: Flow<AppPreferences> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val themeMode = prefs[Keys.THEME_MODE]
                ?.let { raw -> ThemeMode.entries.firstOrNull { it.name == raw } }
                ?: ThemeMode.DARK

            val savePolicy = prefs[Keys.SAVE_POLICY]
                ?.let { raw -> SavePolicy.entries.firstOrNull { it.name == raw } }
                ?: SavePolicy.ENHANCED_ONLY

            val defaultIntensity = prefs[Keys.DEFAULT_INTENSITY]
                ?.let { raw -> IntensityPreset.entries.firstOrNull { it.name == raw } }
                ?: IntensityPreset.CALIBRATED_100

            val showFramingGrid = prefs[Keys.SHOW_FRAMING_GRID] ?: true

            val deviceModel = prefs[Keys.TELEMETRY_DEVICE_MODEL]
                ?.takeIf { it.isNotBlank() }
                ?: resolveRealDeviceModel()

            val activeAccelerator = prefs[Keys.TELEMETRY_ACTIVE_ACCELERATOR]
                ?.takeIf { it.isNotBlank() }

            val lastProcessingMs = prefs[Keys.TELEMETRY_LAST_PROCESSING_MS]

            AppPreferences(
                themeMode = themeMode,
                savePolicy = savePolicy,
                defaultIntensity = defaultIntensity,
                showFramingGrid = showFramingGrid,
                hardwareTelemetry = HardwareTelemetry(
                    deviceModel = deviceModel,
                    activeAccelerator = activeAccelerator,
                    lastProcessingMs = lastProcessingMs,
                ),
            )
        }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.name
        }
    }

    override suspend fun setSavePolicy(policy: SavePolicy) {
        dataStore.edit { prefs ->
            prefs[Keys.SAVE_POLICY] = policy.name
        }
    }

    override suspend fun setDefaultIntensity(preset: IntensityPreset) {
        dataStore.edit { prefs ->
            prefs[Keys.DEFAULT_INTENSITY] = preset.name
        }
    }

    override suspend fun setShowFramingGrid(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.SHOW_FRAMING_GRID] = enabled
        }
    }

    override suspend fun recordHardwareRun(
        deviceModel: String,
        accelerator: String,
        processingMs: Long,
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.TELEMETRY_DEVICE_MODEL] = deviceModel.ifBlank { resolveRealDeviceModel() }
            prefs[Keys.TELEMETRY_ACTIVE_ACCELERATOR] = accelerator
            prefs[Keys.TELEMETRY_LAST_PROCESSING_MS] = processingMs
        }
    }

    private fun resolveRealDeviceModel(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isBlank() -> manufacturer
            manufacturer.isBlank() -> model
            model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
    }

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SAVE_POLICY = stringPreferencesKey("save_policy")
        val DEFAULT_INTENSITY = stringPreferencesKey("default_intensity")
        val SHOW_FRAMING_GRID = booleanPreferencesKey("show_framing_grid")
        val TELEMETRY_DEVICE_MODEL = stringPreferencesKey("telemetry_device_model")
        val TELEMETRY_ACTIVE_ACCELERATOR = stringPreferencesKey("telemetry_active_accelerator")
        val TELEMETRY_LAST_PROCESSING_MS = longPreferencesKey("telemetry_last_processing_ms")
    }
}
