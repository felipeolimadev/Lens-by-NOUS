package com.nous.camera.engine.router

import android.content.Context
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.LiteRtException
import com.google.ai.edge.litert.TensorBuffer
import com.nous.camera.core.model.NeuralModelId
import com.nous.camera.core.model.NousModelCatalog
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Spatial Zero-DCE outputs produced at proxy resolution (<= 512p): either direct blended
 * RGB output ([enhancedRgb512] + [inputRgb512]) or 8 analytical curve maps ([maps]).
 */
data class CurveParameterMaps(
    val width: Int,
    val height: Int,
    val maps: Array<FloatArray>,
    val activeAccelerator: String,
    val inferenceDurationMs: Long,
    val enhancedRgb512: FloatArray? = null,
    val inputRgb512: FloatArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CurveParameterMaps) return false
        return width == other.width &&
            height == other.height &&
            maps.contentDeepEquals(other.maps) &&
            activeAccelerator == other.activeAccelerator &&
            inferenceDurationMs == other.inferenceDurationMs &&
            enhancedRgb512.contentEquals(other.enhancedRgb512) &&
            inputRgb512.contentEquals(other.inputRgb512)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + maps.contentDeepHashCode()
        result = 31 * result + activeAccelerator.hashCode()
        result = 31 * result + inferenceDurationMs.hashCode()
        result = 31 * result + (enhancedRgb512?.contentHashCode() ?: 0)
        result = 31 * result + (inputRgb512?.contentHashCode() ?: 0)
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
 * Single-thread-confined LiteRT 2.3.0 CompiledModel runner for Zero-DCE++ tonal enhancement,
 * loading downloaded .tflite models on demand with GPU -> CPU XNNPACK fallback and automatic
 * fallback to [SciAnalyticalCurveEstimator] when no downloaded model is available.
 */
class LiteRtZeroDceRunner(
    private val context: Context,
    private val resolveModelPath: () -> String? = { null },
) : AutoCloseable {

    @Volatile
    private var executorThread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nous-litert-zero-dce").apply {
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
    private var activeAcceleratorLabel = ACCELERATOR_SCI_CPU

    suspend fun estimateCurveMaps(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
        strength: Float,
        isOverexposed: Boolean,
    ): CurveParameterMaps = withContext(liteRtDispatcher) {
        ensureLoadedForCurrentPathOnSingleThread()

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

    fun invalidateLoadedModel() {
        if (closed.get()) return
        val resetBlock = {
            closeModelAndBuffers()
            loadedModelPath = null
            failedLoadPath = null
            usingLiteRt = false
            activeAcceleratorLabel = ACCELERATOR_SCI_CPU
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
            ?: defaultDownloadedPathIfExists(NeuralModelId.ZERO_DCE_FP16)

        if (candidatePath == null) {
            if (loadedModelPath != null || usingLiteRt) {
                closeModelAndBuffers()
            }
            loadedModelPath = null
            failedLoadPath = null
            usingLiteRt = false
            activeAcceleratorLabel = ACCELERATOR_SCI_CPU
            return
        }

        if (candidatePath == loadedModelPath && usingLiteRt && compiledModel != null) {
            return
        }

        if (candidatePath == failedLoadPath) {
            usingLiteRt = false
            activeAcceleratorLabel = ACCELERATOR_SCI_CPU
            return
        }

        closeModelAndBuffers()
        loadedModelPath = null
        usingLiteRt = false

        val env = environment ?: runCatching { Environment.create() }.getOrElse { t ->
            if (t is CancellationException) throw t
            failedLoadPath = candidatePath
            activeAcceleratorLabel = ACCELERATOR_SCI_CPU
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
            modelFileName = NeuralModelId.ZERO_DCE_FP16.fileName,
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
        activeAcceleratorLabel = ACCELERATOR_SCI_CPU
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
                throw IllegalStateException("LiteRT model produced empty tensor buffers")
            }
            // Warm-up run: measure model.run() + readFloat() together as required.
            inputBuffers[0].writeFloat(FloatArray(LITERT_INPUT_FLOATS))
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

    private fun runLiteRtInference(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
        strength: Float,
    ): CurveParameterMaps? {
        val model = compiledModel ?: return null
        if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) return null
        if (proxyWidth <= 0 || proxyHeight <= 0 || proxyArgb.size < proxyWidth * proxyHeight) return null

        val inputFloats = prepareRgbInput512(proxyArgb, proxyWidth, proxyHeight)
        val startMs = SystemClock.elapsedRealtime()
        inputBuffers[0].writeFloat(inputFloats)
        model.run(inputBuffers, outputBuffers)
        // Always include output buffer readFloat() in measured GPU/CPU latency.
        val rawOutput = outputBuffers[0].readFloat()
        val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)

        if (rawOutput.size == LITERT_INPUT_FLOATS) {
            val clampedStrength = strength.coerceIn(0f, 1f)
            val blended = FloatArray(LITERT_INPUT_FLOATS) { idx ->
                val base = inputFloats[idx]
                (base + (rawOutput[idx] - base) * clampedStrength).coerceIn(0f, 1f)
            }
            return CurveParameterMaps(
                width = LITERT_SIZE,
                height = LITERT_SIZE,
                maps = emptyArray(),
                activeAccelerator = activeAcceleratorLabel,
                inferenceDurationMs = elapsedMs,
                enhancedRgb512 = blended,
                inputRgb512 = inputFloats,
            )
        }

        val maps = extractEightCurveMaps(rawOutput, strength) ?: return null
        return CurveParameterMaps(
            width = LITERT_SIZE,
            height = LITERT_SIZE,
            maps = maps,
            activeAccelerator = activeAcceleratorLabel,
            inferenceDurationMs = elapsedMs,
        )
    }

    private fun prepareRgbInput512(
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

    private fun defaultDownloadedPathIfExists(id: NeuralModelId): String? =
        resolveDownloadedLiteRtModelPath(context, id)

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
        const val LITERT_SIZE = 512
        const val LITERT_INPUT_FLOATS = LITERT_SIZE * LITERT_SIZE * 3
        const val ACCELERATOR_LITERT_GPU = "LiteRT 2.3.0 GPU (Zero-DCE FP16)"
        const val ACCELERATOR_LITERT_CPU_XNNPACK = "LiteRT 2.3.0 CPU XNNPACK (Zero-DCE FP16)"
        const val ACCELERATOR_SCI_CPU = "Motor Analítico SCI/Zero-DCE (CPU)"
    }
}

internal fun resolveDownloadedLiteRtModelPath(context: Context, id: NeuralModelId): String? {
    val spec = NousModelCatalog.specFor(id)
    val file = File(File(context.noBackupFilesDir, "models"), spec.fileName)
    if (!file.isFile || file.length() != spec.sizeBytes) return null
    val hasValidMagic = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(8)
            var totalRead = 0
            while (totalRead < 8) {
                val read = input.read(header, totalRead, 8 - totalRead)
                if (read <= 0) break
                totalRead += read
            }
            totalRead == 8 &&
                header[4] == 'T'.code.toByte() &&
                header[5] == 'F'.code.toByte() &&
                header[6] == 'L'.code.toByte() &&
                header[7] == '3'.code.toByte()
        }
    }.getOrDefault(false)
    return if (hasValidMagic) file.absolutePath else null
}

internal fun buildXnnPackCpuOptions(
    context: Context,
    modelFileName: String,
    cacheVersion: String = "v1",
): CompiledModel.Options = CompiledModel.Options(Accelerator.CPU).apply {
    val prefix = "$modelFileName-"
    val cacheFile = File(context.codeCacheDir, "$prefix$cacheVersion.xnnpack_cache")
    context.codeCacheDir.listFiles()?.forEach { existing ->
        if (
            existing.name.startsWith(prefix) &&
            existing.name.endsWith(".xnnpack_cache") &&
            existing != cacheFile
        ) {
            existing.delete()
        }
    }
    cpuOptions = CompiledModel.CpuOptions(
        numThreads = 4,
        xnnPackFlags = 0x23,
        xnnPackWeightCachePath = cacheFile.path,
    )
}
