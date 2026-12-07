package com.nous.camera.engine

import com.nous.camera.core.model.ImageDiagnosis
import com.nous.camera.core.model.SceneProfile

/** Keeps restoration sparse and separates dark noisy frames from bright high-noise frames. */
internal object AutomaticRestorationPolicy {
    fun shouldTry(diagnosis: ImageDiagnosis): Boolean {
        if (diagnosis.isIntentionalLowKeyNight || diagnosis.sceneProfile == SceneProfile.LOW_KEY_NIGHT) return false
        val noise = maxOf(diagnosis.noiseEstimate, diagnosis.residualNoiseLevel)
        val lowLight = diagnosis.sceneProfile == SceneProfile.LOW_LIGHT ||
            diagnosis.sceneProfile == SceneProfile.PORTRAIT_LOW_LIGHT
        val darkAndNoisy = lowLight && diagnosis.meanLuminance < DARK_MEAN_LIMIT && noise >= LOW_LIGHT_NOISE_LIMIT
        val brightAndClearlyNoisy = diagnosis.meanLuminance >= DARK_MEAN_LIMIT && noise >= BRIGHT_NOISE_LIMIT
        return darkAndNoisy || brightAndClearlyNoisy
    }

    fun strength(diagnosis: ImageDiagnosis): Float {
        val darkness = ((DARK_MEAN_LIMIT - diagnosis.meanLuminance) / DARK_MEAN_LIMIT).coerceIn(0f, 1f)
        val noise = (maxOf(diagnosis.noiseEstimate, diagnosis.residualNoiseLevel) / BRIGHT_NOISE_LIMIT)
            .coerceIn(0f, 1f)
        return (0.18f + darkness * 0.12f + noise * 0.05f).coerceIn(MIN_STRENGTH, MAX_STRENGTH)
    }

    const val DARK_MEAN_LIMIT = 0.38f
    const val LOW_LIGHT_NOISE_LIMIT = 0.020f
    const val BRIGHT_NOISE_LIMIT = 0.030f
    const val MIN_STRENGTH = 0.18f
    const val MAX_STRENGTH = 0.35f
}
