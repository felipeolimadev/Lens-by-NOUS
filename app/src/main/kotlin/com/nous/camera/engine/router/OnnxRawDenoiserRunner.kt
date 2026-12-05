package com.nous.camera.engine.router

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.nous.camera.engine.raw.LinearRgbFrame
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * NAFNet-SIDD-width32 runner with real 512x512 edge-padded tiles.
 *
 * The model is evaluated on NCHW float32 tiles. A single input buffer, a
 * single output buffer, the full-frame accumulator and the weight plane are
 * reused for the complete pass. A null result is the router fallback signal.
 */
class OnnxRawDenoiserRunner(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-nafnet-denoiser").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null
    private val inferenceThread = AtomicReference<Thread?>()
    @Volatile private var closed = false

    fun isAvailable(): Boolean = runCatching { resolveModelPath() != null }.getOrDefault(false)

    /** Denoises a linear RGB frame, or returns null to preserve the input. */
    suspend fun denoise(frame: LinearRgbFrame): LinearRgbFrame? =
        withContext(inferenceDispatcher) {
            inferenceThread.compareAndSet(null, Thread.currentThread())
            currentCoroutineContext().ensureActive()
            val pixelCount = frame.width.toLong() * frame.height.toLong()
            if (workingSetBytes(pixelCount) > MAX_WORKING_BYTES) return@withContext null
            val path = runCatching { resolveModelPath() }.getOrNull() ?: return@withContext null
            val activeSession = getOrCreateSession(path) ?: return@withContext null
            if (!hasExpectedContract(activeSession)) return@withContext null

            val accumulator = FloatArray(frame.pixels.size)
            val weights = FloatArray(frame.width * frame.height)
            val tileInput = FloatArray(TILE_FLOATS)
            val tileOutput = FloatArray(TILE_FLOATS)
            try {
                for (top in NafTiling.positions(frame.height)) {
                    for (left in NafTiling.positions(frame.width)) {
                        currentCoroutineContext().ensureActive()
                        fillEdgePaddedTile(frame, left, top, tileInput)
                        if (!runTile(activeSession, tileInput, tileOutput)) return@withContext null
                        currentCoroutineContext().ensureActive()
                        stitchTile(frame, left, top, tileOutput, accumulator, weights)
                    }
                }
                currentCoroutineContext().ensureActive()
                val output = NafStitching.normalizeInPlace(accumulator, weights) ?: return@withContext null
                LinearRgbFrame(frame.width, frame.height, output)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        }

    private fun runTile(activeSession: OrtSession, input: FloatArray, output: FloatArray): Boolean {
        return try {
            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(input),
                longArrayOf(1L, CHANNELS.toLong(), TILE_SIDE.toLong(), TILE_SIDE.toLong()),
            ).use { tensor ->
                activeSession.run(mapOf(NAF_INPUT_NAME to tensor)).use { results ->
                    val values = flattenNafFloatValue(results.get(0))
                    if (values.size != TILE_FLOATS || values.any { !it.isFinite() }) return false
                    values.copyInto(output)
                    true
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            false
        }
    }

    private fun fillEdgePaddedTile(frame: LinearRgbFrame, left: Int, top: Int, destination: FloatArray) {
        val plane = TILE_SIDE * TILE_SIDE
        for (y in 0 until TILE_SIDE) {
            val sourceY = (top + y).coerceIn(0, frame.height - 1)
            for (x in 0 until TILE_SIDE) {
                val sourceX = (left + x).coerceIn(0, frame.width - 1)
                val source = (sourceY * frame.width + sourceX) * CHANNELS
                val target = y * TILE_SIDE + x
                destination[target] = frame.pixels[source]
                destination[plane + target] = frame.pixels[source + 1]
                destination[2 * plane + target] = frame.pixels[source + 2]
            }
        }
    }

    private fun stitchTile(
        frame: LinearRgbFrame,
        left: Int,
        top: Int,
        tile: FloatArray,
        accumulator: FloatArray,
        weights: FloatArray,
    ) {
        NafStitching.accumulateTile(frame.width, frame.height, left, top, tile, accumulator, weights)
    }

    private fun hasExpectedContract(activeSession: OrtSession): Boolean {
        if (activeSession.inputNames.singleOrNull() != NAF_INPUT_NAME ||
            activeSession.outputNames.singleOrNull() != NAF_OUTPUT_NAME
        ) return false
        if (activeSession.inputNames.singleOrNull() != "input" ||
            activeSession.outputNames.singleOrNull() != "output"
        ) return false
        val input = activeSession.inputInfo.values.singleOrNull()?.info as? TensorInfo ?: return false
        val output = activeSession.outputInfo.values.singleOrNull()?.info as? TensorInfo ?: return false
        if (input.type != OnnxJavaType.FLOAT || output.type != OnnxJavaType.FLOAT) return false
        return hasNchwImageShape(input.shape) && hasNchwImageShape(output.shape)
    }

    private fun hasNchwImageShape(shape: LongArray): Boolean {
        if (shape.size != 4 || !validBatchDimension(shape[0]) || shape[1] != CHANNELS.toLong()) return false
        return validSpatialDimension(shape[2]) && validSpatialDimension(shape[3])
    }

    private fun validBatchDimension(value: Long): Boolean = value == -1L || value == 1L

    private fun validSpatialDimension(value: Long): Boolean =
        value == -1L || (value > 0L && value % PADDING_MULTIPLE == 0L)

    private fun getOrCreateSession(path: String): OrtSession? {
        if (loadedPath == path) return session
        runCatching { session?.close() }
        session = null
        loadedPath = null
        return try {
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(1)
                options.setInterOpNumThreads(1)
                options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                environment.createSession(path, options).also {
                    session = it
                    loadedPath = path
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun invalidateLoadedModel() {
        if (closed) return
        val close = {
            runCatching { session?.close() }
            session = null
            loadedPath = null
        }
        if (Thread.currentThread() === inferenceThread.get()) close()
        else runCatching { runBlocking(inferenceDispatcher) { close() } }
    }

    override fun close() {
        if (closed) return
        runCatching { invalidateLoadedModel() }
        closed = true
        inferenceDispatcher.close()
    }

    companion object {
        const val TILE_SIDE = 512
        const val OVERLAP = 32
        const val PADDING_MULTIPLE = 16
        const val MAX_WORKING_BYTES = 256L * 1024L * 1024L
        const val NAF_INPUT_NAME = "input"
        const val NAF_OUTPUT_NAME = "output"
        private const val CHANNELS = 3
        private const val TILE_FLOATS = CHANNELS * TILE_SIDE * TILE_SIDE

        fun workingSetBytes(pixelCount: Long): Long =
            pixelCount * (CHANNELS * Float.SIZE_BYTES + Float.SIZE_BYTES) +
                2L * TILE_FLOATS * Float.SIZE_BYTES
    }
}

internal object NafTiling {
    fun positions(length: Int): List<Int> {
        require(length > 0)
        if (length <= OnnxRawDenoiserRunner.TILE_SIDE) return listOf(0)
        val last = length - OnnxRawDenoiserRunner.TILE_SIDE
        val positions = ArrayList<Int>()
        var start = 0
        while (true) {
            positions += start
            if (start == last) break
            start = minOf(start + OnnxRawDenoiserRunner.TILE_SIDE - OnnxRawDenoiserRunner.OVERLAP, last)
        }
        return positions
    }

    fun featherWeight(localX: Int, localY: Int, left: Int, top: Int, width: Int, height: Int): Float {
        val horizontal = oneDimensionalWeight(
            local = localX,
            global = left + localX,
            total = width,
        )
        val vertical = oneDimensionalWeight(
            local = localY,
            global = top + localY,
            total = height,
        )
        return max(horizontal * vertical, 1.0e-4f)
    }

    private fun oneDimensionalWeight(local: Int, global: Int, total: Int): Float {
        val tile = OnnxRawDenoiserRunner.TILE_SIDE
        val overlap = OnnxRawDenoiserRunner.OVERLAP
        val leftRamp = if (global > 0 && local < overlap) (local + 1f) / (overlap + 1f) else 1f
        val rightRamp = if (global + 1 < total && local >= tile - overlap) (tile - local).toFloat() / (overlap + 1f) else 1f
        return minOf(leftRamp, rightRamp).coerceIn(1.0e-4f, 1f)
    }
}

internal object NafStitching {
    fun accumulateTile(
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        tile: FloatArray,
        accumulator: FloatArray,
        weights: FloatArray,
    ) {
        val plane = OnnxRawDenoiserRunner.TILE_SIDE * OnnxRawDenoiserRunner.TILE_SIDE
        require(tile.size == 3 * plane)
        require(accumulator.size == width * height * 3)
        require(weights.size == width * height)
        val endX = minOf(left + OnnxRawDenoiserRunner.TILE_SIDE, width)
        val endY = minOf(top + OnnxRawDenoiserRunner.TILE_SIDE, height)
        for (y in top until endY) {
            val localY = y - top
            for (x in left until endX) {
                val localX = x - left
                val weight = NafTiling.featherWeight(localX, localY, left, top, width, height)
                val framePixel = y * width + x
                val frameBase = framePixel * 3
                val tileIndex = localY * OnnxRawDenoiserRunner.TILE_SIDE + localX
                accumulator[frameBase] += tile[tileIndex] * weight
                accumulator[frameBase + 1] += tile[plane + tileIndex] * weight
                accumulator[frameBase + 2] += tile[2 * plane + tileIndex] * weight
                weights[framePixel] += weight
            }
        }
    }

    fun normalizeInPlace(accumulator: FloatArray, weights: FloatArray): FloatArray? {
        if (accumulator.size != weights.size * 3) return null
        for (pixel in weights.indices) {
            val weight = weights[pixel]
            if (!weight.isFinite() || weight <= 0f) return null
            val base = pixel * 3
            for (channel in 0 until 3) {
                val value = accumulator[base + channel] / weight
                if (!value.isFinite()) return null
                accumulator[base + channel] = value.coerceIn(0f, 1f)
            }
        }
        return accumulator
    }

    fun normalize(accumulator: FloatArray, weights: FloatArray): FloatArray? =
        normalizeInPlace(accumulator, weights)
}

private fun flattenNafFloatValue(value: OnnxValue?): FloatArray = when (val raw = value?.value) {
    is FloatArray -> raw
    is Array<*> -> raw.flatMap { flattenNafAnyValue(it).asList() }.toFloatArray()
    is List<*> -> raw.flatMap { flattenNafAnyValue(it).asList() }.toFloatArray()
    else -> FloatArray(0)
}

private fun flattenNafAnyValue(value: Any?): FloatArray = when (value) {
    is FloatArray -> value
    is Array<*> -> value.flatMap { flattenNafAnyValue(it).asList() }.toFloatArray()
    is List<*> -> value.flatMap { flattenNafAnyValue(it).asList() }.toFloatArray()
    is Number -> floatArrayOf(value.toFloat())
    else -> FloatArray(0)
}
