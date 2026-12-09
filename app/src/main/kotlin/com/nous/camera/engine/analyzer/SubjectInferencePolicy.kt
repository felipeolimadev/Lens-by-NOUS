package com.nous.camera.engine.analyzer

/** Conservative initial thresholds; validate against actual backlit photos before tuning. */
internal object SubjectInferencePolicy {
    fun shouldRunNeural(faceCount: Int, p05: Float, p95: Float, mean: Float): Boolean =
        faceCount == 0 && p95 >= 0.68f && p05 <= 0.25f && mean in 0.24f..0.62f
}
