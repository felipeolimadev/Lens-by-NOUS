package com.nous.camera.engine.router

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.nous.camera.engine.raw.AwbGains
import com.nous.camera.engine.raw.LinearRgbFrame
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * FC4 CWP runner for the exported, fixed fold 1 model.
 *
 * The public input is an existing [LinearRgbFrame]. The runner resamples it to
 * a 256x256 linear RGB proxy and sends that proxy directly to ONNX. The export
 * already contains the official x ** (1 / 2.2) preprocessing, so this runner
 * deliberately does not apply gamma conversion a second time.
 */
class OnnxNeuralAwbRunner(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-fc4-awb").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null
    private val inferenceThread = AtomicReference<Thread?>()
    @Volatile private var closed = false

    fun isAvailable(): Boolean = runCatching { resolveModelPath() != null }.getOrDefault(false)

    /** Returns RGB gains whose green channel is exactly 1, or null for fallback. */
    suspend fun estimateGains(
        frame: LinearRgbFrame,
        cameraAwb: AwbGains? = null,
    ): AwbGains? =
        withContext(inferenceDispatcher) {
            inferenceThread.compareAndSet(null, Thread.currentThread())
            currentCoroutineContext().ensureActive()
            val cameraFallback = cameraAwb
            val path = runCatching { resolveModelPath() }.getOrNull() ?: return@withContext cameraFallback
            val activeSession = getOrCreateSession(path) ?: return@withContext cameraFallback
            if (!hasExpectedContract(activeSession)) return@withContext cameraFallback

            try {
                val input = FloatArray(PROXY_PIXELS * CHANNELS)
                Fc4Preprocessing.writeLinearNchw(frame, input)
                OnnxTensor.createTensor(
                    environment,
                    FloatBuffer.wrap(input),
                    longArrayOf(1L, CHANNELS.toLong(), PROXY_SIDE.toLong(), PROXY_SIDE.toLong()),
                ).use { tensor ->
                    currentCoroutineContext().ensureActive()
                    activeSession.run(mapOf(FC4_INPUT_NAME to tensor)).use { results ->
                        val values = flattenFc4FloatValue(results.get(0))
                        if (values.size != CHANNELS || values.any { !it.isFinite() }) {
                            return@withContext cameraFallback
                        }
                        Fc4AwbMath.gainsFromIlluminant(values) ?: cameraFallback
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                cameraFallback
            }
        }

    /** Alias kept small so native callers can use the generic estimate name. */
    suspend fun estimate(frame: LinearRgbFrame, cameraAwb: AwbGains? = null): AwbGains? =
        estimateGains(frame, cameraAwb)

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

    private fun hasExpectedContract(activeSession: OrtSession): Boolean {
        if (activeSession.inputNames.singleOrNull() != FC4_INPUT_NAME ||
            activeSession.outputNames.singleOrNull() != FC4_OUTPUT_NAME
        ) return false
        if (activeSession.inputNames.singleOrNull() != "input" ||
            activeSession.outputNames.singleOrNull() != "output"
        ) return false
        val input = activeSession.inputInfo.values.singleOrNull()?.info as? TensorInfo ?: return false
        val output = activeSession.outputInfo.values.singleOrNull()?.info as? TensorInfo ?: return false
        if (input.type != OnnxJavaType.FLOAT || output.type != OnnxJavaType.FLOAT) return false
        return input.shape.size == 4 &&
            acceptsBatch(input.shape[0]) &&
            input.shape[1] == CHANNELS.toLong() &&
            input.shape[2] == PROXY_SIDE.toLong() &&
            input.shape[3] == PROXY_SIDE.toLong() &&
            output.shape.size == 2 &&
            acceptsBatch(output.shape[0]) &&
            output.shape[1] == CHANNELS.toLong()
    }

    private fun acceptsBatch(value: Long): Boolean = value == -1L || value == 1L

    override fun close() {
        if (closed) return
        runCatching { invalidateLoadedModel() }
        closed = true
        inferenceDispatcher.close()
    }

    companion object {
        const val PROXY_SIDE = 256
        const val CHANNELS = 3
        const val FC4_INPUT_NAME = "input"
        const val FC4_OUTPUT_NAME = "output"
        private const val PROXY_PIXELS = PROXY_SIDE * PROXY_SIDE
    }
}

internal object Fc4Preprocessing {
    fun writeLinearNchw(frame: LinearRgbFrame, destination: FloatArray) {
        require(destination.size == OnnxNeuralAwbRunner.CHANNELS * OnnxNeuralAwbRunner.PROXY_SIDE * OnnxNeuralAwbRunner.PROXY_SIDE)
        val side = OnnxNeuralAwbRunner.PROXY_SIDE
        val plane = side * side
        for (y in 0 until side) {
            val sourceY = if (side == 1) 0f else y.toFloat() * (frame.height - 1) / (side - 1)
            val y0 = sourceY.toInt().coerceIn(0, frame.height - 1)
            val y1 = (y0 + 1).coerceAtMost(frame.height - 1)
            val fy = sourceY - y0
            for (x in 0 until side) {
                val sourceX = if (side == 1) 0f else x.toFloat() * (frame.width - 1) / (side - 1)
                val x0 = sourceX.toInt().coerceIn(0, frame.width - 1)
                val x1 = (x0 + 1).coerceAtMost(frame.width - 1)
                val fx = sourceX - x0
                val outputIndex = y * side + x
                for (channel in 0 until OnnxNeuralAwbRunner.CHANNELS) {
                    val topLeft = frame.channel(x0, y0, channel)
                    val topRight = frame.channel(x1, y0, channel)
                    val bottomLeft = frame.channel(x0, y1, channel)
                    val bottomRight = frame.channel(x1, y1, channel)
                    val top = topLeft + fx * (topRight - topLeft)
                    val bottom = bottomLeft + fx * (bottomRight - bottomLeft)
                    destination[channel * plane + outputIndex] =
                        (top + fy * (bottom - top)).coerceIn(0f, 1f)
                }
            }
        }
    }
}

internal object Fc4AwbMath {
    const val EPSILON = 1.0e-6f
    const val MAX_GAIN = 8.0f

    fun gainsFromIlluminant(illuminant: FloatArray): AwbGains? {
        if (illuminant.size != 3 || illuminant.any { !it.isFinite() || it < 0f }) return null
        val safe = FloatArray(3) { index -> illuminant[index].coerceAtLeast(EPSILON) }
        val green = safe[1]
        return AwbGains(
            red = (green / safe[0]).coerceIn(0f, MAX_GAIN),
            green = 1f,
            blue = (green / safe[2]).coerceIn(0f, MAX_GAIN),
        )
    }
}

private fun flattenFc4FloatValue(value: OnnxValue?): FloatArray = flattenFc4AnyValue(value?.value)

private fun flattenFc4AnyValue(value: Any?): FloatArray = when (value) {
    is FloatArray -> value
    is Array<*> -> value.flatMap { flattenFc4AnyValue(it).asList() }.toFloatArray()
    is List<*> -> value.flatMap { flattenFc4AnyValue(it).asList() }.toFloatArray()
    is Number -> floatArrayOf(value.toFloat())
    else -> FloatArray(0)
}
