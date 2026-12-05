package com.nous.camera.engine.raw

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LinearRgbFrameTest {
    @Test
    fun `demosaic exposes linear RGB before color correction`() {
        val value = 40_000.toShort()
        val raw = HdrPlusBurstMerger.LinearRawFrame(
            width = 4,
            height = 4,
            cfaArrangement = 0,
            samples = ShortArray(16) { value },
        )

        val rgb = LinearRgbFrame.fromLinearRaw(raw)

        assertThat(rgb.channel(2, 2, 0)).isWithin(0.0001f).of(40_000f / 65_535f)
        assertThat(rgb.channel(2, 2, 1)).isWithin(0.0001f).of(40_000f / 65_535f)
        assertThat(rgb.channel(2, 2, 2)).isWithin(0.0001f).of(40_000f / 65_535f)
    }

    @Test
    fun `AWB and CCM are an explicit linear stage`() {
        val input = LinearRgbFrame(1, 1, floatArrayOf(0.2f, 0.3f, 0.4f))

        val corrected = input.applyAwbAndCcm(
            awb = AwbGains(2f, 1f, 0.5f),
            ccm = ColorCorrectionMatrix.IDENTITY,
        )

        assertThat(corrected.pixels.asList()).containsExactly(0.4f, 0.3f, 0.2f).inOrder()
    }
}
