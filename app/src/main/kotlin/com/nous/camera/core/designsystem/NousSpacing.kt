package com.nous.camera.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Escala oficial de espacamento do NOUS-Camera consumida via MaterialTheme.spacing.
 */
@Immutable
data class Spacing(
    val s1: Dp = 4.dp,
    val s2: Dp = 8.dp,
    val s3: Dp = 12.dp,
    val s4: Dp = 16.dp,
    val s6: Dp = 24.dp,
    val s8: Dp = 32.dp,
)

/**
 * Dimensoes padronizadas de componentes opticos e ergonomia de toque.
 */
object OpticalDimensions {
    val touchTargetMin: Dp = 48.dp
    val shutterOuterDiameter: Dp = 72.dp
    val shutterInnerDiameter: Dp = 56.dp
    val shutterCoreDiameter: Dp = 46.dp
    val shutterProgressDiameter: Dp = 64.dp
    val shutterRingStroke: Dp = 2.dp
    val shutterProgressStroke: Dp = 2.5.dp
    val hairline: Dp = 1.dp
    val strokeMedium: Dp = 1.5.dp
    val strokeBold: Dp = 2.dp
    val reticleBracketLength: Dp = 14.dp
    val tickMajorHeight: Dp = 16.dp
    val tickMinorHeight: Dp = 8.dp
    val dialTrackHeight: Dp = 48.dp
    val curtainHandleSize: Dp = 32.dp
    val iconSmall: Dp = 16.dp
    val iconMedium: Dp = 20.dp
    val iconLarge: Dp = 28.dp
    val progressTrackHeight: Dp = 4.dp
    val cardMaxWidth: Dp = 420.dp
    val emptyFrameHeight: Dp = 140.dp
    val previewPhotoHeight: Dp = 220.dp
    val thumbnailSize: Dp = 52.dp
    val rollGridMinCell: Dp = 156.dp
    val mediumBreakpoint: Dp = 600.dp
    val expandedBreakpoint: Dp = 840.dp
    val focusReticleSize: Dp = 64.dp
    val inspectorMaxWidth: Dp = 380.dp
}

val LocalSpacing = staticCompositionLocalOf { Spacing() }

val MaterialTheme.spacing: Spacing
    @Composable
    @ReadOnlyComposable
    get() = LocalSpacing.current
