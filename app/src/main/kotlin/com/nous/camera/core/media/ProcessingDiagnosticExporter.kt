package com.nous.camera.core.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.nous.camera.BuildConfig
import com.nous.camera.core.model.ProcessingLogFormatter
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProcessingDiagnosticExporter(private val context: Context) {
    suspend fun export(
        sourceUri: Uri,
        processed: Bitmap,
        processingLog: String,
        intensityPercent: Int,
    ): Uri = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw IOException("Exportação para Downloads requer Android 10 ou superior.")
        }
        val now = System.currentTimeMillis()
        val fileName = "NOUS_Diagnostic_${now}.zip"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NOUS")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val zipUri = context.contentResolver.insert(collection, values)
            ?: throw IOException("Não foi possível criar o pacote em Download/NOUS.")
        val processedTemp = File.createTempFile("nous-processed-", ".jpg", context.cacheDir)
        try {
            processedTemp.outputStream().use { output ->
                if (!processed.compress(Bitmap.CompressFormat.JPEG, 95, output)) {
                    throw IOException("Não foi possível codificar a imagem processada.")
                }
            }
            copyExif(sourceUri, processedTemp)
            context.contentResolver.openOutputStream(zipUri, "w")?.use { output ->
                ZipOutputStream(output).use { zip ->
                    zip.putNextEntry(ZipEntry("processing-log.txt"))
                    zip.write((processingLog + "\nui.final_intensity_percent=$intensityPercent\n").toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("manifest.txt"))
                    zip.write(
                        ("format_version=${ProcessingLogFormatter.FORMAT_VERSION}\n" +
                            "app_package=${context.packageName}\n" +
                            "app_version=${BuildConfig.VERSION_NAME}\n" +
                            "created_at_epoch_ms=$now\n" +
                            "intensity_percent=$intensityPercent\n" +
                            "original=original.jpg\nprocessed=processed.jpg\nexif=preserved\n")
                            .toByteArray(Charsets.UTF_8),
                    )
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("original.jpg"))
                    context.contentResolver.openInputStream(sourceUri)?.use { it.copyTo(zip) }
                        ?: throw IOException("Não foi possível ler a imagem original.")
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("processed.jpg"))
                    processedTemp.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            } ?: throw IOException("Não foi possível gravar o pacote ZIP.")
            context.contentResolver.update(zipUri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            zipUri
        } catch (error: Throwable) {
            context.contentResolver.delete(zipUri, null, null)
            throw error
        } finally {
            processedTemp.delete()
        }
    }

    private fun copyExif(sourceUri: Uri, destination: File) {
        val input = context.contentResolver.openInputStream(sourceUri) ?: return
        input.use { stream ->
            val source = ExifInterface(stream)
            val target = ExifInterface(destination)
            EXIF_TAGS.forEach { tag -> source.getAttribute(tag)?.let { target.setAttribute(tag, it) } }
            target.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            target.saveAttributes()
        }
    }

    companion object {
        private val EXIF_TAGS = listOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
        )
    }
}
