package com.pocketagy.app.core.storage

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "cached_projects")
data class CachedProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val primaryFolder: String?,
    val updatedAtMs: Long,
)

@Entity(tableName = "cached_conversations")
data class CachedConversationEntity(
    @PrimaryKey val id: String,
    val engine: String,
    val projectId: String?,
    val title: String,
    val runState: String,
    val pinned: Boolean,
    val starred: Boolean,
    val archived: Boolean,
    val updatedAtIso: String,
)

@Dao
interface PocketAgyDao {
    @Query("SELECT * FROM cached_projects ORDER BY name ASC")
    fun observeProjects(): Flow<List<CachedProjectEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProjects(items: List<CachedProjectEntity>)

    @Query("SELECT * FROM cached_conversations WHERE archived = 0 ORDER BY pinned DESC, updatedAtIso DESC")
    fun observeActiveConversations(): Flow<List<CachedConversationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversations(items: List<CachedConversationEntity>)
}

@Database(
    entities = [
        CachedProjectEntity::class,
        CachedConversationEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class PocketAgyDatabase : RoomDatabase() {
    abstract fun dao(): PocketAgyDao
}
