package com.nous.camera.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.opticalColors
import com.nous.camera.core.designsystem.spacing
import com.nous.camera.core.designsystem.telemetryTypography
import kotlin.math.roundToInt

/**
 * Dial tatil Vernier (0% a 100%) com marcas verticais de 1.dp a cada 5%,
 * ticks maiores em 0/25/50/75/100%, leitura tabular e controles acessiveis >= 48.dp.
 */
@Composable
fun VernierIntensityDial(
    intensityPercent: Int,
    onIntensityChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Intensidade da revelacao",
    calibratedMarkerPercent: Int = 100,
    enabled: Boolean = true,
) {
    val clamped = intensityPercent.coerceIn(0, 100)
    val haptic = LocalHapticFeedback.current
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val primaryColor = MaterialTheme.colorScheme.primary
    val currentOnChange by rememberUpdatedState(onIntensityChange)
    var lastHapticStep by remember { mutableIntStateOf(clamped / 5) }

    fun emitPercent(nextRaw: Int) {
        val next = nextRaw.coerceIn(0, 100)
        val step = next / 5
        if (step != lastHapticStep) {
            lastHapticStep = step
            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
        currentOnChange(next)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacing.s1),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    contentDescription = "$label: $clamped por cento"
                },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "$clamped%",
                style = MaterialTheme.telemetryTypography.telemetryMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { emitPercent(clamped - 5) },
                enabled = enabled && clamped > 0,
                modifier = Modifier.sizeIn(
                    minWidth = OpticalDimensions.touchTargetMin,
                    minHeight = OpticalDimensions.touchTargetMin,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Remove,
                    contentDescription = "Diminuir intensidade em 5%",
                )
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(OpticalDimensions.dialTrackHeight)
                    .semantics {
                        contentDescription = label
                        stateDescription = "$clamped por cento"
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            current = clamped.toFloat(),
                            range = 0f..100f,
                            steps = 19,
                        )
                        if (enabled) {
                            setProgress { targetValue ->
                                emitPercent(targetValue.roundToInt())
                                true
                            }
                        }
                    }
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectTapGestures { offset ->
                            if (size.width > 0) {
                                val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                emitPercent((fraction * 100f).roundToInt())
                            }
                        }
                    }
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectHorizontalDragGestures { change, _ ->
                            change.consume()
                            if (size.width > 0) {
                                val fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                emitPercent((fraction * 100f).roundToInt())
                            }
                        }
                    },
            ) {
                val strokeHairline = OpticalDimensions.hairline.toPx()
                val thumbStroke = OpticalDimensions.strokeBold.toPx()
                val majorHeight = OpticalDimensions.tickMajorHeight.toPx()
                val minorHeight = OpticalDimensions.tickMinorHeight.toPx()
                val baselineY = size.height * 0.72f
                val horizontalPadding = strokeHairline
                val usableWidth = (size.width - horizontalPadding * 2f).coerceAtLeast(1f)

                drawLine(
                    color = opticalColors.tickMinor,
                    start = Offset(horizontalPadding, baselineY),
                    end = Offset(horizontalPadding + usableWidth, baselineY),
                    strokeWidth = strokeHairline,
                )

                for (pct in 0..100 step 5) {
                    val x = horizontalPadding + (pct / 100f) * usableWidth
                    val isMajor = pct % 25 == 0
                    val tickHeight = if (isMajor) majorHeight else minorHeight
                    val tickColor = if (isMajor) opticalColors.tickMajor else opticalColors.tickMinor
                    drawLine(
                        color = tickColor,
                        start = Offset(x, baselineY - tickHeight),
                        end = Offset(x, baselineY),
                        strokeWidth = strokeHairline,
                    )
                }

                val calibratedX = horizontalPadding + (calibratedMarkerPercent.coerceIn(0, 100) / 100f) * usableWidth
                drawCircle(
                    color = primaryColor,
                    radius = strokeHairline * 2.5f,
                    center = Offset(calibratedX, baselineY + strokeHairline * 5f),
                )

                val activeX = horizontalPadding + (clamped / 100f) * usableWidth
                drawLine(
                    color = primaryColor,
                    start = Offset(activeX, baselineY - majorHeight - strokeHairline * 4f),
                    end = Offset(activeX, baselineY + strokeHairline * 2f),
                    strokeWidth = thumbStroke,
                )
            }

            IconButton(
                onClick = { emitPercent(clamped + 5) },
                enabled = enabled && clamped < 100,
                modifier = Modifier.sizeIn(
                    minWidth = OpticalDimensions.touchTargetMin,
                    minHeight = OpticalDimensions.touchTargetMin,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Aumentar intensidade em 5%",
                )
            }
        }
    }
}
