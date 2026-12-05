package com.nous.camera.engine.router

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class OnnxNightEnhancerRunnerTest {
    @Test
    fun proxyGeometry_preservesAspectAndPadsEveryDimensionToSixteen() {
        val geometry = ProxyGeometry.forSize(width = 4032, height = 3024)

        assertThat(geometry.proxyWidth).isEqualTo(512)
        assertThat(geometry.proxyHeight).isEqualTo(384)
        assertThat(geometry.paddedWidth % OnnxNightEnhancerRunner.PADDING_MULTIPLE).isEqualTo(0)
        assertThat(geometry.paddedHeight % OnnxNightEnhancerRunner.PADDING_MULTIPLE).isEqualTo(0)
        assertThat(maxOf(geometry.paddedWidth, geometry.paddedHeight))
            .isAtMost(OnnxNightEnhancerRunner.MAX_PROXY_SIDE)
    }

    @Test
    fun proxyGeometry_keepsSmallImageAndAddsOnlyBorderPadding() {
        val geometry = ProxyGeometry.forSize(width = 321, height = 241)

        assertThat(geometry.proxyWidth).isEqualTo(321)
        assertThat(geometry.proxyHeight).isEqualTo(241)
        assertThat(geometry.paddedWidth).isEqualTo(336)
        assertThat(geometry.paddedHeight).isEqualTo(256)
    }

    @Test
    fun safety_reducesBlendForNoiseAndNeverRunsLowKeyScene() {
        assertThat(NightEnhancementSafety.baseBlendStrength(0.65f, 0.04f))
            .isLessThan(NightEnhancementSafety.baseBlendStrength(0.65f, 0.002f))

        val protection = NightEnhancementProtection(
            isIntentionalLowKeyNight = true,
            noiseEstimate = 0.03f,
            skyMask = floatArrayOf(0f, 0f, 0f, 1f),
        )
        assertThat(protection.isIntentionalLowKeyNight).isTrue()
        assertThat(protection.maskWeight(protection.skyMask, 15, 4, 4)).isEqualTo(1f)
        assertThat(protection.maskWeight(protection.skyMask, 2, 4, 4)).isEqualTo(0f)
    }

    @Test
    fun availability_fallsBackWhenNeitherAssetNorVerifiedPathExists() {
        val runner = OnnxNightEnhancerRunner(
            resolveModelPath = { null },
            assetAvailable = { false },
        )

        assertThat(runner.isAvailable()).isFalse()
        runner.close()
    }

    @Test
    fun availability_acceptsBundledAssetBeforePrivateCopyIsStaged() {
        val runner = OnnxNightEnhancerRunner(
            resolveModelPath = { null },
            assetAvailable = { true },
        )

        assertThat(runner.isAvailable()).isTrue()
        runner.close()
    }
}
