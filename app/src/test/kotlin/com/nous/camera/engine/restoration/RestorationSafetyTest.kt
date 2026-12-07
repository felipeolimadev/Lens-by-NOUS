package com.nous.camera.engine.restoration

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class RestorationSafetyTest {

    @Test
    fun choose_uniformShadow_returnsNoRestorationRegion() {
        val pixels = IntArray(256 * 256) { argb(24, 24, 24) }

        assertThat(NoiseRoiSelector.choose(pixels, 256, 256, 128)).isNull()
    }

    @Test
    fun choose_noisyShadowPrefersNoiseOverSharpEdges() {
        val width = 256
        val pixels = IntArray(width * width) { argb(40, 40, 40) }
        for (y in 48 until 208) {
            for (x in 48 until 208) {
                val noise = if ((x * 17 + y * 31) % 2 == 0) 30 else -25
                val value = (40 + noise).coerceIn(0, 255)
                pixels[y * width + x] = argb(value, value, value)
            }
        }
        for (y in 0 until width) {
            for (x in 8 until 12) pixels[y * width + x] = argb(220, 220, 220)
        }

        val result = NoiseRoiSelector.choose(pixels, width, width, 128)

        assertThat(result).isNotNull()
        val selected = result ?: throw AssertionError("Expected a noisy ROI")
        assertThat(selected.score).isGreaterThan(2.6f)
        assertThat(selected.left).isAtLeast(48)
        assertThat(selected.left + selected.size).isAtMost(208)
    }

    @Test
    fun compose_feathersCropAndKeepsChromaticDifference() {
        val width = 64
        val height = 64
        val source = IntArray(width * height) { argb(80, 80, 80) }
        val candidate = IntArray(width * height) { argb(150, 110, 90) }

        val result = RestorationComposer.compose(source, candidate, width, height, 0.25f)

        assertThat(result).isNotNull()
        val center = result!!.pixels[32 * width + 32]
        val centerRed = (center ushr 16) and 0xff
        val centerGreen = (center ushr 8) and 0xff
        val centerBlue = center and 0xff
        assertThat(centerRed - centerGreen).isEqualTo(0)
        assertThat(centerGreen - centerBlue).isEqualTo(0)
        assertThat(result.pixels[0]).isEqualTo(source[0])
        assertThat(result.meanLumaChange).isGreaterThan(0.15f)
    }

    @Test
    fun compose_invalidOrZeroStrength_returnsNoCandidate() {
        val source = IntArray(16) { argb(80, 80, 80) }
        val candidate = IntArray(16) { argb(100, 100, 100) }

        assertThat(RestorationComposer.compose(source, candidate, 4, 4, 0f)).isNull()
        assertThat(RestorationComposer.compose(source, candidate, 4, 5, 0.2f)).isNull()
    }

    private fun argb(red: Int, green: Int, blue: Int): Int =
        (0xff shl 24) or (red shl 16) or (green shl 8) or blue
}
