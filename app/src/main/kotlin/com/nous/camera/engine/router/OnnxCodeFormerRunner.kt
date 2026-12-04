package com.nous.camera.engine.router

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.Closeable
import java.util.concurrent.Executors
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Runner para CodeFormer (restauracao facial).
 *
 * Usa LiteRT 2.3.0 (TFLite FP16) conforme especificado no NeuralModelCatalog.
 * Executa estritamente no dispatcher dedicado `nous-codeformer` (thread unica).
 * Nao roda na Main Thread.
 *
 * O parametro de fidelidade w fica fixado em 0.80.
 */
class OnnxCodeFormerRunner(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-codeformer").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private var environment: Environment? = null
    private var compiledModel: CompiledModel? = null
    private val inputBuffers = mutableListOf<TensorBuffer>()
    private val outputBuffers = mutableListOf<TensorBuffer>()
    private var loadedPath: String? = null

    /**
     * Restaura um recorte facial (256x256 ou 512x512 com margem de 25%),
     * aplicando o fator [strength] (default 0.80).
     *
     * Retorna null se o modelo nao estiver disponível ou houver falha na inferencia.
     */
    suspend fun restoreFace(
        faceCrop: Bitmap,
        strength: Float = 0.80f,
    ): Bitmap? =
        withContext(inferenceDispatcher) {
            val path = resolveModelPath() ?: return@withContext null
            val activeModel = getOrCreateModel(path) ?: return@withContext null
            try {
                ensureBuffers(activeModel)
                if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) return@withContext null

                val inputWidth = 256
                val inputHeight = 256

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

                val outputData = outputBuffers[0].readFloat()
                val result = outputFloatArrayToBitmap(
                    outputData,
                    inputWidth,
                    inputHeight,
                    strength,
                    faceCrop,
                )
                if (scaled !== faceCrop && !scaled.isRecycled) scaled.recycle()
                result
            } catch (_: Exception) {
                null
            }
        }

    private fun ensureBuffers(model: CompiledModel) {
        if (inputBuffers.isEmpty()) {
            inputBuffers += model.createInputBuffers()
        }
        if (outputBuffers.isEmpty()) {
            outputBuffers += model.createOutputBuffers()
        }
    }

    private fun outputFloatArrayToBitmap(
        data: FloatArray,
        width: Int,
        height: Int,
        strength: Float,
        original: Bitmap,
    ): Bitmap {
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val outPixels = IntArray(width * height)
        val total = width * height
        for (i in 0 until total) {
            val r = (data[i] * 255f).coerceIn(0f, 255f).toInt()
            val g = (data[total + i] * 255f).coerceIn(0f, 255f).toInt()
            val b = (data[total * 2 + i] * 255f).coerceIn(0f, 255f).toInt()
            val origPixel = original.getPixel(i % width, i / width)
            val fr = (r * strength + AndroidColor.red(origPixel) * (1 - strength)).coerceIn(0f, 255f).toInt()
            val fg = (g * strength + AndroidColor.green(origPixel) * (1 - strength)).coerceIn(0f, 255f).toInt()
            val fb = (b * strength + AndroidColor.blue(origPixel) * (1 - strength)).coerceIn(0f, 255f).toInt()
            outPixels[i] = AndroidColor.argb(255, fr, fg, fb)
        }
        result.setPixels(outPixels, 0, width, 0, 0, width, height)
        return result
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
                    val dummySize = 256 * 256 * 3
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
        const val DEFAULT_STRENGTH = 0.80f
    }
}
