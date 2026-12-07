package com.nous.camera.engine.restoration

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Color
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Compact, local Real-ESRGAN crop restorer. One 128x128 crop is inferred per call;
 * the 4x result is recomposed only inside that crop at the source dimensions.
 */
class OnnxRealEsrganRestoration(
    private val resolveModelPath: () -> String?,
) : LocalImageRestoration, Closeable {

    private val dispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-local-restoration").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null
    @Volatile private var closed = false

    override suspend fun restore(bitmap: Bitmap, strength: Float): RestorationResult? =
        withContext(dispatcher) {
            if (closed || bitmap.isRecycled || strength <= 0f) return@withContext null
            val requestedStrength = strength.coerceIn(0f, MAX_STRENGTH)
            val path = runCatching { resolveModelPath() }.getOrNull() ?: return@withContext null
            val activeSession = getOrCreateSession(path) ?: return@withContext null
            var proxy: Bitmap? = null
            var sourceCrop: Bitmap? = null
            var modelInput: Bitmap? = null
            var modelOutput: Bitmap? = null
            var outputCrop: Bitmap? = null
            try {
                currentCoroutineContext().ensureActive()
                proxy = makeAnalysisProxy(bitmap)
                val proxyPixels = IntArray(proxy.width * proxy.height)
                proxy.getPixels(proxyPixels, 0, proxy.width, 0, 0, proxy.width, proxy.height)
                val roi = NoiseRoiSelector.choose(proxyPixels, proxy.width, proxy.height, ANALYSIS_TILE)
                    ?: return@withContext null

                val proxyScaleX = bitmap.width.toFloat() / proxy.width
                val proxyScaleY = bitmap.height.toFloat() / proxy.height
                val sourceLeft = (roi.left * proxyScaleX).roundToInt().coerceIn(0, bitmap.width - 1)
                val sourceTop = (roi.top * proxyScaleY).roundToInt().coerceIn(0, bitmap.height - 1)
                val sourceRight = ((roi.left + roi.size) * proxyScaleX).roundToInt().coerceIn(sourceLeft + 1, bitmap.width)
                val sourceBottom = ((roi.top + roi.size) * proxyScaleY).roundToInt().coerceIn(sourceTop + 1, bitmap.height)
                val sourceWidth = sourceRight - sourceLeft
                val sourceHeight = sourceBottom - sourceTop

                sourceCrop = Bitmap.createBitmap(bitmap, sourceLeft, sourceTop, sourceWidth, sourceHeight)
                modelInput = Bitmap.createScaledBitmap(sourceCrop, MODEL_INPUT_SIZE, MODEL_INPUT_SIZE, true)
                val input = bitmapToNchw(modelInput)
                val startNanos = System.nanoTime()
                val restoredNchw = infer(activeSession, input) ?: return@withContext null
                val inferenceMillis = (System.nanoTime() - startNanos) / 1_000_000L
                if (inferenceMillis > MAX_INFERENCE_MILLIS) return@withContext null
                currentCoroutineContext().ensureActive()

                modelOutput = nchwToBitmap(restoredNchw, MODEL_OUTPUT_SIZE)
                outputCrop = Bitmap.createScaledBitmap(modelOutput, sourceWidth, sourceHeight, true)
                val sourcePixels = IntArray(sourceWidth * sourceHeight)
                val candidatePixels = IntArray(sourceWidth * sourceHeight)
                sourceCrop.getPixels(sourcePixels, 0, sourceWidth, 0, 0, sourceWidth, sourceHeight)
                outputCrop.getPixels(candidatePixels, 0, sourceWidth, 0, 0, sourceWidth, sourceHeight)
                val composed = RestorationComposer.compose(
                    source = sourcePixels,
                    candidate = candidatePixels,
                    width = sourceWidth,
                    height = sourceHeight,
                    requestedStrength = requestedStrength,
                ) ?: return@withContext null

                val result = bitmap.copy(Bitmap.Config.ARGB_8888, true)
                result.setPixels(composed.pixels, 0, sourceWidth, sourceLeft, sourceTop, sourceWidth, sourceHeight)
                RestorationResult(
                    bitmap = result,
                    modelId = MODEL_ID,
                    region = RestorationRegion(
                        left = roi.left.toFloat() / proxy.width,
                        top = roi.top.toFloat() / proxy.height,
                        right = (roi.left + roi.size).toFloat() / proxy.width,
                        bottom = (roi.top + roi.size).toFloat() / proxy.height,
                    ),
                    appliedStrength = requestedStrength,
                    noiseScore = roi.score,
                    inferenceMillis = inferenceMillis,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            } finally {
                recycleIfOwned(bitmap, outputCrop, sourceCrop, modelInput, modelOutput, proxy)
            }
        }

    private fun makeAnalysisProxy(bitmap: Bitmap): Bitmap {
        val scale = min(1f, ANALYSIS_MAX_SIDE.toFloat() / max(bitmap.width, bitmap.height))
        val width = max(ANALYSIS_TILE, (bitmap.width * scale).roundToInt())
        val height = max(ANALYSIS_TILE, (bitmap.height * scale).roundToInt())
        return if (bitmap.width == width && bitmap.height == height) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            Bitmap.createScaledBitmap(bitmap, width, height, true)
        }
    }

    private fun bitmapToNchw(bitmap: Bitmap): FloatArray {
        val pixels = IntArray(MODEL_INPUT_SIZE * MODEL_INPUT_SIZE)
        bitmap.getPixels(pixels, 0, MODEL_INPUT_SIZE, 0, 0, MODEL_INPUT_SIZE, MODEL_INPUT_SIZE)
        val planeSize = pixels.size
        val input = FloatArray(planeSize * 3)
        for (index in pixels.indices) {
            val pixel = pixels[index]
            input[index] = Color.red(pixel) / 255f
            input[planeSize + index] = Color.green(pixel) / 255f
            input[planeSize * 2 + index] = Color.blue(pixel) / 255f
        }
        return input
    }

    private fun infer(activeSession: OrtSession, input: FloatArray): FloatArray? {
        return OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(input),
            longArrayOf(1, 3, MODEL_INPUT_SIZE.toLong(), MODEL_INPUT_SIZE.toLong()),
        ).use inputUse@ { inputTensor ->
            activeSession.run(mapOf(INPUT_NAME to inputTensor)).use outputUse@ { outputs ->
                if (outputs.size() != 1) return@outputUse null
                flattenFloatTensor(outputs[0].value).takeIf { it.size == MODEL_OUTPUT_FLOATS }
            }
        }
    }

    private fun nchwToBitmap(data: FloatArray, side: Int): Bitmap {
        val planeSize = side * side
        val pixels = IntArray(planeSize)
        for (index in pixels.indices) {
            val red = (data[index].coerceIn(0f, 1f) * 255f).roundToInt()
            val green = (data[planeSize + index].coerceIn(0f, 1f) * 255f).roundToInt()
            val blue = (data[planeSize * 2 + index].coerceIn(0f, 1f) * 255f).roundToInt()
            pixels[index] = Color.rgb(red, green, blue)
        }
        return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }

    private fun getOrCreateSession(path: String): OrtSession? {
        if (loadedPath == path) return session
        session?.close()
        session = null
        loadedPath = null
        return try {
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(1)
                options.setInterOpNumThreads(1)
                options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                environment.createSession(path, options).also { created ->
                    if (created.inputNames.singleOrNull() != INPUT_NAME ||
                        created.outputNames.singleOrNull() != OUTPUT_NAME
                    ) {
                        created.close()
                        return null
                    }
                    session = created
                    loadedPath = path
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun close() {
        closed = true
        runCatching {
            runBlocking(dispatcher) {
                session?.close()
                session = null
                loadedPath = null
            }
        }
        dispatcher.close()
    }

    private fun recycleIfOwned(protectedBitmap: Bitmap, vararg bitmaps: Bitmap?) {
        bitmaps.filterNotNull().distinct().forEach { candidate ->
            if (candidate !== protectedBitmap && !candidate.isRecycled) candidate.recycle()
        }
    }

    companion object {
        const val MODEL_ID = "qualcomm-real-esrgan-general-x4v3"
        const val MODEL_INPUT_SIZE = 128
        const val MODEL_OUTPUT_SIZE = MODEL_INPUT_SIZE * 4
        const val ANALYSIS_TILE = MODEL_INPUT_SIZE
        const val ANALYSIS_MAX_SIDE = 512
        const val MAX_STRENGTH = 0.35f
        const val MAX_INFERENCE_MILLIS = 2_500L
        private const val INPUT_NAME = "image"
        private const val OUTPUT_NAME = "upscaled_image"
        private const val MODEL_OUTPUT_FLOATS = 3 * MODEL_OUTPUT_SIZE * MODEL_OUTPUT_SIZE
    }
}

internal data class SelectedRestorationRoi(val left: Int, val top: Int, val size: Int, val score: Float)

/** Finds one shadow/noise-dominant square without allocating a full-resolution pixel plane. */
internal object NoiseRoiSelector {
    fun choose(pixels: IntArray, width: Int, height: Int, requestedSize: Int): SelectedRestorationRoi? {
        if (width <= 0 || height <= 0 || pixels.size != width * height || requestedSize <= 0) return null
        val size = min(requestedSize, min(width, height))
        if (size < MIN_TILE_SIZE) return null
        val stride = max(size / 2, 1)
        val lefts = positions(width, size, stride)
        val tops = positions(height, size, stride)
        var best: SelectedRestorationRoi? = null
        for (top in tops) {
            for (left in lefts) {
                val score = score(pixels, width, left, top, size)
                if (score != null && (best == null || score > best.score)) {
                    best = SelectedRestorationRoi(left, top, size, score)
                }
            }
        }
        return best?.takeIf { it.score >= MIN_NOISE_SCORE }
    }

    private fun score(pixels: IntArray, width: Int, left: Int, top: Int, size: Int): Float? {
        var residualSum = 0.0
        var gradientSum = 0.0
        var luminanceSum = 0.0
        var samples = 0
        val endX = left + size - 1
        val endY = top + size - 1
        for (y in top + 1 until endY step SAMPLE_STEP) {
            for (x in left + 1 until endX step SAMPLE_STEP) {
                val center = luminance(pixels[y * width + x])
                val leftValue = luminance(pixels[y * width + x - 1])
                val rightValue = luminance(pixels[y * width + x + 1])
                val topValue = luminance(pixels[(y - 1) * width + x])
                val bottomValue = luminance(pixels[(y + 1) * width + x])
                val neighborhood = (leftValue + rightValue + topValue + bottomValue) * 0.25f
                residualSum += abs(center - neighborhood)
                gradientSum += (abs(rightValue - leftValue) + abs(bottomValue - topValue)) * 0.5f
                luminanceSum += center
                samples++
            }
        }
        if (samples == 0) return null
        val meanLuminance = luminanceSum / samples
        if (meanLuminance !in MIN_MEAN_LUMA..MAX_MEAN_LUMA) return null
        val residual = residualSum / samples
        val gradient = gradientSum / samples
        return (residual - gradient * EDGE_PENALTY).toFloat()
    }

    private fun positions(extent: Int, tile: Int, stride: Int): List<Int> {
        if (extent <= tile) return listOf(0)
        val result = mutableListOf<Int>()
        var position = 0
        while (position + tile < extent) {
            result += position
            position += stride
        }
        val last = extent - tile
        if (result.lastOrNull() != last) result += last
        return result
    }

    private fun luminance(pixel: Int): Float =
        0.2126f * ((pixel ushr 16) and 0xff) +
            0.7152f * ((pixel ushr 8) and 0xff) +
            0.0722f * (pixel and 0xff)

    private const val SAMPLE_STEP = 2
    private const val EDGE_PENALTY = 0.35f
    private const val MIN_MEAN_LUMA = 5.0
    private const val MAX_MEAN_LUMA = 248.0
    private const val MIN_NOISE_SCORE = 2.6f
    private const val MIN_TILE_SIZE = 32
}

internal data class RestorationComposition(val pixels: IntArray, val meanLumaChange: Float)

/** Luma-only, feathered blend keeps hue stable and avoids visible crop edges. */
internal object RestorationComposer {
    fun compose(
        source: IntArray,
        candidate: IntArray,
        width: Int,
        height: Int,
        requestedStrength: Float,
    ): RestorationComposition? {
        if (width <= 0 || height <= 0 || source.size != width * height || candidate.size != source.size) return null
        val strength = requestedStrength.coerceIn(0f, OnnxRealEsrganRestoration.MAX_STRENGTH)
        if (strength <= 0f) return null
        val output = IntArray(source.size)
        var changedLuma = 0.0
        var deltaCount = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                val original = source[index]
                val generated = candidate[index]
                val edgeWeight = edgeWeight(x, y, width, height)
                val delta = (luminance(generated) - luminance(original)) * strength * edgeWeight
                val r = (((original ushr 16) and 0xff) + delta).roundToInt().coerceIn(0, 255)
                val g = (((original ushr 8) and 0xff) + delta).roundToInt().coerceIn(0, 255)
                val b = ((original and 0xff) + delta).roundToInt().coerceIn(0, 255)
                output[index] = (original and -0x1000000) or (r shl 16) or (g shl 8) or b
                changedLuma += abs(delta)
                deltaCount++
            }
        }
        val meanChange = (changedLuma / deltaCount).toFloat()
        if (meanChange < MIN_MEAN_LUMA_CHANGE || meanChange > MAX_MEAN_LUMA_CHANGE) return null
        return RestorationComposition(output, meanChange)
    }

    private fun edgeWeight(x: Int, y: Int, width: Int, height: Int): Float {
        val feather = max(FEATHER_PIXELS, (min(width, height) * FEATHER_FRACTION).roundToInt())
        val edgeDistance = min(min(x, width - 1 - x), min(y, height - 1 - y))
        return (edgeDistance.toFloat() / feather).coerceIn(0f, 1f)
    }

    private fun luminance(pixel: Int): Float =
        0.2126f * ((pixel ushr 16) and 0xff) +
            0.7152f * ((pixel ushr 8) and 0xff) +
            0.0722f * (pixel and 0xff)

    private const val FEATHER_PIXELS = 12
    private const val FEATHER_FRACTION = 0.08f
    private const val MIN_MEAN_LUMA_CHANGE = 0.15f
    private const val MAX_MEAN_LUMA_CHANGE = 22f
}

private fun flattenFloatTensor(value: Any?): FloatArray = when (value) {
    is FloatArray -> value
    is Array<*> -> value.flatMap { flattenFloatTensor(it).asList() }.toFloatArray()
    is List<*> -> value.flatMap { flattenFloatTensor(it).asList() }.toFloatArray()
    else -> FloatArray(0)
}
