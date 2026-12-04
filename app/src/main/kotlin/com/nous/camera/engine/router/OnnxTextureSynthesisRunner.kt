package com.nous.camera.engine.router

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Runner ONNX para síntese de textura (PurePhoto SPAN / ClearReality).
 *
 * Processa a imagem inteira em tiles de 512x512 com sobreposicao de 32px e
 * janela de mesclagem linear (ramp) nas bordas para evitar costuras visiveis.
 * Executa estritamente no dispatcher dedicado `nous-texture-synthesis` (thread unica).
 * Nao roda na Main Thread.
 */
class OnnxTextureSynthesisRunner(
    private val resolveModelPath: () -> String?,
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-texture-synthesis").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null

    /**
     * Processa a imagem inteira em tiles e retorna a imagem com textura sintetizada
     * na mesma resolução. Aplica o fator [strength] (0.0 a 1.0) como mistura
     * entre original e processada.
     *
     * Retorna null se o modelo nao estiver disponível ou houver falha na inferencia.
     */
    suspend fun synthesizeTexture(
        bitmap: Bitmap,
        strength: Float,
    ): Bitmap? =
        withContext(inferenceDispatcher) {
            val path = resolveModelPath() ?: return@withContext null
            val activeSession = getOrCreateSession(path) ?: return@withContext null
            try {
                val result = processTiles(bitmap, activeSession, strength)
                result
            } catch (_: Exception) {
                null
            }
        }

    private fun processTiles(
        bitmap: Bitmap,
        session: OrtSession,
        strength: Float,
    ): Bitmap? {
        val srcWidth = bitmap.width
        val srcHeight = bitmap.height
        val output = Bitmap.createBitmap(srcWidth, srcHeight, Bitmap.Config.ARGB_8888)

        val tile = TILE_SIZE
        val overlap = OVERLAP
        val step = tile - overlap

        // Pre-calcula janela de mesclagem linear (ramp) para bordas
        val blendWindow = FloatArray(tile * tile)
        for (ty in 0 until tile) {
            for (tx in 0 until tile) {
                val wx = blendWeight(tx, overlap, tile)
                val wy = blendWeight(ty, overlap, tile)
                blendWindow[ty * tile + tx] = wx * wy
            }
        }

        var ty = 0
        while (ty < srcHeight) {
            var tx = 0
            while (tx < srcWidth) {
                val tileWidth = minOf(tile, srcWidth - tx)
                val tileHeight = minOf(tile, srcHeight - ty)

                val tileBitmap = Bitmap.createBitmap(
                    bitmap,
                    tx,
                    ty,
                    tileWidth,
                    tileHeight,
                )

                val processed = runInferenceTile(session, tileBitmap, strength)
                if (processed != null) {
                    blendTileInto(output, processed, tx, ty, tileWidth, tileHeight, blendWindow, tile)
                    processed.recycle()
                }
                tileBitmap.recycle()

                tx += step
                if (tx + tile >= srcWidth) tx = maxOf(srcWidth - tile, 0)
                if (tx >= srcWidth) break
            }
            ty += step
            if (ty + tile >= srcHeight) ty = maxOf(srcHeight - tile, 0)
            if (ty >= srcHeight) break
        }

        return output
    }

    private fun runInferenceTile(
        session: OrtSession,
        tile: Bitmap,
        strength: Float,
    ): Bitmap? {
        val scaled = Bitmap.createScaledBitmap(tile, TILE_SIZE, TILE_SIZE, true)
        val pixels = IntArray(TILE_SIZE * TILE_SIZE)
        scaled.getPixels(pixels, 0, TILE_SIZE, 0, 0, TILE_SIZE, TILE_SIZE)
        val input = FloatArray(3 * pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            input[i] = ((p ushr 16) and 0xFF) / 255f
            input[pixels.size + i] = ((p ushr 8) and 0xFF) / 255f
            input[pixels.size * 2 + i] = (p and 0xFF) / 255f
        }
        if (scaled !== tile && !scaled.isRecycled) scaled.recycle()

        val outputTensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(input),
            longArrayOf(1, 3, TILE_SIZE.toLong(), TILE_SIZE.toLong()),
        )
        return outputTensor.use { imageTensor ->
            session.run(mapOf("input" to imageTensor)).use { results ->
                val outputData = extractFloatArray(results.get(0))
                if (outputData.size != TILE_SIZE * TILE_SIZE * 3) return@use null
                tensorToBitmap(outputData, TILE_SIZE, TILE_SIZE, strength, tile)
            }
        }
    }

    private fun tensorToBitmap(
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

    private fun blendTileInto(
        output: Bitmap,
        tile: Bitmap,
        left: Int,
        top: Int,
        tileWidth: Int,
        tileHeight: Int,
        blendWindow: FloatArray,
        tileSize: Int,
    ) {
        for (ty in 0 until tileHeight) {
            for (tx in 0 until tileWidth) {
                val ox = left + tx
                val oy = top + ty
                if (ox >= output.width || oy >= output.height) continue

                val blend = blendWindow[ty * tileSize + tx]
                val tilePixel = tile.getPixel(tx, ty)
                val outPixel = output.getPixel(ox, oy)

                val r = (AndroidColor.red(tilePixel) * blend + AndroidColor.red(outPixel) * (1 - blend)).toInt()
                val g = (AndroidColor.green(tilePixel) * blend + AndroidColor.green(outPixel) * (1 - blend)).toInt()
                val b = (AndroidColor.blue(tilePixel) * blend + AndroidColor.blue(outPixel) * (1 - blend)).toInt()
                val a = AndroidColor.alpha(outPixel)

                output.setPixel(ox, oy, AndroidColor.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255)))
            }
        }
    }

    private fun blendWeight(index: Int, overlap: Int, size: Int): Float {
        if (index < overlap) {
            return index.toFloat() / overlap
        }
        if (index >= size - overlap) {
            return (size - index).toFloat() / overlap
        }
        return 1f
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
        const val TILE_SIZE = 512
        const val OVERLAP = 32
    }
}
