package com.nous.camera.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.nous.camera.core.model.SceneProfile
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Conversores Room para listas de operacoes e perfil de cena.
 */
class NousDatabaseConverters {

    private val json = Json {
        ignoreUnknownKeys = true
    }

    @TypeConverter
    fun fromStringList(value: List<String>): String = json.encodeToString(value)

    @TypeConverter
    fun toStringList(value: String): List<String> =
        if (value.isBlank()) {
            emptyList()
        } else {
            runCatching { json.decodeFromString<List<String>>(value) }.getOrDefault(emptyList())
        }

    @TypeConverter
    fun fromSceneProfile(profile: SceneProfile): String = profile.name

    @TypeConverter
    fun toSceneProfile(value: String): SceneProfile =
        SceneProfile.entries.firstOrNull { it.name == value } ?: SceneProfile.BALANCED
}

/**
 * Banco de dados local Room do NOUS-Camera.
 */
@Database(
    entities = [PhotoRecordEntity::class],
    version = 1,
    exportSchema = false,
)
@TypeConverters(NousDatabaseConverters::class)
abstract class NousDatabase : RoomDatabase() {

    abstract fun photoRecordDao(): PhotoRecordDao

    companion object {
        private const val DATABASE_NAME = "nous_camera.db"

        fun create(context: Context): NousDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                NousDatabase::class.java,
                DATABASE_NAME,
            ).build()
    }
}
