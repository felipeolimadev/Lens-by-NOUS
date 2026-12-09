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
    onOpenModelSettings: (() -> Unit)? = null,
    onOpenPhotoTests: (() -> Unit)? = null,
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
        onDownloadEssentialPack = viewModel::onDownloadEssentialPack,
        onDownloadModel = viewModel::onDownloadModel,
        onOpenModelDetails = onOpenModelSettings ?: {},
        diagnosticContent = { DeviceDiagnosticsSection(viewModel) },
        onOpenPhotoTests = onOpenPhotoTests,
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
    onDownloadEssentialPack: () -> Unit = {},
    onDownloadModel: (NeuralModelId) -> Unit = {},
    onOpenModelDetails: () -> Unit = {},
    diagnosticContent: (@Composable () -> Unit)? = null,
    onOpenPhotoTests: (() -> Unit)? = null,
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
                        onDownloadEssentialPack = onDownloadEssentialPack,
                        onDownloadModel = onDownloadModel,
                        onOpenModelDetails = onOpenModelDetails,
                    )
                }
            }

            if (onOpenPhotoTests != null) {
                item(key = "photo_test_session") {
                    SettingsSectionCard(title = "Sessão de testes fotográficos") {
                        Column(Modifier.fillMaxWidth().padding(spacing.s4),
                            verticalArrangement = Arrangement.spacedBy(spacing.s3)) {
                            Text("Capture cada cenário, retome quando quiser e exporte as amostras com diagnóstico completo.",
                                style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = onOpenPhotoTests, modifier = Modifier.fillMaxWidth()) {
                                Text("Abrir sessão de testes")
                            }
                        }
                    }
                }
            }

            if (diagnosticContent != null) {
                item(key = "device_diagnostics_section") {
                    SettingsSectionCard(title = "Laboratório de diagnóstico") { diagnosticContent() }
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
    onDownloadEssentialPack: () -> Unit,
    onDownloadModel: (NeuralModelId) -> Unit,
    onOpenModelDetails: () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val essentialModels = modelsState.filter { it.spec.isEssential }
    val installedCount = essentialModels.count { it.state is ModelInstallState.Installed }
    val totalCount = essentialModels.size
    val anyDownloading = essentialModels.any { it.state is ModelInstallState.Downloading }
    val anyFailed = essentialModels.any { it.state is ModelInstallState.Failed }
    val progressFraction = if (totalCount > 0) installedCount.toFloat() / totalCount.toFloat() else 0f
    val isComplete = installedCount == totalCount && !anyDownloading

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.s4),
            verticalArrangement = Arrangement.spacedBy(spacing.s3),
        ) {
            Text(
                text = "O Lens seleciona modelos locais conforme a cena. Pesos opcionais são instalados separadamente; a fotografia nunca precisa ser enviada a um servidor.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            modelsState.firstOrNull { it.spec.id == NeuralModelId.ADAPTIVE_PHOTO_NET_INT8 }?.let { item ->
                Text("AdaptivePhotoNet · revelação opcional (6,6 MB)", style = MaterialTheme.typography.titleSmall)
                Text(when (item.state) {
                    is ModelInstallState.Installed -> "Instalado"
                    is ModelInstallState.Downloading -> "Baixando…"
                    is ModelInstallState.Failed -> "Falha na instalação; tente novamente."
                    else -> "Não instalado"
                }, style = MaterialTheme.typography.bodySmall)
                if (item.state !is ModelInstallState.Installed) {
                    OutlinedButton(
                        onClick = { onDownloadModel(NeuralModelId.ADAPTIVE_PHOTO_NET_INT8) },
                        enabled = item.state !is ModelInstallState.Downloading,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Instalar AdaptivePhotoNet") }
                }
            }

            // Unified pipeline status card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                border = androidx.compose.foundation.BorderStroke(
                    width = OpticalDimensions.hairline,
                    color = MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Column(modifier = Modifier.padding(spacing.s4)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(
                                text = "Pipeline Neural Unificada",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "$installedCount de $totalCount modelos instalados",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (anyDownloading) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(OpticalDimensions.iconMedium),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else if (isComplete) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(OpticalDimensions.iconMedium),
                                tint = MaterialTheme.opticalColors.positiveTone,
                            )
                        }
                    }

                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                                .padding(top = spacing.s2),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )

                    if (!isComplete && !anyDownloading) {
                        Button(
                            onClick = onDownloadEssentialPack,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = spacing.s2)
                                .heightIn(min = OpticalDimensions.touchTargetMin),
                        ) {
                            Text(
                                text = if (anyFailed) "Corrigir e baixar modelos pendentes" else "Baixar pipeline completa",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    } else if (isComplete) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = onOpenModelDetails,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = spacing.s2)
                                .heightIn(min = OpticalDimensions.touchTargetMin),
                        ) {
                            Text(
                                text = "Ver detalhes dos modelos",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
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
