package com.nous.camera.engine.raw

import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LaplacianExposureFusionTest {
    @Test
    fun `Mertens bracket preserves details and contains highlights`() {
        val width = 32
        val height = 32
        val pixels = FloatArray(width * height * LinearRgbFrame.CHANNELS)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val base = (y * width + x) * LinearRgbFrame.CHANNELS
                val scene = if (x < width / 2) 0.03f else 0.92f
                val detail = if (x in 8..15 && y in 8..23 && (x + y) % 2 == 0) 0.10f else 0f
                pixels[base] = (scene + detail).coerceAtMost(1.2f)
                pixels[base + 1] = (scene + detail).coerceAtMost(1.2f)
                pixels[base + 2] = (scene + detail).coerceAtMost(1.2f)
            }
        }

        val fused = LaplacianExposureFusion.fuse(LinearRgbFrame(width, height, pixels))

        assertThat(fused.pixels.all { it.isFinite() && it in 0f..1f }).isTrue()
        assertThat(fused.pixels.max()).isLessThan(1f)
        assertThat(detailContrast(fused)).isGreaterThan(0.015f)
        assertThat(fused.channel(width - 2, height / 2, 0)).isGreaterThan(0.35f)
    }

    @Test
    fun `default bracket is minus two zero and plus two point five EV`() {
        assertThat(LaplacianExposureFusion.DEFAULT_EXPOSURES_EV)
            .containsExactly(-2f, 0f, 2.5f)
            .inOrder()
    }

    private fun detailContrast(frame: LinearRgbFrame): Float {
        var sum = 0f
        var count = 0
        for (y in 8 until 24) for (x in 8 until 15) {
            val current = frame.channel(x, y, 0)
            val next = frame.channel(x + 1, y, 0)
            sum += abs(current - next)
            count++
        }
        return sum / count
    }
}
