package com.nous.camera.engine.router

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NightRestorationPolicyTest {
    @Test
    fun resolveStrength_capsExposureRecipeAndAttenuatesNoise() {
        val strength = NightRestorationPolicy.resolveStrength(
            requestedStrength = 1f,
            confidence = 1f,
            residualNoiseLevel = 0.4f,
            isNightScene = true,
            isIntentionalLowKeyNight = false,
        )

        assertThat(strength).isWithin(0.0001f).of(0.15f)
    }

    @Test
    fun resolveStrength_skipsLowConfidenceAndIntentionalLowKeyScenes() {
        val lowConfidence = NightRestorationPolicy.resolveStrength(
            requestedStrength = 1f,
            confidence = 0.44f,
            residualNoiseLevel = 0f,
            isNightScene = true,
            isIntentionalLowKeyNight = false,
        )
        val intentionalLowKey = NightRestorationPolicy.resolveStrength(
            requestedStrength = 1f,
            confidence = 1f,
            residualNoiseLevel = 0f,
            isNightScene = true,
            isIntentionalLowKeyNight = true,
        )

        assertThat(lowConfidence).isNull()
        assertThat(intentionalLowKey).isNull()
    }

    @Test
    fun resolveStrength_skipsWhenNoiseLeavesNoSafeRecipeStrength() {
        val strength = NightRestorationPolicy.resolveStrength(
            requestedStrength = 1f,
            confidence = 1f,
            residualNoiseLevel = 1f,
            isNightScene = true,
            isIntentionalLowKeyNight = false,
        )

        assertThat(strength).isNull()
    }
}
