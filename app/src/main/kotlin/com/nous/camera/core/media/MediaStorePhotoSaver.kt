package com.nous.camera.core.media

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.nous.camera.core.model.SavePolicy
import com.nous.camera.core.model.repository.MediaSaver
import com.nous.camera.core.model.repository.AutoCaptureMediaSaver
import com.nous.camera.core.model.repository.SavedPhotoUris
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exportador JPEG para a galeria do sistema (Pictures/NOUS) com preservacao integral
 * de metadados EXIF seguros e orientacao normalizada.
 */
class MediaStorePhotoSaver(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MediaSaver, AutoCaptureMediaSaver {

    override suspend fun saveAutoCapture(
        sourceUri: Uri,
        captureId: String,
        nativeOriginal: Bitmap,
        nativeFinal: Bitmap,
    ): SavedPhotoUris = withContext(ioDispatcher) {
        val fileName = "NOUS_$captureId.jpg"
        val existing = findPublishedUri(fileName)
        val enhancedUri = existing ?: saveSingleJpeg(
            bitmap = nativeFinal,
            fileName = fileName,
            exifTags = readSafeExifTags(sourceUri),
        )
        SavedPhotoUris(enhancedUri = enhancedUri.toString(), originalUri = null)
    }

    override suspend fun saveAutoCaptureJpeg(
        sourceUri: Uri,
        captureId: String,
    ): SavedPhotoUris? = withContext(ioDispatcher) {
        // Keep the byte-preserving recovery copy separate from a possibly already
        // published enhanced JPEG, so a retry after a partial save can still recover
        // the original bytes without overwriting either gallery item.
        val fileName = "NOUS_${captureId}_ORIGINAL.jpg"
        val existing = findPublishedUri(fileName)
        val enhancedUri = existing ?: run {
            val resolver = context.contentResolver
            val destination = resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                buildMediaStoreValues(fileName, width = 0, height = 0, nowMs = System.currentTimeMillis()),
            ) ?: throw IOException("Nao foi possivel criar entrada na galeria para $fileName.")
            try {
                resolver.openInputStream(sourceUri)?.use { input ->
                    resolver.openOutputStream(destination)?.use { output -> input.copyTo(output) }
                        ?: throw IOException("Nao foi possivel abrir fluxo de escrita para $destination.")
                } ?: throw IOException("Nao foi possivel abrir a captura JPEG para $sourceUri.")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    resolver.update(
                        destination,
                        ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                        null,
                        null,
                    )
                }
                destination
            } catch (error: Throwable) {
                runCatching { resolver.delete(destination, null, null) }
                throw error
            }
        }
        SavedPhotoUris(enhancedUri = enhancedUri.toString(), originalUri = null)
    }

    override suspend fun saveToGallery(
        sourceUri: Uri,
        nativeOriginal: Bitmap,
        nativeFinal: Bitmap,
        savePolicy: SavePolicy,
    ): SavedPhotoUris = withContext(ioDispatcher) {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val baseName = "NOUS_$timestamp"
        val sourceExifTags = readSafeExifTags(sourceUri)

        val enhancedUri = saveSingleJpeg(
            bitmap = nativeFinal,
            fileName = "$baseName.jpg",
            exifTags = sourceExifTags,
        )

        val originalUri = when (savePolicy) {
            SavePolicy.ENHANCED_ONLY -> null
            SavePolicy.KEEP_ORIGINAL_AND_ENHANCED -> saveSingleJpeg(
                bitmap = nativeOriginal,
                fileName = "${baseName}_ORIG.jpg",
                exifTags = sourceExifTags,
            )
        }

        SavedPhotoUris(
            enhancedUri = enhancedUri.toString(),
            originalUri = originalUri?.toString(),
        )
    }

    fun createTempCaptureFile(): Pair<File, Uri> = createTempCaptureFile(context)

    private fun saveSingleJpeg(
        bitmap: Bitmap,
        fileName: String,
        exifTags: Map<String, String>,
    ): Uri {
        val resolver = context.contentResolver
        val nowMs = System.currentTimeMillis()
        val values = buildMediaStoreValues(
            fileName = fileName,
            width = bitmap.width,
            height = bitmap.height,
            nowMs = nowMs,
        )

        val destinationUri = resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values,
        ) ?: throw IOException("Nao foi possivel criar entrada na galeria para $fileName.")

        try {
            resolver.openOutputStream(destinationUri)?.use { outputStream ->
                val compressed = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, outputStream)
                if (!compressed) {
                    throw IOException("Falha ao comprimir JPEG para $fileName.")
                }
                outputStream.flush()
            } ?: throw IOException("Nao foi possivel abrir fluxo de escrita para $destinationUri.")

            writeExifToMediaStoreUri(
                resolver = resolver,
                destinationUri = destinationUri,
                exifTags = exifTags,
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publishValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(destinationUri, publishValues, null, null)
            }

            return destinationUri
        } catch (error: Throwable) {
            runCatching { resolver.delete(destinationUri, null, null) }
            throw error
        }
    }

    private fun findPublishedUri(fileName: String): Uri? {
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.IS_PENDING)
        } else {
            arrayOf(MediaStore.Images.Media._ID)
        }
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND " +
                "${MediaStore.Images.Media.RELATIVE_PATH} = ?"
        } else {
            "${MediaStore.Images.Media.DISPLAY_NAME} = ?"
        }
        val args = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(fileName, "$RELATIVE_PICTURES_DIR/")
        } else {
            arrayOf(fileName)
        }
        return context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val id = cursor.getLong(0)
            val pending = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cursor.getInt(1) != 0
            val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
            if (pending) {
                context.contentResolver.delete(uri, null, null)
                null
            } else {
                uri
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun buildMediaStoreValues(
        fileName: String,
        width: Int,
        height: Int,
        nowMs: Long,
    ): ContentValues = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
        put(MediaStore.Images.Media.MIME_TYPE, MIME_JPEG)
        put(MediaStore.Images.Media.DATE_ADDED, nowMs / 1000L)
        put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
        if (width > 0) put(MediaStore.Images.Media.WIDTH, width)
        if (height > 0) put(MediaStore.Images.Media.HEIGHT, height)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PICTURES_DIR)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        } else {
            val picturesRoot = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_PICTURES,
            )
            val nousDir = File(picturesRoot, NOUS_FOLDER_NAME).apply { mkdirs() }
            put(MediaStore.Images.Media.DATA, File(nousDir, fileName).absolutePath)
        }
    }

    private fun readSafeExifTags(sourceUri: Uri): Map<String, String> =
        runCatching {
            context.contentResolver.openInputStream(sourceUri)?.use { inputStream ->
                val sourceExif = ExifInterface(inputStream)
                buildMap {
                    for (tag in SAFE_EXIF_TAGS) {
                        val value = sourceExif.getAttribute(tag)
                        if (!value.isNullOrEmpty()) {
                            put(tag, value)
                        }
                    }
                }
            } ?: emptyMap()
        }.getOrDefault(emptyMap())

    private fun writeExifToMediaStoreUri(
        resolver: ContentResolver,
        destinationUri: Uri,
        exifTags: Map<String, String>,
    ) {
        resolver.openFileDescriptor(destinationUri, "rw")?.use { pfd ->
            val targetExif = ExifInterface(pfd.fileDescriptor)
            for ((tag, value) in exifTags) {
                targetExif.setAttribute(tag, value)
            }
            targetExif.setAttribute(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL.toString(),
            )
            targetExif.saveAttributes()
        } ?: throw IOException("Nao foi possivel abrir descritor EXIF para $destinationUri.")
    }

    companion object {
        private const val JPEG_QUALITY = 95
        private const val MIME_JPEG = "image/jpeg"
        private const val NOUS_FOLDER_NAME = "NOUS"
        private const val RELATIVE_PICTURES_DIR = "Pictures/NOUS"
        private const val CAPTURES_CACHE_DIR = "captures"

        private val SAFE_EXIF_TAGS = listOf(
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
        )

        /**
         * Cria um arquivo temporario em cacheDir/captures/ e sua URI via FileProvider
         * para saida direta de CameraX ImageCapture.
         */
        fun createTempCaptureFile(context: Context): Pair<File, Uri> {
            val capturesDir = File(context.cacheDir, CAPTURES_CACHE_DIR).apply { mkdirs() }
            val tempFile = File.createTempFile("NOUS_CAP_", ".jpg", capturesDir)
            val authority = "${context.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(context, authority, tempFile)
            return tempFile to contentUri
        }
    }
}
