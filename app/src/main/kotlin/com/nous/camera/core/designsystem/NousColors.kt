package com.nous.camera.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Paleta escura "Optical Matte Carbon" (padrao para visor e sala de revelacao).
 */
val OpticalMatteCarbonScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFE5A93C),
    onPrimary = Color(0xFF191204),
    primaryContainer = Color(0xFF3A2A0C),
    onPrimaryContainer = Color(0xFFF7D794),
    secondary = Color(0xFF9CA5B4),
    onSecondary = Color(0xFF14171C),
    secondaryContainer = Color(0xFF252A34),
    onSecondaryContainer = Color(0xFFECEFF4),
    tertiary = Color(0xFF7CC998),
    onTertiary = Color(0xFF042914),
    tertiaryContainer = Color(0xFF123822),
    onTertiaryContainer = Color(0xFFB7EAD0),
    background = Color(0xFF0B0C0E),
    onBackground = Color(0xFFECEFF4),
    surface = Color(0xFF0B0C0E),
    onSurface = Color(0xFFECEFF4),
    surfaceVariant = Color(0xFF1D2129),
    onSurfaceVariant = Color(0xFF9CA5B4),
    surfaceContainerLowest = Color(0xFF08090B),
    surfaceContainerLow = Color(0xFF101216),
    surfaceContainer = Color(0xFF14171C),
    surfaceContainerHigh = Color(0xFF1D2129),
    surfaceContainerHighest = Color(0xFF252A34),
    outline = Color(0xFF4B5363),
    outlineVariant = Color(0xFF2D3340),
    error = Color(0xFFF28B82),
    onError = Color(0xFF3D0804),
    errorContainer = Color(0xFF561812),
    onErrorContainer = Color(0xFFFBD4D0),
    scrim = Color(0xFF0B0C0E),
)

/**
 * Paleta clara "Warm Baryta Paper" (disponivel na galeria, ajustes e alternancia manual).
 */
val WarmBarytaPaperScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF8A5A00),
    onPrimary = Color(0xFFFFFDF9),
    primaryContainer = Color(0xFFF4E2BF),
    onPrimaryContainer = Color(0xFF2B1B00),
    secondary = Color(0xFF4A505C),
    onSecondary = Color(0xFFF6F4EF),
    secondaryContainer = Color(0xFFDFD9CE),
    onSecondaryContainer = Color(0xFF16181D),
    tertiary = Color(0xFF1E6B3E),
    onTertiary = Color(0xFFF4FFF7),
    tertiaryContainer = Color(0xFFD3ECDC),
    onTertiaryContainer = Color(0xFF072B16),
    background = Color(0xFFF6F4EF),
    onBackground = Color(0xFF16181D),
    surface = Color(0xFFF6F4EF),
    onSurface = Color(0xFF16181D),
    surfaceVariant = Color(0xFFDFD9CE),
    onSurfaceVariant = Color(0xFF4A505C),
    surfaceContainerLowest = Color(0xFFFCFBF8),
    surfaceContainerLow = Color(0xFFF0EDE6),
    surfaceContainer = Color(0xFFEAE6DD),
    surfaceContainerHigh = Color(0xFFDFD9CE),
    surfaceContainerHighest = Color(0xFFD5CEC1),
    outline = Color(0xFF7E786C),
    outlineVariant = Color(0xFFC5BEB0),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFF8F7),
    errorContainer = Color(0xFFF7DCD9),
    onErrorContainer = Color(0xFF410E0B),
    scrim = Color(0xFF16181D),
)

/**
 * Tokens semanticos especificos de instrumento optico e sala escura.
 */
@Immutable
data class OpticalColors(
    val viewfinderOverlay: Color,
    val scrimStrong: Color,
    val cornerReticle: Color,
    val tickMajor: Color,
    val tickMinor: Color,
    val positiveTone: Color,
    val warningTone: Color,
    val negativeTone: Color,
)

val DarkOpticalColors = OpticalColors(
    viewfinderOverlay = Color(0xB80B0C0E),
    scrimStrong = Color(0xDB0B0C0E),
    cornerReticle = Color(0xCCECEFF4),
    tickMajor = Color(0xFFECEFF4),
    tickMinor = Color(0x809CA5B4),
    positiveTone = Color(0xFF7CC998),
    warningTone = Color(0xFFE5A93C),
    negativeTone = Color(0xFFF28B82),
)

val LightOpticalColors = OpticalColors(
    viewfinderOverlay = Color(0xCC0B0C0E),
    scrimStrong = Color(0xE60B0C0E),
    cornerReticle = Color(0xCCECEFF4),
    tickMajor = Color(0xFF16181D),
    tickMinor = Color(0x8A4A505C),
    positiveTone = Color(0xFF1E6B3E),
    warningTone = Color(0xFF8A5A00),
    negativeTone = Color(0xFFB3261E),
)

val LocalOpticalColors = staticCompositionLocalOf { DarkOpticalColors }

val MaterialTheme.opticalColors: OpticalColors
    @Composable
    @ReadOnlyComposable
    get() = LocalOpticalColors.current
