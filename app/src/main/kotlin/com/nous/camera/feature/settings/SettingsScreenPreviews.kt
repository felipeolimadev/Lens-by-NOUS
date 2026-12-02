package com.nous.camera.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nous.camera.core.designsystem.NousTheme
import com.nous.camera.core.model.AppPreferences
import com.nous.camera.core.model.HardwareTelemetry
import com.nous.camera.core.model.IntensityPreset
import com.nous.camera.core.model.SavePolicy
import com.nous.camera.core.model.ThemeMode

private val unmeasuredPrefs = AppPreferences(
    themeMode = ThemeMode.DARK,
    savePolicy = SavePolicy.ENHANCED_ONLY,
    defaultIntensity = IntensityPreset.CALIBRATED_100,
    showFramingGrid = true,
    hardwareTelemetry = HardwareTelemetry(
        deviceModel = "Xiaomi Poco X8 Pro",
        activeAccelerator = null,
        lastProcessingMs = null,
    ),
)

private val measuredLightPrefs = AppPreferences(
    themeMode = ThemeMode.LIGHT,
    savePolicy = SavePolicy.KEEP_ORIGINAL_AND_ENHANCED,
    defaultIntensity = IntensityPreset.SOFT_70,
    showFramingGrid = false,
    hardwareTelemetry = HardwareTelemetry(
        deviceModel = "Xiaomi Poco X8 Pro",
        activeAccelerator = "LiteRT 2.3.0 GPU/CPU",
        lastProcessingMs = 138L,
    ),
)

@Preview(name = "Settings Unmeasured - Dark", showBackground = true)
@Composable
private fun SettingsDarkPreview() {
    NousTheme(themeMode = ThemeMode.DARK) {
        SettingsScreenContent(
            preferences = unmeasuredPrefs,
            onBack = {},
            onThemeModeChange = {},
            onSavePolicyChange = {},
            onDefaultIntensityChange = {},
            onShowFramingGridChange = {},
        )
    }
}

@Preview(name = "Settings Measured - Light", showBackground = true)
@Composable
private fun SettingsLightPreview() {
    NousTheme(themeMode = ThemeMode.LIGHT) {
        SettingsScreenContent(
            preferences = measuredLightPrefs,
            onBack = {},
            onThemeModeChange = {},
            onSavePolicyChange = {},
            onDefaultIntensityChange = {},
            onShowFramingGridChange = {},
        )
    }
}
