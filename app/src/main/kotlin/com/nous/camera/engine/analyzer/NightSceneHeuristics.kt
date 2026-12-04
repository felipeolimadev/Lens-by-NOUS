package com.nous.camera.engine.analyzer

/** Image-only low-light classifier. It never treats clock time as evidence of a night scene. */
internal object NightSceneHeuristics {
    data class Result(val isNight: Boolean, val confidence: Float)

    fun classify(
        meanLuminance: Float,
        p05Luminance: Float,
        p95Luminance: Float,
        shadowClipRatio: Float,
        noiseEstimate: Float,
        rawBurstActive: Boolean = false,
    ): Result {
        val mean = meanLuminance.coerceIn(0f, 1f)
        val p05 = p05Luminance.coerceIn(0f, 1f)
        val p95 = p95Luminance.coerceIn(0f, 1f)
        val shadows = shadowClipRatio.coerceIn(0f, 1f)
        val noise = noiseEstimate.coerceAtLeast(0f)

        val darkness = ((0.58f - mean) / 0.50f).coerceIn(0f, 1f)
        val shadowEvidence = ((shadows - 0.02f) / 0.45f).coerceIn(0f, 1f)
        val noiseEvidence = ((noise - 0.004f) / 0.030f).coerceIn(0f, 1f)
        val highlightEvidence = ((p95 - maxOf(mean, p05) - 0.12f) / 0.50f).coerceIn(0f, 1f)
        val confidence = (
            darkness * 0.45f +
                shadowEvidence * 0.20f +
                noiseEvidence * 0.20f +
                highlightEvidence * 0.15f
            ).coerceIn(0f, 1f)

        val hasLowLightEvidence = shadows >= 0.08f || noise >= 0.007f || p95 >= 0.66f
        return Result(
            isNight = rawBurstActive || (mean < 0.48f && hasLowLightEvidence && confidence >= 0.50f),
            confidence = if (rawBurstActive) maxOf(confidence, 0.90f) else confidence,
        )
    }
}
