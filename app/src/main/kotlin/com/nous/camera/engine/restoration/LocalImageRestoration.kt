package com.nous.camera.engine.restoration

import android.graphics.Bitmap

/** On-device detail restoration for a selected, noise-dominant crop. */
interface LocalImageRestoration {
    /**
     * Returns a new same-size bitmap when a bounded local restoration passes its safety checks.
     * The caller owns the returned bitmap. The input is never mutated or recycled.
     */
    suspend fun restore(bitmap: Bitmap, strength: Float = 0.25f): RestorationResult?
}

data class RestorationResult(
    val bitmap: Bitmap,
    val modelId: String,
    val region: RestorationRegion,
    val appliedStrength: Float,
    val noiseScore: Float,
    val inferenceMillis: Long,
)

/** Region coordinates are normalized to the bounded analysis proxy. */
data class RestorationRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)
