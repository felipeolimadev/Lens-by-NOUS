package com.nous.camera.engine.raw

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class HdrPlusBurstMergerTest {
    private val merger = HdrPlusBurstMerger()

    @Test
    fun `linearizes Bayer samples and takes temporal median for stable pixels`() {
        val merged = merger.merge(
            listOf(
                frame(value = 10_000, motion = 0f),
                frame(value = 11_000, motion = 0.1f),
                frame(value = 12_000, motion = 0.2f),
            ),
        )

        assertThat(merged.unsignedSample(0, 0, 0)).isEqualTo(11_000)
        assertThat(merged.unsignedSample(3, 1, 1)).isEqualTo(11_000)
        assertThat(merged.width).isEqualTo(4)
        assertThat(merged.height).isEqualTo(4)
    }

    @Test
    fun `uses least motion frame where temporal span indicates a moving subject`() {
        val merged = merger.merge(
            listOf(
                frame(value = 10_000, motion = 0f),
                frame(value = 11_000, motion = 0.1f),
                frame(value = 50_000, motion = 0.2f),
            ),
        )

        assertThat(merged.unsignedSample(0, 0, 0)).isEqualTo(10_000)
    }

    @Test
    fun `accounts for row padding and pixel stride`() {
        val padded = frame(value = 10_000, motion = 0f, rowStride = 12, pixelStride = 2)
        val second = frame(value = 10_000, motion = 0.1f, rowStride = 12, pixelStride = 2)
        val third = frame(value = 10_000, motion = 0.2f, rowStride = 12, pixelStride = 2)

        assertThat(merger.merge(listOf(padded, second, third)).unsignedSample(0, 1, 1)).isEqualTo(10_000)
    }

    private fun frame(value: Int, motion: Float, rowStride: Int = 8, pixelStride: Int = 2): HdrPlusBurstMerger.RawFrameBuffer {
        val width = 4
        val height = 4
        val bytes = ByteArray(rowStride * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = y * rowStride + x * pixelStride
                bytes[offset] = value.toByte()
                bytes[offset + 1] = (value ushr 8).toByte()
            }
        }
        return HdrPlusBurstMerger.RawFrameBuffer(
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            data = bytes,
            cfaArrangement = 0,
            blackLevels = intArrayOf(0, 0, 0, 0),
            whiteLevel = 65_535,
            integratedAngularMotionRadians = motion,
        )
    }
}
