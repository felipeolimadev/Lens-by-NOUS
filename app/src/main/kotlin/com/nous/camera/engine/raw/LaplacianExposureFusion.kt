package com.nous.camera.engine.raw

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Mertens exposure fusion over linear RGB using a bounded Laplacian pyramid.
 * The input is the native-resolution linear frame; output remains linear and keeps highlights
 * below one after the exposure bracket is fused.
 */
object LaplacianExposureFusion {
    val DEFAULT_EXPOSURES_EV = listOf(-2f, 0f, 2.5f)

    private const val MAX_PIXELS = 16_000_000
    private const val MAX_LEVELS = 6
    private const val CHANNELS = LinearRgbFrame.CHANNELS

    fun fuse(
        input: LinearRgbFrame,
        exposureOffsetsEv: List<Float> = DEFAULT_EXPOSURES_EV,
    ): LinearRgbFrame {
        require(exposureOffsetsEv.isNotEmpty())
        require(exposureOffsetsEv.all(Float::isFinite))
        require(input.width.toLong() * input.height <= MAX_PIXELS)

        val exposures = exposureOffsetsEv.map { applyExposure(input, it) }
        val baseWeights = exposures.map(::mertensWeights)
        val levels = pyramidLevels(input.width, input.height)
        val imagePyramids = exposures.map {
            buildLaplacianPyramid(it, levels, input.width, input.height)
        }
        val weightPyramids = baseWeights.map {
            buildWeightPyramid(it, levels, input.width, input.height)
        }
        val fusedLevels = Array(levels) { level ->
            val width = pyramidWidth(input.width, level)
            val height = pyramidHeight(input.height, level)
            val output = FloatArray(width * height * CHANNELS)
            for (pixel in 0 until width * height) {
                var weightSum = 0f
                for (exposure in imagePyramids.indices) {
                    weightSum += weightPyramids[exposure][level][pixel]
                }
                val denominator = max(weightSum, 1.0e-6f)
                for (channel in 0 until CHANNELS) {
                    var value = 0f
                    for (exposure in imagePyramids.indices) {
                        value += imagePyramids[exposure][level][pixel * CHANNELS + channel] *
                            weightPyramids[exposure][level][pixel]
                    }
                    output[pixel * CHANNELS + channel] = value / denominator
                }
            }
            output
        }

        var reconstructed = fusedLevels.last()
        for (level in levels - 2 downTo 0) {
            val width = pyramidWidth(input.width, level)
            val height = pyramidHeight(input.height, level)
            val expanded = expand(reconstructed, pyramidWidth(input.width, level + 1),
                pyramidHeight(input.height, level + 1), width, height)
            val output = FloatArray(width * height * CHANNELS)
            val laplacian = fusedLevels[level]
            for (i in output.indices) output[i] = (expanded[i] + laplacian[i]).coerceIn(0f, 1f)
            reconstructed = output
        }
        return LinearRgbFrame(input.width, input.height, reconstructed)
    }

    private fun applyExposure(input: LinearRgbFrame, ev: Float): FloatArray {
        val gain = 2f.pow(ev)
        val output = FloatArray(input.pixels.size)
        for (i in input.pixels.indices) {
            val exposed = input.pixels[i] * gain
            output[i] = (exposed / (1f + exposed)).coerceIn(0f, 1f)
        }
        return output
    }

    private fun mertensWeights(image: FloatArray): FloatArray {
        val pixelCount = image.size / CHANNELS
        val weights = FloatArray(pixelCount)
        for (pixel in 0 until pixelCount) {
            val base = pixel * CHANNELS
            val r = image[base]
            val g = image[base + 1]
            val b = image[base + 2]
            val luminance = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val saturation = sqrt(((r - g) * (r - g) + (g - b) * (g - b) +
                (b - r) * (b - r)) / 3f)
            val neighbor = if (pixelCount <= 1) luminance else {
                val next = minOf(pixel + 1, pixelCount - 1) * CHANNELS
                abs(luminance - (0.2126f * image[next] + 0.7152f * image[next + 1] +
                    0.0722f * image[next + 2]))
            }
            val wellExposed = exp(-0.5f * ((luminance - 0.5f) / 0.20f).pow(2f))
            weights[pixel] = max(1.0e-4f, (neighbor + 1.0e-3f) *
                (saturation + 1.0e-3f) * (wellExposed + 1.0e-3f))
        }
        return weights
    }

    private fun pyramidLevels(width: Int, height: Int): Int {
        var levels = 1
        var currentWidth = width
        var currentHeight = height
        while (levels < MAX_LEVELS && minOf(currentWidth, currentHeight) >= 16) {
            currentWidth = (currentWidth + 1) / 2
            currentHeight = (currentHeight + 1) / 2
            levels++
        }
        return levels
    }

    private fun pyramidWidth(width: Int, level: Int): Int =
        (width + (1 shl level) - 1) / (1 shl level)

    private fun pyramidHeight(height: Int, level: Int): Int =
        (height + (1 shl level) - 1) / (1 shl level)

    private fun buildGaussianPyramid(image: FloatArray, levels: Int, width: Int, height: Int): List<FloatArray> {
        val pyramid = ArrayList<FloatArray>(levels)
        var current = image
        var currentWidth = width
        var currentHeight = height
        pyramid += current
        repeat(levels - 1) {
            current = reduce(current, currentWidth, currentHeight)
            currentWidth = (currentWidth + 1) / 2
            currentHeight = (currentHeight + 1) / 2
            pyramid += current
        }
        return pyramid
    }

    private fun buildLaplacianPyramid(image: FloatArray, levels: Int, width: Int,
                                      height: Int): List<FloatArray> {
        val gaussian = buildGaussianPyramid(image, levels, width, height)
        val laplacian = ArrayList<FloatArray>(levels)
        for (level in 0 until levels - 1) {
            val currentWidth = pyramidWidth(width, level)
            val currentHeight = pyramidHeight(height, level)
            val expanded = expand(
                gaussian[level + 1],
                pyramidWidth(width, level + 1),
                pyramidHeight(height, level + 1),
                currentWidth,
                currentHeight,
            )
            val current = gaussian[level]
            val detail = FloatArray(current.size)
            for (i in detail.indices) detail[i] = current[i] - expanded[i]
            laplacian += detail
        }
        laplacian += gaussian.last()
        return laplacian
    }

    private fun buildWeightPyramid(weights: FloatArray, levels: Int, width: Int, height: Int): List<FloatArray> {
        val pyramid = ArrayList<FloatArray>(levels)
        var current = weights
        var currentWidth = width
        var currentHeight = height
        pyramid += current
        repeat(levels - 1) {
            current = reduceWeight(current, currentWidth, currentHeight)
            currentWidth = (currentWidth + 1) / 2
            currentHeight = (currentHeight + 1) / 2
            pyramid += current
        }
        return pyramid
    }

    private fun reduce(image: FloatArray, width: Int, height: Int): FloatArray {
        val outWidth = (width + 1) / 2
        val outHeight = (height + 1) / 2
        val output = FloatArray(outWidth * outHeight * CHANNELS)
        for (y in 0 until outHeight) for (x in 0 until outWidth) {
            for (channel in 0 until CHANNELS) {
                var sum = 0f
                var count = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val sx = minOf(width - 1, x * 2 + dx)
                    val sy = minOf(height - 1, y * 2 + dy)
                    sum += image[(sy * width + sx) * CHANNELS + channel]
                    count++
                }
                output[(y * outWidth + x) * CHANNELS + channel] = sum / count
            }
        }
        return output
    }

    private fun reduceWeight(weights: FloatArray, width: Int, height: Int): FloatArray {
        val outWidth = (width + 1) / 2
        val outHeight = (height + 1) / 2
        val output = FloatArray(outWidth * outHeight)
        for (y in 0 until outHeight) for (x in 0 until outWidth) {
            var sum = 0f
            for (dy in 0..1) for (dx in 0..1) {
                sum += weights[minOf(height - 1, y * 2 + dy) * width + minOf(width - 1, x * 2 + dx)]
            }
            output[y * outWidth + x] = sum / 4f
        }
        return output
    }

    private fun expand(image: FloatArray, sourceWidth: Int, sourceHeight: Int,
                       targetWidth: Int, targetHeight: Int): FloatArray {
        val output = FloatArray(targetWidth * targetHeight * CHANNELS)
        for (y in 0 until targetHeight) for (x in 0 until targetWidth) {
            val sx = minOf(sourceWidth - 1, x / 2)
            val sy = minOf(sourceHeight - 1, y / 2)
            val source = (sy * sourceWidth + sx) * CHANNELS
            val target = (y * targetWidth + x) * CHANNELS
            for (channel in 0 until CHANNELS) output[target + channel] = image[source + channel]
        }
        return output
    }
}
