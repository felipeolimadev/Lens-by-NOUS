package com.nous.camera.engine.router

import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Runner ONNX para LUT 3D adaptativa por imagem (33x33x3).
 *
 * Calcula pesos interpolados da LUT 3D com base na imagem de entrada.
 * Executa estritamente no dispatcher dedicado `nous-adaptive-3dlut` (thread unica).
 * Nao roda na Main Thread.
 */
class OnnxAdaptive3dLutRunner(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-adaptive-3dlut").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null

    /**
     * Estima os pesos interpolados da LUT 3D para o bitmap informado,
     * aplicando o fator [strength] (0.0 a 1.0).
     *
     * Retorna null se o modelo nao estiver disponível ou houver falha na inferencia.
     */
    suspend fun estimateLutWeights(
        bitmap: Bitmap,
        strength: Float,
    ): FloatArray? =
        withContext(inferenceDispatcher) {
            val path = resolveModelPath() ?: return@withContext null
            val activeSession = getOrCreateSession(path) ?: return@withContext null
            try {
                val input = prepareLutInput(bitmap)
                OnnxTensor.createTensor(
                    environment,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 3, LUT_INPUT_SIDE.toLong(), LUT_INPUT_SIDE.toLong()),
                ).use { imageTensor ->
                    activeSession.run(mapOf("input" to imageTensor)).use { results ->
                        val weights = extractFloatArray(results.get(0))
                        if (weights.size != LUT_WEIGHTS_SIZE) {
                            return@withContext null
                        }
                        // Aplica o fator de forca como mistura com identidade
                        val blended = FloatArray(weights.size) { i ->
                            weights[i] * strength + (1.0f - strength) / LUT_WEIGHTS_SIZE
                        }
                        blended
                    }
                }
            } catch (_: Exception) {
                null
            }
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

    private fun prepareLutInput(bitmap: Bitmap): FloatArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, LUT_INPUT_SIDE, LUT_INPUT_SIDE, true)
        val pixels = IntArray(LUT_INPUT_SIDE * LUT_INPUT_SIDE)
        scaled.getPixels(pixels, 0, LUT_INPUT_SIDE, 0, 0, LUT_INPUT_SIDE, LUT_INPUT_SIDE)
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

    override fun close() {
        runCatching { invalidateLoadedModel() }
        (inferenceDispatcher as? Closeable)?.close()
    }

    companion object {
        const val LUT_INPUT_SIDE = 64
        const val LUT_GRID = 33
        const val LUT_WEIGHTS_SIZE = LUT_GRID * LUT_GRID * LUT_GRID * 3
    }
}
