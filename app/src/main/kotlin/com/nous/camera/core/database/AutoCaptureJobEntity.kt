package com.nous.camera.core.database

import androidx.room.Entity
import androidx.room.Index

/** Durable state machine for automatic point-and-shoot captures. */
@Entity(
    tableName = "auto_capture_jobs",
    indices = [Index(value = ["sourceUri"], unique = true)],
)
data class AutoCaptureJobEntity(
    @androidx.room.PrimaryKey val id: String,
    val sourceUri: String,
    val state: String,
    val outputUri: String?,
    val originalUri: String?,
    val errorMessage: String?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val attempts: Int,
)

enum class AutoCaptureJobState {
    QUEUED,
    PROCESSING,
    SAVED,
    FALLBACK_SAVED,
    FAILED,
}
