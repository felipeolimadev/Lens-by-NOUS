package com.nous.camera.core.designsystem.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.nous.camera.core.designsystem.NousTheme
import com.nous.camera.core.designsystem.components.CameraPermissionDeniedCard
import com.nous.camera.core.designsystem.components.CameraPermissionPrimingCard
import com.nous.camera.core.designsystem.components.DiagnosticTelemetryStrip
import com.nous.camera.core.designsystem.components.NousEmptyState
import com.nous.camera.core.designsystem.components.NousEmptyVariant
import com.nous.camera.core.designsystem.components.NousErrorState
import com.nous.camera.core.designsystem.components.NousProcessingOverlay
import com.nous.camera.core.designsystem.components.NousWordmark
import com.nous.camera.core.designsystem.components.ShutterButton
import com.nous.camera.core.designsystem.components.VernierIntensityDial
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.PlannedOperation
import com.nous.camera.core.model.QualityReport
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SkippedOperation
import com.nous.camera.core.model.ThemeMode
import com.nous.camera.core.model.pipeline.ProcessingStage

@Composable
private fun PreviewContainer(
    themeMode: ThemeMode,
    content: @Composable () -> Unit,
) {
    NousTheme(themeMode = themeMode) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MaterialTheme.spacing.s4),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.s4),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                content()
            }
        }
    }
}

@Preview(name = "Shutter - Dark", showBackground = true)
@Composable
private fun ShutterButtonDarkPreview() {
    PreviewContainer(themeMode = ThemeMode.DARK) {
        Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.s6)) {
            ShutterButton(onClick = {}, isCapturing = false)
            ShutterButton(onClick = {}, isCapturing = true)
        }
    }
}

@Preview(name = "Shutter - Light", showBackground = true)
@Composable
private fun ShutterButtonLightPreview() {
    PreviewContainer(themeMode = ThemeMode.LIGHT) {
        Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.s6)) {
            ShutterButton(onClick = {}, isCapturing = false)
            ShutterButton(onClick = {}, isCapturing = true)
        }
    }
}

@Preview(name = "Vernier Dial - Dark", showBackground = true)
@Composable
private fun VernierDialDarkPreview() {
    PreviewContainer(themeMode = ThemeMode.DARK) {
        VernierIntensityDial(intensityPercent = 75, onIntensityChange = {})
    }
}

@Preview(name = "Vernier Dial - Light", showBackground = true)
@Composable
private fun VernierDialLightPreview() {
    PreviewContainer(themeMode = ThemeMode.LIGHT) {
        VernierIntensityDial(intensityPercent = 100, onIntensityChange = {})
    }
}

private val sampleBalancedPlan = EnhancementPlan(
    sceneProfile = SceneProfile.BALANCED,
    summaryLabel = "Luz e cores equilibradas",
    isAlreadyBalanced = true,
    operations = emptyList(),
    skipped = listOf(
        SkippedOperation(
            type = OperationType.EXPOSURE_AND_CCM_RECOVERY,
            reason = "Exposição média dentro da faixa ideal.",
        ),
    ),
)

private val sampleEnhancedPlan = EnhancementPlan(
    sceneProfile = SceneProfile.BACKLIT_PORTRAIT,
    summaryLabel = "Sombras recuperadas e rosto iluminado",
    isAlreadyBalanced = false,
    operations = listOf(
        PlannedOperation(
            type = OperationType.EXPOSURE_AND_CCM_RECOVERY,
            strength = 0.78f,
            rationale = "Baixa luminância detectada no plano principal.",
        ),
        PlannedOperation(
            type = OperationType.PORTRAIT_RELIGHT_AND_FILL,
            strength = 0.65f,
            rationale = "Rosto em contraluz em relação ao fundo.",
        ),
    ),
    skipped = listOf(
        SkippedOperation(
            type = OperationType.OPTICAL_DEPTH_BOKEH,
            reason = "Nitidez original preservada: foco nítido detectado.",
        ),
    ),
)

private val sampleQualityReport = QualityReport(
    passed = true,
    structuralSimilarity = 0.964f,
    highlightClipDelta = 0.004f,
    skinHueLocked = true,
    recommendedAlpha = 1.0f,
    adjustmentNotes = listOf("Altas luzes preservadas sem estouro adicional."),
    totalProcessingMs = 148L,
    activeAccelerator = "LiteRT GPU",
)

@Preview(name = "Diagnostic Balanced - Dark", showBackground = true)
@Composable
private fun DiagnosticBalancedDarkPreview() {
    PreviewContainer(themeMode = ThemeMode.DARK) {
        DiagnosticTelemetryStrip(plan = sampleBalancedPlan, initiallyExpanded = false)
    }
}

@Preview(name = "Diagnostic Enhanced - Dark", showBackground = true)
@Composable
private fun DiagnosticEnhancedDarkPreview() {
    PreviewContainer(themeMode = ThemeMode.DARK) {
        DiagnosticTelemetryStrip(
            plan = sampleEnhancedPlan,
            qualityReport = sampleQualityReport,
            initiallyExpanded = true,
        )
    }
}

@Preview(name = "Diagnostic Enhanced - Light", showBackground = true)
@Composable
private fun DiagnosticEnhancedLightPreview() {
    PreviewContainer(themeMode = ThemeMode.LIGHT) {
        DiagnosticTelemetryStrip(
            plan = sampleEnhancedPlan,
            qualityReport = sampleQualityReport,
            initiallyExpanded = true,
        )
    }
}

@Preview(name = "Diagnostic Balanced - Light", showBackground = true)
@Composable
private fun DiagnosticBalancedLightPreview() {
    PreviewContainer(themeMode = ThemeMode.LIGHT) {
        DiagnosticTelemetryStrip(plan = sampleBalancedPlan, initiallyExpanded = false)
    }
}

@Preview(name = "State Views - Dark", showBackground = true)
@Composable
private fun StateViewsDarkPreview() {
    PreviewContainer(themeMode = ThemeMode.DARK) {
        NousWordmark()
        NousProcessingOverlay(stage = ProcessingStage.ENHANCING)
        NousEmptyState(
            variant = NousEmptyVariant.FIRST_USE,
            onPrimaryAction = {},
            onSecondaryAction = {},
        )
        NousErrorState(
            title = "Câmera ocupada por outro aplicativo",
            message = "Feche o outro aplicativo de câmera e tente abrir o visor novamente.",
            onRetry = {},
        )
        CameraPermissionPrimingCard(onGrantClick = {}, onImportClick = {})
        CameraPermissionDeniedCard(
            onOpenSettingsClick = {},
            onImportFromGalleryClick = {},
        )
    }
}

@Preview(name = "State Views - Light", showBackground = true)
@Composable
private fun StateViewsLightPreview() {
    PreviewContainer(themeMode = ThemeMode.LIGHT) {
        NousWordmark()
        NousProcessingOverlay(stage = ProcessingStage.VALIDATING)
        NousEmptyState(
            variant = NousEmptyVariant.FILTER_EMPTY,
            onPrimaryAction = {},
        )
        NousErrorState(
            title = "Não foi possível carregar a foto",
            message = "O arquivo selecionado parece incompleto ou em formato não suportado.",
            onRetry = {},
        )
        CameraPermissionPrimingCard(onGrantClick = {}, onImportClick = {})
        CameraPermissionDeniedCard(
            onOpenSettingsClick = {},
            onImportFromGalleryClick = {},
        )
    }
}
