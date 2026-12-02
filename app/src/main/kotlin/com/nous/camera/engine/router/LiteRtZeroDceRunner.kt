package com.nous.camera.engine.router

import android.content.Context
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * 8 spatial Zero-DCE curve parameter maps A_1..A_8 produced at proxy resolution (<= 384p).
 */
data class CurveParameterMaps(
    val width: Int,
    val height: Int,
    val maps: Array<FloatArray>,
    val activeAccelerator: String,
    val inferenceDurationMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CurveParameterMaps) return false
        return width == other.width &&
            height == other.height &&
            maps.contentDeepEquals(other.maps) &&
            activeAccelerator == other.activeAccelerator &&
            inferenceDurationMs == other.inferenceDurationMs
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + maps.contentDeepHashCode()
        result = 31 * result + activeAccelerator.hashCode()
        result = 31 * result + inferenceDurationMs.hashCode()
        return result
    }
}

/**
 * Pure analytical multi-scale Self-Calibrated Illumination (SCI) + Zero-DCE curve map
 * estimator used when no .tflite asset is bundled or if device delegate initialization fails.
 */
object SciAnalyticalCurveEstimator {

    const val CURVE_ITERATIONS = 8

    fun estimate(
        proxyArgb: IntArray,
        width: Int,
        height: Int,
        strength: Float,
        isOverexposed: Boolean,
    ): Array<FloatArray> {
        val total = width * height
        val luma = FloatArray(total)
        val maxChannel = FloatArray(total)

        for (i in 0 until total) {
            val px = proxyArgb[i]
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            luma[i] = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
            maxChannel[i] = max(r, max(g, b)).coerceIn(0f, 1f)
        }

        val minDim = min(width, height)
        val fineRadius = max(3, minDim / 36)
        val coarseRadius = max(10, minDim / 10)

        val fineIllum = boxBlur2D(maxChannel, width, height, fineRadius)
        val coarseIllum = boxBlur2D(maxChannel, width, height, coarseRadius)

        val baseAlpha = FloatArray(total)
        val clampedStrength = strength.coerceIn(0f, 1f)

        for (i in 0 until total) {
            val illum = (0.55f * coarseIllum[i] + 0.45f * fineIllum[i]).coerceIn(0.01f, 0.99f)
            val rawA = if (!isOverexposed) {
                // Lift dark and midtone regions while tapering smoothly near highlights.
                val deficit = ((0.56f - illum) / 0.56f).coerceIn(0f, 1f)
                val highlightGuard = (1f - illum * illum).coerceIn(0.05f, 1f)
                val gain = (0.14f + 0.82f * deficit) * highlightGuard * clampedStrength
                gain.coerceIn(0f, 0.95f)
            } else {
                // Compress bright regions smoothly without crushing shadows.
                val excess = ((illum - 0.50f) / 0.50f).coerceIn(0f, 1f)
                val compression = -(0.12f + 0.72f * excess) * clampedStrength
                compression.coerceIn(-0.90f, 0f)
            }
            baseAlpha[i] = rawA
        }

        // Smooth the alpha map slightly so curve transitions across edges never halo.
        val smoothBase = boxBlur2D(baseAlpha, width, height, max(2, fineRadius / 2))

        // Distribute across 8 Zero-DCE quadratic stages with progressive taper.
        val weights = floatArrayOf(1.18f, 1.12f, 1.06f, 1.00f, 0.96f, 0.92f, 0.88f, 0.84f)
        return Array(CURVE_ITERATIONS) { iter ->
            val w = weights[iter] * 0.52f
            FloatArray(total) { idx ->
                (smoothBase[idx] * w).coerceIn(-0.95f, 0.95f)
            }
        }
    }

    internal fun boxBlur2D(src: FloatArray, width: Int, height: Int, radius: Int): FloatArray {
        if (radius <= 0 || width <= 2 || height <= 2) return src.copyOf()
        val temp = FloatArray(src.size)
        val dst = FloatArray(src.size)
        val window = radius * 2 + 1

        // Horizontal pass
        for (y in 0 until height) {
            val row = y * width
            var sum = 0f
            for (k in -radius..radius) {
                sum += src[row + k.coerceIn(0, width - 1)]
            }
            for (x in 0 until width) {
                temp[row + x] = sum / window
                val removeIdx = (x - radius).coerceIn(0, width - 1)
                val addIdx = (x + radius + 1).coerceIn(0, width - 1)
                sum += src[row + addIdx] - src[row + removeIdx]
            }
        }

        // Vertical pass
        for (x in 0 until width) {
            var sum = 0f
            for (k in -radius..radius) {
                sum += temp[k.coerceIn(0, height - 1) * width + x]
            }
            for (y in 0 until height) {
                dst[y * width + x] = sum / window
                val removeY = (y - radius).coerceIn(0, height - 1)
                val addY = (y + radius + 1).coerceIn(0, height - 1)
                sum += temp[addY * width + x] - temp[removeY * width + x]
            }
        }
        return dst
    }
}

/**
 * Single-thread-confined LiteRT 2.3.0 CompiledModel runner for Zero-DCE++ curve estimation,
 * with automatic fallback to [SciAnalyticalCurveEstimator] when no .tflite model is bundled
 * or when hardware initialization fails.
 */
class LiteRtZeroDceRunner(
    private val context: Context,
) : AutoCloseable {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nous-litert-zero-dce").apply { isDaemon = true }
    }
    private val liteRtDispatcher = executor.asCoroutineDispatcher()
    private val closed = AtomicBoolean(false)

    private var environment: Environment? = null
    private var compiledModel: CompiledModel? = null
    private val inputBuffers = mutableListOf<TensorBuffer>()
    private val outputBuffers = mutableListOf<TensorBuffer>()
    private var initialized = false
    private var usingLiteRt = false
    private var activeAcceleratorLabel = ACCELERATOR_SCI_CPU

    suspend fun estimateCurveMaps(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
        strength: Float,
        isOverexposed: Boolean,
    ): CurveParameterMaps = withContext(liteRtDispatcher) {
        ensureInitializedOnSingleThread()

        if (usingLiteRt && !isOverexposed) {
            val liteRtResult = runCatching {
                runLiteRtInference(proxyArgb, proxyWidth, proxyHeight, strength)
            }.getOrNull()
            if (liteRtResult != null) {
                return@withContext liteRtResult
            }
        }

        val startMs = SystemClock.elapsedRealtime()
        val maps = SciAnalyticalCurveEstimator.estimate(
            proxyArgb = proxyArgb,
            width = proxyWidth,
            height = proxyHeight,
            strength = strength,
            isOverexposed = isOverexposed,
        )
        val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        CurveParameterMaps(
            width = proxyWidth,
            height = proxyHeight,
            maps = maps,
            activeAccelerator = activeAcceleratorLabel,
            inferenceDurationMs = elapsedMs,
        )
    }

    fun currentAcceleratorLabel(): String = activeAcceleratorLabel

    private fun ensureInitializedOnSingleThread() {
        if (initialized || closed.get()) return
        initialized = true

        if (!hasAsset(MODEL_ASSET_PATH)) {
            usingLiteRt = false
            activeAcceleratorLabel = ACCELERATOR_SCI_CPU
            return
        }

        try {
            val env = Environment.create()
            environment = env
            val options = CompiledModel.Options(Accelerator.GPU, Accelerator.CPU)
            val model = CompiledModel.create(
                context.assets,
                MODEL_ASSET_PATH,
                options,
                env,
            )
            compiledModel = model

            try {
                inputBuffers += model.createInputBuffers()
                outputBuffers += model.createOutputBuffers()
                if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) {
                    throw IllegalStateException("LiteRT model produced empty tensor buffers")
                }
                // Warm-up run: measure model.run() + readFloat() together as required.
                inputBuffers[0].writeFloat(FloatArray(LITERT_INPUT_FLOATS))
                model.run(inputBuffers, outputBuffers)
                outputBuffers[0].readFloat()

                usingLiteRt = true
                activeAcceleratorLabel = ACCELERATOR_LITERT_GPU_CPU
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                closeLiteRtHandles()
                usingLiteRt = false
                activeAcceleratorLabel = ACCELERATOR_SCI_CPU
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            closeLiteRtHandles()
            usingLiteRt = false
            activeAcceleratorLabel = ACCELERATOR_SCI_CPU
        }
    }

    private fun runLiteRtInference(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
        strength: Float,
    ): CurveParameterMaps? {
        val model = compiledModel ?: return null
        if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) return null

        val inputFloats = prepareRgbInput384(proxyArgb, proxyWidth, proxyHeight)
        val startMs = SystemClock.elapsedRealtime()
        inputBuffers[0].writeFloat(inputFloats)
        model.run(inputBuffers, outputBuffers)
        // Always include output buffer readFloat() in measured GPU/CPU latency.
        val rawOutput = outputBuffers[0].readFloat()
        val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)

        val maps = extractEightCurveMaps(rawOutput, strength) ?: return null
        return CurveParameterMaps(
            width = LITERT_SIZE,
            height = LITERT_SIZE,
            maps = maps,
            activeAccelerator = activeAcceleratorLabel,
            inferenceDurationMs = elapsedMs,
        )
    }

    private fun prepareRgbInput384(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
    ): FloatArray {
        val out = FloatArray(LITERT_INPUT_FLOATS)
        var dstIdx = 0
        for (y in 0 until LITERT_SIZE) {
            val srcY = ((y.toFloat() / LITERT_SIZE) * proxyHeight).toInt()
                .coerceIn(0, proxyHeight - 1)
            val rowOffset = srcY * proxyWidth
            for (x in 0 until LITERT_SIZE) {
                val srcX = ((x.toFloat() / LITERT_SIZE) * proxyWidth).toInt()
                    .coerceIn(0, proxyWidth - 1)
                val px = proxyArgb[rowOffset + srcX]
                out[dstIdx++] = ((px ushr 16) and 0xFF) / 255f
                out[dstIdx++] = ((px ushr 8) and 0xFF) / 255f
                out[dstIdx++] = (px and 0xFF) / 255f
            }
        }
        return out
    }

    private fun extractEightCurveMaps(rawOutput: FloatArray, strength: Float): Array<FloatArray>? {
        val pixelCount = LITERT_SIZE * LITERT_SIZE
        val clampedStrength = strength.coerceIn(0f, 1f)
        return when (rawOutput.size) {
            pixelCount * 8 -> {
                Array(8) { iter ->
                    FloatArray(pixelCount) { idx ->
                        (rawOutput[idx * 8 + iter] * clampedStrength).coerceIn(-1f, 1f)
                    }
                }
            }
            pixelCount * 24 -> {
                Array(8) { iter ->
                    val baseCh = iter * 3
                    FloatArray(pixelCount) { idx ->
                        val offset = idx * 24 + baseCh
                        val meanRgbA = (rawOutput[offset] + rawOutput[offset + 1] + rawOutput[offset + 2]) / 3f
                        (meanRgbA * clampedStrength).coerceIn(-1f, 1f)
                    }
                }
            }
            else -> null
        }
    }

    private fun hasAsset(path: String): Boolean {
        return runCatching {
            context.assets.open(path).use { true }
        }.getOrDefault(false)
    }

    private fun closeLiteRtHandles() {
        (inputBuffers + outputBuffers).forEach { buffer ->
            runCatching { buffer.close() }
        }
        inputBuffers.clear()
        outputBuffers.clear()
        runCatching { compiledModel?.close() }
        compiledModel = null
        runCatching { environment?.close() }
        environment = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val cleanupFuture = runCatching {
            executor.submit { closeLiteRtHandles() }
        }.getOrNull()
        runCatching { cleanupFuture?.get(2, TimeUnit.SECONDS) }
        runCatching { liteRtDispatcher.close() }
        executor.shutdown()
    }

    companion object {
        const val MODEL_ASSET_PATH = "models/zero_dce.tflite"
        const val LITERT_SIZE = 384
        const val LITERT_INPUT_FLOATS = LITERT_SIZE * LITERT_SIZE * 3
        const val ACCELERATOR_LITERT_GPU_CPU = "LiteRT 2.3.0 GPU/CPU"
        const val ACCELERATOR_SCI_CPU = "Motor de Curvas SCI/Zero-DCE Nativo (CPU)"
    }
}
