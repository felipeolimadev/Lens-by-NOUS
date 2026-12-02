package com.nous.camera.core.model

/**
 * Entrada persistida no Rolo NOUS local.
 */
data class PhotoRecord(
    val id: Long = 0L,
    val mediaStoreUri: String,
    val originalCopyUri: String?,
    val createdAtEpochMs: Long,
    val sceneProfile: SceneProfile,
    val summaryLabel: String,
    val appliedOperations: List<String>,
    val skippedOperations: List<String>,
    val appliedIntensityPercent: Int,
    val hasPortrait: Boolean,
    val isLowLight: Boolean,
    val isImported: Boolean,
    val processingDurationMs: Long,
    val structuralSimilarity: Float,
    val activeAccelerator: String,
)

enum class RollFilter(val label: String) {
    ALL("Todas"),
    PORTRAITS("Retratos"),
    LOW_LIGHT("Baixa Luz"),
    IMPORTED("Importadas"),
}

enum class ThemeMode(val label: String) {
    SYSTEM("Seguir sistema"),
    DARK("Carbono óptico"),
    LIGHT("Papel Baryta claro"),
}

enum class SavePolicy(val label: String, val description: String) {
    ENHANCED_ONLY(
        label = "Salvar apenas versão revelada",
        description = "Exporta um único JPEG final com EXIF preservado em Imagens/NOUS.",
    ),
    KEEP_ORIGINAL_AND_ENHANCED(
        label = "Manter cópia original e revelada",
        description = "Salva o arquivo original sem edições junto com a versão revelada.",
    ),
}

enum class IntensityPreset(val percent: Int, val label: String) {
    SOFT_70(70, "Suave (70%)"),
    CALIBRATED_100(100, "Calibrada (100%)"),
}

data class HardwareTelemetry(
    val deviceModel: String,
    val activeAccelerator: String?,
    val lastProcessingMs: Long?,
)

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val savePolicy: SavePolicy = SavePolicy.ENHANCED_ONLY,
    val defaultIntensity: IntensityPreset = IntensityPreset.CALIBRATED_100,
    val showFramingGrid: Boolean = true,
    val hardwareTelemetry: HardwareTelemetry = HardwareTelemetry(
        deviceModel = "",
        activeAccelerator = null,
        lastProcessingMs = null,
    ),
)
