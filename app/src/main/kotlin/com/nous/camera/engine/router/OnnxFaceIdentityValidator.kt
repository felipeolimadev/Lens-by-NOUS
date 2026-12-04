package com.nous.camera.engine.router

import android.graphics.Bitmap
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.Closeable
import java.util.concurrent.Executors
import kotlin.math.sqrt
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Runner para validacao de identidade facial (MobileFaceNet / ArcFace INT8).
 *
 * Usa LiteRT 2.3.0 (TFLite INT8) conforme especificado no NeuralModelCatalog.
 * Executa estritamente no dispatcher dedicado `nous-face-identity` (thread unica).
 * Nao roda na Main Thread.
 */
class OnnxFaceIdentityValidator(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-face-identity").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private var environment: Environment? = null
    private var compiledModel: CompiledModel? = null
    private val inputBuffers = mutableListOf<TensorBuffer>()
    private val outputBuffers = mutableListOf<TensorBuffer>()
    private var loadedPath: String? = null

    /**
     * Extrai o embedding facial de um recorte de rosto (tipicamente 112x112).
     *
     * Retorna null se o modelo nao estiver disponível ou houver falha na inferencia.
     */
    suspend fun extractEmbedding(faceCrop: Bitmap): FloatArray? =
        withContext(inferenceDispatcher) {
            val path = resolveModelPath() ?: return@withContext null
            val activeModel = getOrCreateModel(path) ?: return@withContext null
            try {
                ensureBuffers(activeModel)
                if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) return@withContext null

                val inputWidth = 112
                val inputHeight = 112

                val scaled = Bitmap.createScaledBitmap(faceCrop, inputWidth, inputHeight, true)
                val pixels = IntArray(inputWidth * inputHeight)
                scaled.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)

                val inputFloats = FloatArray(inputWidth * inputHeight * 3)
                for (i in pixels.indices) {
                    val pixel = pixels[i]
                    inputFloats[i] = ((pixel ushr 16) and 0xFF) / 255f
                    inputFloats[inputWidth * inputHeight + i] = ((pixel ushr 8) and 0xFF) / 255f
                    inputFloats[inputWidth * inputHeight * 2 + i] = (pixel and 0xFF) / 255f
                }

                inputBuffers[0].writeFloat(inputFloats)
                activeModel.run(inputBuffers, outputBuffers)

                val embedding = outputBuffers[0].readFloat()
                if (scaled !== faceCrop && !scaled.isRecycled) scaled.recycle()
                embedding
            } catch (_: Exception) {
                null
            }
        }

    /**
     * Similaridade de cosseno entre dois embeddings (puro Kotlin, sem dependencia de modelo).
     */
    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA * normB)
        return if (denom == 0f) 0f else dot / denom
    }

    private fun ensureBuffers(model: CompiledModel) {
        if (inputBuffers.isEmpty()) {
            inputBuffers += model.createInputBuffers()
        }
        if (outputBuffers.isEmpty()) {
            outputBuffers += model.createOutputBuffers()
        }
    }

    fun invalidateLoadedModel() {
        kotlinx.coroutines.runBlocking(inferenceDispatcher) {
            (inputBuffers + outputBuffers).forEach { buffer ->
                runCatching { buffer.close() }
            }
            inputBuffers.clear()
            outputBuffers.clear()
            runCatching { compiledModel?.close() }
            compiledModel = null
            runCatching { environment?.close() }
            environment = null
            loadedPath = null
        }
    }

    private fun getOrCreateModel(path: String): CompiledModel? {
        if (loadedPath == path) return compiledModel
        compiledModel?.close()
        compiledModel = null
        inputBuffers.clear()
        outputBuffers.clear()
        loadedPath = null
        return try {
            val env = environment ?: runCatching { Environment.create() }.getOrNull() ?: return null
            environment = env
            val options = CompiledModel.Options(Accelerator.CPU)
            CompiledModel.create(path, options, env).also {
                compiledModel = it
                loadedPath = path
                // Warm-up run
                ensureBuffers(it)
                if (inputBuffers.isNotEmpty() && outputBuffers.isNotEmpty()) {
                    val dummySize = 112 * 112 * 3
                    val dummyInput = FloatArray(dummySize)
                    inputBuffers[0].writeFloat(dummyInput)
                    it.run(inputBuffers, outputBuffers)
                    runCatching { outputBuffers[0].readFloat() }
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
        const val INPUT_SIZE = 112
        const val EMBEDDING_SIZE = 128
    }
}
