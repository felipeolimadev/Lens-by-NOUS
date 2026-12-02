package com.nous.camera.core.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.FilterAltOff
import androidx.compose.material.icons.outlined.NoPhotography
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.opticalColors
import com.nous.camera.core.designsystem.rememberIsReducedMotion
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.core.designsystem.telemetryTypography
import com.nous.camera.core.model.pipeline.ProcessingStage

/**
 * Variantes do estado vazio do Rolo NOUS.
 */
enum class NousEmptyVariant {
    FIRST_USE,
    FILTER_EMPTY,
    HISTORY_CLEARED,
}

/**
 * Wordmark tipográfico honesto até definição do símbolo definitivo (R-23).
 */
@Composable
fun NousWordmark(
    modifier: Modifier = Modifier,
) {
    Text(
        text = "[NOUS]",
        style = MaterialTheme.typography.titleMedium.copy(letterSpacing = 0.08.em),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.semantics {
            contentDescription = "NOUS Camera"
        },
    )
}

/**
 * Estado vazio reutilizável cobrindo primeiro uso, filtro sem resultados e histórico limpo.
 */
@Composable
fun NousEmptyState(
    variant: NousEmptyVariant,
    onPrimaryAction: () -> Unit,
    modifier: Modifier = Modifier,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val spacing = MaterialTheme.spacing
    val outlineColor = MaterialTheme.colorScheme.outlineVariant

    val title: String
    val body: String
    val primaryLabel: String
    val secondaryLabel: String?
    val icon: ImageVector

    when (variant) {
        NousEmptyVariant.FIRST_USE -> {
            title = "Nenhuma fotografia revelada ainda"
            body = "Capture uma cena no visor ou importe uma imagem da galeria para revelar localmente."
            primaryLabel = "Abrir câmera"
            secondaryLabel = if (onSecondaryAction != null) "Importar foto da galeria" else null
            icon = Icons.Outlined.PhotoCamera
        }
        NousEmptyVariant.FILTER_EMPTY -> {
            title = "Nenhuma foto encontrada neste filtro"
            body = "Tente outro filtro do Rolo NOUS ou limpe a seleção atual."
            primaryLabel = "Limpar filtro"
            secondaryLabel = null
            icon = Icons.Outlined.FilterAltOff
        }
        NousEmptyVariant.HISTORY_CLEARED -> {
            title = "Histórico local limpo"
            body = "Suas capturas futuras aparecerão aqui com o diagnóstico de cada revelação."
            primaryLabel = "Abrir câmera"
            secondaryLabel = null
            icon = Icons.Outlined.Collections
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = OpticalDimensions.cardMaxWidth)
            .padding(spacing.s6),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.s4),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(OpticalDimensions.emptyFrameHeight),
            contentAlignment = Alignment.Center,
        ) {
            if (variant == NousEmptyVariant.FIRST_USE) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val strokeWidth = OpticalDimensions.hairline.toPx()
                    val dashLength = strokeWidth * 6f
                    val gapLength = strokeWidth * 6f
                    drawRoundRect(
                        color = outlineColor,
                        cornerRadius = CornerRadius(strokeWidth * 4f, strokeWidth * 4f),
                        style = Stroke(
                            width = strokeWidth,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashLength, gapLength), 0f),
                        ),
                    )
                }
            }
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(OpticalDimensions.iconLarge),
            )
        }

        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )

        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Button(
                onClick = onPrimaryAction,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpticalDimensions.touchTargetMin),
            ) {
                Text(text = primaryLabel, style = MaterialTheme.typography.labelLarge)
            }

            if (secondaryLabel != null && onSecondaryAction != null) {
                OutlinedButton(
                    onClick = onSecondaryAction,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(text = secondaryLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/**
 * Cartão de erro recuperável com ícone triangular e botão de nova tentativa >= 48.dp.
 */
@Composable
fun NousErrorState(
    title: String,
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retryLabel: String = "Tentar novamente",
    secondaryLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = OpticalDimensions.cardMaxWidth),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(
            width = OpticalDimensions.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(spacing.s6),
            verticalArrangement = Arrangement.spacedBy(spacing.s4),
            horizontalAlignment = Alignment.Start,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = opticalColors.negativeTone,
                    modifier = Modifier.size(OpticalDimensions.iconMedium),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                Button(
                    onClick = onRetry,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(text = retryLabel, style = MaterialTheme.typography.labelLarge)
                }

                if (secondaryLabel != null && onSecondaryAction != null) {
                    OutlinedButton(
                        onClick = onSecondaryAction,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpticalDimensions.touchTargetMin),
                    ) {
                        Text(text = secondaryLabel, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/**
 * Barra sobreposta translúcida exibida sobre a foto original durante o processamento,
 * evitando tela preta bloqueante e informando a etapa real em andamento.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NousProcessingOverlay(
    stage: ProcessingStage,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val isReducedMotion = rememberIsReducedMotion()
    val rawProgress = (stage.stepIndex.toFloat() / stage.totalSteps.coerceAtLeast(1).toFloat())
        .coerceIn(0f, 1f)

    val progress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "processingStageProgress",
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = opticalColors.scrimStrong,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = OpticalDimensions.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.s4, vertical = spacing.s3)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Processando revelação: ${stage.label}"
                },
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stage.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = opticalColors.cornerReticle,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = spacing.s2),
                )
                Text(
                    text = "${stage.stepIndex}/${stage.totalSteps}",
                    style = MaterialTheme.telemetryTypography.telemetryMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            LinearProgressIndicator(
                progress = { if (isReducedMotion) rawProgress else progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(OpticalDimensions.progressTrackHeight),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}

/**
 * Cartão contextual exibido antes do prompt do sistema para explicar o uso da câmera.
 */
@Composable
fun CameraPermissionPrimingCard(
    onGrantClick: () -> Unit,
    modifier: Modifier = Modifier,
    onImportClick: (() -> Unit)? = null,
) {
    val spacing = MaterialTheme.spacing

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = OpticalDimensions.cardMaxWidth),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(
            width = OpticalDimensions.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(spacing.s6),
            verticalArrangement = Arrangement.spacedBy(spacing.s4),
        ) {
            Icon(
                imageVector = Icons.Outlined.PhotoCamera,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(OpticalDimensions.iconLarge),
            )

            Text(
                text = "Acesso à câmera",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
                text = "O NOUS-Camera usa a câmera para capturar fotos e analisar a luz localmente no aparelho. Nenhuma imagem sai deste dispositivo.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                Button(
                    onClick = onGrantClick,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(
                        text = "Permitir acesso à câmera",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                if (onImportClick != null) {
                    OutlinedButton(
                        onClick = onImportClick,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpticalDimensions.touchTargetMin),
                    ) {
                        Text(
                            text = "Importar foto da galeria",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Cartão exibido quando a permissão da câmera foi negada, oferecendo configurações e importação.
 */
@Composable
fun CameraPermissionDeniedCard(
    onOpenSettingsClick: () -> Unit,
    onImportFromGalleryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = OpticalDimensions.cardMaxWidth),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(
            width = OpticalDimensions.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(spacing.s6),
            verticalArrangement = Arrangement.spacedBy(spacing.s4),
        ) {
            Icon(
                imageVector = Icons.Outlined.NoPhotography,
                contentDescription = null,
                tint = opticalColors.warningTone,
                modifier = Modifier.size(OpticalDimensions.iconLarge),
            )

            Text(
                text = "Permissão da câmera desativada",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
                text = "Para fotografar pelo visor, ative a permissão da câmera nas configurações do Android. Você também pode revelar fotos já salvas na sua galeria.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                Button(
                    onClick = onOpenSettingsClick,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(
                        text = "Abrir configurações do Android",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                OutlinedButton(
                    onClick = onImportFromGalleryClick,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(
                        text = "Importar foto da galeria",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
