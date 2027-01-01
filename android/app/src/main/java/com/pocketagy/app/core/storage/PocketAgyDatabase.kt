package com.pocketagy.app.core.storage

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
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
    val pinned: Boolean = false,
    val starred: Boolean = false,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "cached_conversations",
    indices = [
        Index(value = ["archived", "pinned", "updatedAtMs"]),
        Index(value = ["projectId"]),
    ],
)
data class CachedConversationEntity(
    @PrimaryKey val id: String,
    val engine: String,
    val projectId: String?,
    val title: String,
    val summary: String? = null,
    val runState: String,
    val activityPhase: String? = null,
    val activeBackgroundTaskCount: Int = 0,
    val activeSubagentCount: Int = 0,
    val awaitingDesktopInput: Boolean = false,
    val pinned: Boolean,
    val starred: Boolean,
    val archived: Boolean,
    val createdAtIso: String? = null,
    val updatedAtIso: String,
    val updatedAtMs: Long = 0L,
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
    @Query("SELECT * FROM cached_projects ORDER BY pinned DESC, starred DESC, name ASC")
    fun observeProjects(): Flow<List<CachedProjectEntity>>

    @Query("SELECT * FROM cached_projects WHERE id = :id LIMIT 1")
    suspend fun getProject(id: String): CachedProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProjects(items: List<CachedProjectEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(item: CachedProjectEntity)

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
            "ORDER BY pinned DESC, updatedAtMs DESC, updatedAtIso DESC",
    )
    fun observeActiveConversations(): Flow<List<CachedConversationEntity>>

    @Query("SELECT * FROM cached_conversations ORDER BY pinned DESC, updatedAtMs DESC, updatedAtIso DESC")
    fun observeAllConversations(): Flow<List<CachedConversationEntity>>

    @Query("SELECT id FROM cached_conversations WHERE archived = 0")
    suspend fun getActiveConversationIds(): List<String>

    @Query("SELECT * FROM cached_conversations WHERE id = :id LIMIT 1")
    suspend fun getConversation(id: String): CachedConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversations(items: List<CachedConversationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(item: CachedConversationEntity)

    @Query("DELETE FROM cached_conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("DELETE FROM cached_conversations WHERE id IN (:ids)")
    suspend fun deleteConversationsByIds(ids: List<String>)

    @Query("DELETE FROM cached_conversations")
    suspend fun clearConversations()

    @Transaction
    suspend fun reconcileActiveConversations(freshItems: List<CachedConversationEntity>) {
        val freshIds = freshItems.map { it.id }.toHashSet()
        val staleIds = getActiveConversationIds().filterNot { it in freshIds }
        if (staleIds.isNotEmpty()) {
            staleIds.chunked(500).forEach { chunk ->
                deleteConversationsByIds(chunk)
                deleteStepsForConversationIds(chunk)
            }
        }
        if (freshItems.isNotEmpty()) {
            upsertConversations(freshItems)
        }
    }

    @Transaction
    suspend fun applyConversationsDelta(
        upserted: List<CachedConversationEntity>,
        deletedIds: List<String>,
    ) {
        if (deletedIds.isNotEmpty()) {
            deletedIds.chunked(500).forEach { chunk ->
                deleteConversationsByIds(chunk)
                deleteStepsForConversationIds(chunk)
            }
        }
        if (upserted.isNotEmpty()) {
            upsertConversations(upserted)
        }
    }

    @Query(
        "UPDATE cached_conversations " +
            "SET runState = :runState, " +
            "activityPhase = COALESCE(:activityPhase, activityPhase), " +
            "activeBackgroundTaskCount = :activeBackgroundTaskCount, " +
            "awaitingDesktopInput = :awaitingDesktopInput, " +
            "title = COALESCE(:title, title), " +
            "updatedAtIso = :updatedAtIso, " +
            "updatedAtMs = CASE WHEN :updatedAtMs > 0 THEN :updatedAtMs ELSE updatedAtMs END " +
            "WHERE id = :id",
    )
    suspend fun updateConversationState(
        id: String,
        runState: String,
        activityPhase: String? = null,
        activeBackgroundTaskCount: Int = 0,
        awaitingDesktopInput: Boolean = false,
        title: String?,
        updatedAtIso: String,
        updatedAtMs: Long = 0L,
    )

    @Query(
        "SELECT * FROM cached_transcript_steps " +
            "WHERE conversationId = :conversationId ORDER BY stepIndex ASC",
    )
    fun observeSteps(conversationId: String): Flow<List<CachedTranscriptStepEntity>>

    @Query(
        "SELECT * FROM (" +
            "SELECT * FROM cached_transcript_steps " +
            "WHERE conversationId = :conversationId ORDER BY stepIndex DESC LIMIT :limit" +
            ") ORDER BY stepIndex ASC",
    )
    fun observeRecentSteps(conversationId: String, limit: Int): Flow<List<CachedTranscriptStepEntity>>

    @Query("SELECT COUNT(*) FROM cached_transcript_steps WHERE conversationId = :conversationId")
    suspend fun countSteps(conversationId: String): Int

    @Query("SELECT MIN(stepIndex) FROM cached_transcript_steps WHERE conversationId = :conversationId")
    suspend fun minStepIndex(conversationId: String): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSteps(items: List<CachedTranscriptStepEntity>)

    @Query("DELETE FROM cached_transcript_steps WHERE conversationId = :conversationId")
    suspend fun deleteStepsForConversation(conversationId: String)

    @Transaction
    suspend fun replaceStepsForConversation(
        conversationId: String,
        items: List<CachedTranscriptStepEntity>,
    ) {
        deleteStepsForConversation(conversationId)
        if (items.isNotEmpty()) {
            upsertSteps(items)
        }
    }

    @Query("DELETE FROM cached_transcript_steps WHERE conversationId IN (:ids)")
    suspend fun deleteStepsForConversationIds(ids: List<String>)

    @Query(
        "DELETE FROM cached_transcript_steps " +
            "WHERE conversationId NOT IN (" +
            "SELECT id FROM cached_conversations ORDER BY pinned DESC, updatedAtMs DESC LIMIT :keepConversations" +
            ")",
    )
    suspend fun pruneStaleTranscriptSteps(keepConversations: Int)

    @Query("DELETE FROM cached_transcript_steps")
    suspend fun clearSteps()

    @Query("SELECT MAX(stepIndex) FROM cached_transcript_steps WHERE conversationId = :conversationId")
    suspend fun maxStepIndex(conversationId: String): Int?

    @Query(
        "SELECT EXISTS(" +
            "SELECT 1 FROM cached_transcript_steps " +
            "WHERE conversationId = :conversationId AND payloadJson LIKE '%<truncated %'" +
            ")",
    )
    suspend fun hasTruncatedSteps(conversationId: String): Boolean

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
    version = 5,
    exportSchema = false,
)
abstract class PocketAgyDatabase : RoomDatabase() {
    abstract fun dao(): PocketAgyDao
}
