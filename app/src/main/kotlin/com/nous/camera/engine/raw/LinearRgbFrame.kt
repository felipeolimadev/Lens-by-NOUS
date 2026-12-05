package com.nous.camera.engine.raw

import kotlin.math.max

/** Linear RGB output of the RAW Bayer demosaic, before display tone mapping. */
data class LinearRgbFrame(
    val width: Int,
    val height: Int,
    val pixels: FloatArray,
) {
    init {
        require(width > 0 && height > 0)
        require(pixels.size == width * height * CHANNELS)
        require(pixels.all(Float::isFinite))
    }

    fun channel(x: Int, y: Int, channel: Int): Float {
        require(x in 0 until width && y in 0 until height && channel in 0 until CHANNELS)
        return pixels[(y * width + x) * CHANNELS + channel]
    }

    /** Applies the camera color gains and matrix while retaining linear headroom. */
    fun applyAwbAndCcm(
        awb: AwbGains = AwbGains.IDENTITY,
        ccm: ColorCorrectionMatrix = ColorCorrectionMatrix.IDENTITY,
    ): LinearRgbFrame {
        val output = FloatArray(pixels.size)
        for (index in pixels.indices step CHANNELS) {
            val r = pixels[index] * awb.red
            val g = pixels[index + 1] * awb.green
            val b = pixels[index + 2] * awb.blue
            output[index] = max(0f, ccm.values[0] * r + ccm.values[1] * g + ccm.values[2] * b)
            output[index + 1] = max(0f, ccm.values[3] * r + ccm.values[4] * g + ccm.values[5] * b)
            output[index + 2] = max(0f, ccm.values[6] * r + ccm.values[7] * g + ccm.values[8] * b)
        }
        return LinearRgbFrame(width, height, output)
    }

    companion object {
        const val CHANNELS = 3

        fun fromLinearRaw(raw: HdrPlusBurstMerger.LinearRawFrame): LinearRgbFrame {
            require(raw.width % 2 == 0 && raw.height % 2 == 0)
            val output = FloatArray(raw.width * raw.height * CHANNELS)
            val offsets = cfaPositions(raw.cfaArrangement)
            for (y in 0 until raw.height) {
                for (x in 0 until raw.width) {
                    val red = bilinearPlane(raw, 0, offsets[0], x, y)
                    val greenTop = bilinearPlane(raw, 1, offsets[1], x, y)
                    val greenBottom = bilinearPlane(raw, 2, offsets[2], x, y)
                    val blue = bilinearPlane(raw, 3, offsets[3], x, y)
                    val index = (y * raw.width + x) * CHANNELS
                    output[index] = red
                    output[index + 1] = (greenTop + greenBottom) * 0.5f
                    output[index + 2] = blue
                }
            }
            return LinearRgbFrame(raw.width, raw.height, output)
        }

        private fun cfaPositions(cfa: Int): Array<Pair<Int, Int>> = when (cfa) {
            0 -> arrayOf(0 to 0, 0 to 1, 1 to 0, 1 to 1)
            1 -> arrayOf(0 to 1, 0 to 0, 1 to 1, 1 to 0)
            2 -> arrayOf(1 to 0, 1 to 1, 0 to 0, 0 to 1)
            3 -> arrayOf(1 to 1, 1 to 0, 0 to 1, 0 to 0)
            else -> error("Unsupported CFA arrangement: $cfa")
        }

        private fun bilinearPlane(
            raw: HdrPlusBurstMerger.LinearRawFrame,
            plane: Int,
            offset: Pair<Int, Int>,
            x: Int,
            y: Int,
        ): Float {
            val planeWidth = raw.width / 2
            val planeHeight = raw.height / 2
            val sourceX = (x - offset.second) * 0.5f
            val sourceY = (y - offset.first) * 0.5f
            val x0 = sourceX.toInt().coerceIn(0, planeWidth - 1)
            val y0 = sourceY.toInt().coerceIn(0, planeHeight - 1)
            val x1 = (x0 + 1).coerceAtMost(planeWidth - 1)
            val y1 = (y0 + 1).coerceAtMost(planeHeight - 1)
            val tx = (sourceX - sourceX.toInt()).coerceIn(0f, 1f)
            val ty = (sourceY - sourceY.toInt()).coerceIn(0f, 1f)
            fun sample(px: Int, py: Int): Float = raw.unsignedSample(plane, px, py) / 65535f
            val top = sample(x0, y0) + tx * (sample(x1, y0) - sample(x0, y0))
            val bottom = sample(x0, y1) + tx * (sample(x1, y1) - sample(x0, y1))
            return (top + ty * (bottom - top)).coerceAtLeast(0f)
        }
    }
}

data class AwbGains(val red: Float, val green: Float, val blue: Float) {
    init {
        require(red.isFinite() && green.isFinite() && blue.isFinite())
        require(red >= 0f && green >= 0f && blue >= 0f)
    }

    companion object {
        val IDENTITY = AwbGains(1f, 1f, 1f)
    }
}

data class ColorCorrectionMatrix(val values: FloatArray) {
    init {
        require(values.size == 9)
        require(values.all(Float::isFinite))
    }

    companion object {
        val IDENTITY = ColorCorrectionMatrix(
            floatArrayOf(
                1f, 0f, 0f,
                0f, 1f, 0f,
                0f, 0f, 1f,
            ),
        )
    }
}
