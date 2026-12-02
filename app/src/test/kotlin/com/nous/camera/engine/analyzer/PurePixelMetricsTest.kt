package com.nous.camera.engine.analyzer

import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class PurePixelMetricsTest {

    @Test
    fun analyzePixels_darkAndBrightHalves_computesAccurateHistogramPercentilesAndClips() {
        val w = 32
        val h = 32
        val argb = IntArray(w * h)
        // Top half near black (Y = 4 < 8), bottom half near white (Y = 252 > 247)
        for (y in 0 until h) {
            val rgb = if (y < h / 2) 0xFF040404.toInt() else 0xFFFCFCFC.toInt()
            for (x in 0 until w) {
                argb[y * w + x] = rgb
            }
        }

        val result = PurePixelMetrics.analyzePixels(argb, w, h)

        assertThat(result.shadowClipRatio).isWithin(0.01f).of(0.50f)
        assertThat(result.highlightClipRatio).isWithin(0.01f).of(0.50f)
        assertThat(result.meanLuminance).isWithin(0.02f).of(0.50f)
        assertThat(result.p05Luminance).isLessThan(0.05f)
        assertThat(result.p95Luminance).isGreaterThan(0.95f)
        assertThat(result.contrastSpan).isGreaterThan(0.90f)
        assertThat(result.luminanceHistogram.sum()).isEqualTo(w * h)
    }

    @Test
    fun rgbToLabAndBack_d65WhiteNeutralGrayAndWarmCast_matchStandardValues() {
        val white = PurePixelMetrics.rgbToLab(255, 255, 255)
        assertThat(white.l).isWithin(0.2f).of(100f)
        assertThat(abs(white.a)).isLessThan(0.2f)
        assertThat(abs(white.b)).isLessThan(0.2f)

        val gray = PurePixelMetrics.rgbToLab(128, 128, 128)
        assertThat(gray.l).isWithin(1.0f).of(53.5f)
        assertThat(abs(gray.a)).isLessThan(0.2f)
        assertThat(abs(gray.b)).isLessThan(0.2f)

        val warmYellow = PurePixelMetrics.rgbToLab(235, 210, 120)
        assertThat(warmYellow.b).isGreaterThan(25f)

        // Round-trip accuracy
        val argbRoundTrip = PurePixelMetrics.labToArgb(warmYellow.l, warmYellow.a, warmYellow.b)
        val r = (argbRoundTrip ushr 16) and 0xFF
        val g = (argbRoundTrip ushr 8) and 0xFF
        val b = argbRoundTrip and 0xFF
        assertThat(r).isIn(233..237)
        assertThat(g).isIn(208..212)
        assertThat(b).isIn(118..122)
    }

    @Test
    fun sharpnessScore_crispEdgesSignificantlyExceedFlatSurface() {
        val w = 32
        val h = 32
        val flat = IntArray(w * h) { 0xFF707070.toInt() }
        val sharp = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (((x / 2) + (y / 2)) % 2 == 0) 0xFF202020.toInt() else 0xFFD0D0D0.toInt()
        }

        val flatMetrics = PurePixelMetrics.analyzePixels(flat, w, h)
        val sharpMetrics = PurePixelMetrics.analyzePixels(sharp, w, h)

        assertThat(flatMetrics.sharpnessScore).isWithin(0.0001f).of(0f)
        assertThat(sharpMetrics.sharpnessScore).isGreaterThan(0.1f)
    }

    @Test
    fun noiseEstimate_darkNoisyFlatBlocksExceedCleanDarkBlocks() {
        val w = 48
        val h = 48
        val cleanDark = IntArray(w * h) { 0xFF242424.toInt() }
        val rng = Random(42)
        val noisyDark = IntArray(w * h) {
            val base = 36 + rng.nextInt(-18, 19)
            val c = base.coerceIn(0, 255)
            (0xFF shl 24) or (c shl 16) or (c shl 8) or c
        }

        val cleanMetrics = PurePixelMetrics.analyzePixels(cleanDark, w, h)
        val noisyMetrics = PurePixelMetrics.analyzePixels(noisyDark, w, h)

        assertThat(cleanMetrics.noiseEstimate).isWithin(0.001f).of(0f)
        assertThat(noisyMetrics.noiseEstimate).isGreaterThan(0.025f)
    }

    @Test
    fun analyzeLumaBytes_detectsIntentionalLowKeyNightWithPointHighlights() {
        val w = 64
        val h = 64
        val luma = ByteArray(w * h) { idx ->
            // 90% deep black sky, 10% bright neon point highlights
            if (idx % 10 == 0) 245.toByte() else 4.toByte()
        }

        val live = PurePixelMetrics.analyzeLumaBytes(luma, w, h)

        assertThat(live.meanLuminance).isLessThan(0.22f)
        assertThat(live.shadowClipRatio).isGreaterThan(0.35f)
        assertThat(live.p95Luminance).isGreaterThan(0.78f)
        assertThat(live.isIntentionalLowKeyNight).isTrue()
    }

    @Test
    fun computeLuminanceSsim_identicalBufferReturnsOne_distortedReturnsLower() {
        val w = 32
        val h = 32
        val orig = IntArray(w * h) { idx ->
            val v = ((idx * 7) % 200) + 25
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val inverted = IntArray(w * h) { idx ->
            val v = 255 - (((idx * 7) % 200) + 25)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        val sameSsim = PurePixelMetrics.computeLuminanceSsim(orig, orig.copyOf(), w, h)
        val diffSsim = PurePixelMetrics.computeLuminanceSsim(orig, inverted, w, h)

        assertThat(sameSsim).isWithin(0.001f).of(1.0f)
        assertThat(diffSsim).isLessThan(0.50f)
    }
}
