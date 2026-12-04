package com.nous.camera.engine.router

import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.nous.camera.core.model.DepthMap
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Runner ONNX para Depth Anything V2 (estimativa de profundidade monocular).
 *
 * Executa estritamente no dispatcher dedicado `nous-depth-estimator` (thread unica).
 * Nao roda na Main Thread.
 */
class OnnxDepthEstimatorRunner(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-depth-estimator").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null

    /**
     * Estima o mapa de profundidade para o bitmap informado.
     *
     * Retorna null se o modelo nao estiver disponível ou houver falha na inferencia.
     */
    suspend fun estimateDepth(bitmap: Bitmap): DepthMap? =
        withContext(inferenceDispatcher) {
            val path = resolveModelPath() ?: return@withContext null
            val activeSession = getOrCreateSession(path) ?: return@withContext null
            try {
                val input = prepareDepthInput(bitmap)
                OnnxTensor.createTensor(
                    environment,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 3, INPUT_SIDE.toLong(), INPUT_SIDE.toLong()),
                ).use { imageTensor ->
                    val inputName = activeSession.inputNames.firstOrNull()
                        ?: return@withContext null
                    activeSession.run(mapOf(inputName to imageTensor)).use { results ->
                        val depthData = extractFloatArray(results.get(0))
                        val outputInfo = activeSession.outputInfo.values.firstOrNull()
                            ?: return@withContext null
                        val outputShape = outputInfo.info as? ai.onnxruntime.TensorInfo
                            ?: return@withContext null
                        val outputHeight = outputShape.shape.getOrNull(outputShape.shape.lastIndex - 1)?.toInt()
                            ?: return@withContext null
                        val outputWidth = outputShape.shape.lastOrNull()?.toInt()
                            ?: return@withContext null
                        if (outputHeight <= 0 || outputWidth <= 0 ||
                            depthData.size != outputHeight * outputWidth
                        ) {
                            return@withContext null
                        }
                        val resized = resizeDepthMap(
                            depthData,
                            outputWidth,
                            outputHeight,
                            INPUT_SIDE,
                            INPUT_SIDE,
                        )
                        val depthMap = buildDepthMap(resized, INPUT_SIDE, INPUT_SIDE)
                        depthMap
                    }
                }
            } catch (_: Exception) {
                null
            }
        }

    private fun buildDepthMap(
        data: FloatArray,
        width: Int,
        height: Int,
    ): DepthMap {
        // Normaliza para [0f, 1f]
        val minVal = data.minOrNull() ?: 0f
        val maxVal = data.maxOrNull() ?: 1f
        val range = (maxVal - minVal).coerceAtLeast(0.0001f)
        val normalized = FloatArray(data.size)
        for (i in data.indices) {
            normalized[i] = ((data[i] - minVal) / range).coerceIn(0f, 1f)
        }

        // Calcula medianas de assunto (metade superior) e fundo (metade inferior)
        val midRow = height / 2
        val subjectRegion = FloatArray(midRow * width)
        val backgroundRegion = FloatArray((height - midRow) * width)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val idx = y * width + x
                if (y < midRow) {
                    subjectRegion[y * width + x] = normalized[idx]
                } else {
                    backgroundRegion[(y - midRow) * width + x] = normalized[idx]
                }
            }
        }
        val subjectMedian = median(subjectRegion)
        val backgroundMedian = median(backgroundRegion)
        val separationScore = abs(subjectMedian - backgroundMedian)

        return DepthMap(
            width = width,
            height = height,
            normalizedDepth = normalized,
            subjectDepthMedian = subjectMedian,
            backgroundDepthMedian = backgroundMedian,
            depthSeparationScore = separationScore,
        )
    }

    private fun median(values: FloatArray): Float {
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) {
            sorted[n / 2]
        } else {
            (sorted[n / 2 - 1] + sorted[n / 2]) / 2f
        }
    }

    private fun resizeDepthMap(
        source: FloatArray,
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): FloatArray {
        val resized = FloatArray(targetWidth * targetHeight)
        for (y in 0 until targetHeight) {
            val sourceY = y.toFloat() * sourceHeight / targetHeight
            val y0 = sourceY.toInt().coerceIn(0, sourceHeight - 1)
            val y1 = (y0 + 1).coerceAtMost(sourceHeight - 1)
            val fy = sourceY - y0
            for (x in 0 until targetWidth) {
                val sourceX = x.toFloat() * sourceWidth / targetWidth
                val x0 = sourceX.toInt().coerceIn(0, sourceWidth - 1)
                val x1 = (x0 + 1).coerceAtMost(sourceWidth - 1)
                val fx = sourceX - x0
                val top = source[y0 * sourceWidth + x0] * (1f - fx) +
                    source[y0 * sourceWidth + x1] * fx
                val bottom = source[y1 * sourceWidth + x0] * (1f - fx) +
                    source[y1 * sourceWidth + x1] * fx
                resized[y * targetWidth + x] = top * (1f - fy) + bottom * fy
            }
        }
        return resized
    }

    private fun prepareDepthInput(bitmap: Bitmap): FloatArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, INPUT_SIDE, INPUT_SIDE, true)
        val pixels = IntArray(INPUT_SIDE * INPUT_SIDE)
        scaled.getPixels(pixels, 0, INPUT_SIDE, 0, 0, INPUT_SIDE, INPUT_SIDE)
        val data = FloatArray(3 * pixels.size)
        for (i in pixels.indices) {
            val pixel = pixels[i]
            data[i] = ((pixel ushr 16) and 0xFF) / 255f
            data[pixels.size + i] = ((pixel ushr 8) and 0xFF) / 255f
            data[pixels.size * 2 + i] = (pixel and 0xFF) / 255f
        }
        if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        return data
    }

    private fun extractFloatArray(value: ai.onnxruntime.OnnxValue): FloatArray {
        return runCatching {
            (value.value as? FloatArray) ?: FloatArray(0)
        }.getOrDefault(FloatArray(0))
    }

    fun invalidateLoadedModel() {
        kotlinx.coroutines.runBlocking(inferenceDispatcher) {
            session?.close()
            session = null
            loadedPath = null
        }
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
                environment.createSession(path, options).also {
                    loadedPath = path
                    session = it
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun close() {
        runCatching { invalidateLoadedModel() }
        (inferenceDispatcher as? Closeable)?.close()
    }

    companion object {
        const val INPUT_SIDE = 384
    }
}
