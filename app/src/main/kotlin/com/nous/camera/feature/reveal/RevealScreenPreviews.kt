package com.nous.camera.feature.reveal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import com.nous.camera.core.designsystem.NousTheme
import com.nous.camera.core.designsystem.components.CompareMode
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.EnhancementResult
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.NormalizedRect
import com.nous.camera.core.model.OperationType
import com.nous.camera.core.model.PlannedOperation
import com.nous.camera.core.model.QualityReport
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.SkippedOperation
import com.nous.camera.core.model.ThemeMode
import com.nous.camera.core.model.pipeline.ProcessingStage

private fun createSampleTonalBitmap(isEnhanced: Boolean): Bitmap {
    val width = 360
    val height = 480
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val topColor = if (isEnhanced) android.graphics.Color.rgb(66, 82, 108) else android.graphics.Color.rgb(34, 40, 52)
    val bottomColor = if (isEnhanced) android.graphics.Color.rgb(174, 134, 92) else android.graphics.Color.rgb(92, 74, 58)
    val bgPaint = Paint().apply {
        shader = LinearGradient(
            0f,
            0f,
            0f,
            height.toFloat(),
            topColor,
            bottomColor,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

    val subjectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (isEnhanced) android.graphics.Color.rgb(218, 178, 146) else android.graphics.Color.rgb(122, 98, 82)
    }
    canvas.drawCircle(width * 0.5f, height * 0.42f, width * 0.22f, subjectPaint)
    return bitmap
}

private fun createPortraitResult(): EnhancementResult {
    val orig = createSampleTonalBitmap(isEnhanced = false)
    val enh = createSampleTonalBitmap(isEnhanced = true)
    return EnhancementResult(
        diagnosis = ImageDiagnosis(
            width = 3000,
            height = 4000,
            meanLuminance = 0.28f,
            p05Luminance = 0.05f,
            p95Luminance = 0.86f,
            shadowClipRatio = 0.14f,
            highlightClipRatio = 0.01f,
            contrastSpan = 0.81f,
            sharpnessScore = 0.72f,
            noiseEstimate = 0.03f,
            labMeanA = 2.1f,
            labMeanB = 3.4f,
            saturationMean = 0.36f,
            faces = listOf(
                FaceRegion(
                    boundsNormalized = NormalizedRect(0.28f, 0.24f, 0.72f, 0.62f),
                    faceLuminance = 0.24f,
                    skinChromaA = 14f,
                    skinChromaB = 18f,
                ),
            ),
            backgroundLuminance = 0.64f,
            isIntentionalLowKeyNight = false,
            sceneProfile = SceneProfile.BACKLIT_PORTRAIT,
            analysisDurationMs = 18L,
        ),
        plan = EnhancementPlan(
            sceneProfile = SceneProfile.BACKLIT_PORTRAIT,
            summaryLabel = "Sombras recuperadas e rosto iluminado",
            isAlreadyBalanced = false,
            operations = listOf(
                PlannedOperation(
                    type = OperationType.EXPOSURE_AND_CCM_RECOVERY,
                    strength = 0.72f,
                    rationale = "Luminância baixa no plano principal.",
                ),
                PlannedOperation(
                    type = OperationType.PORTRAIT_RELIGHT_AND_FILL,
                    strength = 0.65f,
                    rationale = "Rosto em contraluz frente ao fundo.",
                ),
            ),
            skipped = listOf(
                SkippedOperation(
                    type = OperationType.OPTICAL_DEPTH_BOKEH,
                    reason = "Nitidez original preservada: foco nítido detectado.",
                ),
            ),
        ),
        qualityReport = QualityReport(
            passed = true,
            structuralSimilarity = 0.962f,
            highlightClipDelta = 0.002f,
            skinHueLocked = true,
            recommendedAlpha = 1.0f,
            adjustmentNotes = listOf("Altas luzes preservadas sem estouro."),
            totalProcessingMs = 142L,
            activeAccelerator = "LiteRT GPU",
        ),
        originalPreview = orig,
        enhancedPreview = enh,
        nativeOriginal = orig,
        nativeEnhanced = enh,
    )
}

private fun createBalancedResult(): EnhancementResult {
    val orig = createSampleTonalBitmap(isEnhanced = true)
    return EnhancementResult(
        diagnosis = ImageDiagnosis(
            width = 3000,
            height = 4000,
            meanLuminance = 0.50f,
            p05Luminance = 0.10f,
            p95Luminance = 0.89f,
            shadowClipRatio = 0.01f,
            highlightClipRatio = 0.01f,
            contrastSpan = 0.79f,
            sharpnessScore = 0.80f,
            noiseEstimate = 0.01f,
            labMeanA = 0.5f,
            labMeanB = 1.1f,
            saturationMean = 0.40f,
            faces = emptyList(),
            backgroundLuminance = 0.50f,
            isIntentionalLowKeyNight = false,
            sceneProfile = SceneProfile.BALANCED,
            analysisDurationMs = 12L,
        ),
        plan = EnhancementPlan(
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
        ),
        qualityReport = QualityReport(
            passed = true,
            structuralSimilarity = 1.000f,
            highlightClipDelta = 0f,
            skinHueLocked = false,
            recommendedAlpha = 1.0f,
            adjustmentNotes = listOf("Foto original preservada sem alterações."),
            totalProcessingMs = 28L,
            activeAccelerator = "Motor Analítico Nativo",
        ),
        originalPreview = orig,
        enhancedPreview = orig,
        nativeOriginal = orig,
        nativeEnhanced = orig,
    )
}

@Preview(name = "Reveal Processing - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun RevealProcessingDarkPreview() {
    val previewBitmap = remember { createSampleTonalBitmap(isEnhanced = false) }
    NousTheme(themeMode = ThemeMode.DARK) {
        RevealScreenContent(
            uiState = RevealUiState.Processing(
                previewOriginal = previewBitmap,
                stage = ProcessingStage.ENHANCING,
            ),
            isImported = false,
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onIntensityChange = {},
            onCompareModeChange = {},
            onSplitFractionChange = {},
            onSavePhoto = {},
            onRetry = {},
        )
    }
}

@Preview(name = "Reveal Processing - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun RevealProcessingLightPreview() {
    val previewBitmap = remember { createSampleTonalBitmap(isEnhanced = false) }
    NousTheme(themeMode = ThemeMode.LIGHT) {
        RevealScreenContent(
            uiState = RevealUiState.Processing(
                previewOriginal = previewBitmap,
                stage = ProcessingStage.ENHANCING,
            ),
            isImported = false,
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onIntensityChange = {},
            onCompareModeChange = {},
            onSplitFractionChange = {},
            onSavePhoto = {},
            onRetry = {},
        )
    }
}

@Preview(name = "Reveal Portrait Loaded - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun RevealPortraitLoadedDarkPreview() {
    val result = remember { createPortraitResult() }
    NousTheme(themeMode = ThemeMode.DARK) {
        RevealScreenContent(
            uiState = RevealUiState.Loaded(
                result = result,
                intensityPercent = 100,
                compareMode = CompareMode.SPLIT,
                splitFraction = 0.5f,
            ),
            isImported = false,
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onIntensityChange = {},
            onCompareModeChange = {},
            onSplitFractionChange = {},
            onSavePhoto = {},
            onRetry = {},
        )
    }
}

@Preview(name = "Reveal Portrait Loaded - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun RevealPortraitLoadedLightPreview() {
    val result = remember { createPortraitResult() }
    NousTheme(themeMode = ThemeMode.LIGHT) {
        RevealScreenContent(
            uiState = RevealUiState.Loaded(
                result = result,
                intensityPercent = 100,
                compareMode = CompareMode.SPLIT,
                splitFraction = 0.5f,
            ),
            isImported = false,
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onIntensityChange = {},
            onCompareModeChange = {},
            onSplitFractionChange = {},
            onSavePhoto = {},
            onRetry = {},
        )
    }
}

@Preview(name = "Reveal Balanced Loaded - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun RevealBalancedLoadedDarkPreview() {
    val result = remember { createBalancedResult() }
    NousTheme(themeMode = ThemeMode.DARK) {
        RevealScreenContent(
            uiState = RevealUiState.Loaded(
                result = result,
                intensityPercent = 100,
                compareMode = CompareMode.REVEALED,
                splitFraction = 0.5f,
            ),
            isImported = true,
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onIntensityChange = {},
            onCompareModeChange = {},
            onSplitFractionChange = {},
            onSavePhoto = {},
            onRetry = {},
            onOpenModelSettings = {},
        )
    }
}

@Preview(name = "Reveal Balanced Loaded - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun RevealBalancedLoadedLightPreview() {
    val result = remember { createBalancedResult() }
    NousTheme(themeMode = ThemeMode.LIGHT) {
        RevealScreenContent(
            uiState = RevealUiState.Loaded(
                result = result,
                intensityPercent = 100,
                compareMode = CompareMode.REVEALED,
                splitFraction = 0.5f,
            ),
            isImported = true,
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onIntensityChange = {},
            onCompareModeChange = {},
            onSplitFractionChange = {},
            onSavePhoto = {},
            onRetry = {},
            onOpenModelSettings = {},
        )
    }
}

@Preview(name = "Reveal Error - Dark", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun RevealErrorDarkPreview() {
    NousTheme(themeMode = ThemeMode.DARK) {
        RevealScreenContent(
            uiState = RevealUiState.Error(
                title = "Não foi possível revelar a foto",
                message = "O arquivo selecionado parece incompleto ou em formato não suportado.",
            ),
            isImported = true,
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onIntensityChange = {},
            onCompareModeChange = {},
            onSplitFractionChange = {},
            onSavePhoto = {},
            onRetry = {},
        )
    }
}

@Preview(name = "Reveal Error - Light", showBackground = true, widthDp = 390, heightDp = 820)
@Composable
private fun RevealErrorLightPreview() {
    NousTheme(themeMode = ThemeMode.LIGHT) {
        RevealScreenContent(
            uiState = RevealUiState.Error(
                title = "Não foi possível revelar a foto",
                message = "O arquivo selecionado parece incompleto ou em formato não suportado.",
            ),
            isImported = true,
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onIntensityChange = {},
            onCompareModeChange = {},
            onSplitFractionChange = {},
            onSavePhoto = {},
            onRetry = {},
        )
    }
}
