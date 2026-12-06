package com.nous.camera.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * DAO de acesso ao historico local do Rolo NOUS ordenado do registro mais recente ao mais antigo.
 */
@Dao
interface PhotoRecordDao {

    @Query("SELECT * FROM photo_records ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<PhotoRecordEntity>>

    @Query("SELECT * FROM photo_records WHERE hasPortrait = 1 ORDER BY createdAtEpochMs DESC")
    fun observePortraits(): Flow<List<PhotoRecordEntity>>

    @Query("SELECT * FROM photo_records WHERE isLowLight = 1 ORDER BY createdAtEpochMs DESC")
    fun observeLowLight(): Flow<List<PhotoRecordEntity>>

    @Query("SELECT * FROM photo_records WHERE isImported = 1 ORDER BY createdAtEpochMs DESC")
    fun observeImported(): Flow<List<PhotoRecordEntity>>

    @Query("SELECT * FROM photo_records ORDER BY createdAtEpochMs DESC LIMIT 1")
    fun observeLatest(): Flow<PhotoRecordEntity?>

    @Query("SELECT * FROM photo_records WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): PhotoRecordEntity?

    @Query("SELECT * FROM photo_records WHERE mediaStoreUri = :uri LIMIT 1")
    suspend fun getByMediaStoreUri(uri: String): PhotoRecordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: PhotoRecordEntity): Long

    @Query("DELETE FROM photo_records WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM photo_records")
    suspend fun clearAll()
}
