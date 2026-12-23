package com.shoppi.database.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.SyncOutboxEntity

data class OutboxRow(val position: Long, val ceiling: Long, @Embedded val entry: SyncOutboxEntity)

/** Keep insertion order and stop at the first page's high-water mark even during new edits. */
suspend fun SyncOutboxDao.scanOutbox(
    now: Long,
    pageSize: Int,
    type: String? = null,
    company: String? = null,
): List<SyncOutboxEntity> {
    val result = mutableListOf<SyncOutboxEntity>()
    var after = 0L
    var through = Long.MAX_VALUE
    while (after < through) {
        val page = scanPage(after, through, now, pageSize, type, company)
        page.mapTo(result) { it.entry }
        if (page.size < pageSize) break
        through = minOf(through, page.first().ceiling)
        after = page.last().position
    }
    return result
}

@Dao
interface SyncOutboxDao {

    // Due scans retain foreign rows for deferred counts. Dependency scans include
    // backoff and conflict rows, with link filtering before the page limit.
    @Query(
        """
        SELECT rowid AS position, (SELECT MAX(rowid) FROM sync_outbox) AS ceiling, *
        FROM sync_outbox
        WHERE rowid > :after AND rowid <= :through AND (
            (:type IS NULL AND (status = 'PENDING' OR (status = 'FAILED' AND next_attempt_at <= :now)))
            OR (entity_type = :type AND company_id = :company AND status IN ('PENDING','FAILED','CONFLICT'))
        )
        ORDER BY rowid LIMIT :limit
        """,
    )
    suspend fun scanPage(
        after: Long, through: Long, now: Long, limit: Int, type: String?, company: String?,
    ): List<OutboxRow>

    @Insert
    suspend fun insertAll(rows: List<SyncOutboxEntity>)

    @Insert
    suspend fun insert(entry: SyncOutboxEntity)

    @Query(
        """
        SELECT * FROM sync_outbox
        WHERE status = 'PENDING'
        ORDER BY created_at ASC, op_id ASC
        LIMIT :limit
        """,
    )
    suspend fun pending(limit: Int): List<SyncOutboxEntity>

    @Query("UPDATE sync_outbox SET status = :status, error = :error WHERE op_id = :opId")
    suspend fun updateStatus(opId: String, status: String, error: String?)

    /**
     * M23 protocol: all actionable rows in insertion order - every PENDING
     * row plus FAILED rows whose backoff has elapsed. CONFLICT rows are never
     * due. rowid (insertion order) is the tie-breaker for equal created_at.
     */
    @Query(
        """
        SELECT * FROM sync_outbox
        WHERE status = 'PENDING' OR (status = 'FAILED' AND next_attempt_at <= :nowMillis)
        ORDER BY rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun due(nowMillis: Long, limit: Int): List<SyncOutboxEntity>

    /** Acknowledge = physical delete; missing ids are a no-op. */
    @Query("DELETE FROM sync_outbox WHERE op_id IN (:opIds)")
    suspend fun ack(opIds: List<String>)

    /** Transport failure: status FAILED, attempt count and next retry time stored. */
    @Query(
        "UPDATE sync_outbox SET status = 'FAILED', attempt_count = :attempt, " +
            "next_attempt_at = :nextAttemptAt, error = :error WHERE op_id = :opId",
    )
    suspend fun markFailed(opId: String, attempt: Int, nextAttemptAt: Long, error: String)

    /** Server rejection: terminal CONFLICT, never retried automatically. */
    @Query("UPDATE sync_outbox SET status = 'CONFLICT', error = :error WHERE op_id = :opId")
    suspend fun markConflict(opId: String, error: String)

    /** Non-terminal work for one entity (PENDING + FAILED), in insertion order. */
    @Query(
        """
        SELECT * FROM sync_outbox
        WHERE entity_type = :entityType AND entity_id = :entityId
          AND status IN ('PENDING', 'FAILED')
        ORDER BY rowid ASC
        """,
    )
    suspend fun pendingForEntity(entityType: String, entityId: String): List<SyncOutboxEntity>

    /**
     * M23 fix round: all non-terminal rows of one entity type (PENDING + FAILED
     * + CONFLICT), in insertion order. Needed by dependency/coverage gates that
     * must see aggregates outside the current `due()` snapshot (backoff/conflict).
     */
    @Query(
        """
        SELECT * FROM sync_outbox
        WHERE entity_type = :entityType AND status IN ('PENDING', 'FAILED', 'CONFLICT')
        ORDER BY rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun allNonTerminalForType(entityType: String, limit: Int): List<SyncOutboxEntity>

    /** Count of actionable work (PENDING + FAILED), including scheduled retries. */
    @Query("SELECT COUNT(*) FROM sync_outbox WHERE status IN ('PENDING', 'FAILED')")
    suspend fun countPending(): Int

    @Query("SELECT COUNT(*) FROM sync_outbox WHERE status = 'CONFLICT'")
    suspend fun countConflicts(): Int

    @Query("SELECT EXISTS(SELECT 1 FROM sync_outbox WHERE status = 'CONFLICT' AND entity_type = :type AND entity_id = :id AND (:company IS NULL OR company_id = :company))")
    suspend fun hasConflict(type: String, id: String, company: String?): Boolean

    @Query("SELECT * FROM sync_outbox WHERE status = 'CONFLICT' ORDER BY rowid ASC")
    suspend fun conflicts(): List<SyncOutboxEntity>

    /**
     * Wave #5 (signed-out null-stamp healing): single atomic UPDATE stamping
     * ops created while signed out (company_id IS NULL) to the relinked
     * company. Rows stamped with any other company are deliberately untouched.
     */
    @Query("UPDATE sync_outbox SET company_id = :companyId WHERE company_id IS NULL")
    suspend fun stampNullCompany(companyId: String): Int
}
