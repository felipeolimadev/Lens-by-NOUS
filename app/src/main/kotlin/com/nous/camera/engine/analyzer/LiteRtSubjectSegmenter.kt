package com.nous.camera.engine.analyzer

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.LiteRtException
import com.google.ai.edge.litert.TensorBuffer
import com.nous.camera.core.model.FaceRegion
import com.nous.camera.core.model.SubjectMask
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Segmentador de sujeito em resolução proxy com modelo LiteRT U2-Net FP16
 * confinado em thread única e fallback geométrico suave para retratos quando o
 * modelo opcional ainda não foi baixado.
 */
class LiteRtSubjectSegmenter(
    private val context: Context? = null,
    private val resolveModelPath: () -> String? = { null },
) : AutoCloseable {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nous-litert-u2net").apply { isDaemon = true }
    }
    private val liteRtDispatcher = executor.asCoroutineDispatcher()
    private val closed = AtomicBoolean(false)

    private var environment: Environment? = null
    private var compiledModel: CompiledModel? = null
    private val inputBuffers = mutableListOf<TensorBuffer>()
    private val outputBuffers = mutableListOf<TensorBuffer>()
    private val inputScratch = FloatArray(U2NET_INPUT_FLOATS)
    private var initialized = false
    private var loadedModelPath: String? = null

    suspend fun segmentSubject(
        proxyArgb: IntArray,
        width: Int,
        height: Int,
        faces: List<FaceRegion>,
        allowNeural: Boolean = true,
    ): SubjectMask? {
        if (width <= 0 || height <= 0 || proxyArgb.size < width * height) {
            return null
        }
        if (closed.get()) {
            return null
        }

        return withContext(liteRtDispatcher) {
            if (closed.get()) {
                return@withContext null
            }

            if (!allowNeural) {
                return@withContext if (faces.isNotEmpty()) buildGeometricPortraitMask(proxyArgb, width, height, faces) else null
            }
            ensureInitializedOnSingleThread()

            if (compiledModel != null) {
                val inferenceOutcome = runCatching {
                    runLiteRtInference(proxyArgb, width, height)
                }
                if (inferenceOutcome.isSuccess && inferenceOutcome.getOrNull() != null) {
                    return@withContext inferenceOutcome.getOrNull()
                }
                val failure = inferenceOutcome.exceptionOrNull()
                if (failure is CancellationException) {
                    throw failure
                }
            }

            if (faces.isNotEmpty()) {
                buildGeometricPortraitMask(proxyArgb, width, height, faces)
            } else {
                null
            }
        }
    }

    suspend fun releaseSession() = withContext(liteRtDispatcher) {
        if (!closed.get()) {
            closeLiteRtHandles()
            runCatching { environment?.close() }
            environment = null
            initialized = false
            loadedModelPath = null
        }
    }

    fun invalidateLoadedModel() {
        if (closed.get()) return
        runCatching {
            executor.execute {
                closeLiteRtHandles()
                initialized = false
                loadedModelPath = null
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val cleanupFuture = runCatching {
            executor.submit {
                closeLiteRtHandles()
                runCatching { environment?.close() }
                environment = null
            }
        }.getOrNull()
        runCatching { cleanupFuture?.get(2, TimeUnit.SECONDS) }
        runCatching { liteRtDispatcher.close() }
        executor.shutdown()
    }

    private fun ensureInitializedOnSingleThread() {
        val resolvedPath = resolveModelPath()
            ?.takeIf { it.isNotBlank() && File(it).isFile }

        if (initialized && resolvedPath == loadedModelPath) {
            return
        }

        closeLiteRtHandles()
        initialized = true
        loadedModelPath = resolvedPath

        if (resolvedPath == null) {
            return
        }

        val env = try {
            environment ?: Environment.create().also { environment = it }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            return
        }

        val gpuLoaded = tryLoadModel(
            modelPath = resolvedPath,
            env = env,
            options = CompiledModel.Options(Accelerator.GPU),
        )
        if (gpuLoaded != null) {
            compiledModel = gpuLoaded
            return
        }

        val cpuOptions = buildCpuXnnpackOptions(resolvedPath)
        val cpuLoaded = tryLoadModel(
            modelPath = resolvedPath,
            env = env,
            options = cpuOptions,
        )
        compiledModel = cpuLoaded
    }

    private fun tryLoadModel(
        modelPath: String,
        env: Environment,
        options: CompiledModel.Options,
    ): CompiledModel? {
        var model: CompiledModel? = null
        return try {
            model = CompiledModel.create(modelPath, options, env)
            inputBuffers += model.createInputBuffers()
            outputBuffers += model.createOutputBuffers()
            if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) {
                throw IllegalStateException("LiteRT U2-Net produced empty tensor buffers")
            }
            inputScratch.fill(0f)
            inputBuffers[0].writeFloat(inputScratch)
            model.run(inputBuffers, outputBuffers)
            outputBuffers[0].readFloat()
            model
        } catch (e: LiteRtException) {
            closeBuffersAndModel(model)
            null
        } catch (t: Throwable) {
            closeBuffersAndModel(model)
            if (t is CancellationException) throw t
            null
        }
    }

    private fun buildCpuXnnpackOptions(modelPath: String): CompiledModel.Options {
        return CompiledModel.Options(Accelerator.CPU).apply {
            val cacheDir = context?.codeCacheDir ?: File(modelPath).parentFile
            if (cacheDir != null) {
                val cacheFile = File(cacheDir, XNNPACK_CACHE_FILE)
                cpuOptions = CompiledModel.CpuOptions(
                    numThreads = 4,
                    xnnPackFlags = 0x23,
                    xnnPackWeightCachePath = cacheFile.path,
                )
            } else {
                cpuOptions = CompiledModel.CpuOptions(
                    numThreads = 4,
                    xnnPackFlags = 0x23,
                )
            }
        }
    }

    private fun runLiteRtInference(
        proxyArgb: IntArray,
        width: Int,
        height: Int,
    ): SubjectMask? {
        val model = compiledModel ?: return null
        if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) return null

        prepareU2NetInputNchw(proxyArgb, width, height, inputScratch)
        inputBuffers[0].writeFloat(inputScratch)
        model.run(inputBuffers, outputBuffers)
        val rawOutput = outputBuffers[0].readFloat()
        if (rawOutput.size < U2NET_PLANE_SIZE) {
            return null
        }

        val alpha = FloatArray(U2NET_PLANE_SIZE) { idx ->
            val raw = rawOutput[idx]
            if (raw.isNaN()) 0f else raw.coerceIn(0f, 1f)
        }

        return measureMaskAndBuildResult(
            proxyArgb = proxyArgb,
            proxyWidth = width,
            proxyHeight = height,
            maskWidth = U2NET_SIZE,
            maskHeight = U2NET_SIZE,
            alpha = alpha,
        )
    }

    private fun prepareU2NetInputNchw(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
        dst: FloatArray,
    ) {
        var maxChannel = 0f
        val xScale = if (proxyWidth > 1) (proxyWidth - 1).toFloat() / (U2NET_SIZE - 1).toFloat() else 0f
        val yScale = if (proxyHeight > 1) (proxyHeight - 1).toFloat() / (U2NET_SIZE - 1).toFloat() else 0f

        for (y in 0 until U2NET_SIZE) {
            val srcY = y * yScale
            val y0 = srcY.toInt().coerceIn(0, proxyHeight - 1)
            val y1 = min(y0 + 1, proxyHeight - 1)
            val wy = srcY - y0
            val invWy = 1f - wy
            val row0 = y0 * proxyWidth
            val row1 = y1 * proxyWidth

            for (x in 0 until U2NET_SIZE) {
                val srcX = x * xScale
                val x0 = srcX.toInt().coerceIn(0, proxyWidth - 1)
                val x1 = min(x0 + 1, proxyWidth - 1)
                val wx = srcX - x0
                val invWx = 1f - wx

                val c00 = proxyArgb[row0 + x0]
                val c10 = proxyArgb[row0 + x1]
                val c01 = proxyArgb[row1 + x0]
                val c11 = proxyArgb[row1 + x1]

                val w00 = invWx * invWy
                val w10 = wx * invWy
                val w01 = invWx * wy
                val w11 = wx * wy

                val r = ((c00 ushr 16) and 0xFF) * w00 +
                    ((c10 ushr 16) and 0xFF) * w10 +
                    ((c01 ushr 16) and 0xFF) * w01 +
                    ((c11 ushr 16) and 0xFF) * w11
                val g = ((c00 ushr 8) and 0xFF) * w00 +
                    ((c10 ushr 8) and 0xFF) * w10 +
                    ((c01 ushr 8) and 0xFF) * w01 +
                    ((c11 ushr 8) and 0xFF) * w11
                val b = (c00 and 0xFF) * w00 +
                    (c10 and 0xFF) * w10 +
                    (c01 and 0xFF) * w01 +
                    (c11 and 0xFF) * w11

                val idx = y * U2NET_SIZE + x
                dst[idx] = r
                dst[U2NET_PLANE_SIZE + idx] = g
                dst[2 * U2NET_PLANE_SIZE + idx] = b

                val localMax = max(r, max(g, b))
                if (localMax > maxChannel) {
                    maxChannel = localMax
                }
            }
        }

        val invMax = if (maxChannel > 0f) 1f / maxChannel else 1f
        for (i in 0 until U2NET_PLANE_SIZE) {
            dst[i] = (dst[i] * invMax - IMAGENET_MEAN_R) / IMAGENET_STD_R
            val gIdx = U2NET_PLANE_SIZE + i
            dst[gIdx] = (dst[gIdx] * invMax - IMAGENET_MEAN_G) / IMAGENET_STD_G
            val bIdx = 2 * U2NET_PLANE_SIZE + i
            dst[bIdx] = (dst[bIdx] * invMax - IMAGENET_MEAN_B) / IMAGENET_STD_B
        }
    }

    private fun buildGeometricPortraitMask(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
        faces: List<FaceRegion>,
    ): SubjectMask? {
        val (maskW, maskH) = if (proxyWidth >= proxyHeight) {
            GEOMETRIC_MAX_SIDE to (GEOMETRIC_MAX_SIDE.toFloat() * proxyHeight / proxyWidth)
                .roundToInt()
                .coerceIn(48, GEOMETRIC_MAX_SIDE)
        } else {
            (GEOMETRIC_MAX_SIDE.toFloat() * proxyWidth / proxyHeight)
                .roundToInt()
                .coerceIn(48, GEOMETRIC_MAX_SIDE) to GEOMETRIC_MAX_SIDE
        }

        val alpha = FloatArray(maskW * maskH)
        for (my in 0 until maskH) {
            val ny = (my + 0.5f) / maskH.toFloat()
            val rowOffset = my * maskW
            for (mx in 0 until maskW) {
                val nx = (mx + 0.5f) / maskW.toFloat()
                var maxAlpha = 0f

                for (face in faces) {
                    val rect = face.boundsNormalized
                    val fw = rect.width.coerceAtLeast(0.02f)
                    val fh = rect.height.coerceAtLeast(0.02f)
                    val cx = rect.centerX

                    // Elipse da cabeça levemente deslocada para cima para incluir cabelo.
                    val headCy = rect.centerY - fh * 0.05f
                    val rxHead = fw * 0.72f
                    val ryHead = fh * 0.85f
                    val dxHead = (nx - cx) / rxHead
                    val dyHead = (ny - headCy) / ryHead
                    val dHead = sqrt(dxHead * dxHead + dyHead * dyHead)
                    val headAlpha = 1f - smoothstep(0.70f, 1.15f, dHead)

                    // Elipse ampliada de ombros e tronco abaixo do rosto.
                    val torsoCy = rect.bottom + fh * 0.78f
                    val rxTorso = fw * 1.65f
                    val ryTorso = fh * 1.15f
                    val dxTorso = (nx - cx) / rxTorso
                    val dyTorso = (ny - torsoCy) / ryTorso
                    val dTorso = sqrt(dxTorso * dxTorso + dyTorso * dyTorso)
                    val torsoAlpha = 1f - smoothstep(0.65f, 1.18f, dTorso)

                    val faceComposite = max(headAlpha, torsoAlpha)
                    if (faceComposite > maxAlpha) {
                        maxAlpha = faceComposite
                    }
                }

                alpha[rowOffset + mx] = maxAlpha.coerceIn(0f, 1f)
            }
        }

        return measureMaskAndBuildResult(
            proxyArgb = proxyArgb,
            proxyWidth = proxyWidth,
            proxyHeight = proxyHeight,
            maskWidth = maskW,
            maskHeight = maskH,
            alpha = alpha,
        )
    }

    private fun measureMaskAndBuildResult(
        proxyArgb: IntArray,
        proxyWidth: Int,
        proxyHeight: Int,
        maskWidth: Int,
        maskHeight: Int,
        alpha: FloatArray,
    ): SubjectMask? {
        val totalPixels = maskWidth * maskHeight
        if (totalPixels == 0 || alpha.size < totalPixels) return null

        var subjectCount = 0
        var subjectWeightSum = 0.0
        var subjectLumaSum = 0.0
        var bgWeightSum = 0.0
        var bgLumaSum = 0.0
        var fallbackBgSum = 0.0
        var fallbackBgCount = 0

        val xScale = if (proxyWidth > 1 && maskWidth > 1) {
            (proxyWidth - 1).toFloat() / (maskWidth - 1).toFloat()
        } else {
            0f
        }
        val yScale = if (proxyHeight > 1 && maskHeight > 1) {
            (proxyHeight - 1).toFloat() / (maskHeight - 1).toFloat()
        } else {
            0f
        }

        for (my in 0 until maskHeight) {
            val py = (my * yScale).roundToInt().coerceIn(0, proxyHeight - 1)
            val proxyRow = py * proxyWidth
            val maskRow = my * maskWidth
            for (mx in 0 until maskWidth) {
                val px = (mx * xScale).roundToInt().coerceIn(0, proxyWidth - 1)
                val yLuma = PurePixelMetrics.rec709Luminance(proxyArgb[proxyRow + px]).toDouble()
                val a = alpha[maskRow + mx]

                if (a >= SUBJECT_ALPHA_THRESHOLD) {
                    subjectCount++
                    val w = a.toDouble()
                    subjectWeightSum += w
                    subjectLumaSum += w * yLuma
                } else {
                    fallbackBgSum += yLuma
                    fallbackBgCount++
                    if (a < BACKGROUND_ALPHA_THRESHOLD) {
                        val w = (1f - a).toDouble()
                        bgWeightSum += w
                        bgLumaSum += w * yLuma
                    }
                }
            }
        }

        val coverageRatio = subjectCount.toFloat() / totalPixels.toFloat()
        if (coverageRatio < MIN_COVERAGE_RATIO || coverageRatio > MAX_COVERAGE_RATIO) {
            return null
        }

        val subjectLuminance = if (subjectWeightSum > 0.0) {
            (subjectLumaSum / subjectWeightSum).toFloat().coerceIn(0f, 1f)
        } else {
            return null
        }

        val backgroundLuminance = when {
            bgWeightSum > 0.0 -> (bgLumaSum / bgWeightSum).toFloat().coerceIn(0f, 1f)
            fallbackBgCount > 0 -> (fallbackBgSum / fallbackBgCount).toFloat().coerceIn(0f, 1f)
            else -> subjectLuminance
        }

        return SubjectMask(
            width = maskWidth,
            height = maskHeight,
            alpha = alpha,
            subjectLuminance = subjectLuminance,
            backgroundLuminance = backgroundLuminance,
            coverageRatio = coverageRatio,
        )
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun closeBuffersAndModel(model: CompiledModel?) {
        (inputBuffers + outputBuffers).forEach { buffer ->
            runCatching { buffer.close() }
        }
        inputBuffers.clear()
        outputBuffers.clear()
        runCatching { model?.close() }
    }

    private fun closeLiteRtHandles() {
        closeBuffersAndModel(compiledModel)
        compiledModel = null
    }

    companion object {
        private const val U2NET_SIZE = 320
        private const val U2NET_PLANE_SIZE = U2NET_SIZE * U2NET_SIZE
        private const val U2NET_INPUT_FLOATS = U2NET_PLANE_SIZE * 3
        private const val GEOMETRIC_MAX_SIDE = 128

        private const val IMAGENET_MEAN_R = 0.485f
        private const val IMAGENET_MEAN_G = 0.456f
        private const val IMAGENET_MEAN_B = 0.406f
        private const val IMAGENET_STD_R = 0.229f
        private const val IMAGENET_STD_G = 0.224f
        private const val IMAGENET_STD_B = 0.225f

        private const val SUBJECT_ALPHA_THRESHOLD = 0.45f
        private const val BACKGROUND_ALPHA_THRESHOLD = 0.25f
        private const val MIN_COVERAGE_RATIO = 0.02f
        private const val MAX_COVERAGE_RATIO = 0.96f

        private const val XNNPACK_CACHE_FILE = "u2net_fp16.tflite-v1.xnnpack_cache"
    }
}
