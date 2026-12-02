package com.nous.camera.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nous.camera.core.designsystem.NousTheme
import com.nous.camera.core.model.AppPreferences
import com.nous.camera.core.model.HardwareTelemetry
import com.nous.camera.core.model.IntensityPreset
import com.nous.camera.core.model.ModelInstallState
import com.nous.camera.core.model.NeuralModelId
import com.nous.camera.core.model.NeuralModelItemState
import com.nous.camera.core.model.NousModelCatalog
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

private val mixedModelsPreviewState: List<NeuralModelItemState> = listOf(
    NeuralModelItemState(
        spec = NousModelCatalog.specFor(NeuralModelId.ZERO_DCE_FP16),
        state = ModelInstallState.Installed(
            localPath = "/data/user/0/com.nous.camera/files/models/zerodce_512_fp16.tflite",
            sizeBytes = 178_900L,
        ),
    ),
    NeuralModelItemState(
        spec = NousModelCatalog.specFor(NeuralModelId.VDSR_DETAIL_FP16),
        state = ModelInstallState.Downloading(
            downloadedBytes = 845_000L,
            totalBytes = 1_354_192L,
        ),
    ),
    NeuralModelItemState(
        spec = NousModelCatalog.specFor(NeuralModelId.U2NET_MATTING_FP16),
        state = ModelInstallState.NotInstalled,
    ),
)

private val failedAndInstalledModelsPreviewState: List<NeuralModelItemState> = listOf(
    NeuralModelItemState(
        spec = NousModelCatalog.specFor(NeuralModelId.ZERO_DCE_FP16),
        state = ModelInstallState.Installed(
            localPath = "/data/user/0/com.nous.camera/files/models/zerodce_512_fp16.tflite",
            sizeBytes = 178_900L,
        ),
    ),
    NeuralModelItemState(
        spec = NousModelCatalog.specFor(NeuralModelId.VDSR_DETAIL_FP16),
        state = ModelInstallState.Failed(
            message = "Falha na verificação de integridade SHA-256. Tente novamente.",
        ),
    ),
    NeuralModelItemState(
        spec = NousModelCatalog.specFor(NeuralModelId.U2NET_MATTING_FP16),
        state = ModelInstallState.Downloading(
            downloadedBytes = 32_500_000L,
            totalBytes = 88_230_272L,
        ),
    ),
)

@Preview(name = "Settings Unmeasured NotInstalled - Dark", showBackground = true)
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
            modelsState = defaultCatalogPreviewState(),
        )
    }
}

@Preview(name = "Settings Measured Models Mixed - Light", showBackground = true)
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
            modelsState = mixedModelsPreviewState,
        )
    }
}

@Preview(name = "Settings Models Mixed States - Dark", showBackground = true)
@Composable
private fun SettingsModelsMixedDarkPreview() {
    NousTheme(themeMode = ThemeMode.DARK) {
        SettingsScreenContent(
            preferences = measuredLightPrefs.copy(themeMode = ThemeMode.DARK),
            onBack = {},
            onThemeModeChange = {},
            onSavePolicyChange = {},
            onDefaultIntensityChange = {},
            onShowFramingGridChange = {},
            modelsState = failedAndInstalledModelsPreviewState,
        )
    }
}
