package com.nous.camera.next.capture

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Same-shutter JPEG bytes, no bitmap decode or recompression. IS_PENDING hides incomplete files. */
internal object JpegStore {
    private val revision=MutableStateFlow(0L)
    val changes=revision.asStateFlow()
    // Scoped storage exposes this app's own JPEGs without broad gallery permission.
    // Restrict the query to our capture directory and generated names.
    fun photos(context: Context): List<LabPhoto> {
        val collection=MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns=arrayOf(MediaStore.Images.Media._ID,MediaStore.Images.Media.DATE_ADDED)
        val selection="${MediaStore.Images.Media.RELATIVE_PATH}=? AND ${MediaStore.Images.Media.DISPLAY_NAME} LIKE ? AND ${MediaStore.Images.Media.IS_PENDING}=0 AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME}=?"
        return buildList {
            context.contentResolver.query(collection,columns,selection,
                arrayOf("Pictures/LensNext/","LensNext_%",context.packageName),
                "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC")?.use { cursor ->
                while(cursor.moveToNext()) add(LabPhoto(ContentUris.withAppendedId(collection,cursor.getLong(0)),
                    "Captura JPEG",cursor.getLong(1)*1000))
            } ?: error("guided_gallery_unavailable")
        }
    }
    fun save(context: Context, bytes: ByteArray): Uri {
        require(bytes.size >= 4 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte())
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "LensNext_${UUID.randomUUID()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/LensNext")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        var published = false
        try {
            resolver.openOutputStream(uri, "w")?.use { stream -> stream.write(bytes); stream.flush() }
                ?: error("No output stream")
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null) == 1)
            published = true
            revision.update { it+1 }
            return uri
        } finally {
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
    }
}
