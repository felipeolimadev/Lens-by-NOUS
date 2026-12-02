package com.nous.camera.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.nous.camera.core.model.repository.LoadedPhotoBuffers
import com.nous.camera.core.model.repository.MediaLoader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Carregador seguro de imagens via ContentResolver com subamostragem por potencia de 2
 * e normalizacao de orientacao EXIF antes da exibicao e processamento.
 */
class ExifBitmapLoader(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MediaLoader {

    override suspend fun loadPhoto(
        sourceUri: Uri,
        maxNativeMegapixels: Int,
        maxPreviewSidePx: Int,
    ): LoadedPhotoBuffers = withContext(ioDispatcher) {
        val resolver = context.contentResolver
        val maxPixels = maxNativeMegapixels.coerceAtLeast(1).toLong() * ONE_MEGAPIXEL

        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        val boundsStream = resolver.openInputStream(sourceUri)
            ?: throw IOException("Nao foi possivel abrir a imagem selecionada.")
        boundsStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOptions)
        }

        val rawWidth = boundsOptions.outWidth
        val rawHeight = boundsOptions.outHeight
        if (rawWidth <= 0 || rawHeight <= 0) {
            throw IllegalArgumentException("Imagem invalida ou corrompida: dimensoes indisponiveis.")
        }

        val sampleSize = calculatePowerOfTwoSampleSize(
            width = rawWidth,
            height = rawHeight,
            maxPixels = maxPixels,
        )

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }

        val decodeStream = resolver.openInputStream(sourceUri)
            ?: throw IOException("Nao foi possivel abrir a imagem selecionada.")
        val decodedBitmap = decodeStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: throw IOException("Nao foi possivel decodificar os pixels da imagem.")

        val argbBitmap = ensureArgb8888(decodedBitmap)
        val orientation = readExifOrientation(sourceUri)
        val nativeBitmap = applyExifOrientation(argbBitmap, orientation)
        val previewBitmap = createPreviewBitmap(
            nativeBitmap = nativeBitmap,
            maxPreviewSidePx = maxPreviewSidePx.coerceAtLeast(1),
        )

        LoadedPhotoBuffers(
            nativeBitmap = nativeBitmap,
            previewBitmap = previewBitmap,
        )
    }

    private fun readExifOrientation(sourceUri: Uri): Int =
        runCatching {
            context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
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
        if (transformed !== bitmap) {
            bitmap.recycle()
        }
        return ensureArgb8888(transformed)
    }

    private fun ensureArgb8888(bitmap: Bitmap): Bitmap {
        if (bitmap.config == Bitmap.Config.ARGB_8888) {
            return bitmap
        }
        val converted = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        bitmap.recycle()
        return converted
    }

    private fun createPreviewBitmap(nativeBitmap: Bitmap, maxPreviewSidePx: Int): Bitmap {
        val longestSide = max(nativeBitmap.width, nativeBitmap.height)
        if (longestSide <= maxPreviewSidePx) {
            return nativeBitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        val scale = maxPreviewSidePx.toFloat() / longestSide.toFloat()
        val targetWidth = (nativeBitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (nativeBitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(nativeBitmap, targetWidth, targetHeight, true)
    }

    private fun calculatePowerOfTwoSampleSize(
        width: Int,
        height: Int,
        maxPixels: Long,
    ): Int {
        var inSampleSize = 1
        while (true) {
            val sampledWidth = (width.toLong() + inSampleSize - 1L) / inSampleSize
            val sampledHeight = (height.toLong() + inSampleSize - 1L) / inSampleSize
            if (sampledWidth * sampledHeight <= maxPixels) {
                break
            }
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private companion object {
        const val ONE_MEGAPIXEL = 1_000_000L
    }
}
