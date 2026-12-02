package com.nous.camera.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.SceneProfile

/**
 * Entidade Room que representa uma fotografia salva no Rolo NOUS local.
 */
@Entity(tableName = "photo_records")
data class PhotoRecordEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val mediaStoreUri: String,
    val originalCopyUri: String?,
    val createdAtEpochMs: Long,
    val sceneProfile: SceneProfile,
    val summaryLabel: String,
    val appliedOperations: List<String>,
    val skippedOperations: List<String>,
    val appliedIntensityPercent: Int,
    val hasPortrait: Boolean,
    val isLowLight: Boolean,
    val isImported: Boolean,
    val processingDurationMs: Long,
    val structuralSimilarity: Float,
    val activeAccelerator: String,
)

fun PhotoRecordEntity.toDomain(): PhotoRecord = PhotoRecord(
    id = id,
    mediaStoreUri = mediaStoreUri,
    originalCopyUri = originalCopyUri,
    createdAtEpochMs = createdAtEpochMs,
    sceneProfile = sceneProfile,
    summaryLabel = summaryLabel,
    appliedOperations = appliedOperations,
    skippedOperations = skippedOperations,
    appliedIntensityPercent = appliedIntensityPercent,
    hasPortrait = hasPortrait,
    isLowLight = isLowLight,
    isImported = isImported,
    processingDurationMs = processingDurationMs,
    structuralSimilarity = structuralSimilarity,
    activeAccelerator = activeAccelerator,
)

fun PhotoRecord.toEntity(): PhotoRecordEntity = PhotoRecordEntity(
    id = id,
    mediaStoreUri = mediaStoreUri,
    originalCopyUri = originalCopyUri,
    createdAtEpochMs = createdAtEpochMs,
    sceneProfile = sceneProfile,
    summaryLabel = summaryLabel,
    appliedOperations = appliedOperations,
    skippedOperations = skippedOperations,
    appliedIntensityPercent = appliedIntensityPercent,
    hasPortrait = hasPortrait,
    isLowLight = isLowLight,
    isImported = isImported,
    processingDurationMs = processingDurationMs,
    structuralSimilarity = structuralSimilarity,
    activeAccelerator = activeAccelerator,
)
