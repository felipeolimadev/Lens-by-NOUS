package com.nous.camera.engine.router

/** Conservative gate for the existing AdaptivePhotoNet tonal recipe in night scenes. */
internal object NightRestorationPolicy {
    private const val MIN_CONFIDENCE = 0.45f
    private const val MAX_RECIPE_STRENGTH = 0.25f
    private const val MIN_APPLIED_STRENGTH = 0.01f

    fun resolveStrength(
        requestedStrength: Float,
        confidence: Float,
        residualNoiseLevel: Float,
        isNightScene: Boolean,
        isIntentionalLowKeyNight: Boolean,
    ): Float? {
        if (!isNightScene || isIntentionalLowKeyNight || confidence < MIN_CONFIDENCE) return null
        if (!requestedStrength.isFinite() || !confidence.isFinite() || !residualNoiseLevel.isFinite()) return null

        val confidenceScale = confidence.coerceIn(0f, 1f)
        val noiseScale = 1f - residualNoiseLevel.coerceIn(0f, 1f)
        val strength = requestedStrength.coerceIn(0f, 1f) *
            confidenceScale *
            noiseScale *
            MAX_RECIPE_STRENGTH
        return strength.takeIf { it >= MIN_APPLIED_STRENGTH }
    }
}
