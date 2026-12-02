package com.nous.camera.feature.roll

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nous.camera.core.designsystem.NousTheme
import com.nous.camera.core.designsystem.components.NousEmptyVariant
import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.RollFilter
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.ThemeMode

private val samplePhotos = listOf(
    PhotoRecord(
        id = 1L,
        mediaStoreUri = "content://media/external/images/media/101",
        originalCopyUri = null,
        createdAtEpochMs = 1_733_000_000_000L,
        sceneProfile = SceneProfile.BACKLIT_PORTRAIT,
        summaryLabel = "Contraluz no rosto: 2 ajustes aplicados",
        appliedOperations = listOf("Preenchimento facial", "Contraste local LAB"),
        skippedOperations = listOf("Micro-nitidez óptica: Nitidez original preservada"),
        appliedIntensityPercent = 100,
        hasPortrait = true,
        isLowLight = false,
        isImported = false,
        processingDurationMs = 142L,
        structuralSimilarity = 0.961f,
        activeAccelerator = "LiteRT 2.3.0 GPU/CPU",
    ),
    PhotoRecord(
        id = 2L,
        mediaStoreUri = "content://media/external/images/media/102",
        originalCopyUri = null,
        createdAtEpochMs = 1_733_004_000_000L,
        sceneProfile = SceneProfile.LOW_LIGHT,
        summaryLabel = "Baixa luz: 2 ajustes aplicados",
        appliedOperations = listOf("Curva tonal e exposição", "Redução de ruído cromático"),
        skippedOperations = listOf("Preenchimento facial: Nenhum rosto detectado"),
        appliedIntensityPercent = 85,
        hasPortrait = false,
        isLowLight = true,
        isImported = true,
        processingDurationMs = 186L,
        structuralSimilarity = 0.944f,
        activeAccelerator = "Motor de Curvas SCI/Zero-DCE Nativo (CPU)",
    ),
    PhotoRecord(
        id = 3L,
        mediaStoreUri = "content://media/external/images/media/103",
        originalCopyUri = null,
        createdAtEpochMs = 1_733_008_000_000L,
        sceneProfile = SceneProfile.BALANCED,
        summaryLabel = "Luz e cor equilibradas: fotografia preservada intacta",
        appliedOperations = emptyList(),
        skippedOperations = listOf("Fotografia já equilibrada em exposição, contraste e cor."),
        appliedIntensityPercent = 100,
        hasPortrait = false,
        isLowLight = false,
        isImported = false,
        processingDurationMs = 38L,
        structuralSimilarity = 1.000f,
        activeAccelerator = "Motor de Curvas SCI/Zero-DCE Nativo (CPU)",
    ),
)

@Composable
private fun RollPreviewShell(
    themeMode: ThemeMode,
    uiState: RollUiState,
    selectedFilter: RollFilter = RollFilter.ALL,
    selectedPhotoId: Long? = 1L,
) {
    NousTheme(themeMode = themeMode) {
        RollScreenContent(
            uiState = uiState,
            selectedFilter = selectedFilter,
            selectedPhotoId = selectedPhotoId,
            onBack = {},
            onOpenCamera = {},
            onImportClick = {},
            onSelectFilter = {},
            onSelectPhoto = {},
            onOpenPhotoInReveal = {},
            onDeletePhoto = {},
            onClearHistory = {},
            onRetry = {},
        )
    }
}

@Preview(name = "Roll Loaded - Dark", showBackground = true)
@Composable
private fun RollLoadedDarkPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.DARK,
        uiState = RollUiState.Loaded(samplePhotos),
    )
}

@Preview(name = "Roll Loaded - Light", showBackground = true)
@Composable
private fun RollLoadedLightPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.LIGHT,
        uiState = RollUiState.Loaded(samplePhotos),
    )
}

@Preview(name = "Roll Loaded Expanded - Dark", showBackground = true, widthDp = 960, heightDp = 640)
@Composable
private fun RollLoadedExpandedDarkPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.DARK,
        uiState = RollUiState.Loaded(samplePhotos),
        selectedPhotoId = 1L,
    )
}

@Preview(name = "Roll Loaded Expanded - Light", showBackground = true, widthDp = 960, heightDp = 640)
@Composable
private fun RollLoadedExpandedLightPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.LIGHT,
        uiState = RollUiState.Loaded(samplePhotos),
        selectedPhotoId = 1L,
    )
}

@Preview(name = "Roll Empty First Use - Dark", showBackground = true)
@Composable
private fun RollEmptyFirstUseDarkPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.DARK,
        uiState = RollUiState.Empty(NousEmptyVariant.FIRST_USE),
    )
}

@Preview(name = "Roll Empty First Use - Light", showBackground = true)
@Composable
private fun RollEmptyFirstUseLightPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.LIGHT,
        uiState = RollUiState.Empty(NousEmptyVariant.FIRST_USE),
    )
}

@Preview(name = "Roll Empty Filter - Dark", showBackground = true)
@Composable
private fun RollEmptyFilterDarkPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.DARK,
        uiState = RollUiState.Empty(NousEmptyVariant.FILTER_EMPTY),
        selectedFilter = RollFilter.PORTRAITS,
    )
}

@Preview(name = "Roll Empty Filter - Light", showBackground = true)
@Composable
private fun RollEmptyFilterLightPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.LIGHT,
        uiState = RollUiState.Empty(NousEmptyVariant.FILTER_EMPTY),
        selectedFilter = RollFilter.PORTRAITS,
    )
}

@Preview(name = "Roll Loading - Dark", showBackground = true)
@Composable
private fun RollLoadingDarkPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.DARK,
        uiState = RollUiState.Loading,
    )
}

@Preview(name = "Roll Loading - Light", showBackground = true)
@Composable
private fun RollLoadingLightPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.LIGHT,
        uiState = RollUiState.Loading,
    )
}

@Preview(name = "Roll Error - Dark", showBackground = true)
@Composable
private fun RollErrorDarkPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.DARK,
        uiState = RollUiState.Error("Banco de registros local indisponível no momento."),
    )
}

@Preview(name = "Roll Error - Light", showBackground = true)
@Composable
private fun RollErrorLightPreview() {
    RollPreviewShell(
        themeMode = ThemeMode.LIGHT,
        uiState = RollUiState.Error("Banco de registros local indisponível no momento."),
    )
}
