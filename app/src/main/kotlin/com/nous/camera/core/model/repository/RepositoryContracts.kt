package com.nous.camera.core.model.repository

import android.graphics.Bitmap
import android.net.Uri
import com.nous.camera.core.model.AppPreferences
import com.nous.camera.core.model.IntensityPreset
import com.nous.camera.core.model.NeuralModelId
import com.nous.camera.core.model.NeuralModelItemState
import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.RollFilter
import com.nous.camera.core.model.SavePolicy
import com.nous.camera.core.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface PhotoRepository {
    fun observePhotos(filter: RollFilter): Flow<List<PhotoRecord>>
    fun observeLatestPhoto(): Flow<PhotoRecord?>
    suspend fun getById(id: Long): PhotoRecord?
    /** Optional idempotency lookup used by durable background writers. */
    suspend fun getByMediaStoreUri(uri: String): PhotoRecord? = null
    suspend fun insert(record: PhotoRecord): Long
    suspend fun deleteById(id: Long)
    suspend fun clearAll()
}

interface PreferencesRepository {
    val preferences: Flow<AppPreferences>
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setSavePolicy(policy: SavePolicy)
    suspend fun setDefaultIntensity(preset: IntensityPreset)
    suspend fun setShowFramingGrid(enabled: Boolean)
    suspend fun recordHardwareRun(deviceModel: String, accelerator: String, processingMs: Long)
}

data class LoadedPhotoBuffers(
    val nativeBitmap: Bitmap,
    val previewBitmap: Bitmap,
)

data class SavedPhotoUris(
    val enhancedUri: String,
    val originalUri: String?,
)

interface MediaLoader {
    suspend fun loadPhoto(sourceUri: Uri, maxNativeMegapixels: Int = 16, maxPreviewSidePx: Int = 1440): LoadedPhotoBuffers
}

interface MediaSaver {
    suspend fun saveToGallery(
        sourceUri: Uri,
        nativeOriginal: Bitmap,
        nativeFinal: Bitmap,
        savePolicy: SavePolicy,
    ): SavedPhotoUris
}

interface AutoCaptureMediaSaver {
    suspend fun saveAutoCapture(
        sourceUri: Uri,
        captureId: String,
        nativeOriginal: Bitmap,
        nativeFinal: Bitmap,
    ): SavedPhotoUris

    /** Publishes the original JPEG bytes without recompression for recovery paths. */
    suspend fun saveAutoCaptureJpeg(
        sourceUri: Uri,
        captureId: String,
    ): SavedPhotoUris? = null
}

interface ModelDownloadRepository {
    val modelsState: StateFlow<List<NeuralModelItemState>>
    fun resolveInstalledModelPath(id: NeuralModelId): String?
    suspend fun downloadModel(id: NeuralModelId)
    suspend fun downloadUnifiedPipelinePack()
    suspend fun deleteModel(id: NeuralModelId)
    fun refreshDiskState()
}
