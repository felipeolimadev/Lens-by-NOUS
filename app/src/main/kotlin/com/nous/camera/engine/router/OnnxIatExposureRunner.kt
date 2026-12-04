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
 * Runner ONNX para o modelo IAT (Image-Adaptive Tone) de correcao de exposicao
 * local e matriz de cor 3x3.
 *
 * Executa estritamente no dispatcher dedicado `nous-iat-exposure` (thread unica).
 * Nao roda na Main Thread.
 */
class OnnxIatExposureRunner(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-iat-exposure").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null

    /**
     * Estima o mapa de correcao de exposicao local e a matriz de cor 3x3
     * para o bitmap informado, aplicando o fator [strength] (0.0 a 1.0).
     *
     * Retorna null se o modelo nao estiver disponível ou houver falha na inferencia.
     */
    suspend fun estimateExposureAndCCM(
        bitmap: Bitmap,
        strength: Float,
    ): Pair<FloatArray, FloatArray>? =
        withContext(inferenceDispatcher) {
            val path = resolveModelPath() ?: return@withContext null
            val activeSession = getOrCreateSession(path) ?: return@withContext null
            try {
                val input = prepareIatInput(bitmap)
                OnnxTensor.createTensor(
                    environment,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 3, INPUT_SIDE.toLong(), INPUT_SIDE.toLong()),
                ).use { imageTensor ->
                    activeSession.run(mapOf("input" to imageTensor)).use { results ->
                        val correctionMap = extractFloatArray(results.get(0))
                        val colorMatrix = extractFloatArray(results.get(1))

                        if (correctionMap.size != CORRECTION_MAP_SIZE ||
                            colorMatrix.size != COLOR_MATRIX_SIZE
                        ) {
                            return@withContext null
                        }

                        // Aplica o fator de forca ao mapa de correcao e CCM
                        val scaledCorrection = FloatArray(correctionMap.size) { i ->
                            correctionMap[i] * strength
                        }
                        val scaledCCM = FloatArray(colorMatrix.size) { i ->
                            colorMatrix[i] * strength + (1.0f - strength) / 3.0f
                        }

                        Pair(scaledCorrection, scaledCCM)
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

    private fun prepareIatInput(bitmap: Bitmap): FloatArray {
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

    override fun close() {
        runCatching { invalidateLoadedModel() }
        (inferenceDispatcher as? Closeable)?.close()
    }

    companion object {
        const val INPUT_SIDE = 256
        const val CORRECTION_MAP_SIZE = INPUT_SIDE * INPUT_SIDE
        const val COLOR_MATRIX_SIZE = 9 // 3x3
    }
}
