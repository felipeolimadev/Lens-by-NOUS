package com.nous.camera.engine.router

import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.nous.camera.core.model.AdaptivePhotoRecipe
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** Runs AdaptivePhotoNet against a small preview and returns adjustment parameters, not pixels. */
class AdaptivePhotoNetRunner(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-adaptive-photo-net").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null

    suspend fun estimateRecipe(bitmap: Bitmap, portrait: Boolean): AdaptivePhotoRecipe? =
        withContext(inferenceDispatcher) {
            val path = resolveModelPath() ?: return@withContext null
            val activeSession = getOrCreateSession(path) ?: return@withContext null
            val preview = Bitmap.createScaledBitmap(bitmap, INPUT_SIDE, INPUT_SIDE, true)
            try {
                val pixels = IntArray(INPUT_SIDE * INPUT_SIDE)
                preview.getPixels(pixels, 0, INPUT_SIDE, 0, 0, INPUT_SIDE, INPUT_SIDE)
                val imageTensorData = FloatArray(3 * pixels.size)
                for (i in pixels.indices) {
                    val pixel = pixels[i]
                    imageTensorData[i] = ((pixel ushr 16) and 0xFF) / 255f
                    imageTensorData[pixels.size + i] = ((pixel ushr 8) and 0xFF) / 255f
                    imageTensorData[pixels.size * 2 + i] = (pixel and 0xFF) / 255f
                }

                OnnxTensor.createTensor(
                    environment,
                    FloatBuffer.wrap(imageTensorData),
                    longArrayOf(1, 3, INPUT_SIDE.toLong(), INPUT_SIDE.toLong()),
                ).use { imageTensor ->
                    OnnxTensor.createTensor(
                        environment,
                        LongBuffer.wrap(longArrayOf(if (portrait) PORTRAIT_STYLE_ID else NATURAL_STYLE_ID)),
                        longArrayOf(1),
                    ).use { styleTensor ->
                        activeSession.run(mapOf("image" to imageTensor, "style_id" to styleTensor)).use { result ->
                            val recipe = result.get(0).value.toFloatArray()
                            val scene = result.get(1).value.toFloatArray()
                            if (recipe.size != AdaptivePhotoRecipe.PARAMETER_COUNT ||
                                scene.size != AdaptivePhotoRecipe.SCENE_COUNT
                            ) return@withContext null
                            AdaptivePhotoRecipe(
                                styleId = if (portrait) PORTRAIT_STYLE_ID else NATURAL_STYLE_ID,
                                parameters = recipe.toList(),
                                sceneProbabilities = scene.toList(),
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                null
            } finally {
                if (preview !== bitmap && !preview.isRecycled) preview.recycle()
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

    private fun Any.toFloatArray(): FloatArray = when (this) {
        is FloatArray -> this
        is Array<*> -> firstOrNull().let { first ->
            when (first) {
                is FloatArray -> first
                is Array<*> -> first.flatMap { row -> (row as? FloatArray)?.asIterable().orEmpty() }.toFloatArray()
                else -> FloatArray(0)
            }
        }
        else -> FloatArray(0)
    }

    override fun close() {
        runCatching { invalidateLoadedModel() }
        (inferenceDispatcher as? Closeable)?.close()
    }

    companion object {
        const val INPUT_SIDE = 224
        const val NATURAL_STYLE_ID = 0
        const val PORTRAIT_STYLE_ID = 3
    }
}
