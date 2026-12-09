package com.nous.camera.core.designsystem.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.opticalColors
import com.nous.camera.core.designsystem.rememberIsReducedMotion
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.core.designsystem.telemetryTypography
import com.nous.camera.core.model.EnhancementPlan
import com.nous.camera.core.model.QualityReport
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Tira expansível de telemetria e auditoria do DecisionEngine e QualityGate.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticTelemetryStrip(
    plan: EnhancementPlan,
    qualityReport: QualityReport? = null,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val isReducedMotion = rememberIsReducedMotion()
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }

    val headlineText = if (plan.isAlreadyBalanced) {
        "Luz e cores originais equilibradas. Nenhum ajuste aplicado."
    } else {
        if (qualityReport == null) plan.summaryLabel else {
            val count = plan.operations.count { op -> qualityReport.operationOutcomes[op.type]?.let { it == "executed" || it.startsWith("fallback:") } == true }
            "${plan.sceneProfile.displayLabel}: $count de ${plan.operations.size} etapas executadas"
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(
            width = OpticalDimensions.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.s4, vertical = spacing.s3),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpticalDimensions.touchTargetMin)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "Diagnóstico da imagem: $headlineText"
                        stateDescription = if (expanded) "Expandido" else "Recolhido"
                    }
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (plan.isAlreadyBalanced) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = opticalColors.positiveTone,
                            modifier = Modifier.size(OpticalDimensions.iconMedium),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                        Text(
                            text = headlineText,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = plan.sceneProfile.displayLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Recolher detalhes" else "Expandir detalhes",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(OpticalDimensions.iconMedium),
                )
            }

            if (plan.operations.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    verticalArrangement = Arrangement.spacedBy(spacing.s1),
                ) {
                    plan.operations.forEach { operation ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(
                                width = OpticalDimensions.hairline,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            ),
                        ) {
                            Text(
                                text = "${operation.type.displayTitle}: ${qualityReport?.operationOutcomes?.get(operation.type) ?: "planejada"}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(
                                    horizontal = spacing.s2,
                                    vertical = spacing.s1,
                                ),
                            )
                        }
                    }
                }
            }

            if (isReducedMotion) {
                if (expanded) {
                    ExpandedDiagnosticContent(plan = plan, qualityReport = qualityReport)
                }
            } else {
                AnimatedVisibility(visible = expanded) {
                    ExpandedDiagnosticContent(plan = plan, qualityReport = qualityReport)
                }
            }
        }
    }
}

@Composable
private fun ExpandedDiagnosticContent(
    plan: EnhancementPlan,
    qualityReport: QualityReport?,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = spacing.s1),
        verticalArrangement = Arrangement.spacedBy(spacing.s3),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (plan.operations.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                Text(
                    text = "Resultado das etapas planejadas",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                plan.operations.forEach { op ->
                    val strengthPct = (op.strength * 100f).roundToInt()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = spacing.s2),
                        ) {
                            Text(
                                text = op.type.displayTitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${qualityReport?.operationOutcomes?.get(op.type) ?: "planejada"}: ${op.rationale}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = "$strengthPct%",
                            style = MaterialTheme.telemetryTypography.telemetrySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        if (plan.skipped.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                Text(
                    text = "Etapas dispensadas",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                plan.skipped.forEach { skipped ->
                    Column {
                        Text(
                            text = skipped.type.displayTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = skipped.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (qualityReport != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
                Text(
                    text = "Verificação óptica",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TelemetryMetricItem(
                        label = "SSIM",
                        value = String.format(Locale.US, "%.3f", qualityReport.structuralSimilarity),
                    )
                    TelemetryMetricItem(
                        label = "Acelerador",
                        value = qualityReport.activeAccelerator,
                    )
                    TelemetryMetricItem(
                        label = "Tempo",
                        value = "${qualityReport.totalProcessingMs} ms",
                    )
                }

                if (qualityReport.skinHueLocked) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(spacing.s1),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = opticalColors.positiveTone,
                            modifier = Modifier.size(OpticalDimensions.iconSmall),
                        )
                        Text(
                            text = "Tons de pele protegidos",
                            style = MaterialTheme.typography.labelMedium,
                            color = opticalColors.positiveTone,
                        )
                    }
                }

                qualityReport.adjustmentNotes.forEach { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryMetricItem(
    label: String,
    value: String,
) {
    val spacing = MaterialTheme.spacing
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(spacing.s1),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.telemetryTypography.telemetryMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
