package com.nous.camera.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import com.nous.camera.feature.tests.PhotoTestSessionScreen
import com.nous.camera.feature.tests.TestScenario
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import com.nous.camera.feature.reveal.RevealUiState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.window.core.layout.WindowSizeClass
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.components.NousWordmark
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.di.AppContainer
import com.nous.camera.feature.camera.CameraScreen
import com.nous.camera.feature.camera.CameraViewModel
import com.nous.camera.feature.reveal.RevealScreen
import com.nous.camera.feature.reveal.RevealViewModel
import com.nous.camera.feature.roll.RollScreen
import com.nous.camera.feature.roll.RollViewModel
import com.nous.camera.feature.settings.SettingsScreen
import com.nous.camera.feature.settings.SettingsViewModel

private data class RailDestination(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val route: NousRoute,
)

private val railDestinations = listOf(
    RailDestination(
        label = "Visor",
        selectedIcon = Icons.Filled.PhotoCamera,
        unselectedIcon = Icons.Outlined.PhotoCamera,
        route = NousRoute.CameraRoute,
    ),
    RailDestination(
        label = "Rolo NOUS",
        selectedIcon = Icons.Filled.Collections,
        unselectedIcon = Icons.Outlined.Collections,
        route = NousRoute.RollRoute,
    ),
    RailDestination(
        label = "Calibração",
        selectedIcon = Icons.Filled.Tune,
        unselectedIcon = Icons.Outlined.Tune,
        route = NousRoute.SettingsRoute,
    ),
)

/**
 * Host principal de navegação usando Jetpack Navigation 3 com ViewModels escopados por entrada
 * e NavigationRail adaptativa em larguras médias ou expandidas (>= 600dp).
 */
@Composable
fun NousNavDisplay(
    appContainer: AppContainer,
    modifier: Modifier = Modifier,
) {
    val backStack = remember { mutableStateListOf<NousRoute>(NousRoute.CameraRoute) }
    val windowSizeClass = currentWindowAdaptiveInfo().windowSizeClass
    val isMediumOrExpanded = windowSizeClass.isWidthAtLeastBreakpoint(
        WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND,
    )
    val currentRoute = backStack.lastOrNull()
    val showNavigationRail = isMediumOrExpanded && currentRoute !is NousRoute.RevealRoute && currentRoute !is NousRoute.PhotoTestCameraRoute && currentRoute != NousRoute.PhotoTestSessionRoute

    Row(modifier = modifier.fillMaxSize()) {
        if (showNavigationRail) {
            NousNavigationRail(
                currentRoute = currentRoute,
                onSelectRoute = { target ->
                    navigateFromRail(backStack = backStack, target = target)
                },
            )
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        val contentModifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .let { base ->
                if (showNavigationRail) {
                    base.consumeWindowInsets(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Start),
                    )
                } else {
                    base
                }
            }

        NavDisplay(
            backStack = backStack,
            modifier = contentModifier,
            onBack = {
                if (backStack.size > 1) {
                    backStack.removeLastOrNull()
                }
            },
            entryDecorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
            ),
            entryProvider = entryProvider {
                entry<NousRoute.CameraRoute> {
                    val cameraViewModel: CameraViewModel = viewModel(
                        factory = appContainer.cameraViewModelFactory(),
                    )
                    CameraScreen(
                        viewModel = cameraViewModel,
                        rawCapturePayloadStore = appContainer.rawCapturePayloadStore,
                        onPhotoReadyForReveal = { uri, isImported ->
                            backStack.add(
                                NousRoute.RevealRoute(
                                    imageUri = uri,
                                    isImported = isImported,
                                ),
                            )
                        },
                        onOpenRoll = {
                            if (backStack.lastOrNull() !is NousRoute.RollRoute) {
                                backStack.add(NousRoute.RollRoute)
                            }
                        },
                        onOpenSettings = {
                            if (backStack.lastOrNull() !is NousRoute.SettingsRoute) {
                                backStack.add(NousRoute.SettingsRoute)
                            }
                        },
                    )
                }

                entry<NousRoute.PhotoTestSessionRoute> {
                    PhotoTestSessionScreen(
                        container = appContainer,
                        onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
                        onCapture = { scenario, attempt ->
                            backStack.add(NousRoute.PhotoTestCameraRoute(scenario.id, attempt))
                        },
                        onResumeCapture = { scenario, attempt ->
                            backStack.add(NousRoute.RevealRoute(
                                imageUri = appContainer.photoTestSession.source(scenario, attempt),
                                isImported = appContainer.photoTestSession.isImported(scenario, attempt), testScenario = scenario.id, testAttempt = attempt,
                            ))
                        },
                    )
                }

                entry<NousRoute.PhotoTestCameraRoute> { key ->
                    val scenario = TestScenario.fromId(key.scenario)
                    val context = LocalContext.current
                    val cameraViewModel: CameraViewModel = viewModel(
                        key = "test_" + key.attempt,
                        factory = appContainer.cameraViewModelFactory(key.scenario, key.attempt),
                    )
                    Column(Modifier.fillMaxSize()) {
                        TextButton(onClick = { if (backStack.lastOrNull() == key) backStack.removeLastOrNull() }) {
                            Text("Voltar à sessão")
                        }
                        Text(scenario.title + " · " + scenario.instruction,
                            modifier = Modifier.padding(horizontal = MaterialTheme.spacing.s4),
                            style = MaterialTheme.typography.bodyMedium)
                        CameraScreen(
                            viewModel = cameraViewModel,
                            rawCapturePayloadStore = appContainer.rawCapturePayloadStore,
                            onJpegPersisted = { cameraId, rotation, lens, rawEligible ->
                                appContainer.photoTestSession.markCaptured(scenario, key.attempt, cameraId, rotation, lens, rawEligible)
                            },
                            onPhotoReadyForReveal = { uri, imported ->
                                if (backStack.lastOrNull() == key) {
                                    if (imported) Toast.makeText(context, "Use a câmera para este teste.", Toast.LENGTH_SHORT).show()
                                    else {
                                        backStack.removeLastOrNull()
                                        backStack.add(NousRoute.RevealRoute(uri, false, key.scenario, key.attempt))
                                    }
                                }
                            },
                            onOpenRoll = { Toast.makeText(context, "Conclua ou volte à sessão de testes.", Toast.LENGTH_SHORT).show() },
                            onOpenSettings = { Toast.makeText(context, "Volte à sessão para acessar ajustes.", Toast.LENGTH_SHORT).show() },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                entry<NousRoute.RevealRoute> { key ->
                    val revealViewModel: RevealViewModel = viewModel(
                        key = "${key.imageUri}_${key.isImported}_${key.testAttempt}",
                        factory = appContainer.revealViewModelFactory(
                            sourceUriString = key.imageUri,
                            isImported = key.isImported,
                            testScenario = key.testScenario,
                            testAttempt = key.testAttempt,
                        ),
                    )
                    if (key.testScenario != null) {
                        val testState by revealViewModel.uiState.collectAsStateWithLifecycle()
                        Column(Modifier.fillMaxSize()) {
                            Text(
                                if (testState is RevealUiState.Loaded) "Amostra registrada automaticamente a 100%."
                                else "Amostra de teste · original preservado; aguarde a revelação.",
                                modifier = Modifier.padding(horizontal = MaterialTheme.spacing.s4),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            TextButton(onClick = { if (backStack.lastOrNull() == key) backStack.removeLastOrNull() }) {
                                Text(if (testState is RevealUiState.Loaded) "Continuar sessão de testes" else "Voltar e retomar depois")
                            }
                            RevealScreen(
                                viewModel = revealViewModel,
                                onBack = { if (backStack.lastOrNull() == key) backStack.removeLastOrNull() },
                                onOpenRoll = { if (backStack.lastOrNull() == key) backStack.removeLastOrNull() },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        RevealScreen(
                            viewModel = revealViewModel,
                            onBack = {
                                if (backStack.size > 1) {
                                    backStack.removeLastOrNull()
                                }
                            },
                            onOpenRoll = {
                                if (backStack.lastOrNull() !is NousRoute.RollRoute) {
                                    backStack.add(NousRoute.RollRoute)
                                }
                            },
                            onOpenModelSettings = {
                                if (backStack.lastOrNull() !is NousRoute.SettingsRoute) {
                                    backStack.add(NousRoute.SettingsRoute)
                                }
                            },
                        )
                    }
                }

                entry<NousRoute.RollRoute> {
                    val rollViewModel: RollViewModel = viewModel(
                        factory = appContainer.rollViewModelFactory(),
                    )
                    RollScreen(
                        viewModel = rollViewModel,
                        onBack = {
                            if (backStack.size > 1) {
                                backStack.removeLastOrNull()
                            }
                        },
                        onOpenCamera = {
                            backStack.clear()
                            backStack.add(NousRoute.CameraRoute)
                        },
                        onImportFromGallery = { uri ->
                            backStack.add(
                                NousRoute.RevealRoute(
                                    imageUri = uri,
                                    isImported = true,
                                ),
                            )
                        },
                        onOpenPhotoInReveal = { uri ->
                            backStack.add(
                                NousRoute.RevealRoute(
                                    imageUri = uri,
                                    isImported = false,
                                ),
                            )
                        },
                    )
                }

                entry<NousRoute.SettingsRoute> {
                    val settingsViewModel: SettingsViewModel = viewModel(
                        factory = appContainer.settingsViewModelFactory(),
                    )
                    SettingsScreen(
                        viewModel = settingsViewModel,
                        onOpenPhotoTests = { backStack.add(NousRoute.PhotoTestSessionRoute) },
                        onBack = {
                            if (backStack.size > 1) {
                                backStack.removeLastOrNull()
                            }
                        },
                    )
                }
            },
        )
    }
}

@Composable
private fun NousNavigationRail(
    currentRoute: NousRoute?,
    onSelectRoute: (NousRoute) -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val itemColors = NavigationRailItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        selectedTextColor = MaterialTheme.colorScheme.onSurface,
        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        windowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Vertical + WindowInsetsSides.Start,
        ),
        header = {
            NousWordmark(
                modifier = Modifier.padding(vertical = spacing.s3),
            )
        },
    ) {
        railDestinations.forEach { destination ->
            val selected = currentRoute == destination.route
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectRoute(destination.route) },
                icon = {
                    Icon(
                        imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                        contentDescription = null,
                    )
                },
                label = {
                    Text(
                        text = destination.label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                alwaysShowLabel = true,
                colors = itemColors,
                modifier = Modifier.sizeIn(
                    minWidth = OpticalDimensions.touchTargetMin,
                    minHeight = OpticalDimensions.touchTargetMin,
                ),
            )
        }
    }
}

private fun navigateFromRail(
    backStack: SnapshotStateList<NousRoute>,
    target: NousRoute,
) {
    if (backStack.lastOrNull() == target) return
    backStack.clear()
    backStack.add(NousRoute.CameraRoute)
    if (target != NousRoute.CameraRoute) {
        backStack.add(target)
    }
}
