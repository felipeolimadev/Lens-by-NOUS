package com.nous.camera

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nous.camera.core.designsystem.NousTheme
import com.nous.camera.core.model.AppPreferences
import com.nous.camera.core.model.ThemeMode
import com.nous.camera.navigation.NousNavDisplay

/**
 * Activity unica edge-to-edge do NOUS-Camera.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val appContainer = (application as NousApplication).container

        setContent {
            val preferences by appContainer.preferencesRepository.preferences
                .collectAsStateWithLifecycle(initialValue = AppPreferences())

            val isSystemDark = isSystemInDarkTheme()
            val isDark = when (preferences.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemDark
            }

            val view = LocalView.current
            if (!view.isInEditMode) {
                SideEffect {
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = !isDark
                    controller.isAppearanceLightNavigationBars = !isDark
                }
            }

            NousTheme(themeMode = preferences.themeMode) {
                NousNavDisplay(appContainer = appContainer)
            }
        }
    }
}
