package com.nous.camera.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AutoCaptureJobDao {
    @Query("SELECT * FROM auto_capture_jobs ORDER BY createdAtEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AutoCaptureJobEntity>>

    @Query("SELECT * FROM auto_capture_jobs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AutoCaptureJobEntity?

    @Query("SELECT * FROM auto_capture_jobs WHERE sourceUri = :sourceUri LIMIT 1")
    suspend fun getBySourceUri(sourceUri: String): AutoCaptureJobEntity?

    @Query("SELECT * FROM auto_capture_jobs WHERE state = 'QUEUED' ORDER BY createdAtEpochMs ASC LIMIT 1")
    suspend fun nextQueued(): AutoCaptureJobEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: AutoCaptureJobEntity): Long

    @Query(
        "UPDATE auto_capture_jobs SET state = :state, outputUri = :outputUri, " +
            "originalUri = :originalUri, errorMessage = :errorMessage, " +
            "updatedAtEpochMs = :updatedAtEpochMs, attempts = :attempts " +
            "WHERE id = :id AND state = :expectedState",
    )
    suspend fun updateState(
        id: String,
        expectedState: String,
        state: String,
        outputUri: String?,
        originalUri: String?,
        errorMessage: String?,
        updatedAtEpochMs: Long,
        attempts: Int,
    ): Int

    @Query("UPDATE auto_capture_jobs SET state = 'QUEUED', updatedAtEpochMs = :now WHERE state = 'PROCESSING'")
    suspend fun requeueProcessing(now: Long)
}
