package com.nous.camera.core.designsystem

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import com.nous.camera.core.model.ThemeMode

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NousTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val isDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = if (isDark) OpticalMatteCarbonScheme else WarmBarytaPaperScheme
    val opticalColors = if (isDark) DarkOpticalColors else LightOpticalColors

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = NousShapes,
        typography = NousTypography,
    ) {
        CompositionLocalProvider(
            LocalSpacing provides Spacing(),
            LocalOpticalColors provides opticalColors,
            LocalTelemetryTypography provides TelemetryTypography(),
            content = content,
        )
    }
}

/**
 * Le com seguranca a configuracao do sistema para reducao de movimento (escala de animacao == 0f).
 * Em modo de inspecao de preview retorna false sem acessar o ContentResolver.
 */
@Composable
fun rememberIsReducedMotion(): Boolean {
    if (LocalInspectionMode.current) {
        return false
    }
    val context = LocalContext.current
    val resolver = remember(context) { context.contentResolver }

    fun readScaleZero(): Boolean {
        return runCatching {
            Settings.Global.getFloat(
                resolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }

    var isReduced by remember(resolver) { mutableStateOf(readScaleZero()) }

    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                isReduced = readScaleZero()
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        runCatching {
            resolver.registerContentObserver(uri, false, observer)
        }
        onDispose {
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }

    return isReduced
}
