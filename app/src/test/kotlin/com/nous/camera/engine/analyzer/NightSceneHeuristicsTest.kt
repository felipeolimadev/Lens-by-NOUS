package com.nous.camera.engine.analyzer

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class NightSceneHeuristicsTest {
    @Test
    fun dimNoisyImageWithClippedShadowsIsClassifiedAsNight() {
        val result = NightSceneHeuristics.classify(
            meanLuminance = 0.21f,
            p05Luminance = 0.01f,
            p95Luminance = 0.74f,
            shadowClipRatio = 0.24f,
            noiseEstimate = 0.018f,
        )

        assertThat(result.isNight).isTrue()
        assertThat(result.confidence).isAtLeast(0.50f)
    }

    @Test
    fun balancedCleanImageIsNotClassifiedAsNight() {
        val result = NightSceneHeuristics.classify(
            meanLuminance = 0.52f,
            p05Luminance = 0.18f,
            p95Luminance = 0.86f,
            shadowClipRatio = 0.01f,
            noiseEstimate = 0.002f,
        )

        assertThat(result.isNight).isFalse()
        assertThat(result.confidence).isLessThan(0.50f)
    }

    @Test
    fun activeRawBurstRaisesNightConfidenceAndConfirmsNightScene() {
        val result = NightSceneHeuristics.classify(
            meanLuminance = 0.50f,
            p05Luminance = 0.10f,
            p95Luminance = 0.80f,
            shadowClipRatio = 0.02f,
            noiseEstimate = 0.003f,
            rawBurstActive = true,
        )

        assertThat(result.isNight).isTrue()
        assertThat(result.confidence).isAtLeast(0.90f)
    }
}
