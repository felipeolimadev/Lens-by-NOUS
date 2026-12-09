package com.nous.camera.engine.router

import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Runs the bundled HVI-CIDNet Generalization model on a bounded proportional
 * proxy. The model is deliberately opened lazily and all ONNX objects belong
 * to the same single inference thread.
 */
class OnnxNightEnhancerRunner(
    private val resolveModelPath: () -> String?,
    private val assetAvailable: () -> Boolean = { false },
    private val ensureModelPath: suspend () -> String? = { null },
) : Closeable {

    private val inferenceDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nous-hvi-cidnet").apply { isDaemon = true }
        }.asCoroutineDispatcher()

    private val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var loadedPath: String? = null

    /** True when the packaged asset or its verified private copy is available. */
    fun isAvailable(): Boolean = assetAvailable() || resolveModelPath() != null

    /**
     * Enhances a night image and returns a full-resolution, detail-preserving
     * blend. A null result is a safe signal for the router to keep its input.
     */
    suspend fun enhance(
        bitmap: Bitmap,
        strength: Float,
        protection: NightEnhancementProtection = NightEnhancementProtection(),
    ): Bitmap? = withContext(inferenceDispatcher) {
        if (protection.isIntentionalLowKeyNight) return@withContext null
        val path = resolveModelPath() ?: ensureModelPath() ?: return@withContext null
        val activeSession = getOrCreateSession(path) ?: return@withContext null
        var proxyBitmap: Bitmap? = null
        var enhancedProxy: Bitmap? = null
        try {
            val geometry = ProxyGeometry.forBitmap(bitmap)
            proxyBitmap = Bitmap.createScaledBitmap(bitmap, geometry.proxyWidth, geometry.proxyHeight, true)
            val input = prepareInput(proxyBitmap, geometry)
            val output = runModel(activeSession, input, geometry) ?: return@withContext null
            enhancedProxy = outputToBitmap(output, geometry)
            blendWithOriginal(bitmap, proxyBitmap, enhancedProxy, strength, protection)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            if (enhancedProxy != null && enhancedProxy !== bitmap && !enhancedProxy.isRecycled) {
                enhancedProxy.recycle()
            }
            if (proxyBitmap != null && proxyBitmap !== bitmap && !proxyBitmap.isRecycled) {
                proxyBitmap.recycle()
            }
        }
    }

    private fun runModel(
        activeSession: OrtSession,
        input: FloatArray,
        geometry: ProxyGeometry,
    ): FloatArray? {
        val inputName = activeSession.inputNames.singleOrNull() ?: return null
        if (activeSession.outputNames.singleOrNull() == null) return null
        if (!hasExpectedContract(activeSession)) return null

        OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(input),
            longArrayOf(1L, 3L, geometry.paddedHeight.toLong(), geometry.paddedWidth.toLong()),
        ).use { imageTensor ->
            activeSession.run(mapOf(inputName to imageTensor)).use { results ->
                val result = results.get(0) ?: return null
                val values = flattenFloatValue(result.value)
                val expected = 3 * geometry.paddedWidth * geometry.paddedHeight
                if (values.size != expected || values.any { !it.isFinite() }) return null
                return values
            }
        }
    }

    private fun hasExpectedContract(activeSession: OrtSession): Boolean {
        val inputInfo = activeSession.inputInfo.values.singleOrNull()?.info as? TensorInfo ?: return false
        val outputInfo = activeSession.outputInfo.values.singleOrNull()?.info as? TensorInfo ?: return false
        if (inputInfo.type != ai.onnxruntime.OnnxJavaType.FLOAT ||
            outputInfo.type != ai.onnxruntime.OnnxJavaType.FLOAT
        ) {
            return false
        }
        return hasImageShape(inputInfo.shape) && hasImageShape(outputInfo.shape)
    }

    private fun hasImageShape(shape: LongArray): Boolean =
        shape.size == 4 && shape[1] == 3L

    private fun prepareInput(bitmap: Bitmap, geometry: ProxyGeometry): FloatArray {
        val sourcePixels = IntArray(geometry.proxyWidth * geometry.proxyHeight)
        bitmap.getPixels(
            sourcePixels,
            0,
            geometry.proxyWidth,
            0,
            0,
            geometry.proxyWidth,
            geometry.proxyHeight,
        )
        val planeSize = geometry.paddedWidth * geometry.paddedHeight
        val input = FloatArray(planeSize * 3)
        for (y in 0 until geometry.paddedHeight) {
            val sourceY = y.coerceAtMost(geometry.proxyHeight - 1)
            for (x in 0 until geometry.paddedWidth) {
                val sourceX = x.coerceAtMost(geometry.proxyWidth - 1)
                val pixel = sourcePixels[sourceY * geometry.proxyWidth + sourceX]
                val index = y * geometry.paddedWidth + x
                input[index] = ((pixel ushr 16) and 0xFF) / 255f
                input[planeSize + index] = ((pixel ushr 8) and 0xFF) / 255f
                input[2 * planeSize + index] = (pixel and 0xFF) / 255f
            }
        }
        return input
    }

    private fun outputToBitmap(output: FloatArray, geometry: ProxyGeometry): Bitmap {
        val planeSize = geometry.paddedWidth * geometry.paddedHeight
        val pixels = IntArray(geometry.proxyWidth * geometry.proxyHeight)
        for (y in 0 until geometry.proxyHeight) {
            for (x in 0 until geometry.proxyWidth) {
                val outputIndex = y * geometry.paddedWidth + x
                val r = (output[outputIndex].coerceIn(0f, 1f) * 255f).roundToInt()
                val g = (output[planeSize + outputIndex].coerceIn(0f, 1f) * 255f).roundToInt()
                val b = (output[2 * planeSize + outputIndex].coerceIn(0f, 1f) * 255f).roundToInt()
                pixels[y * geometry.proxyWidth + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(
            pixels,
            geometry.proxyWidth,
            geometry.proxyHeight,
            Bitmap.Config.ARGB_8888,
        )
    }

    private fun blendWithOriginal(
        original: Bitmap,
        proxyOriginal: Bitmap,
        enhanced: Bitmap,
        requestedStrength: Float,
        protection: NightEnhancementProtection,
    ): Bitmap {
        val width = original.width
        val height = original.height
        val pw = proxyOriginal.width
        val ph = proxyOriginal.height
        require(enhanced.width == pw && enhanced.height == ph)
        val before = IntArray(pw * ph)
        val after = IntArray(pw * ph)
        proxyOriginal.getPixels(before, 0, pw, 0, 0, pw, ph)
        enhanced.getPixels(after, 0, pw, 0, 0, pw, ph)
        val skyGeometry = protection.maskGeometry(protection.skyMask, width, height)
        val skinGeometry = protection.maskGeometry(protection.skinMask, width, height)
        val baseStrength = NightEnhancementSafety.baseBlendStrength(requestedStrength, protection.noiseEstimate)
        val result = original.copy(Bitmap.Config.ARGB_8888, true)
        val row = IntArray(width)
        try {
            for (y in 0 until height) {
                original.getPixels(row, 0, width, 0, y, width, 1)
                val fy = ((y + 0.5f) * ph / height - 0.5f).coerceIn(0f, (ph - 1).toFloat())
                val y0 = fy.toInt()
                val y1 = (y0 + 1).coerceAtMost(ph - 1)
                val ty = fy - y0
                for (x in 0 until width) {
                    val p = row[x]
                    val r = (p ushr 16) and 255
                    val g = (p ushr 8) and 255
                    val b = p and 255
                    val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                    val peak = maxOf(r, g, b) / 255f
                    val index = y * width + x
                    var blend = baseStrength
                    blend *= 1f - 0.82f * protection.maskWeight(protection.skyMask, index, width, height, skyGeometry)
                    blend *= 1f - 0.45f * protection.maskWeight(protection.skinMask, index, width, height, skinGeometry)
                    if (peak > 0.90f) blend *= 0.18f
                    if (luma < 0.035f && protection.noiseEstimate > 0.018f) blend *= 0.45f
                    val fx = ((x + 0.5f) * pw / width - 0.5f).coerceIn(0f, (pw - 1).toFloat())
                    val x0 = fx.toInt()
                    val x1 = (x0 + 1).coerceAtMost(pw - 1)
                    val tx = fx - x0
                    fun delta(shift: Int): Float {
                        fun at(px: Int, py: Int): Float {
                            val i = py * pw + px
                            return (((after[i] ushr shift) and 255) - ((before[i] ushr shift) and 255)).toFloat()
                        }
                        val top = at(x0, y0) * (1f - tx) + at(x1, y0) * tx
                        val bottom = at(x0, y1) * (1f - tx) + at(x1, y1) * tx
                        return (top * (1f - ty) + bottom * ty).coerceIn(-64f, 64f)
                    }
                    // Transfer only the low-frequency correction, never the resized photograph.
                    row[x] = (p and -0x1000000) or
                        ((r + delta(16) * blend).roundToInt().coerceIn(0, 255) shl 16) or
                        ((g + delta(8) * blend).roundToInt().coerceIn(0, 255) shl 8) or
                        (b + delta(0) * blend).roundToInt().coerceIn(0, 255)
                }
                result.setPixels(row, 0, width, 0, y, width, 1)
            }
            return result
        } catch (error: Throwable) {
            result.recycle()
            throw error
        }
    }

    private fun getOrCreateSession(path: String): OrtSession? {
        if (loadedPath == path) return session
        session?.close()
        session = null
        loadedPath = null
        return try {
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(INTRA_OP_THREADS)
                options.setInterOpNumThreads(1)
                options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                environment.createSession(path, options).also {
                    session = it
                    loadedPath = path
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun invalidateLoadedModel() {
        runBlocking(inferenceDispatcher) {
            session?.close()
            session = null
            loadedPath = null
        }
    }

    override fun close() {
        runCatching { invalidateLoadedModel() }
        inferenceDispatcher.close()
    }

    companion object {
        const val MAX_PROXY_SIDE = 512
        const val PADDING_MULTIPLE = 16
        private const val INTRA_OP_THREADS = 2
    }
}

data class NightEnhancementProtection(
    val isIntentionalLowKeyNight: Boolean = false,
    val noiseEstimate: Float = 0f,
    val skyMask: FloatArray = floatArrayOf(),
    val skinMask: FloatArray = floatArrayOf(),
) {
    internal fun maskGeometry(mask: FloatArray, width: Int, height: Int): MaskGeometry? =
        MaskGeometry.from(mask.size, width, height)

    internal fun maskWeight(
        mask: FloatArray,
        index: Int,
        width: Int,
        height: Int,
        geometry: MaskGeometry? = maskGeometry(mask, width, height),
    ): Float {
        if (mask.isEmpty()) return 0f
        if (index !in 0 until (width * height)) return 0f
        val resolved = geometry ?: return 0f
        val x = index % width
        val y = index / width
        val sourceX = (x * resolved.width / width).coerceIn(0, resolved.width - 1)
        val sourceY = (y * resolved.height / height).coerceIn(0, resolved.height - 1)
        return mask[sourceY * resolved.width + sourceX].coerceIn(0f, 1f)
    }
}

internal data class MaskGeometry(val width: Int, val height: Int) {
    companion object {
        fun from(size: Int, targetWidth: Int, targetHeight: Int): MaskGeometry? {
            if (size <= 0 || targetWidth <= 0 || targetHeight <= 0) return null
            if (size == targetWidth * targetHeight) return MaskGeometry(targetWidth, targetHeight)
            val targetAspect = targetWidth.toDouble() / targetHeight.toDouble()
            val limit = sqrt(size.toDouble()).toInt()
            var best: MaskGeometry? = null
            var bestError = Double.POSITIVE_INFINITY
            for (candidate in 1..limit) {
                if (size % candidate != 0) continue
                val paired = size / candidate
                for (candidateWidth in intArrayOf(candidate, paired)) {
                    val candidateHeight = size / candidateWidth
                    val error = abs(ln((candidateWidth.toDouble() / candidateHeight) / targetAspect))
                    if (error < bestError) {
                        bestError = error
                        best = MaskGeometry(candidateWidth, candidateHeight)
                    }
                }
            }
            return best
        }
    }
}

internal data class ProxyGeometry(
    val proxyWidth: Int,
    val proxyHeight: Int,
    val paddedWidth: Int,
    val paddedHeight: Int,
) {
    companion object {
        fun forBitmap(bitmap: Bitmap): ProxyGeometry = forSize(bitmap.width, bitmap.height)

        fun forSize(width: Int, height: Int): ProxyGeometry {
            require(width > 0 && height > 0)
            val scale = minOf(1f, OnnxNightEnhancerRunner.MAX_PROXY_SIDE.toFloat() / maxOf(width, height).toFloat())
            val proxyWidth = (width * scale).roundToInt().coerceAtLeast(1)
            val proxyHeight = (height * scale).roundToInt().coerceAtLeast(1)
            return ProxyGeometry(
                proxyWidth = proxyWidth,
                proxyHeight = proxyHeight,
                paddedWidth = roundUp(proxyWidth, OnnxNightEnhancerRunner.PADDING_MULTIPLE),
                paddedHeight = roundUp(proxyHeight, OnnxNightEnhancerRunner.PADDING_MULTIPLE),
            )
        }

        private fun roundUp(value: Int, multiple: Int): Int =
            ((value + multiple - 1) / multiple) * multiple
    }
}

internal object NightEnhancementSafety {
    fun baseBlendStrength(requestedStrength: Float, noiseEstimate: Float): Float {
        val requested = requestedStrength.coerceIn(0f, 1f)
        val noiseAttenuation = 1f - (noiseEstimate.coerceAtLeast(0f) / 0.05f).coerceIn(0f, 0.65f)
        return (requested * 0.80f * noiseAttenuation).coerceIn(0f, 1f)
    }
}

private fun flattenFloatValue(value: Any?): FloatArray = when (value) {
    is FloatArray -> value
    is Array<*> -> value.flatMap { flattenFloatValue(it).asList() }.toFloatArray()
    is List<*> -> value.flatMap { flattenFloatValue(it).asList() }.toFloatArray()
    else -> FloatArray(0)
}
