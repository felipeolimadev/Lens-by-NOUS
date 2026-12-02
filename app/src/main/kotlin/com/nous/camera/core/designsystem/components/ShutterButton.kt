package com.nous.camera.core.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.rememberIsReducedMotion

/**
 * Obturador optico de anel duplo (72.dp), com anel externo em Prata Selenio,
 * filete interno em Ambar Fosforo, feedback tatil imediato e bloqueio de duplo disparo.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShutterButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isCapturing: Boolean = false,
    contentDescription: String = "Capturar fotografia",
) {
    val haptic = LocalHapticFeedback.current
    val isReducedMotion = rememberIsReducedMotion()
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val targetScale = if (!isReducedMotion && isPressed && enabled && !isCapturing) {
        0.92f
    } else {
        1f
    }
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "shutterScale",
    )

    val outerRingColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val innerAccentColor = if (enabled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val coreFillColor = MaterialTheme.colorScheme.onSurface.copy(
        alpha = if (enabled && !isCapturing) 0.92f else 0.45f,
    )

    Box(
        modifier = modifier
            .size(OpticalDimensions.shutterOuterDiameter)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
                role = Role.Button
                if (isCapturing) {
                    stateDescription = "Capturando"
                }
            }
            .clickable(
                enabled = enabled && !isCapturing,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    if (!isCapturing) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        onClick()
                    }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(OpticalDimensions.shutterOuterDiameter)) {
            val outerStroke = OpticalDimensions.shutterRingStroke.toPx()
            val hairlineStroke = OpticalDimensions.hairline.toPx()
            val outerRadius = (size.minDimension - outerStroke) / 2f
            val accentRadius = (OpticalDimensions.shutterInnerDiameter.toPx() - hairlineStroke) / 2f
            val coreRadius = OpticalDimensions.shutterCoreDiameter.toPx() / 2f

            drawCircle(
                color = outerRingColor,
                radius = outerRadius,
                style = Stroke(width = outerStroke),
            )
            drawCircle(
                color = innerAccentColor,
                radius = accentRadius,
                style = Stroke(width = hairlineStroke),
            )
            drawCircle(
                color = coreFillColor,
                radius = coreRadius,
            )
        }

        if (isCapturing) {
            CircularProgressIndicator(
                modifier = Modifier.size(OpticalDimensions.shutterProgressDiameter),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant,
                strokeWidth = OpticalDimensions.shutterProgressStroke,
            )
        }
    }
}
