package com.nous.camera.engine.analyzer

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure CIE LAB triplet: L* in [0, 100], a* and b* centered around 0.
 */
data class LabColor(
    val l: Float,
    val a: Float,
    val b: Float,
)

/**
 * Pure Kotlin photometric and chromatic metrics derived from an ARGB proxy buffer.
 */
data class PixelMetricsResult(
    val width: Int,
    val height: Int,
    val luminanceHistogram: IntArray,
    val meanLuminance: Float,
    val p05Luminance: Float,
    val p95Luminance: Float,
    val shadowClipRatio: Float,
    val highlightClipRatio: Float,
    val contrastSpan: Float,
    val sharpnessScore: Float,
    val noiseEstimate: Float,
    val labMeanL: Float,
    val labMeanA: Float,
    val labMeanB: Float,
    val saturationMean: Float,
    val midtoneStdDev: Float = 0.22f,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PixelMetricsResult) return false
        return width == other.width &&
            height == other.height &&
            luminanceHistogram.contentEquals(other.luminanceHistogram) &&
            meanLuminance == other.meanLuminance &&
            p05Luminance == other.p05Luminance &&
            p95Luminance == other.p95Luminance &&
            shadowClipRatio == other.shadowClipRatio &&
            highlightClipRatio == other.highlightClipRatio &&
            contrastSpan == other.contrastSpan &&
            sharpnessScore == other.sharpnessScore &&
            noiseEstimate == other.noiseEstimate &&
            labMeanL == other.labMeanL &&
            labMeanA == other.labMeanA &&
            labMeanB == other.labMeanB &&
            saturationMean == other.saturationMean &&
            midtoneStdDev == other.midtoneStdDev
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + luminanceHistogram.contentHashCode()
        result = 31 * result + meanLuminance.hashCode()
        result = 31 * result + p05Luminance.hashCode()
        result = 31 * result + p95Luminance.hashCode()
        result = 31 * result + shadowClipRatio.hashCode()
        result = 31 * result + highlightClipRatio.hashCode()
        result = 31 * result + contrastSpan.hashCode()
        result = 31 * result + sharpnessScore.hashCode()
        result = 31 * result + noiseEstimate.hashCode()
        result = 31 * result + labMeanL.hashCode()
        result = 31 * result + labMeanA.hashCode()
        result = 31 * result + labMeanB.hashCode()
        result = 31 * result + saturationMean.hashCode()
        result = 31 * result + midtoneStdDev.hashCode()
        return result
    }
}

/**
 * Lightweight luminance summary computed from CameraX YUV Y-plane bytes (~4 fps).
 */
data class LiveLumaMetrics(
    val meanLuminance: Float,
    val p05Luminance: Float,
    val p95Luminance: Float,
    val shadowClipRatio: Float,
    val highlightClipRatio: Float,
    val contrastSpan: Float,
    val isIntentionalLowKeyNight: Boolean,
)

/**
 * 100% pure Kotlin Level-A image metrics and color-space conversions.
 * Zero android.* dependencies so every routine runs deterministically on the JVM.
 */
object PurePixelMetrics {

    private const val D65_XN = 0.95047
    private const val D65_YN = 1.00000
    private const val D65_ZN = 1.08883
    private const val LAB_EPSILON = 216.0 / 24389.0
    private const val LAB_KAPPA_SCALE = 841.0 / 108.0
    private const val LAB_OFFSET = 4.0 / 29.0

    // Precomputed sRGB [0..255] -> linear [0..1] lookup table for fast exact LAB math.
    private val srgbToLinearLut = DoubleArray(256) { i ->
        val c = i / 255.0
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun analyzePixels(argb: IntArray, width: Int, height: Int): PixelMetricsResult {
        require(width > 0 && height > 0) { "Dimensions must be positive: ${width}x$height" }
        val totalPixels = width * height
        require(argb.size >= totalPixels) {
            "Pixel buffer (${argb.size}) smaller than ${width}x$height"
        }

        val histogram = IntArray(256)
        val lumaMap = FloatArray(totalPixels)

        var sumY = 0.0
        var shadowClipCount = 0
        var highlightClipCount = 0
        var sumL = 0.0
        var sumA = 0.0
        var sumB = 0.0
        var sumSat = 0.0

        // Sample LAB + HSV every pixel on <= 512px proxy; still well under 15ms.
        for (i in 0 until totalPixels) {
            val px = argb[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF

            val y255 = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val yNorm = (y255 / 255f).coerceIn(0f, 1f)
            lumaMap[i] = yNorm
            sumY += yNorm

            val bin = y255.roundToInt().coerceIn(0, 255)
            histogram[bin]++
            if (bin < 8) shadowClipCount++
            if (bin > 247) highlightClipCount++

            val lab = rgbToLab(r, g, b)
            sumL += lab.l
            sumA += lab.a
            sumB += lab.b

            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val sat = if (maxC == 0) 0f else (maxC - minC).toFloat() / maxC.toFloat()
            sumSat += sat
        }

        val meanLuminance = (sumY / totalPixels).toFloat()
        var sumSqDiff = 0.0
        for (i in 0 until totalPixels) {
            val diff = lumaMap[i] - meanLuminance
            sumSqDiff += diff * diff
        }
        val midtoneStdDev = sqrt((sumSqDiff / totalPixels).coerceAtLeast(0.0))
            .toFloat()
            .coerceIn(0f, 0.5f)
        val p05Luminance = percentileFromHistogram(histogram, totalPixels, 0.05f)
        val p95Luminance = percentileFromHistogram(histogram, totalPixels, 0.95f)
        val shadowClipRatio = shadowClipCount.toFloat() / totalPixels
        val highlightClipRatio = highlightClipCount.toFloat() / totalPixels
        val contrastSpan = (p95Luminance - p05Luminance).coerceAtLeast(0f)

        val sharpnessScore = computeNormalizedLaplacianVariance(
            lumaMap = lumaMap,
            width = width,
            height = height,
            meanLuminance = meanLuminance,
        )
        val noiseEstimate = computeDarkFlatBlockNoiseMad(
            lumaMap = lumaMap,
            width = width,
            height = height,
        )

        return PixelMetricsResult(
            width = width,
            height = height,
            luminanceHistogram = histogram,
            meanLuminance = meanLuminance,
            p05Luminance = p05Luminance,
            p95Luminance = p95Luminance,
            shadowClipRatio = shadowClipRatio,
            highlightClipRatio = highlightClipRatio,
            contrastSpan = contrastSpan,
            sharpnessScore = sharpnessScore,
            noiseEstimate = noiseEstimate,
            labMeanL = (sumL / totalPixels).toFloat(),
            labMeanA = (sumA / totalPixels).toFloat(),
            labMeanB = (sumB / totalPixels).toFloat(),
            saturationMean = (sumSat / totalPixels).toFloat(),
            midtoneStdDev = midtoneStdDev,
        )
    }

    /**
     * Fast Y-plane analysis for CameraX 4fps viewfinder live hints.
     */
    fun analyzeLumaBytes(luma: ByteArray, width: Int, height: Int): LiveLumaMetrics {
        if (width <= 0 || height <= 0 || luma.isEmpty()) {
            return LiveLumaMetrics(
                meanLuminance = 0.5f,
                p05Luminance = 0.1f,
                p95Luminance = 0.9f,
                shadowClipRatio = 0f,
                highlightClipRatio = 0f,
                contrastSpan = 0.8f,
                isIntentionalLowKeyNight = false,
            )
        }

        val usableLen = min(luma.size, width * height)
        val stride = if (usableLen > 120_000) 4 else if (usableLen > 30_000) 2 else 1
        val histogram = IntArray(256)
        var count = 0
        var sum = 0.0
        var shadowClip = 0
        var highlightClip = 0

        var idx = 0
        while (idx < usableLen) {
            val yByte = luma[idx].toInt() and 0xFF
            histogram[yByte]++
            sum += yByte / 255.0
            if (yByte < 8) shadowClip++
            if (yByte > 247) highlightClip++
            count++
            idx += stride
        }

        if (count == 0) {
            return LiveLumaMetrics(0.5f, 0.1f, 0.9f, 0f, 0f, 0.8f, false)
        }

        val mean = (sum / count).toFloat()
        val p05 = percentileFromHistogram(histogram, count, 0.05f)
        val p95 = percentileFromHistogram(histogram, count, 0.95f)
        val shadowRatio = shadowClip.toFloat() / count
        val highlightRatio = highlightClip.toFloat() / count
        val span = (p95 - p05).coerceAtLeast(0f)
        val isLowKeyNight = mean < 0.22f && shadowRatio > 0.35f && p95 > 0.78f

        return LiveLumaMetrics(
            meanLuminance = mean,
            p05Luminance = p05,
            p95Luminance = p95,
            shadowClipRatio = shadowRatio,
            highlightClipRatio = highlightRatio,
            contrastSpan = span,
            isIntentionalLowKeyNight = isLowKeyNight,
        )
    }

    /**
     * Exact sRGB -> linear RGB -> XYZ (D65) -> CIE L*a*b* conversion.
     */
    fun rgbToLab(r: Int, g: Int, b: Int): LabColor {
        val lr = srgbToLinearLut[r.coerceIn(0, 255)]
        val lg = srgbToLinearLut[g.coerceIn(0, 255)]
        val lb = srgbToLinearLut[b.coerceIn(0, 255)]

        val x = 0.4124564 * lr + 0.3575761 * lg + 0.1804375 * lb
        val y = 0.2126729 * lr + 0.7151522 * lg + 0.0721750 * lb
        val z = 0.0193339 * lr + 0.1191920 * lg + 0.9503041 * lb

        val fx = labForward(x / D65_XN)
        val fy = labForward(y / D65_YN)
        val fz = labForward(z / D65_ZN)

        val lStar = (116.0 * fy - 16.0).toFloat()
        val aStar = (500.0 * (fx - fy)).toFloat()
        val bStar = (200.0 * (fy - fz)).toFloat()
        return LabColor(lStar, aStar, bStar)
    }

    /**
     * Exact inverse CIE L*a*b* -> XYZ (D65) -> linear RGB -> sRGB packed ARGB int.
     */
    fun labToArgb(lStar: Float, aStar: Float, bStar: Float, alpha: Int = 0xFF): Int {
        val fy = (lStar + 16.0) / 116.0
        val fx = fy + aStar / 500.0
        val fz = fy - bStar / 200.0

        val x = D65_XN * labInverse(fx)
        val y = D65_YN * labInverse(fy)
        val z = D65_ZN * labInverse(fz)

        val lr = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val lg = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val lb = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z

        val r = linearToSrgbByte(lr)
        val g = linearToSrgbByte(lg)
        val b = linearToSrgbByte(lb)
        return ((alpha and 0xFF) shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Computes luminance Structural Similarity (SSIM) over 8x8 windows on ARGB buffers.
     */
    fun computeLuminanceSsim(originalArgb: IntArray, candidateArgb: IntArray, width: Int, height: Int): Float {
        if (width < 8 || height < 8) return 1f
        val total = width * height
        if (originalArgb.size < total || candidateArgb.size < total) return 1f

        val lumaA = FloatArray(total)
        val lumaB = FloatArray(total)
        for (i in 0 until total) {
            lumaA[i] = rec709Luminance(originalArgb[i])
            lumaB[i] = rec709Luminance(candidateArgb[i])
        }

        val c1 = 0.01f * 0.01f
        val c2 = 0.03f * 0.03f
        var ssimSum = 0.0
        var windowCount = 0

        var y = 0
        while (y + 8 <= height) {
            var x = 0
            while (x + 8 <= width) {
                var meanA = 0.0
                var meanB = 0.0
                for (dy in 0 until 8) {
                    val rowOffset = (y + dy) * width + x
                    for (dx in 0 until 8) {
                        meanA += lumaA[rowOffset + dx]
                        meanB += lumaB[rowOffset + dx]
                    }
                }
                meanA /= 64.0
                meanB /= 64.0

                var varA = 0.0
                var varB = 0.0
                var covAB = 0.0
                for (dy in 0 until 8) {
                    val rowOffset = (y + dy) * width + x
                    for (dx in 0 until 8) {
                        val da = lumaA[rowOffset + dx] - meanA
                        val db = lumaB[rowOffset + dx] - meanB
                        varA += da * da
                        varB += db * db
                        covAB += da * db
                    }
                }
                varA /= 63.0
                varB /= 63.0
                covAB /= 63.0

                val num = (2.0 * meanA * meanB + c1) * (2.0 * covAB + c2)
                val den = (meanA * meanA + meanB * meanB + c1) * (varA + varB + c2)
                if (den > 0.0) {
                    ssimSum += (num / den).coerceIn(-1.0, 1.0)
                    windowCount++
                }
                x += 8
            }
            y += 8
        }

        return if (windowCount == 0) 1f else (ssimSum / windowCount).toFloat().coerceIn(0f, 1f)
    }

    fun rec709Luminance(argb: Int): Float {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return ((0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f).coerceIn(0f, 1f)
    }

    internal fun percentileFromHistogram(histogram: IntArray, totalCount: Int, percentile: Float): Float {
        if (totalCount <= 0) return 0f
        val target = (totalCount * percentile.coerceIn(0f, 1f)).coerceAtLeast(1f)
        var cumulative = 0
        for (bin in 0..255) {
            cumulative += histogram[bin]
            if (cumulative >= target) {
                return bin / 255f
            }
        }
        return 1f
    }

    internal fun computeNormalizedLaplacianVariance(
        lumaMap: FloatArray,
        width: Int,
        height: Int,
        meanLuminance: Float,
    ): Float {
        if (width < 3 || height < 3) return 0f
        var sum = 0.0
        var sumSq = 0.0
        var count = 0

        for (y in 1 until height - 1) {
            val row = y * width
            val prevRow = row - width
            val nextRow = row + width
            for (x in 1 until width - 1) {
                val center = lumaMap[row + x]
                val lap = (4f * center -
                    lumaMap[prevRow + x] -
                    lumaMap[nextRow + x] -
                    lumaMap[row + x - 1] -
                    lumaMap[row + x + 1]).toDouble()
                sum += lap
                sumSq += lap * lap
                count++
            }
        }
        if (count == 0) return 0f
        val meanLap = sum / count
        val variance = (sumSq / count - meanLap * meanLap).coerceAtLeast(0.0)
        val brightnessNorm = (meanLuminance + 0.08f).toDouble()
        return (variance / brightnessNorm).toFloat()
    }

    internal fun computeDarkFlatBlockNoiseMad(
        lumaMap: FloatArray,
        width: Int,
        height: Int,
    ): Float {
        if (width < 8 || height < 8) return 0f
        val blockSize = 8
        val blockMeans = ArrayList<Float>()
        val blockGrads = ArrayList<Float>()
        val blockOrigins = ArrayList<Int>()

        var by = 0
        while (by + blockSize <= height) {
            var bx = 0
            while (bx + blockSize <= width) {
                var sum = 0f
                var gradSum = 0f
                var samples = 0
                for (dy in 0 until blockSize - 1) {
                    val row = (by + dy) * width + bx
                    val nextRow = row + width
                    for (dx in 0 until blockSize - 1) {
                        val c = lumaMap[row + dx]
                        sum += c
                        gradSum += abs(c - lumaMap[row + dx + 1]) + abs(c - lumaMap[nextRow + dx])
                        samples++
                    }
                }
                val bMean = sum / samples
                val bGrad = gradSum / samples
                blockMeans += bMean
                blockGrads += bGrad
                blockOrigins += by * width + bx
                bx += blockSize
            }
            by += blockSize
        }

        if (blockOrigins.isEmpty()) return 0f

        // Prefer dark flat blocks; fall back to flattest blocks overall if image has no dark areas.
        val darkFlatIndices = blockOrigins.indices.filter { idx ->
            blockMeans[idx] <= 0.38f && blockGrads[idx] <= 0.08f
        }
        val selectedIndices = if (darkFlatIndices.isNotEmpty()) {
            darkFlatIndices
        } else {
            blockOrigins.indices.sortedBy { blockGrads[it] }.take(max(1, blockOrigins.size / 4))
        }

        val residuals = ArrayList<Float>(selectedIndices.size * 36)
        for (blockIdx in selectedIndices) {
            val origin = blockOrigins[blockIdx]
            for (dy in 1 until blockSize - 1) {
                val row = origin + dy * width
                val prevRow = row - width
                val nextRow = row + width
                for (dx in 1 until blockSize - 1) {
                    val c = lumaMap[row + dx]
                    val localAvg = (
                        lumaMap[prevRow + dx] +
                            lumaMap[nextRow + dx] +
                            lumaMap[row + dx - 1] +
                            lumaMap[row + dx + 1]
                        ) * 0.25f
                    residuals += abs(c - localAvg)
                }
            }
        }

        if (residuals.isEmpty()) return 0f
        residuals.sort()
        val median = residuals[residuals.size / 2]
        // Scale by 1.4826 for standard Gaussian-consistent MAD estimator.
        return (median * 1.4826f).coerceIn(0f, 1f)
    }

    private fun labForward(t: Double): Double {
        return if (t > LAB_EPSILON) cbrt(t) else LAB_KAPPA_SCALE * t + LAB_OFFSET
    }

    private fun labInverse(t: Double): Double {
        val t3 = t * t * t
        return if (t3 > LAB_EPSILON) t3 else (t - LAB_OFFSET) / LAB_KAPPA_SCALE
    }

    private fun linearToSrgbByte(c: Double): Int {
        val clamped = c.coerceIn(0.0, 1.0)
        val srgb = if (clamped <= 0.0031308) {
            clamped * 12.92
        } else {
            1.055 * clamped.pow(1.0 / 2.4) - 0.055
        }
        return (srgb * 255.0).roundToInt().coerceIn(0, 255)
    }
}
