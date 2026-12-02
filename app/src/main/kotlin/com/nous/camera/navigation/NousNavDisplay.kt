package com.nous.camera.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.nous.camera.di.AppContainer
import com.nous.camera.feature.camera.CameraScreen
import com.nous.camera.feature.camera.CameraViewModel
import com.nous.camera.feature.reveal.RevealScreen
import com.nous.camera.feature.reveal.RevealViewModel
import com.nous.camera.feature.roll.RollScreen
import com.nous.camera.feature.roll.RollViewModel
import com.nous.camera.feature.settings.SettingsScreen
import com.nous.camera.feature.settings.SettingsViewModel

/**
 * Host principal de navegacao usando Jetpack Navigation 3 com ViewModels escopados por entrada.
 */
@Composable
fun NousNavDisplay(
    appContainer: AppContainer,
    modifier: Modifier = Modifier,
) {
    val backStack = remember { mutableStateListOf<NousRoute>(NousRoute.CameraRoute) }

    NavDisplay(
        backStack = backStack,
        modifier = modifier,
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

            entry<NousRoute.RevealRoute> { key ->
                val revealViewModel: RevealViewModel = viewModel(
                    key = "${key.imageUri}_${key.isImported}",
                    factory = appContainer.revealViewModelFactory(
                        sourceUriString = key.imageUri,
                        isImported = key.isImported,
                    ),
                )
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
                )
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
