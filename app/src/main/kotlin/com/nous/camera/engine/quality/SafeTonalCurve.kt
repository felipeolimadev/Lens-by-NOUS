package com.nous.camera.engine.quality

import kotlin.math.max
import kotlin.math.roundToInt

/** Deterministic, monotone, hue-preserving fallback. No synthesis or clipped-detail recovery. */
internal object SafeTonalCurve {
    fun correctPixel(pixel: Int, strength: Float, brighten: Boolean): Int {
        val r = pixel ushr 16 and 255
        val g = pixel ushr 8 and 255
        val b = pixel and 255
        val peak = max(r, max(g, b))
        if (peak == 0) return pixel
        val y = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
        val s = strength.coerceIn(0f, 1f)
        // f(y) = y + k*y*(1-y)^2, k<=2.4: derivative always positive.
        // Underexposure: lift existing signal, keep black and a smooth shoulder.
        // Overexposure: compress the bright end without claiming recovered detail.
        val requestedGain = if (brighten) 1f + 2.4f * s * (1f-y) * (1f-y)
            else 1f - 0.24f * s * y * y
        // Do not create new saturated channels; leave a smooth headroom margin.
        val headroom = if (peak >= 249) 1f else 1f + 0.8f * (249f - peak) / peak
        val gain = if (brighten) requestedGain.coerceAtMost(headroom) else requestedGain
        fun channel(v: Int) = (v * gain).roundToInt().coerceIn(0, 255)
        return (pixel and -0x1000000) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }
}
