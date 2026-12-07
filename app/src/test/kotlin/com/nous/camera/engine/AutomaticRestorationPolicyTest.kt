package com.nous.camera.engine

import com.google.common.truth.Truth.assertThat
import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.SceneProfile
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class AutomaticRestorationPolicyTest {
    @Test
    fun lowLightRestorationRequiresHighNoiseAndProtectsIntentionalNightScenes() {
        assertThat(AutomaticRestorationPolicy.shouldTry(diagnosis(
            mean = 0.20f,
            noise = 0.024f,
            profile = SceneProfile.LOW_LIGHT,
        ))).isTrue()
        assertThat(AutomaticRestorationPolicy.shouldTry(diagnosis(
            mean = 0.20f,
            noise = 0.010f,
            profile = SceneProfile.LOW_LIGHT,
        ))).isFalse()
        assertThat(AutomaticRestorationPolicy.shouldTry(diagnosis(
            mean = 0.20f,
            noise = 0.040f,
            profile = SceneProfile.LOW_KEY_NIGHT,
            intentionalLowKey = true,
        ))).isFalse()
    }

    @Test
    fun brightFrameCanBeRestoredOnlyWhenNoiseIsClearlyHigh() {
        assertThat(AutomaticRestorationPolicy.shouldTry(diagnosis(
            mean = 0.60f,
            noise = 0.035f,
            profile = SceneProfile.BALANCED,
        ))).isTrue()
        assertThat(AutomaticRestorationPolicy.shouldTry(diagnosis(
            mean = 0.60f,
            noise = 0.024f,
            profile = SceneProfile.BALANCED,
        ))).isFalse()
    }

    @Test
    fun restorationStrengthStaysWithinModelBlendLimit() {
        val strength = AutomaticRestorationPolicy.strength(diagnosis(
            mean = 0.08f,
            noise = 0.08f,
            profile = SceneProfile.LOW_LIGHT,
        ))
        assertThat(strength).isAtLeast(AutomaticRestorationPolicy.MIN_STRENGTH)
        assertThat(strength).isAtMost(AutomaticRestorationPolicy.MAX_STRENGTH)
    }

    private fun diagnosis(
        mean: Float,
        noise: Float,
        profile: SceneProfile,
        intentionalLowKey: Boolean = false,
    ) = ImageDiagnosis(
        width = 512,
        height = 384,
        meanLuminance = mean,
        p05Luminance = 0.02f,
        p95Luminance = 0.90f,
        shadowClipRatio = if (mean < 0.3f) 0.1f else 0f,
        highlightClipRatio = 0f,
        contrastSpan = 0.8f,
        sharpnessScore = 0.25f,
        noiseEstimate = noise,
        labMeanA = 0f,
        labMeanB = 0f,
        saturationMean = 0.3f,
        faces = emptyList(),
        backgroundLuminance = mean,
        isIntentionalLowKeyNight = intentionalLowKey,
        sceneProfile = profile,
        analysisDurationMs = 1L,
        isNightScene = profile == SceneProfile.LOW_KEY_NIGHT,
        residualNoiseLevel = noise,
    )
}
