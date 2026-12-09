package com.nous.camera.feature.reveal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.components.CompareMode
import com.nous.camera.core.designsystem.components.DiagnosticTelemetryStrip
import com.nous.camera.core.designsystem.components.NousErrorState
import com.nous.camera.core.designsystem.components.NousProcessingOverlay
import com.nous.camera.core.designsystem.components.OpticalSplitCurtain
import com.nous.camera.core.designsystem.components.VernierIntensityDial
import com.nous.camera.core.designsystem.spacing

/**
 * Sala de Revelação (RevealScreen) conectada ao [RevealViewModel].
 */
@Composable
fun RevealScreen(
    viewModel: RevealViewModel,
    onBack: () -> Unit,
    onOpenRoll: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenModelSettings: (() -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboardManager = LocalClipboardManager.current

    val snackbarEvent = (uiState as? RevealUiState.Loaded)?.snackbarEvent
    LaunchedEffect(snackbarEvent) {
        val event = snackbarEvent ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = event.message,
            actionLabel = event.actionLabel,
            duration = SnackbarDuration.Short,
        )
        viewModel.onConsumeSnackbar()
        if (result == SnackbarResult.ActionPerformed && !event.isError) {
            onOpenRoll()
        }
    }

    RevealScreenContent(
        uiState = uiState,
        isImported = viewModel.isImported,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onIntensityChange = viewModel::onIntensityChange,
        onCompareModeChange = viewModel::onCompareModeChange,
        onSplitFractionChange = viewModel::onSplitFractionChange,
        onSavePhoto = viewModel::onSavePhoto,
        onCopyProcessingLog = {
            val log = (uiState as? RevealUiState.Loaded)?.result?.processingLog.orEmpty()
            if (log.isNotBlank()) {
                clipboardManager.setText(AnnotatedString(log))
                viewModel.onProcessingLogCopied()
            }
        },
        onExportDiagnostic = viewModel::onExportDiagnostic,
        onRetry = viewModel::onRetry,
        modifier = modifier,
        onOpenModelSettings = onOpenModelSettings,
    )
}

/**
 * Conteúdo stateless da Sala de Revelação cobrindo Processing, Loaded e Error.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RevealScreenContent(
    uiState: RevealUiState,
    isImported: Boolean,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onIntensityChange: (Int) -> Unit,
    onCompareModeChange: (CompareMode) -> Unit,
    onSplitFractionChange: (Float) -> Unit,
    onSavePhoto: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenModelSettings: (() -> Unit)? = null,
    onCopyProcessingLog: () -> Unit = {},
    onExportDiagnostic: () -> Unit = {},
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "Sala de Revelação",
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.sizeIn(
                            minWidth = OpticalDimensions.touchTargetMin,
                            minHeight = OpticalDimensions.touchTargetMin,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Voltar",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState)
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            when (uiState) {
                is RevealUiState.Processing -> {
                    ProcessingContent(state = uiState)
                }

                is RevealUiState.Loaded -> {
                    LoadedContent(
                        state = uiState,
                        isImported = isImported,
                        onBack = onBack,
                        onIntensityChange = onIntensityChange,
                        onCompareModeChange = onCompareModeChange,
                        onSplitFractionChange = onSplitFractionChange,
                        onSavePhoto = onSavePhoto,
                        onCopyProcessingLog = onCopyProcessingLog,
                        onExportDiagnostic = onExportDiagnostic,
                        onOpenModelSettings = onOpenModelSettings,
                    )
                }

                is RevealUiState.Error -> {
                    ErrorContent(
                        state = uiState,
                        onRetry = onRetry,
                        onBack = onBack,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProcessingContent(
    state: RevealUiState.Processing,
) {
    val spacing = MaterialTheme.spacing
    val previewBitmap = state.previewOriginal
    val previewImage = remember(previewBitmap) { previewBitmap?.asImageBitmap() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = spacing.s4, vertical = spacing.s3),
    ) {
        if (previewImage != null) {
            Image(
                bitmap = previewImage,
                contentDescription = "Fotografia original em análise",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(MaterialTheme.shapes.extraSmall),
            )
        } else {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = MaterialTheme.shapes.extraSmall,
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Carregando negativo digital...",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        NousProcessingOverlay(
            stage = state.stage,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(spacing.s4),
        )
    }
}

@Composable
private fun LoadedContent(
    state: RevealUiState.Loaded,
    isImported: Boolean,
    onBack: () -> Unit,
    onIntensityChange: (Int) -> Unit,
    onCompareModeChange: (CompareMode) -> Unit,
    onSplitFractionChange: (Float) -> Unit,
    onSavePhoto: () -> Unit,
    onCopyProcessingLog: () -> Unit,
    onExportDiagnostic: () -> Unit,
    onOpenModelSettings: (() -> Unit)? = null,
) {
    val spacing = MaterialTheme.spacing
    val haptic = LocalHapticFeedback.current
    val originalImage = remember(state.result.originalPreview) {
        state.result.originalPreview.asImageBitmap()
    }
    val enhancedImage = remember(state.result.enhancedPreview) {
        state.result.enhancedPreview.asImageBitmap()
    }
    val activeAccelerator = state.result.qualityReport.activeAccelerator
    val showGpuModelsPrompt = onOpenModelSettings != null

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = spacing.s4, vertical = spacing.s2),
    ) {
        val telemetryScrollMaxHeight = maxHeight * 0.48f

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(spacing.s3),
        ) {
            OpticalSplitCurtain(
                original = originalImage,
                revealed = enhancedImage,
                intensityAlpha = state.intensityPercent / 100f,
                compareMode = state.compareMode,
                onCompareModeChange = onCompareModeChange,
                splitFraction = state.splitFraction,
                onSplitFractionChange = onSplitFractionChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = telemetryScrollMaxHeight)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing.s3),
            ) {
                if (showGpuModelsPrompt) {
                    ModelSettingsPromptButton(
                        onClick = onOpenModelSettings!!,
                    )
                }

                DiagnosticTelemetryStrip(
                    plan = state.result.plan,
                    qualityReport = state.result.qualityReport,
                    initiallyExpanded = false,
                )

                VernierIntensityDial(
                    intensityPercent = state.intensityPercent,
                    onIntensityChange = onIntensityChange,
                    enabled = !state.isSaving,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = spacing.s2),
                horizontalArrangement = Arrangement.spacedBy(spacing.s3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onBack,
                    enabled = !state.isSaving,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(
                        text = if (isImported) "Escolher outra" else "Descartar foto",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        onSavePhoto()
                    },
                    enabled = !state.isSaving,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(
                        text = if (state.isSaving) "Salvando..." else "Salvar na galeria",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = spacing.s2),
                horizontalArrangement = Arrangement.spacedBy(spacing.s3),
            ) {
                OutlinedButton(
                    onClick = onCopyProcessingLog,
                    enabled = !state.isSaving && !state.isExportingDiagnostic,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f).heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text("Copiar log", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButton(
                    onClick = onExportDiagnostic,
                    enabled = !state.isSaving && !state.isExportingDiagnostic,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f).heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(
                        if (state.isExportingDiagnostic) "Criando ZIP..." else "Salvar pacote ZIP",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelSettingsPromptButton(
    onClick: () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpticalDimensions.touchTargetMin),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = OpticalDimensions.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.s3, vertical = spacing.s2)
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Tune,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(OpticalDimensions.iconSmall),
            )
            Text(
                text = "Pipeline neural unificada: 9 modelos em Ajustes",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(OpticalDimensions.iconMedium),
            )
        }
    }
}

@Composable
private fun ErrorContent(
    state: RevealUiState.Error,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.s6),
        contentAlignment = Alignment.Center,
    ) {
        NousErrorState(
            title = state.title,
            message = state.message,
            onRetry = onRetry,
            retryLabel = "Tentar novamente",
            secondaryLabel = "Voltar",
            onSecondaryAction = onBack,
        )
    }
}
