package com.nous.camera.feature.roll

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import coil3.compose.AsyncImage
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.opticalColors
import com.nous.camera.core.designsystem.rememberIsReducedMotion
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.core.designsystem.telemetryTypography
import com.nous.camera.core.designsystem.components.NousEmptyState
import com.nous.camera.core.designsystem.components.NousEmptyVariant
import com.nous.camera.core.designsystem.components.NousErrorState
import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.RollFilter
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RollScreen(
    viewModel: RollViewModel,
    onBack: () -> Unit,
    onOpenCamera: () -> Unit,
    onImportFromGallery: (String) -> Unit,
    onOpenPhotoInReveal: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val selectedPhotoId by viewModel.selectedPhotoId.collectAsStateWithLifecycle()

    val pickMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            onImportFromGallery(uri.toString())
        }
    }

    val launchGalleryPicker = {
        pickMediaLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }

    RollScreenContent(
        uiState = uiState,
        selectedFilter = selectedFilter,
        selectedPhotoId = selectedPhotoId,
        onBack = onBack,
        onOpenCamera = onOpenCamera,
        onImportClick = launchGalleryPicker,
        onSelectFilter = viewModel::onSelectFilter,
        onSelectPhoto = viewModel::onSelectPhoto,
        onOpenPhotoInReveal = onOpenPhotoInReveal,
        onDeletePhoto = viewModel::onDeletePhoto,
        onClearHistory = viewModel::onClearHistory,
        onRetry = viewModel::onRetry,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RollScreenContent(
    uiState: RollUiState,
    selectedFilter: RollFilter,
    selectedPhotoId: Long?,
    onBack: () -> Unit,
    onOpenCamera: () -> Unit,
    onImportClick: () -> Unit,
    onSelectFilter: (RollFilter) -> Unit,
    onSelectPhoto: (Long?) -> Unit,
    onOpenPhotoInReveal: (String) -> Unit,
    onDeletePhoto: (Long) -> Unit,
    onClearHistory: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val layoutDirection = LocalLayoutDirection.current
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = {
                Text(
                    text = "Limpar histórico local?",
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = "Isso remove apenas os registros de diagnóstico do Rolo NOUS. As fotos salvas na galeria do aparelho permanecem intactas.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearHistory()
                    },
                    modifier = Modifier.heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text("Limpar histórico", style = MaterialTheme.typography.labelLarge)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearConfirmDialog = false },
                    modifier = Modifier.heightIn(min = OpticalDimensions.touchTargetMin),
                ) {
                    Text("Cancelar", style = MaterialTheme.typography.labelLarge)
                }
            },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Rolo NOUS",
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
                actions = {
                    IconButton(
                        onClick = onImportClick,
                        modifier = Modifier.sizeIn(
                            minWidth = OpticalDimensions.touchTargetMin,
                            minHeight = OpticalDimensions.touchTargetMin,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AddPhotoAlternate,
                            contentDescription = "Importar foto da galeria",
                        )
                    }
                    if (uiState is RollUiState.Loaded) {
                        Spacer(modifier = Modifier.width(spacing.s1))
                        IconButton(
                            onClick = { showClearConfirmDialog = true },
                            modifier = Modifier.sizeIn(
                                minWidth = OpticalDimensions.touchTargetMin,
                                minHeight = OpticalDimensions.touchTargetMin,
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteSweep,
                                contentDescription = "Limpar histórico local",
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = innerPadding.calculateTopPadding(),
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                )
                .consumeWindowInsets(innerPadding),
        ) {
            RollFilterStrip(
                selectedFilter = selectedFilter,
                onSelectFilter = onSelectFilter,
            )

            when (uiState) {
                is RollUiState.Loading -> {
                    RollLoadingGrid(
                        bottomInsetPadding = innerPadding.calculateBottomPadding(),
                        modifier = Modifier.weight(1f),
                    )
                }

                is RollUiState.Error -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(
                                start = spacing.s4,
                                end = spacing.s4,
                                top = spacing.s4,
                                bottom = spacing.s4 + innerPadding.calculateBottomPadding(),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        NousErrorState(
                            title = "Erro ao carregar o Rolo NOUS",
                            message = uiState.message,
                            onRetry = onRetry,
                        )
                    }
                }

                is RollUiState.Empty -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = innerPadding.calculateBottomPadding()),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (uiState.variant) {
                            NousEmptyVariant.FIRST_USE -> NousEmptyState(
                                variant = NousEmptyVariant.FIRST_USE,
                                onPrimaryAction = onOpenCamera,
                                onSecondaryAction = onImportClick,
                            )

                            NousEmptyVariant.FILTER_EMPTY -> NousEmptyState(
                                variant = NousEmptyVariant.FILTER_EMPTY,
                                onPrimaryAction = { onSelectFilter(RollFilter.ALL) },
                            )

                            NousEmptyVariant.HISTORY_CLEARED -> NousEmptyState(
                                variant = NousEmptyVariant.HISTORY_CLEARED,
                                onPrimaryAction = onOpenCamera,
                            )
                        }
                    }
                }

                is RollUiState.Loaded -> {
                    RollLoadedAdaptiveBody(
                        photos = uiState.photos,
                        selectedPhotoId = selectedPhotoId,
                        bottomInsetPadding = innerPadding.calculateBottomPadding(),
                        onSelectPhoto = onSelectPhoto,
                        onOpenPhotoInReveal = onOpenPhotoInReveal,
                        onDeletePhoto = onDeletePhoto,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun RollFilterStrip(
    selectedFilter: RollFilter,
    onSelectFilter: (RollFilter) -> Unit,
) {
    val spacing = MaterialTheme.spacing
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = spacing.s4, vertical = spacing.s2),
        horizontalArrangement = Arrangement.spacedBy(spacing.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(items = RollFilter.entries, key = { it.name }) { filter ->
            val selected = filter == selectedFilter
            FilterChip(
                selected = selected,
                onClick = { onSelectFilter(filter) },
                label = {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelLarge,
                    )
                },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.heightIn(min = OpticalDimensions.touchTargetMin),
            )
        }
    }
}

@Composable
private fun RollLoadingGrid(
    bottomInsetPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val isReducedMotion = rememberIsReducedMotion()
    val pulseAlpha = if (isReducedMotion) {
        0.7f
    } else {
        val transition = rememberInfiniteTransition(label = "rollLoadingPulse")
        val alpha by transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 0.85f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "skeletonAlpha",
        )
        alpha
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = OpticalDimensions.rollGridMinCell),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = spacing.s4,
            end = spacing.s4,
            top = spacing.s2,
            bottom = spacing.s4 + bottomInsetPadding,
        ),
        horizontalArrangement = Arrangement.spacedBy(spacing.s2),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        items(count = 8, key = { index -> "skeleton_$index" }) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f),
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = pulseAlpha),
                border = BorderStroke(
                    width = OpticalDimensions.hairline,
                    color = MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {}
        }
    }
}

@Composable
private fun RollLoadedAdaptiveBody(
    photos: List<PhotoRecord>,
    selectedPhotoId: Long?,
    bottomInsetPadding: Dp,
    onSelectPhoto: (Long?) -> Unit,
    onOpenPhotoInReveal: (String) -> Unit,
    onDeletePhoto: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val windowSizeClass = currentWindowAdaptiveInfo().windowSizeClass

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isExpanded = windowSizeClass.isWidthAtLeastBreakpoint(
            WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND,
        ) || maxWidth >= OpticalDimensions.expandedBreakpoint
        val activePhoto = photos.firstOrNull { it.id == selectedPhotoId } ?: photos.firstOrNull()

        Row(modifier = Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = OpticalDimensions.rollGridMinCell),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                contentPadding = PaddingValues(
                    start = spacing.s4,
                    end = spacing.s4,
                    top = spacing.s2,
                    bottom = spacing.s4 + bottomInsetPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                verticalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                items(items = photos, key = { it.id }) { photo ->
                    val isSelected = isExpanded && activePhoto?.id == photo.id
                    RollPhotoGridCard(
                        photo = photo,
                        isSelected = isSelected,
                        onClick = {
                            if (isExpanded) {
                                onSelectPhoto(photo.id)
                            } else {
                                onOpenPhotoInReveal(photo.mediaStoreUri)
                            }
                        },
                    )
                }
            }

            if (isExpanded) {
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                RollDiagnosticInspectorPane(
                    photo = activePhoto,
                    bottomInsetPadding = bottomInsetPadding,
                    onOpenPhotoInReveal = onOpenPhotoInReveal,
                    onDeletePhoto = onDeletePhoto,
                    modifier = Modifier
                        .width(OpticalDimensions.inspectorMaxWidth)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun RollPhotoGridCard(
    photo: PhotoRecord,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val borderStroke = if (isSelected) {
        BorderStroke(OpticalDimensions.strokeBold, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(OpticalDimensions.hairline, MaterialTheme.colorScheme.outlineVariant)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(3f / 4f)
            .clip(MaterialTheme.shapes.extraSmall)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "${photo.sceneProfile.displayLabel}. ${photo.summaryLabel}"
                if (isSelected) {
                    stateDescription = "Selecionada"
                }
            }
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = borderStroke,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Collections,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(OpticalDimensions.iconMedium),
                )
            }

            AsyncImage(
                model = photo.mediaStoreUri,
                contentDescription = photo.sceneProfile.displayLabel,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(opticalColors.scrimStrong)
                    .padding(horizontal = spacing.s2, vertical = spacing.s1),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = photo.sceneProfile.displayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = opticalColors.cornerReticle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = spacing.s1),
                )
                Text(
                    text = "${photo.processingDurationMs} ms",
                    style = MaterialTheme.telemetryTypography.telemetrySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RollDiagnosticInspectorPane(
    photo: PhotoRecord?,
    bottomInsetPadding: Dp,
    onOpenPhotoInReveal: (String) -> Unit,
    onDeletePhoto: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing

    if (photo == null) {
        Box(
            modifier = modifier.padding(spacing.s6),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Selecione uma fotografia na grade para inspecionar o diagnóstico.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    val formattedDate = remember(photo.createdAtEpochMs) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
            .format(Date(photo.createdAtEpochMs))
    }

    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .verticalScroll(rememberScrollState())
            .padding(
                start = spacing.s4,
                end = spacing.s4,
                top = spacing.s4,
                bottom = spacing.s4 + bottomInsetPadding,
            ),
        verticalArrangement = Arrangement.spacedBy(spacing.s4),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f),
            shape = MaterialTheme.shapes.extraSmall,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                width = OpticalDimensions.hairline,
                color = MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            AsyncImage(
                model = photo.mediaStoreUri,
                contentDescription = photo.sceneProfile.displayLabel,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
            Text(
                text = photo.sceneProfile.displayLabel,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = photo.summaryLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = formattedDate,
                style = MaterialTheme.telemetryTypography.telemetrySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    InspectorTelemetryCell(
                        label = "Intensidade",
                        value = "${photo.appliedIntensityPercent}%",
                    )
                    InspectorTelemetryCell(
                        label = "SSIM",
                        value = String.format(Locale.US, "%.3f", photo.structuralSimilarity),
                    )
                    InspectorTelemetryCell(
                        label = "Tempo",
                        value = "${photo.processingDurationMs} ms",
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                    Text(
                        text = "Acelerador",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = photo.activeAccelerator,
                        style = MaterialTheme.telemetryTypography.telemetrySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                if (photo.appliedOperations.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                        Text(
                            text = "Etapas aplicadas",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                            verticalArrangement = Arrangement.spacedBy(spacing.s1),
                        ) {
                            photo.appliedOperations.forEach { op ->
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        OpticalDimensions.hairline,
                                        MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                ) {
                                    Text(
                                        text = op,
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
                }

                if (photo.skippedOperations.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                        Text(
                            text = "Etapas dispensadas",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        photo.skippedOperations.forEach { skipped ->
                            Text(
                                text = skipped,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            Button(
                onClick = { onOpenPhotoInReveal(photo.mediaStoreUri) },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpticalDimensions.touchTargetMin),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(OpticalDimensions.iconSmall),
                )
                Spacer(modifier = Modifier.width(spacing.s2))
                Text(
                    text = "Abrir na Sala de Revelação",
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            OutlinedButton(
                onClick = { onDeletePhoto(photo.id) },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpticalDimensions.touchTargetMin),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(OpticalDimensions.iconSmall),
                )
                Spacer(modifier = Modifier.width(spacing.s2))
                Text(
                    text = "Remover do Rolo",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun InspectorTelemetryCell(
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
