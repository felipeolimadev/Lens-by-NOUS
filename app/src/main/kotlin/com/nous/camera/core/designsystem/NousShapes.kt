package com.nous.camera.core.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Escala de formas com variacao deliberada:
 * cantos precisos (4.dp/8.dp) para quadros fotograficos e raios ergonômicos (12.dp/16.dp/24.dp) para controles.
 */
val NousShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)
