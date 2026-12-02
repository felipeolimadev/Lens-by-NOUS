package com.nous.camera.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.nous.camera.core.designsystem.OpticalDimensions
import com.nous.camera.core.designsystem.opticalColors
import com.nous.camera.core.designsystem.spacing
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modos de comparação na Sala de Revelação.
 */
enum class CompareMode(val label: String) {
    ORIGINAL("Original"),
    SPLIT("Dividir"),
    REVEALED("Revelada"),
}

/**
 * Comparador óptico com cortina vertical arrastável, cantoneiras de 1.dp,
 * gesto de segurar para espiar original e seletor segmentado >= 48.dp (WCAG 2.2 AA).
 */
@Composable
fun OpticalSplitCurtain(
    original: ImageBitmap,
    revealed: ImageBitmap,
    intensityAlpha: Float,
    compareMode: CompareMode,
    onCompareModeChange: (CompareMode) -> Unit,
    modifier: Modifier = Modifier,
    splitFraction: Float = 0.5f,
    onSplitFractionChange: ((Float) -> Unit)? = null,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    val primaryColor = MaterialTheme.colorScheme.primary
    val clampedAlpha = intensityAlpha.coerceIn(0f, 1f)

    var internalSplit by remember { mutableFloatStateOf(splitFraction.coerceIn(0.05f, 0.95f)) }
    val activeSplit = if (onSplitFractionChange != null) {
        splitFraction.coerceIn(0.05f, 0.95f)
    } else {
        internalSplit
    }

    val currentMode by rememberUpdatedState(compareMode)
    val currentOnSplitChange by rememberUpdatedState(onSplitFractionChange)
    var isPeekingOriginal by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(spacing.s3),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(min = OpticalDimensions.previewPhotoHeight)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .semantics {
                    contentDescription = "Comparador antes e depois"
                    stateDescription = if (isPeekingOriginal) {
                        "Espiando imagem original"
                    } else {
                        compareMode.label
                    }
                }
                .pointerInput(Unit) {
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        var draggingSplit = false
                        isPeekingOriginal = true
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!pointer.pressed) {
                                    break
                                }
                                val dx = pointer.position.x - startPos.x
                                val dy = pointer.position.y - startPos.y
                                if (!draggingSplit && currentMode == CompareMode.SPLIT && abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                                    draggingSplit = true
                                    isPeekingOriginal = false
                                }
                                if (draggingSplit && size.width > 0) {
                                    pointer.consume()
                                    val nextFraction = (pointer.position.x / size.width.toFloat()).coerceIn(0.05f, 0.95f)
                                    if (currentOnSplitChange != null) {
                                        currentOnSplitChange?.invoke(nextFraction)
                                    } else {
                                        internalSplit = nextFraction
                                    }
                                }
                            }
                        } finally {
                            isPeekingOriginal = false
                        }
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val canvasW = size.width
                val canvasH = size.height
                if (canvasW <= 0f || canvasH <= 0f || original.width <= 0 || original.height <= 0) {
                    return@Canvas
                }

                val scale = min(canvasW / original.width.toFloat(), canvasH / original.height.toFloat())
                val drawW = (original.width * scale).roundToInt().coerceAtLeast(1)
                val drawH = (original.height * scale).roundToInt().coerceAtLeast(1)
                val offsetX = ((canvasW - drawW) * 0.5f).roundToInt()
                val offsetY = ((canvasH - drawH) * 0.5f).roundToInt()
                val dstOffset = IntOffset(offsetX, offsetY)
                val dstSize = IntSize(drawW, drawH)

                val effectiveMode = if (isPeekingOriginal) CompareMode.ORIGINAL else compareMode

                drawImage(
                    image = original,
                    dstOffset = dstOffset,
                    dstSize = dstSize,
                )

                when (effectiveMode) {
                    CompareMode.ORIGINAL -> Unit
                    CompareMode.REVEALED -> {
                        if (clampedAlpha > 0f) {
                            drawImage(
                                image = revealed,
                                dstOffset = dstOffset,
                                dstSize = dstSize,
                                alpha = clampedAlpha,
                            )
                        }
                    }
                    CompareMode.SPLIT -> {
                        val dividerX = offsetX + drawW * activeSplit
                        if (clampedAlpha > 0f) {
                            clipRect(
                                left = dividerX,
                                top = offsetY.toFloat(),
                                right = (offsetX + drawW).toFloat(),
                                bottom = (offsetY + drawH).toFloat(),
                            ) {
                                drawImage(
                                    image = revealed,
                                    dstOffset = dstOffset,
                                    dstSize = dstSize,
                                    alpha = clampedAlpha,
                                )
                            }
                        }

                        val hairline = OpticalDimensions.hairline.toPx()
                        drawLine(
                            color = opticalColors.cornerReticle,
                            start = Offset(dividerX, offsetY.toFloat()),
                            end = Offset(dividerX, (offsetY + drawH).toFloat()),
                            strokeWidth = hairline,
                        )

                        val centerY = offsetY + drawH * 0.5f
                        val handleRadius = OpticalDimensions.curtainHandleSize.toPx() * 0.5f
                        drawCircle(
                            color = opticalColors.scrimStrong,
                            radius = handleRadius,
                            center = Offset(dividerX, centerY),
                        )
                        drawCircle(
                            color = primaryColor,
                            radius = handleRadius,
                            center = Offset(dividerX, centerY),
                            style = Stroke(width = hairline),
                        )

                        val chevronOffset = handleRadius * 0.35f
                        val chevronSize = handleRadius * 0.28f
                        val chevronPath = Path().apply {
                            moveTo(dividerX - chevronOffset + chevronSize, centerY - chevronSize)
                            lineTo(dividerX - chevronOffset, centerY)
                            lineTo(dividerX - chevronOffset + chevronSize, centerY + chevronSize)
                            moveTo(dividerX + chevronOffset - chevronSize, centerY - chevronSize)
                            lineTo(dividerX + chevronOffset, centerY)
                            lineTo(dividerX + chevronOffset - chevronSize, centerY + chevronSize)
                        }
                        drawPath(
                            path = chevronPath,
                            color = opticalColors.cornerReticle,
                            style = Stroke(width = hairline * 1.5f),
                        )
                    }
                }

                // Cantoneiras discretas de 1.dp ao redor do quadro fotográfico
                val bracketLen = min(
                    OpticalDimensions.reticleBracketLength.toPx(),
                    min(drawW, drawH) * 0.2f,
                )
                val hairline = OpticalDimensions.hairline.toPx()
                val left = offsetX.toFloat()
                val top = offsetY.toFloat()
                val right = (offsetX + drawW).toFloat()
                val bottom = (offsetY + drawH).toFloat()

                val bracketPath = Path().apply {
                    moveTo(left, top + bracketLen)
                    lineTo(left, top)
                    lineTo(left + bracketLen, top)

                    moveTo(right - bracketLen, top)
                    lineTo(right, top)
                    lineTo(right, top + bracketLen)

                    moveTo(left, bottom - bracketLen)
                    lineTo(left, bottom)
                    lineTo(left + bracketLen, bottom)

                    moveTo(right - bracketLen, bottom)
                    lineTo(right, bottom)
                    lineTo(right, bottom - bracketLen)
                }
                drawPath(
                    path = bracketPath,
                    color = opticalColors.cornerReticle,
                    style = Stroke(width = hairline),
                )
            }

            if (isPeekingOriginal) {
                FrameBadge(
                    text = "Original",
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = spacing.s2),
                )
            } else if (compareMode == CompareMode.SPLIT) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(spacing.s2),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    FrameBadge(text = "Original")
                    FrameBadge(text = "Revelada")
                }
            }
        }

        val modes = CompareMode.entries
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpticalDimensions.touchTargetMin),
        ) {
            modes.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = compareMode == mode,
                    onClick = { onCompareModeChange(mode) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = modes.size,
                        baseShape = MaterialTheme.shapes.medium,
                    ),
                    modifier = Modifier.heightIn(min = OpticalDimensions.touchTargetMin),
                    label = {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun FrameBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    val opticalColors = MaterialTheme.opticalColors
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = opticalColors.cornerReticle,
        modifier = modifier
            .background(
                color = opticalColors.scrimStrong,
                shape = MaterialTheme.shapes.extraSmall,
            )
            .padding(horizontal = spacing.s2, vertical = spacing.s1),
    )
}
