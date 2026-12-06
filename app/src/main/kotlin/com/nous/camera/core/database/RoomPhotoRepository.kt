package com.nous.camera.core.database

import com.nous.camera.core.model.PhotoRecord
import com.nous.camera.core.model.RollFilter
import com.nous.camera.core.model.repository.PhotoRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Implementacao de [PhotoRepository] respaldada pelo Room local.
 */
class RoomPhotoRepository(
    private val dao: PhotoRecordDao,
) : PhotoRepository {

    override fun observePhotos(filter: RollFilter): Flow<List<PhotoRecord>> {
        val source = when (filter) {
            RollFilter.ALL -> dao.observeAll()
            RollFilter.PORTRAITS -> dao.observePortraits()
            RollFilter.LOW_LIGHT -> dao.observeLowLight()
            RollFilter.IMPORTED -> dao.observeImported()
        }
        return source.map { entities -> entities.map { it.toDomain() } }
    }

    override fun observeLatestPhoto(): Flow<PhotoRecord?> =
        dao.observeLatest().map { entity -> entity?.toDomain() }

    override suspend fun getById(id: Long): PhotoRecord? =
        dao.getById(id)?.toDomain()

    override suspend fun getByMediaStoreUri(uri: String): PhotoRecord? =
        dao.getByMediaStoreUri(uri)?.toDomain()

    override suspend fun insert(record: PhotoRecord): Long =
        dao.insert(record.toEntity())

    override suspend fun deleteById(id: Long) {
        dao.deleteById(id)
    }

    override suspend fun clearAll() {
        dao.clearAll()
    }
}
