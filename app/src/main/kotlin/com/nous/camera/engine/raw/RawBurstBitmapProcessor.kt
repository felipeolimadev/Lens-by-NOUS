package com.nous.camera.engine.raw

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Stable boundary between RAW capture and the single-bitmap reveal pipeline. */
interface RawBurstBitmapProcessor {
    suspend fun process(
        jpegUri: String,
        jpegBitmap: Bitmap,
        payload: RawBurstCaptureController.RawCapturePayload,
    ): RawBurstBitmapResult?
}

data class RawBurstBitmapResult(
    val bitmap: Bitmap,
    val acceleratorLabel: String = "HDR+ RAW + Laplacian Exposure Fusion",
)

/**
 * Adapter for the native-session merger contract. It owns no capture state and never changes the
 * JPEG source of truth. A failed merge, geometry mismatch, orientation mismatch, or motion
 * metadata error returns null so the caller can continue with JPEG and HVI. The RAW handoff is
 * sequential after JPEG, with a bounded timestamp window rather than simultaneous ZSL; the
 * structural proxy gate below is the final guard against a scene change in that window.
 */
class HdrPlusRawBurstBitmapProcessor(
    private val context: Context,
    private val merger: HdrPlusBurstMerger = HdrPlusBurstMerger(),
) : RawBurstBitmapProcessor {
    override suspend fun process(
        jpegUri: String,
        jpegBitmap: Bitmap,
        payload: RawBurstCaptureController.RawCapturePayload,
    ): RawBurstBitmapResult? = withContext(Dispatchers.Default) {
        if (!RawBurstProcessingContract.isEligible(payload, jpegUri, jpegBitmap.width, jpegBitmap.height)) {
            return@withContext null
        }

        var fusedBitmap: Bitmap? = null
        var orientedBitmap: Bitmap? = null
        var outputBitmap: Bitmap? = null
        try {
            val anchor = payload.frames.minByOrNull {
                it.metadata.integratedAngularMotionRadians
            } ?: return@withContext null
            val ccm = anchor.metadata.colorCorrectionTransform
                ?.takeIf { it.size == 9 && it.all(Float::isFinite) }
                ?.let(::ColorCorrectionMatrix)
                ?: ColorCorrectionMatrix.IDENTITY
            val awb = RawBurstProcessingContract.resolveCameraAwb(anchor.metadata)

            // FC4 is intentionally not involved. Camera gains are applied by the merger before
            // its CCM stage. NEURAL_AWB remains a separate, unavailable operation.
            val linear = merger.mergeToExposureFusedRgb(
                frames = payload.frames,
                awb = awb,
                ccm = ccm,
            )
            fusedBitmap = linearToBitmap(linear)
            orientedBitmap = applyExifOrientation(fusedBitmap, jpegUri)
            if (!RawBurstProcessingContract.isAspectCompatible(
                    orientedBitmap.width,
                    orientedBitmap.height,
                    jpegBitmap.width,
                    jpegBitmap.height,
                )
            ) {
                return@withContext null
            }

            outputBitmap = if (
                orientedBitmap.width == jpegBitmap.width && orientedBitmap.height == jpegBitmap.height
            ) {
                orientedBitmap
            } else {
                Bitmap.createScaledBitmap(
                    orientedBitmap,
                    jpegBitmap.width,
                    jpegBitmap.height,
                    true,
                )
            }
            if (outputBitmap !== orientedBitmap) orientedBitmap.recycle()
            orientedBitmap = null
            if (outputBitmap !== fusedBitmap) fusedBitmap.recycle()
            fusedBitmap = null
            if (!RawBurstProcessingContract.isStructurallyCompatible(jpegBitmap, outputBitmap)) {
                outputBitmap.recycle()
                outputBitmap = null
                return@withContext null
            }
            RawBurstBitmapResult(outputBitmap)
        } catch (_: Throwable) {
            null
        } finally {
            if (fusedBitmap != null && fusedBitmap !== outputBitmap && !fusedBitmap.isRecycled) {
                fusedBitmap.recycle()
            }
            if (orientedBitmap != null && orientedBitmap !== outputBitmap && !orientedBitmap.isRecycled) {
                orientedBitmap.recycle()
            }
        }
    }

    private fun linearToBitmap(frame: LinearRgbFrame): Bitmap {
        val pixels = IntArray(frame.width * frame.height)
        for (index in pixels.indices) {
            val base = index * LinearRgbFrame.CHANNELS
            val red = linearToSrgb(frame.pixels[base])
            val green = linearToSrgb(frame.pixels[base + 1])
            val blue = linearToSrgb(frame.pixels[base + 2])
            pixels[index] = (0xFF shl 24) or
                (red shl 16) or
                (green shl 8) or
                blue
        }
        return Bitmap.createBitmap(pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
    }

    private fun linearToSrgb(value: Float): Int {
        val clamped = value.coerceIn(0f, 1f)
        val encoded = if (clamped <= 0.0031308f) {
            clamped * 12.92f
        } else {
            1.055f * clamped.toDouble().pow(1.0 / 2.4).toFloat() - 0.055f
        }
        return (encoded.coerceIn(0f, 1f) * 255f).roundToInt()
    }

    private fun applyExifOrientation(bitmap: Bitmap, jpegUri: String): Bitmap {
        val orientation = runCatching {
            context.contentResolver.openInputStream(Uri.parse(jpegUri))?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val transformed = Bitmap.createBitmap(
            bitmap,
            0,
            0,
            bitmap.width,
            bitmap.height,
            matrix,
            true,
        )
        if (transformed !== bitmap) bitmap.recycle()
        return transformed
    }
}

object RawBurstProcessingContract {
    private const val STRUCTURAL_PROXY_SIZE = 32
    private const val STRUCTURAL_SIMILARITY_THRESHOLD = 0.65f

    internal fun resolveCameraAwb(
        metadata: RawBurstCaptureController.RawFrameMetadata,
    ): AwbGains {
        val gains = metadata.effectiveColorCorrectionGains
        if (gains.size != 4 || gains.any { !it.isFinite() || it <= 0f }) {
            return AwbGains.IDENTITY
        }
        return AwbGains(
            red = gains[0],
            green = ((gains[1] + gains[2]) * 0.5f).takeIf { it.isFinite() && it > 0f } ?: 1f,
            blue = gains[3],
        )
    }

    fun isEligible(
        payload: RawBurstCaptureController.RawCapturePayload,
        jpegUri: String,
        jpegWidth: Int,
        jpegHeight: Int,
    ): Boolean {
        if (payload.jpegUri != jpegUri || jpegWidth <= 0 || jpegHeight <= 0) return false
        if (payload.frames.size !in RawBurstCaptureController.MIN_BURST_FRAMES..RawBurstCaptureController.MAX_BURST_FRAMES) {
            return false
        }
        if (!RawCaptureSupport.isValidPayload(payload, payload.frames.size)) return false
        if (payload.frames.any {
                val motion = it.metadata.integratedAngularMotionRadians
                !motion.isFinite() || motion < 0f
            }
        ) return false
        val first = payload.frames.first()
        return payload.frames.all {
            it.width == first.width &&
                it.height == first.height &&
                it.metadata.cfa == first.metadata.cfa
        } && isAspectCompatible(first.width, first.height, jpegWidth, jpegHeight)
    }

    fun isAspectCompatible(rawWidth: Int, rawHeight: Int, jpegWidth: Int, jpegHeight: Int): Boolean {
        if (rawWidth <= 0 || rawHeight <= 0 || jpegWidth <= 0 || jpegHeight <= 0) return false
        val rawAspect = rawWidth.toDouble() / rawHeight.toDouble()
        val jpegAspect = jpegWidth.toDouble() / jpegHeight.toDouble()
        val directError = abs(rawAspect - jpegAspect) / jpegAspect
        val rotatedError = abs(1.0 / rawAspect - jpegAspect) / jpegAspect
        return minOf(directError, rotatedError) <= ASPECT_TOLERANCE
    }

    /**
     * Compares only normalized local gradients, so exposure and Mertens tone mapping do not
     * reject an otherwise matching scene. The proxy is sampled after RAW orientation and output
     * scaling, which also makes the comparison independent of sensor resolution.
     */
    internal fun isStructurallyCompatible(jpeg: Bitmap, orientedRaw: Bitmap): Boolean =
        structuralSimilarity(
            bitmapProxy(jpeg),
            bitmapProxy(orientedRaw),
            STRUCTURAL_PROXY_SIZE,
            STRUCTURAL_PROXY_SIZE,
        ) >= STRUCTURAL_SIMILARITY_THRESHOLD

    internal fun structuralSimilarity(
        first: FloatArray,
        second: FloatArray,
        width: Int,
        height: Int,
    ): Float {
        if (width < 3 || height < 3 || first.size != width * height || second.size != first.size) {
            return 0f
        }
        val firstGradients = gradientMagnitudes(first, width, height)
        val secondGradients = gradientMagnitudes(second, width, height)
        val firstMean = firstGradients.average().toFloat()
        val secondMean = secondGradients.average().toFloat()
        var dot = 0.0
        var firstEnergy = 0.0
        var secondEnergy = 0.0
        for (index in firstGradients.indices) {
            val firstCentered = firstGradients[index] - firstMean
            val secondCentered = secondGradients[index] - secondMean
            dot += firstCentered * secondCentered
            firstEnergy += firstCentered * firstCentered
            secondEnergy += secondCentered * secondCentered
        }
        if (firstEnergy <= STRUCTURAL_EPSILON || secondEnergy <= STRUCTURAL_EPSILON) return 0f
        return (dot / kotlin.math.sqrt(firstEnergy * secondEnergy)).toFloat().coerceIn(-1f, 1f)
    }

    private fun bitmapProxy(bitmap: Bitmap): FloatArray {
        val proxy = FloatArray(STRUCTURAL_PROXY_SIZE * STRUCTURAL_PROXY_SIZE)
        for (y in 0 until STRUCTURAL_PROXY_SIZE) {
            val sourceY = ((y + 0.5f) * bitmap.height / STRUCTURAL_PROXY_SIZE).toInt()
                .coerceIn(0, bitmap.height - 1)
            for (x in 0 until STRUCTURAL_PROXY_SIZE) {
                val sourceX = ((x + 0.5f) * bitmap.width / STRUCTURAL_PROXY_SIZE).toInt()
                    .coerceIn(0, bitmap.width - 1)
                val pixel = bitmap.getPixel(sourceX, sourceY)
                val red = (pixel shr 16 and 0xff) / 255f
                val green = (pixel shr 8 and 0xff) / 255f
                val blue = (pixel and 0xff) / 255f
                proxy[y * STRUCTURAL_PROXY_SIZE + x] =
                    0.2126f * red + 0.7152f * green + 0.0722f * blue
            }
        }
        return proxy
    }

    private fun gradientMagnitudes(samples: FloatArray, width: Int, height: Int): FloatArray {
        val gradients = FloatArray(samples.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val left = samples[y * width + (x - 1).coerceAtLeast(0)]
                val right = samples[y * width + (x + 1).coerceAtMost(width - 1)]
                val top = samples[(y - 1).coerceAtLeast(0) * width + x]
                val bottom = samples[(y + 1).coerceAtMost(height - 1) * width + x]
                val dx = (right - left) * 0.5f
                val dy = (bottom - top) * 0.5f
                gradients[y * width + x] = kotlin.math.sqrt(dx * dx + dy * dy)
            }
        }
        return gradients
    }

    private const val ASPECT_TOLERANCE = 0.01
    private const val STRUCTURAL_EPSILON = 1e-10
}
