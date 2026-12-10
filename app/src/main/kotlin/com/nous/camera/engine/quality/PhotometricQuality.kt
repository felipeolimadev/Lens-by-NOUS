package com.nous.camera.engine.quality

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Exposure-aware, reference-relative safeguards, not a general aesthetic IQA model.
 * Local affine fits are estimated from aligned, smoothed source/candidate luminance.
 * They allow changes of illumination but do not excuse lost/reversed edges, large
 * residual detail, flat-area noise or a monochrome color cast. All thresholds are
 * conservative initial engineering values and require paired-image calibration.
 */
internal object PhotometricQuality {
    data class Metrics(
        val structure: Float,
        val edgeRetention: Float,
        val detailRatio: Float,
        val flatNoiseExcess: Float,
        val flatCorruptionFraction: Float,
        val colorDrift: Float,
        val colorDriftFraction: Float,
        val sourceMean: Float,
        val candidateMean: Float,
        val sourceChroma: Float,
        val candidateChroma: Float,
        val shadowClipDelta: Float,
        val channelClipDelta: Float,
    ) {
        val monochromeOk: Boolean get() = sourceChroma > 0.012f || candidateChroma <= max(0.018f, sourceChroma * 1.5f)
        val textureOk: Boolean get() = detailRatio in 0.45f..2.0f && flatNoiseExcess <= 0.018f && flatCorruptionFraction <= 0.08f
        val colorOk: Boolean get() = monochromeOk && colorDrift <= 0.055f && colorDriftFraction <= 0.15f
        val structureOk: Boolean get() = structure >= 0.88f && edgeRetention >= 0.80f
    }

    private fun luma(p: Int): Float =
        (0.2126f * (p ushr 16 and 255) + 0.7152f * (p ushr 8 and 255) + 0.0722f * (p and 255)) / 255f

    private fun chroma(p: Int): Float {
        val r = p ushr 16 and 255
        val g = p ushr 8 and 255
        val b = p and 255
        return (max(r, max(g, b)) - min(r, min(g, b))) / 255f
    }

    private fun channelClipped(p: Int): Boolean = max(p ushr 16 and 255, max(p ushr 8 and 255, p and 255)) >= 250

    fun measure(source: IntArray, candidate: IntArray, width: Int, height: Int): Metrics {
        require(width > 0 && height > 0 && source.size == width * height && candidate.size == source.size)
        val n = source.size
        val a = FloatArray(n) { luma(source[it]) }
        val b = FloatArray(n) { luma(candidate[it]) }
        val sa = smooth(a, width, height)
        val sb = smooth(b, width, height)
        var correlation = 0.0
        var weightSum = 0.0
        var edgeTotal = 0.0
        var edgePreserved = 0.0
        var detailOrig = 0.0
        var detailCand = 0.0
        var flatExcess = 0.0
        var flatCount = 0
        var flatCorruptionCount = 0
        val tile = 16
        for (top in 0 until height step tile) for (left in 0 until width step tile) {
            val bottom = min(top + tile, height)
            val right = min(left + tile, width)
            val count = (bottom - top) * (right - left)
            if (count < 4) continue
            var ma = 0.0
            var mb = 0.0
            for (y in top until bottom) for (x in left until right) {
                val i = y * width + x
                ma += sa[i]; mb += sb[i]
            }
            ma /= count; mb /= count
            var va = 0.0; var vb = 0.0; var cov = 0.0
            for (y in top until bottom) for (x in left until right) {
                val i = y * width + x
                val da = sa[i] - ma
                val db = sb[i] - mb
                va += da * da; vb += db * db; cov += da * db
            }
            va /= count; vb /= count; cov /= count
            val stdA = sqrt(va)
            // The expected local tone slope is bounded; a constant tile cannot masquerade as a good restoration.
            val gain = if (va > 0.000025) (cov / va).coerceIn(0.18, 5.0)
                else ((mb + 0.035) / (ma + 0.035)).coerceIn(0.18, 5.0)
            if (stdA >= 0.008) {
                val w = stdA * count
                val corr = if (vb < va * 0.025) 0.0 else (cov / sqrt(va * vb)).coerceIn(0.0, 1.0)
                correlation += w * corr
                weightSum += w
            }
            var hpA = 0.0; var hpB = 0.0
            for (y in top until bottom) for (x in left until right) {
                val i = y * width + x
                val da = a[i] - sa[i]
                val db = (b[i] - sb[i]) / gain
                hpA += da * da; hpB += db * db
                if (x + 1 < right && y + 1 < bottom) {
                    val ax = (sa[i + 1] - sa[i]).toDouble()
                    val ay = (sa[i + width] - sa[i]).toDouble()
                    val bx = (sb[i + 1] - sb[i]) / gain
                    val by = (sb[i + width] - sb[i]) / gain
                    val mag = sqrt(ax * ax + ay * ay)
                    if (mag >= 0.012) {
                        val bm = sqrt(bx * bx + by * by)
                        val cos = if (bm > 1e-6) ((ax * bx + ay * by) / (mag * bm)).coerceIn(0.0, 1.0) else 0.0
                        edgeTotal += mag
                        edgePreserved += mag * cos * min(1.0, bm / (mag * 0.45))
                    }
                }
            }
            if (stdA < 0.012) {
                val excess = max(0.0, sqrt(hpB / count) - sqrt(hpA / count))
                flatExcess += excess
                // Do not allow a handful of strongly corrupted flat regions to
                // disappear into an image-wide mean.
                if (excess > 0.04 || sqrt(vb) / gain - stdA > 0.04) flatCorruptionCount++
                flatCount++
            } else {
                detailOrig += hpA
                detailCand += hpB
            }
        }
        var driftSum = 0.0
        var colorCount = 0
        var highDriftCount = 0
        var sourceChromaSum = 0.0
        var candidateChromaSum = 0.0
        for (i in source.indices) {
            val p = source[i]
            val q = candidate[i]
            val c = chroma(p)
            sourceChromaSum += c
            candidateChromaSum += chroma(q)
            // Ignore unstable near-black or achromatic source chroma; the
            // separate monochrome guard handles neutral photos.
            if (a[i] < 0.045f || c < 0.04f) continue
            val pr = p ushr 16 and 255; val pg = p ushr 8 and 255; val pb = p and 255
            val qr = q ushr 16 and 255; val qg = q ushr 8 and 255; val qb = q and 255
            val ps = (pr + pg + pb).coerceAtLeast(1).toDouble()
            val qs = (qr + qg + qb).coerceAtLeast(1).toDouble()
            val drift = (kotlin.math.abs(pr / ps - qr / qs) + kotlin.math.abs(pg / ps - qg / qs) +
                kotlin.math.abs(pb / ps - qb / qs)) * 0.5
            driftSum += drift
            colorCount++
            if (drift > 0.12) highDriftCount++
        }
        val detailFloor = n * 0.000025
        val shadowDelta = (b.count { it <= 0.012f } - a.count { it <= 0.012f }).toFloat() / n
        return Metrics(
            structure = if (weightSum > 0) (correlation / weightSum).toFloat() else 1f,
            edgeRetention = if (edgeTotal > 0) (edgePreserved / edgeTotal).toFloat() else 1f,
            detailRatio = sqrt((detailCand + detailFloor) / (detailOrig + detailFloor)).toFloat(),
            flatNoiseExcess = if (flatCount > 0) (flatExcess / flatCount).toFloat() else 0f,
            sourceMean = a.average().toFloat(), candidateMean = b.average().toFloat(),
            flatCorruptionFraction = if (flatCount > 0) flatCorruptionCount.toFloat() / flatCount else 0f,
            colorDrift = if (colorCount > 0) (driftSum / colorCount).toFloat() else 0f,
            colorDriftFraction = if (colorCount > 0) highDriftCount.toFloat() / colorCount else 0f,
            sourceChroma = (sourceChromaSum / n).toFloat(),
            candidateChroma = (candidateChromaSum / n).toFloat(),
            shadowClipDelta = shadowDelta,
            channelClipDelta = (candidate.count(::channelClipped) - source.count(::channelClipped)).toFloat() / n,
        )
    }

    private fun smooth(input: FloatArray, width: Int, height: Int): FloatArray {
        val horizontal = FloatArray(input.size)
        val out = FloatArray(input.size)
        for (y in 0 until height) for (x in 0 until width) {
            val i = y * width + x
            horizontal[i] = (input[y * width + max(0, x - 1)] + 2f * input[i] +
                input[y * width + min(width - 1, x + 1)]) * 0.25f
        }
        for (y in 0 until height) for (x in 0 until width) {
            val i = y * width + x
            out[i] = (horizontal[max(0, y - 1) * width + x] + 2f * horizontal[i] +
                horizontal[min(height - 1, y + 1) * width + x]) * 0.25f
        }
        return out
    }
}
