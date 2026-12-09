package com.nous.camera.engine.router

import kotlin.math.abs
import kotlin.math.roundToInt

/** Edge-aware 3x3 chroma filter; uses three source rows instead of a full-resolution float tensor. */
internal object PointAndShootChromaDenoise {
    fun apply(pixels: IntArray, width: Int, height: Int, strength: Float) {
        if (width < 3 || height < 3 || pixels.size < width * height || strength <= 0f) return
        var previous = pixels.copyOfRange(0, width)
        var center = pixels.copyOfRange(width, 2 * width)
        var next = pixels.copyOfRange(2 * width, 3 * width)
        val amount = strength.coerceIn(0f, 1f)
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val p = center[x]
                val l = luma(p)
                val r = (p ushr 16) and 255
                val b = p and 255
                var redChroma = 0f
                var blueChroma = 0f
                var weights = 0f
                for (dy in -1..1) {
                    val row = when (dy) { -1 -> previous; 0 -> center; else -> next }
                    for (dx in -1..1) {
                        val q = row[x + dx]
                        val ql = luma(q)
                        val w = (1f - abs(ql - l) / 22f).coerceIn(0f, 1f)
                        redChroma += (((q ushr 16) and 255) - ql) * w
                        blueChroma += ((q and 255) - ql) * w
                        weights += w
                    }
                }
                val blend = amount * (1f - l / 255f) * 0.7f
                val nr = r + (l + redChroma / weights - r) * blend
                val nb = b + (l + blueChroma / weights - b) * blend
                val ng = (l - 0.2126f * nr - 0.0722f * nb) / 0.7152f
                pixels[y * width + x] = (p and -0x1000000) or
                    (nr.roundToInt().coerceIn(0, 255) shl 16) or
                    (ng.roundToInt().coerceIn(0, 255) shl 8) or nb.roundToInt().coerceIn(0, 255)
            }
            if (y + 2 < height) {
                val recycled = previous
                previous = center
                center = next
                next = recycled
                pixels.copyInto(next, 0, (y + 2) * width, (y + 3) * width)
            }
        }
    }

    private fun luma(p: Int): Float =
        0.2126f * ((p ushr 16) and 255) + 0.7152f * ((p ushr 8) and 255) + 0.0722f * (p and 255)
}
