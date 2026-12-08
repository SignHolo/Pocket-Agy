package com.pocketagy.app.core.storage

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "cached_projects")
data class CachedProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val primaryFolder: String?,
    val foldersJson: String = "[]",
    val isWorkspaceOnly: Boolean = false,
    val updatedAtMs: Long,
)

@Entity(tableName = "cached_conversations")
data class CachedConversationEntity(
    @PrimaryKey val id: String,
    val engine: String,
    val projectId: String?,
    val title: String,
    val summary: String? = null,
    val runState: String,
    val pinned: Boolean,
    val starred: Boolean,
    val archived: Boolean,
    val createdAtIso: String? = null,
    val updatedAtIso: String,
)

@Entity(
    tableName = "cached_transcript_steps",
    primaryKeys = ["conversationId", "stepIndex"],
)
data class CachedTranscriptStepEntity(
    val conversationId: String,
    val stepIndex: Int,
    val payloadJson: String,
)

@Dao
interface PocketAgyDao {
    @Query("SELECT * FROM cached_projects ORDER BY name ASC")
    fun observeProjects(): Flow<List<CachedProjectEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProjects(items: List<CachedProjectEntity>)

    @Query("DELETE FROM cached_projects")
    suspend fun clearProjects()

    @Transaction
    suspend fun replaceProjects(items: List<CachedProjectEntity>) {
        clearProjects()
        if (items.isNotEmpty()) {
            upsertProjects(items)
        }
    }

    @Query(
        "SELECT * FROM cached_conversations WHERE archived = 0 " +
            "ORDER BY pinned DESC, updatedAtIso DESC",
    )
    fun observeActiveConversations(): Flow<List<CachedConversationEntity>>

    @Query("SELECT * FROM cached_conversations ORDER BY pinned DESC, updatedAtIso DESC")
    fun observeAllConversations(): Flow<List<CachedConversationEntity>>

    @Query("SELECT * FROM cached_conversations WHERE id = :id LIMIT 1")
    suspend fun getConversation(id: String): CachedConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversations(items: List<CachedConversationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(item: CachedConversationEntity)

    @Query("DELETE FROM cached_conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("DELETE FROM cached_conversations")
    suspend fun clearConversations()

    @Query(
        "UPDATE cached_conversations " +
            "SET runState = :runState, title = COALESCE(:title, title), updatedAtIso = :updatedAtIso " +
            "WHERE id = :id",
    )
    suspend fun updateConversationState(
        id: String,
        runState: String,
        title: String?,
        updatedAtIso: String,
    )

    @Query(
        "SELECT * FROM cached_transcript_steps " +
            "WHERE conversationId = :conversationId ORDER BY stepIndex ASC",
    )
    fun observeSteps(conversationId: String): Flow<List<CachedTranscriptStepEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSteps(items: List<CachedTranscriptStepEntity>)

    @Query("DELETE FROM cached_transcript_steps WHERE conversationId = :conversationId")
    suspend fun deleteStepsForConversation(conversationId: String)

    @Query("DELETE FROM cached_transcript_steps")
    suspend fun clearSteps()

    @Query("SELECT MAX(stepIndex) FROM cached_transcript_steps WHERE conversationId = :conversationId")
    suspend fun maxStepIndex(conversationId: String): Int?

    @Transaction
    suspend fun clearAll() {
        clearSteps()
        clearConversations()
        clearProjects()
    }
}

@Database(
    entities = [
        CachedProjectEntity::class,
        CachedConversationEntity::class,
        CachedTranscriptStepEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class PocketAgyDatabase : RoomDatabase() {
    abstract fun dao(): PocketAgyDao
}
