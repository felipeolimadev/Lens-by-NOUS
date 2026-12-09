package com.nous.camera.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * Destinos tipados do grafo Navigation 3 do NOUS-Camera.
 */
@Serializable
sealed interface NousRoute : NavKey {

    @Serializable
    data object CameraRoute : NousRoute

    @Serializable
    data class RevealRoute(
        val imageUri: String,
        val isImported: Boolean,
        val testScenario: String? = null,
        val testAttempt: String? = null,
    ) : NousRoute

    @Serializable
    data object PhotoTestSessionRoute : NousRoute

    @Serializable
    data class PhotoTestCameraRoute(val scenario: String, val attempt: String) : NousRoute

    @Serializable
    data object RollRoute : NousRoute

    @Serializable
    data object SettingsRoute : NousRoute
}
