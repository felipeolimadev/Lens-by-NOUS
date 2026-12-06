package com.nous.camera.engine.router

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.NormalizedRect
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class BacklightSelectiveCurvesTest {
    @Test
    fun darkFace_isLiftedButBrightBackgroundRemainsProtected() {
        val width = 8
        val height = 4
        val pixels = IntArray(width * height) { index ->
            if (index % width < 4) 0xFF303030.toInt() else 0xFFF8F8F8.toInt()
        }
        val face = FaceRegion(
            boundsNormalized = NormalizedRect(0f, 0f, 0.5f, 1f),
            faceLuminance = 0.18f,
            skinChromaA = 12f,
            skinChromaB = 18f,
        )

        val result = BacklightSelectiveCurves.apply(pixels, width, height, listOf(face), null, 0.8f)

        assertThat((result[width / 2] ushr 16) and 0xFF).isEqualTo(248)
        assertThat((result[1] ushr 16) and 0xFF).isGreaterThan(48)
        assertThat((result[1] ushr 16) and 0xFF).isLessThan(160)
    }

    @Test
    fun zeroStrength_isIdentity() {
        val pixels = intArrayOf(0xFF202020.toInt(), 0xFF909090.toInt())
        assertThat(BacklightSelectiveCurves.apply(pixels, 2, 1, emptyList(), null, 0f))
            .isEqualTo(pixels)
    }
}
