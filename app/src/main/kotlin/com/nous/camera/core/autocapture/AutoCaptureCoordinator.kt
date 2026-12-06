package com.nous.camera.core.autocapture

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.nous.camera.core.database.AutoCaptureJobDao
import com.nous.camera.core.database.AutoCaptureJobEntity
import com.nous.camera.core.database.AutoCaptureJobState
import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.SceneProfile
import com.nous.camera.core.model.pipeline.PhotoEnhancementOrchestrator
import com.nous.camera.core.model.pipeline.AutomaticPhotoEnhancementOrchestrator
import com.nous.camera.core.model.repository.AutoCaptureMediaSaver
import com.nous.camera.core.model.repository.MediaLoader
import com.nous.camera.core.model.repository.PhotoRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID

data class AutoCaptureStatus(
    val id: String,
    val state: AutoCaptureJobState,
    val outputUri: String?,
    val originalUri: String?,
    val thumbnailUri: String?,
    val errorMessage: String?,
    val attempts: Int,
)

data class AutoCaptureHandle(val id: String)

/**
 * Process-independent point-and-shoot executor. The queue is durable in Room and the
 * source JPEG is copied to app-private storage before a job is inserted, so a UI
 * recreation never owns the lifetime of a capture.
 */
class AutoCaptureCoordinator(
    private val context: Context,
    private val jobDao: AutoCaptureJobDao,
    private val mediaLoader: MediaLoader,
    private val mediaSaver: AutoCaptureMediaSaver,
    private val orchestrator: PhotoEnhancementOrchestrator,
    private val photoRepository: PhotoRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxRecentJobs: Int = 24,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val drainMutex = Mutex()
    private val enqueuedSourceIds = ConcurrentHashMap<String, String>()

    val states: StateFlow<List<AutoCaptureStatus>> = jobDao.observeRecent(maxRecentJobs)
        .map { jobs -> jobs.map(::toStatus) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val latest: StateFlow<AutoCaptureStatus?> = states
        .map { it.firstOrNull() }
        .stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch {
            jobDao.requeueProcessing(System.currentTimeMillis())
            drain()
        }
    }

    /** Enqueue a CameraX or gallery URI without blocking the camera callback. */
    fun enqueue(sourceUri: Uri): AutoCaptureHandle = enqueue(sourceUri.toString())

    fun enqueue(sourceUriString: String): AutoCaptureHandle {
        enqueuedSourceIds[sourceUriString]?.let { return AutoCaptureHandle(it) }
        val id = autoCaptureJobId(sourceUriString)
        enqueuedSourceIds.putIfAbsent(sourceUriString, id)?.let { return AutoCaptureHandle(it) }
        if (enqueuedSourceIds.size >= MAX_IN_FLIGHT_KEYS) {
            enqueuedSourceIds.keys.firstOrNull()?.let(enqueuedSourceIds::remove)
        }
        scope.launch {
            try {
                if (jobDao.getBySourceUri(sourceUriString) != null) return@launch
                val durableUri = copyToDurableSource(Uri.parse(sourceUriString), id)
                val now = System.currentTimeMillis()
                val inserted = jobDao.insert(
                    AutoCaptureJobEntity(
                        id = id,
                        sourceUri = sourceUriString,
                        state = AutoCaptureJobState.QUEUED.name,
                        outputUri = null,
                        originalUri = durableUri.toString(),
                        errorMessage = null,
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now,
                        attempts = 0,
                    ),
                )
                if (inserted != -1L) scheduleDrain()
            } catch (error: Throwable) {
                val now = System.currentTimeMillis()
                jobDao.insert(
                    AutoCaptureJobEntity(
                        id = id,
                        sourceUri = sourceUriString,
                        state = AutoCaptureJobState.FAILED.name,
                        outputUri = null,
                        originalUri = sourceUriString,
                        errorMessage = error.message ?: "Não foi possível tornar a captura recuperável.",
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now,
                        attempts = 0,
                    ),
                )
            }
        }
        return AutoCaptureHandle(id)
    }

    fun retry(id: String) {
        scope.launch {
            val current = jobDao.getById(id) ?: return@launch
            if (current.state != AutoCaptureJobState.FAILED.name) return@launch
            val queued = jobDao.updateState(
                id = id,
                expectedState = AutoCaptureJobState.FAILED.name,
                state = AutoCaptureJobState.QUEUED.name,
                outputUri = null,
                originalUri = current.originalUri ?: current.sourceUri,
                errorMessage = null,
                updatedAtEpochMs = System.currentTimeMillis(),
                attempts = current.attempts,
            )
            if (queued == 1) scheduleDrain()
        }
    }

    private fun scheduleDrain() {
        // Every enqueue wakes the worker. Mutex serialization makes concurrent wake-ups cheap,
        // and launching unconditionally avoids a race with a drain that is about to return.
        scope.launch { drain() }
    }

    private suspend fun drain() {
        drainMutex.withLock {
            var queued = jobDao.nextQueued()
            while (queued != null) {
                process(queued)
                queued = jobDao.nextQueued()
            }
        }
    }

    private suspend fun process(job: AutoCaptureJobEntity) {
        val startedAtMs = System.currentTimeMillis()
        val attempts = job.attempts + 1
        val claimed = jobDao.updateState(
            id = job.id,
            expectedState = AutoCaptureJobState.QUEUED.name,
            state = AutoCaptureJobState.PROCESSING.name,
            outputUri = job.outputUri,
            originalUri = job.originalUri ?: job.sourceUri,
            errorMessage = null,
            updatedAtEpochMs = System.currentTimeMillis(),
            attempts = attempts,
        )
        if (claimed != 1) return

        val sourceUri = Uri.parse(job.originalUri ?: job.sourceUri)
        val originalUriString = sourceUri.toString()
        var nativeOriginal: Bitmap? = null
        var preview: Bitmap? = null
        var nativeEnhanced: Bitmap? = null
        try {
            val buffers = mediaLoader.loadPhoto(sourceUri)
            nativeOriginal = buffers.nativeBitmap
            preview = buffers.previewBitmap
            val automaticOrchestrator = orchestrator as? AutomaticPhotoEnhancementOrchestrator
            val automaticResult = automaticOrchestrator?.enhanceAutomatically(
                nativeOriginal = nativeOriginal,
                previewOriginal = preview,
            )
            val result = automaticResult?.enhancement ?: orchestrator.enhance(nativeOriginal, preview)
            nativeEnhanced = automaticResult?.selectedBitmap ?: result.nativeEnhanced
            val usedCandidate = automaticResult?.usedCandidate ?: true
            if (!usedCandidate) {
                val fallback = mediaSaver.saveAutoCaptureJpeg(sourceUri, job.id)
                    ?: error("O JPEG original não pôde ser publicado sem recompressão.")
                insertFallbackRecord(
                    outputUri = fallback.enhancedUri,
                    originalUri = originalUriString,
                    startedAtMs = startedAtMs,
                )
                jobDao.updateState(
                    id = job.id,
                    expectedState = AutoCaptureJobState.PROCESSING.name,
                    state = AutoCaptureJobState.FALLBACK_SAVED.name,
                    outputUri = fallback.enhancedUri,
                    originalUri = originalUriString,
                    errorMessage = automaticResult.selectionReason,
                    updatedAtEpochMs = System.currentTimeMillis(),
                    attempts = attempts,
                )
                return
            }
            val saved = mediaSaver.saveAutoCapture(
                sourceUri = sourceUri,
                captureId = job.id,
                nativeOriginal = nativeOriginal,
                nativeFinal = nativeEnhanced,
            )
            if (photoRepository.getByMediaStoreUri(saved.enhancedUri) == null) {
                photoRepository.insert(result.toPhotoRecord(saved.enhancedUri, originalUriString, false))
            }
            jobDao.updateState(
                id = job.id,
                expectedState = AutoCaptureJobState.PROCESSING.name,
                state = AutoCaptureJobState.SAVED.name,
                outputUri = saved.enhancedUri,
                originalUri = originalUriString,
                errorMessage = null,
                updatedAtEpochMs = System.currentTimeMillis(),
                attempts = attempts,
            )
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            val fallback = runCatching {
                mediaSaver.saveAutoCaptureJpeg(sourceUri, job.id)
            }.getOrNull() ?: runCatching {
                if (nativeOriginal == null) {
                    val buffers = mediaLoader.loadPhoto(sourceUri)
                    nativeOriginal = buffers.nativeBitmap
                    preview = buffers.previewBitmap
                }
                val fallbackOriginal = requireNotNull(nativeOriginal)
                mediaSaver.saveAutoCapture(
                    sourceUri = sourceUri,
                    captureId = job.id,
                    nativeOriginal = fallbackOriginal,
                    nativeFinal = fallbackOriginal,
                )
            }.getOrNull()
            if (fallback != null) {
                if (photoRepository.getByMediaStoreUri(fallback.enhancedUri) == null) {
                    photoRepository.insert(
                        PhotoRecord(
                        mediaStoreUri = fallback.enhancedUri,
                    originalCopyUri = originalUriString,
                        createdAtEpochMs = System.currentTimeMillis(),
                        sceneProfile = SceneProfile.BALANCED,
                        summaryLabel = "Foto original salva após falha no processamento",
                        appliedOperations = emptyList(),
                        skippedOperations = emptyList(),
                        appliedIntensityPercent = 100,
                        hasPortrait = false,
                        isLowLight = false,
                        isImported = false,
                        processingDurationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
                        structuralSimilarity = 0f,
                        activeAccelerator = "fallback-jpeg",
                        ),
                    )
                }
                jobDao.updateState(
                    id = job.id,
                    expectedState = AutoCaptureJobState.PROCESSING.name,
                    state = AutoCaptureJobState.FALLBACK_SAVED.name,
                    outputUri = fallback.enhancedUri,
                    originalUri = originalUriString,
                    errorMessage = error.message ?: "Processamento indisponível, JPEG original salvo.",
                    updatedAtEpochMs = System.currentTimeMillis(),
                    attempts = attempts,
                )
            } else {
                jobDao.updateState(
                    id = job.id,
                    expectedState = AutoCaptureJobState.PROCESSING.name,
                    state = AutoCaptureJobState.FAILED.name,
                    outputUri = null,
                    originalUri = originalUriString,
                    errorMessage = error.message ?: "Não foi possível salvar a captura.",
                    updatedAtEpochMs = System.currentTimeMillis(),
                    attempts = attempts,
                )
            }
        } finally {
            listOf(preview, nativeEnhanced).forEach { bitmap ->
                if (bitmap != null && bitmap !== nativeOriginal && !bitmap.isRecycled) bitmap.recycle()
            }
            nativeOriginal?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private suspend fun copyToDurableSource(sourceUri: Uri, id: String): Uri {
        val directory = File(context.filesDir, SOURCE_DIRECTORY).apply { mkdirs() }
        val destination = File(directory, "$id.jpg")
        val temporary = File(directory, "$id.tmp")
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(temporary).use { output -> input.copyTo(output) }
        } ?: error("Não foi possível abrir a captura JPEG.")
        if (!temporary.renameTo(destination)) {
            temporary.delete()
            error("Não foi possível tornar a captura recuperável.")
        }
        return Uri.fromFile(destination)
    }

    private fun toStatus(job: AutoCaptureJobEntity): AutoCaptureStatus {
        val state = runCatching { AutoCaptureJobState.valueOf(job.state) }
            .getOrDefault(AutoCaptureJobState.FAILED)
        return AutoCaptureStatus(
            id = job.id,
            state = state,
            outputUri = job.outputUri,
            originalUri = job.originalUri ?: job.sourceUri,
            thumbnailUri = job.outputUri ?: job.sourceUri,
            errorMessage = job.errorMessage,
            attempts = job.attempts,
        )
    }

    private suspend fun insertFallbackRecord(
        outputUri: String,
        originalUri: String,
        startedAtMs: Long,
    ) {
        if (photoRepository.getByMediaStoreUri(outputUri) == null) {
            photoRepository.insert(
                PhotoRecord(
                    mediaStoreUri = outputUri,
                    originalCopyUri = originalUri,
                    createdAtEpochMs = System.currentTimeMillis(),
                    sceneProfile = SceneProfile.BALANCED,
                    summaryLabel = "Foto original salva sem alteração.",
                    appliedOperations = emptyList(),
                    skippedOperations = emptyList(),
                    appliedIntensityPercent = 100,
                    hasPortrait = false,
                    isLowLight = false,
                    isImported = false,
                    processingDurationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
                    structuralSimilarity = 0f,
                    activeAccelerator = "fallback-jpeg",
                ),
            )
        }
    }

    private fun com.nous.camera.core.model.EnhancementResult.toPhotoRecord(
        outputUri: String,
        originalUri: String,
        isImported: Boolean,
    ): PhotoRecord = PhotoRecord(
        mediaStoreUri = outputUri,
        originalCopyUri = originalUri,
        createdAtEpochMs = System.currentTimeMillis(),
        sceneProfile = plan.sceneProfile,
        summaryLabel = plan.summaryLabel,
        appliedOperations = plan.operations.map { it.type.displayTitle },
        skippedOperations = plan.skipped.map { it.type.displayTitle },
        appliedIntensityPercent = 100,
        hasPortrait = diagnosis.hasPortrait,
        isLowLight = diagnosis.sceneProfile == SceneProfile.LOW_LIGHT ||
            diagnosis.sceneProfile == SceneProfile.PORTRAIT_LOW_LIGHT ||
            diagnosis.sceneProfile == SceneProfile.LOW_KEY_NIGHT,
        isImported = isImported,
        processingDurationMs = qualityReport.totalProcessingMs,
        structuralSimilarity = qualityReport.structuralSimilarity,
        activeAccelerator = qualityReport.activeAccelerator,
    )

    private companion object {
        const val SOURCE_DIRECTORY = "auto-capture"
        const val MAX_IN_FLIGHT_KEYS = 128
    }
}

internal fun autoCaptureJobId(sourceUri: String): String =
    UUID.nameUUIDFromBytes(sourceUri.toByteArray(Charsets.UTF_8)).toString()
