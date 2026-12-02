package com.nous.camera.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.opticalColors
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.core.designsystem.telemetryTypography
import com.nous.camera.core.model.AppPreferences
import com.nous.camera.core.model.HardwareTelemetry
import com.nous.camera.core.model.IntensityPreset
import com.nous.camera.core.model.ModelInstallState
import com.nous.camera.core.model.NeuralModelId
import com.nous.camera.core.model.NeuralModelItemState
import com.nous.camera.core.model.NousModelCatalog
import com.nous.camera.core.model.SavePolicy
import com.nous.camera.core.model.ThemeMode
import java.util.Locale

internal fun defaultCatalogPreviewState(): List<NeuralModelItemState> =
    NousModelCatalog.entries.map { NeuralModelItemState(it, ModelInstallState.NotInstalled) }

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val modelsState by viewModel.modelsState.collectAsStateWithLifecycle()

    SettingsScreenContent(
        preferences = preferences,
        onBack = onBack,
        onThemeModeChange = viewModel::onThemeModeChange,
        onSavePolicyChange = viewModel::onSavePolicyChange,
        onDefaultIntensityChange = viewModel::onDefaultIntensityChange,
        onShowFramingGridChange = viewModel::onShowFramingGridChange,
        modifier = modifier,
        modelsState = modelsState,
        onDownloadModel = viewModel::onDownloadModel,
        onDownloadEssentialPack = viewModel::onDownloadEssentialPack,
        onDeleteModel = viewModel::onDeleteModel,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreenContent(
    preferences: AppPreferences,
    onBack: () -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onSavePolicyChange: (SavePolicy) -> Unit,
    onDefaultIntensityChange: (IntensityPreset) -> Unit,
    onShowFramingGridChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    modelsState: List<NeuralModelItemState> = defaultCatalogPreviewState(),
    onDownloadModel: (NeuralModelId) -> Unit = {},
    onDownloadEssentialPack: () -> Unit = {},
    onDeleteModel: (NeuralModelId) -> Unit = {},
) {
    val spacing = MaterialTheme.spacing
    val layoutDirection = LocalLayoutDirection.current

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Calibração e Hardware",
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
                            contentDescription = "Voltar ao visor",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding),
            contentPadding = PaddingValues(
                start = innerPadding.calculateStartPadding(layoutDirection) + spacing.s4,
                end = innerPadding.calculateEndPadding(layoutDirection) + spacing.s4,
                top = innerPadding.calculateTopPadding() + spacing.s4,
                bottom = innerPadding.calculateBottomPadding() + spacing.s6,
            ),
            verticalArrangement = Arrangement.spacedBy(spacing.s4),
        ) {
            item(key = "theme_section") {
                SettingsSectionCard(title = "Tema da interface") {
                    Column(modifier = Modifier.selectableGroup()) {
                        ThemeMode.entries.forEachIndexed { index, mode ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            SettingsRadioRow(
                                label = mode.label,
                                description = when (mode) {
                                    ThemeMode.DARK -> "Fundo neutro escuro padrão para avaliação tonal precisa."
                                    ThemeMode.LIGHT -> "Papel claro para leitura confortável sob luz ambiente intensa."
                                    ThemeMode.SYSTEM -> "Acompanha automaticamente o tema ativo do Android."
                                },
                                selected = preferences.themeMode == mode,
                                onClick = { onThemeModeChange(mode) },
                            )
                        }
                    }
                }
            }

            item(key = "save_policy_section") {
                SettingsSectionCard(title = "Política de arquivo") {
                    Column(modifier = Modifier.selectableGroup()) {
                        SavePolicy.entries.forEachIndexed { index, policy ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            SettingsRadioRow(
                                label = policy.label,
                                description = policy.description,
                                selected = preferences.savePolicy == policy,
                                onClick = { onSavePolicyChange(policy) },
                            )
                        }
                    }
                }
            }

            item(key = "intensity_section") {
                SettingsSectionCard(title = "Intensidade padrão na Sala de Revelação") {
                    Column(modifier = Modifier.selectableGroup()) {
                        IntensityPreset.entries.forEachIndexed { index, preset ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            SettingsRadioRow(
                                label = preset.label,
                                description = when (preset) {
                                    IntensityPreset.SOFT_70 -> "Aplica revelação contida mantendo maior reserva da exposição original."
                                    IntensityPreset.CALIBRATED_100 -> "Usa integralmente a intensidade aprovada pelo QualityGate."
                                },
                                selected = preferences.defaultIntensity == preset,
                                onClick = { onDefaultIntensityChange(preset) },
                            )
                        }
                    }
                }
            }

            item(key = "viewfinder_section") {
                SettingsSectionCard(title = "Visor óptico") {
                    SettingsSwitchRow(
                        label = "Grade de enquadramento",
                        description = "Exibe linhas de terços discretas sobre o preview ao vivo.",
                        checked = preferences.showFramingGrid,
                        onCheckedChange = onShowFramingGridChange,
                    )
                }
            }

            item(key = "neural_models_section") {
                SettingsSectionCard(title = "Modelos Neurais On-Device (Hugging Face)") {
                    NeuralModelsSectionContent(
                        modelsState = modelsState,
                        onDownloadModel = onDownloadModel,
                        onDownloadEssentialPack = onDownloadEssentialPack,
                        onDeleteModel = onDeleteModel,
                    )
                }
            }

            item(key = "hardware_transparency_section") {
                LocalHardwareTransparencyCard(telemetry = preferences.hardwareTelemetry)
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    Column(verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.large,
            border = BorderStroke(
                width = OpticalDimensions.hairline,
                color = MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsRadioRow(
    label: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpticalDimensions.touchTargetMin)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = spacing.s4, vertical = spacing.s3)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.s3),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(spacing.s1),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val spacing = MaterialTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpticalDimensions.touchTargetMin)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = spacing.s4, vertical = spacing.s3)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.s3),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(spacing.s1),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun NeuralModelsSectionContent(
    modelsState: List<NeuralModelItemState>,
    onDownloadModel: (NeuralModelId) -> Unit,
    onDownloadEssentialPack: () -> Unit,
    onDeleteModel: (NeuralModelId) -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val essentialModels = modelsState.filter { it.spec.isEssential }
    val anyEssentialDownloading = essentialModels.any { it.state is ModelInstallState.Downloading }
    val needsEssentialDownload = essentialModels.any {
        it.state is ModelInstallState.NotInstalled || it.state is ModelInstallState.Failed
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.s4),
            verticalArrangement = Arrangement.spacedBy(spacing.s3),
        ) {
            Text(
                text = "Os modelos são baixados sob demanda direto do Hugging Face (HTTPS com validação SHA-256) e executados 100% offline nas suas fotos, sem inflar o tamanho do APK.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (needsEssentialDownload && !anyEssentialDownloading) {
                Button(
                    onClick = onDownloadEssentialPack,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(
                        text = "Baixar pacote essencial (1,5 MB)",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }

        modelsState.forEach { itemState ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            NeuralModelItemRow(
                itemState = itemState,
                onDownloadModel = onDownloadModel,
                onDeleteModel = onDeleteModel,
            )
        }
    }
}

@Composable
private fun NeuralModelItemRow(
    itemState: NeuralModelItemState,
    onDownloadModel: (NeuralModelId) -> Unit,
    onDeleteModel: (NeuralModelId) -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val spec = itemState.spec

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(spacing.s4),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        Text(
            text = spec.title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.weight(1f, fill = false),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(
                    width = OpticalDimensions.hairline,
                    color = MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Text(
                    text = spec.repoId,
                    style = MaterialTheme.telemetryTypography.telemetrySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        horizontal = spacing.s2,
                        vertical = spacing.s1,
                    ),
                )
            }
            Spacer(modifier = Modifier.width(spacing.s2))
            Text(
                text = formatModelSizeMb(spec.sizeBytes),
                style = MaterialTheme.telemetryTypography.telemetrySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(
            text = spec.roleSummary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        when (val state = itemState.state) {
            is ModelInstallState.NotInstalled -> {
                OutlinedButton(
                    onClick = { onDownloadModel(spec.id) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text(
                        text = "Baixar",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            is ModelInstallState.Downloading -> {
                val totalBytes = if (state.totalBytes > 0L) state.totalBytes else spec.sizeBytes
                val percent = (state.progressFraction * 100f).toInt().coerceIn(0, 100)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(spacing.s2),
                ) {
                    LinearProgressIndicator(
                        progress = { state.progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "$percent%",
                            style = MaterialTheme.telemetryTypography.telemetrySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "${formatModelSizeMb(state.downloadedBytes)} / ${formatModelSizeMb(totalBytes)}",
                            style = MaterialTheme.telemetryTypography.telemetrySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            is ModelInstallState.Installed -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = spacing.s2)
                            .semantics(mergeDescendants = true) {},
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
                            text = "Instalado · SHA-256 verificado",
                            style = MaterialTheme.typography.labelMedium,
                            color = opticalColors.positiveTone,
                        )
                    }
                    OutlinedButton(
                        onClick = { onDeleteModel(spec.id) },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.heightIn(min = OpticalDimensions.touchTargetMin),
                    ) {
                        Text(
                            text = "Remover",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            is ModelInstallState.Failed -> {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(spacing.s2),
                ) {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = opticalColors.negativeTone,
                    )
                    Button(
                        onClick = { onDownloadModel(spec.id) },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.heightIn(min = OpticalDimensions.touchTargetMin),
                    ) {
                        Text(
                            text = "Tentar novamente",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

private val ptBrLocale: Locale = Locale.forLanguageTag("pt-BR")

private fun formatModelSizeMb(sizeBytes: Long): String {
    if (sizeBytes <= 0L) return "0,00 MB"
    return if (sizeBytes < 1_048_576L) {
        val mb = sizeBytes / 1_000_000.0
        String.format(ptBrLocale, "%.2f MB", mb)
    } else {
        val mb = sizeBytes / 1_048_576.0
        String.format(ptBrLocale, "%.1f MB", mb)
    }
}

@Composable
private fun LocalHardwareTransparencyCard(
    telemetry: HardwareTelemetry,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val resolvedModel = telemetry.deviceModel.ifBlank { "Dispositivo Android" }
    val resolvedAccelerator = telemetry.activeAccelerator ?: "Ainda não medido"
    val resolvedDuration = telemetry.lastProcessingMs?.let { "${it} ms" } ?: "Ainda não medido"

    Column(verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
        Text(
            text = "Transparência de Hardware Local",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.large,
            border = BorderStroke(
                width = OpticalDimensions.hairline,
                color = MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            Column(
                modifier = Modifier.padding(spacing.s4),
                verticalArrangement = Arrangement.spacedBy(spacing.s3),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(OpticalDimensions.iconMedium),
                    )
                    Text(
                        text = "Leitura real do dispositivo",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                HardwareTelemetryRow(
                    label = "Aparelho",
                    value = resolvedModel,
                    useTelemetryFont = false,
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                HardwareTelemetryRow(
                    label = "Acelerador ativo",
                    value = resolvedAccelerator,
                    useTelemetryFont = false,
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                HardwareTelemetryRow(
                    label = "Última revelação",
                    value = resolvedDuration,
                    useTelemetryFont = telemetry.lastProcessingMs != null,
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Surface(
                    modifier = Modifier.fillMaxWidth(),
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
                            .padding(spacing.s3)
                            .semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = opticalColors.positiveTone,
                            modifier = Modifier
                                .padding(top = spacing.s1)
                                .size(OpticalDimensions.iconSmall),
                        )
                        Spacer(modifier = Modifier.width(spacing.s2))
                        Text(
                            text = "Processamento 100% local: nenhuma foto ou dado pessoal sai deste aparelho. A conexão HTTPS é usada apenas ao baixar modelos públicos do Hugging Face.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HardwareTelemetryRow(
    label: String,
    value: String,
    useTelemetryFont: Boolean,
) {
    val spacing = MaterialTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = spacing.s3),
        )
        Text(
            text = value,
            style = if (useTelemetryFont) {
                MaterialTheme.telemetryTypography.telemetryMedium
            } else {
                MaterialTheme.typography.bodyMedium
            },
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
