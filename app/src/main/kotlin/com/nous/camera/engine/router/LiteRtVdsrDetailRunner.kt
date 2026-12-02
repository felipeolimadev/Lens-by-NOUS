package com.nous.camera.engine.router

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.LiteRtException
import com.google.ai.edge.litert.TensorBuffer
import com.nous.camera.core.model.NeuralModelId
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Single-thread-confined LiteRT 2.3.0 CompiledModel runner for VDSR neural luminance
 * residual sharpening at 256x256, with GPU -> CPU XNNPACK fallback.
 */
class LiteRtVdsrDetailRunner(
    private val context: Context,
    private val resolveModelPath: () -> String? = { null },
) : AutoCloseable {

    @Volatile
    private var executorThread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nous-litert-vdsr").apply {
            isDaemon = true
            executorThread = this
        }
    }
    private val liteRtDispatcher = executor.asCoroutineDispatcher()
    private val closed = AtomicBoolean(false)

    private var environment: Environment? = null
    private var compiledModel: CompiledModel? = null
    private val inputBuffers = mutableListOf<TensorBuffer>()
    private val outputBuffers = mutableListOf<TensorBuffer>()
    private var loadedModelPath: String? = null
    private var failedLoadPath: String? = null
    private var usingLiteRt = false

    @Volatile
    private var activeAcceleratorLabel: String? = null

    suspend fun estimateDetailResidual256(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
    ): FloatArray? = withContext(liteRtDispatcher) {
        if (closed.get()) return@withContext null
        if (proxyWidth <= 0 || proxyHeight <= 0 || proxyArgb.size < proxyWidth * proxyHeight) {
            return@withContext null
        }

        ensureLoadedForCurrentPathOnSingleThread()
        val model = compiledModel
        if (!usingLiteRt || model == null || inputBuffers.isEmpty() || outputBuffers.isEmpty()) {
            return@withContext null
        }

        runCatching {
            val inputY = prepareLumaInput256(proxyArgb, proxyWidth, proxyHeight)
            inputBuffers[0].writeFloat(inputY)
            model.run(inputBuffers, outputBuffers)
            val refinedY = outputBuffers[0].readFloat()
            if (refinedY.size != VDSR_INPUT_FLOATS) {
                return@runCatching null
            }
            FloatArray(VDSR_INPUT_FLOATS) { idx ->
                (refinedY[idx] - inputY[idx]).coerceIn(MIN_RESIDUAL, MAX_RESIDUAL)
            }
        }.getOrNull()
    }

    fun currentAcceleratorLabel(): String? = activeAcceleratorLabel

    fun invalidateLoadedModel() {
        if (closed.get()) return
        val resetBlock = {
            closeModelAndBuffers()
            loadedModelPath = null
            failedLoadPath = null
            usingLiteRt = false
            activeAcceleratorLabel = null
        }
        if (Thread.currentThread() === executorThread) {
            resetBlock()
            return
        }
        val future = runCatching { executor.submit(resetBlock) }.getOrNull()
        runCatching { future?.get(2, TimeUnit.SECONDS) }
    }

    private fun ensureLoadedForCurrentPathOnSingleThread() {
        if (closed.get()) return

        val candidatePath = resolveModelPath()
            ?.takeIf { File(it).isFile }
            ?: resolveDownloadedLiteRtModelPath(context, NeuralModelId.VDSR_DETAIL_FP16)

        if (candidatePath == null) {
            if (loadedModelPath != null || usingLiteRt) {
                closeModelAndBuffers()
            }
            loadedModelPath = null
            failedLoadPath = null
            usingLiteRt = false
            activeAcceleratorLabel = null
            return
        }

        if (candidatePath == loadedModelPath && usingLiteRt && compiledModel != null) {
            return
        }

        if (candidatePath == failedLoadPath) {
            usingLiteRt = false
            activeAcceleratorLabel = null
            return
        }

        closeModelAndBuffers()
        loadedModelPath = null
        usingLiteRt = false

        val env = environment ?: runCatching { Environment.create() }.getOrElse { t ->
            if (t is CancellationException) throw t
            failedLoadPath = candidatePath
            activeAcceleratorLabel = null
            return
        }.also { environment = it }

        val gpuSuccess = tryCreateAndWarmUp(
            path = candidatePath,
            options = CompiledModel.Options(Accelerator.GPU),
            env = env,
            acceleratorLabel = ACCELERATOR_LITERT_GPU,
        )
        if (gpuSuccess) {
            loadedModelPath = candidatePath
            failedLoadPath = null
            return
        }

        val cpuOptions = buildXnnPackCpuOptions(
            context = context,
            modelFileName = NeuralModelId.VDSR_DETAIL_FP16.fileName,
        )
        val cpuSuccess = tryCreateAndWarmUp(
            path = candidatePath,
            options = cpuOptions,
            env = env,
            acceleratorLabel = ACCELERATOR_LITERT_CPU_XNNPACK,
        )
        if (cpuSuccess) {
            loadedModelPath = candidatePath
            failedLoadPath = null
            return
        }

        failedLoadPath = candidatePath
        usingLiteRt = false
        activeAcceleratorLabel = null
    }

    private fun tryCreateAndWarmUp(
        path: String,
        options: CompiledModel.Options,
        env: Environment,
        acceleratorLabel: String,
    ): Boolean {
        return try {
            val model = CompiledModel.create(path, options, env)
            compiledModel = model
            inputBuffers += model.createInputBuffers()
            outputBuffers += model.createOutputBuffers()
            if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) {
                throw IllegalStateException("LiteRT VDSR model produced empty tensor buffers")
            }
            // Warm-up run: measure model.run() + readFloat() together as required.
            inputBuffers[0].writeFloat(FloatArray(VDSR_INPUT_FLOATS))
            model.run(inputBuffers, outputBuffers)
            outputBuffers[0].readFloat()

            usingLiteRt = true
            activeAcceleratorLabel = acceleratorLabel
            true
        } catch (e: LiteRtException) {
            closeModelAndBuffers()
            false
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            closeModelAndBuffers()
            false
        }
    }

    private fun prepareLumaInput256(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
    ): FloatArray {
        val out = FloatArray(VDSR_INPUT_FLOATS)
        var dstIdx = 0
        for (y in 0 until VDSR_SIZE) {
            val srcY = ((y.toFloat() / VDSR_SIZE) * proxyHeight).toInt()
                .coerceIn(0, proxyHeight - 1)
            val rowOffset = srcY * proxyWidth
            for (x in 0 until VDSR_SIZE) {
                val srcX = ((x.toFloat() / VDSR_SIZE) * proxyWidth).toInt()
                    .coerceIn(0, proxyWidth - 1)
                val px = proxyArgb[rowOffset + srcX]
                val r = ((px ushr 16) and 0xFF) / 255f
                val g = ((px ushr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                out[dstIdx++] = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun closeModelAndBuffers() {
        (inputBuffers + outputBuffers).forEach { buffer ->
            runCatching { buffer.close() }
        }
        inputBuffers.clear()
        outputBuffers.clear()
        runCatching { compiledModel?.close() }
        compiledModel = null
    }

    private fun closeLiteRtHandles() {
        closeModelAndBuffers()
        runCatching { environment?.close() }
        environment = null
        loadedModelPath = null
        usingLiteRt = false
        activeAcceleratorLabel = null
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
        const val VDSR_SIZE = 256
        const val VDSR_INPUT_FLOATS = VDSR_SIZE * VDSR_SIZE
        const val MIN_RESIDUAL = -0.20f
        const val MAX_RESIDUAL = 0.20f
        const val ACCELERATOR_LITERT_GPU = "LiteRT 2.3.0 GPU (VDSR FP16)"
        const val ACCELERATOR_LITERT_CPU_XNNPACK = "LiteRT 2.3.0 CPU XNNPACK (VDSR FP16)"
    }
}
