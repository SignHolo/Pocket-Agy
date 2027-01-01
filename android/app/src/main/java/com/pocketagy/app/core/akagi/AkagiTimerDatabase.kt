package com.pocketagy.app.core.akagi

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.pocketagy.app.core.model.AkagiPulseOp
import com.pocketagy.app.core.model.AkagiTimer
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "akagi_timers",
    primaryKeys = ["hostProfileId", "id"],
    indices = [
        Index(value = ["hostProfileId", "status", "fireAtMs"]),
        Index(value = ["hostProfileId", "roomId"]),
    ],
)
data class AkagiTimerEntity(
    val hostProfileId: String,
    val id: String,
    val kind: String,
    val roomId: String,
    val fireAtIso: String,
    val fireAtMs: Long,
    val prompt: String,
    val label: String = "",
    val onLate: String = "deliver",
    val maxLateMinutes: Int? = null,
    val status: String = "pending",
    val createdAtIso: String,
    val deliveredAtIso: String? = null,
    val resolvedAtIso: String? = null,
    val resolvedAtMs: Long? = null,
    val lateByMinutes: Int? = null,
    val skipReason: String? = null,
    val interruptedReason: String? = null,
    val resetAtIso: String? = null,
)

@Entity(
    tableName = "applied_pulse_ops",
    primaryKeys = ["hostProfileId", "opId"],
)
data class AppliedPulseOpEntity(
    val hostProfileId: String,
    val opId: String,
    val appliedAtMs: Long,
)

fun AkagiTimerEntity.toDomain(): AkagiTimer = AkagiTimer(
    id = id,
    kind = kind,
    roomId = roomId,
    fireAt = fireAtIso,
    prompt = prompt,
    label = label,
    onLate = onLate,
    maxLateMinutes = maxLateMinutes,
    status = status,
    createdAt = createdAtIso,
    deliveredAt = deliveredAtIso,
    resolvedAt = resolvedAtIso,
    lateByMinutes = lateByMinutes,
    skipReason = skipReason,
    interruptedReason = interruptedReason,
    resetAt = resetAtIso,
)

fun AkagiTimer.toEntity(hostProfileId: String, fallbackNowMs: Long): AkagiTimerEntity {
    val parsedFireMs = AkagiTimerLogic.parseIsoEpochMs(fireAt) ?: fallbackNowMs
    val parsedResolvedMs = resolvedAt?.let { AkagiTimerLogic.parseIsoEpochMs(it) }
    return AkagiTimerEntity(
        hostProfileId = hostProfileId,
        id = id,
        kind = kind,
        roomId = roomId,
        fireAtIso = fireAt,
        fireAtMs = parsedFireMs,
        prompt = prompt,
        label = label,
        onLate = onLate,
        maxLateMinutes = maxLateMinutes,
        status = status,
        createdAtIso = createdAt,
        deliveredAtIso = deliveredAt,
        resolvedAtIso = resolvedAt,
        resolvedAtMs = parsedResolvedMs,
        lateByMinutes = lateByMinutes,
        skipReason = skipReason,
        interruptedReason = interruptedReason,
        resetAtIso = resetAt,
    )
}

@Dao
interface AkagiTimerDao {
    @Query("SELECT * FROM akagi_timers WHERE hostProfileId = :hostProfileId ORDER BY fireAtMs ASC")
    fun observeTimers(hostProfileId: String): Flow<List<AkagiTimerEntity>>

    @Query("SELECT * FROM akagi_timers ORDER BY fireAtMs ASC")
    fun observeAllTimers(): Flow<List<AkagiTimerEntity>>

    @Query("SELECT * FROM akagi_timers WHERE hostProfileId = :hostProfileId ORDER BY fireAtMs ASC")
    suspend fun getTimersForHost(hostProfileId: String): List<AkagiTimerEntity>

    @Query("SELECT * FROM akagi_timers WHERE hostProfileId = :hostProfileId AND id = :id LIMIT 1")
    suspend fun getTimer(hostProfileId: String, id: String): AkagiTimerEntity?

    @Query(
        "SELECT * FROM akagi_timers " +
            "WHERE hostProfileId = :hostProfileId AND status = 'pending' AND fireAtMs <= :nowMs " +
            "ORDER BY CASE WHEN kind = 'heartbeat' THEN 0 ELSE 1 END, fireAtMs ASC",
    )
    suspend fun getDuePendingTimers(hostProfileId: String, nowMs: Long): List<AkagiTimerEntity>

    @Query("SELECT MIN(fireAtMs) FROM akagi_timers WHERE status = 'pending'")
    suspend fun getSoonestPendingFireAtMs(): Long?

    @Query(
        "SELECT MIN(fireAtMs) FROM akagi_timers " +
            "WHERE hostProfileId = :hostProfileId AND status = 'pending'",
    )
    suspend fun getSoonestPendingFireAtMsForHost(hostProfileId: String): Long?

    @Query("SELECT * FROM akagi_timers WHERE hostProfileId = :hostProfileId AND status = 'pending' ORDER BY fireAtMs ASC")
    suspend fun getPendingTimersForHost(hostProfileId: String): List<AkagiTimerEntity>

    @Query("SELECT DISTINCT hostProfileId FROM akagi_timers WHERE status = 'pending'")
    suspend fun getPendingHostProfileIds(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTimer(entity: AkagiTimerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTimers(entities: List<AkagiTimerEntity>)

    @Query(
        "SELECT EXISTS(SELECT 1 FROM applied_pulse_ops WHERE hostProfileId = :hostProfileId AND opId = :opId)",
    )
    suspend fun isOpApplied(hostProfileId: String, opId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAppliedOp(entity: AppliedPulseOpEntity)

    @Query(
        "DELETE FROM akagi_timers " +
            "WHERE status IN ('delivered', 'skipped', 'cancelled') " +
            "AND resolvedAtMs IS NOT NULL AND resolvedAtMs < :cutoffMs",
    )
    suspend fun pruneExpiredHistory(cutoffMs: Long)

    @Query("DELETE FROM applied_pulse_ops WHERE appliedAtMs < :cutoffMs")
    suspend fun pruneOldAppliedOps(cutoffMs: Long)

    @Transaction
    suspend fun applyPulseOpsTransactionally(
        hostProfileId: String,
        ops: List<AkagiPulseOp>,
        nowMs: Long,
        nowIso: String,
    ): List<AkagiTimer> {
        var current = getTimersForHost(hostProfileId).map { it.toDomain() }
        var changed = false
        for (op in ops) {
            if (isOpApplied(hostProfileId, op.opId)) {
                continue
            }
            current = AkagiTimerLogic.applyPulseOpToList(current, op, nowIso)
            insertAppliedOp(
                AppliedPulseOpEntity(
                    hostProfileId = hostProfileId,
                    opId = op.opId,
                    appliedAtMs = nowMs,
                ),
            )
            changed = true
        }
        if (changed) {
            upsertTimers(current.map { it.toEntity(hostProfileId, nowMs) })
        }
        return current
    }
}

/**
 * Dedicated durable SQLite database for Akagi's persistent timers (`akagi_timers.db`).
 * Deliberately separated from `pocket_agy.db` (disposable cache) with NO destructive
 * migration fallback so Akagi's timers survive app updates, cache clears, and profile switches.
 */
@Database(
    entities = [
        AkagiTimerEntity::class,
        AppliedPulseOpEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AkagiTimerDatabase : RoomDatabase() {
    abstract fun timerDao(): AkagiTimerDao
}
