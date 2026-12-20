package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sync_outbox",
    indices = [
        Index(value = ["status", "created_at"]),
        // M23: due() selects PENDING and elapsed FAILED rows; the second
        // index serves the next_attempt_at cutoff. sync_outbox has a TEXT PK
        // but is NOT WITHOUT ROWID, so SQLite rowid remains available for the
        // deterministic insertion-order queries in SyncOutboxDao.
        Index(value = ["status", "next_attempt_at"]),
    ],
)
data class SyncOutboxEntity(
    @PrimaryKey
    @ColumnInfo(name = "op_id")
    val opId: String,
    @ColumnInfo(name = "entity_type")
    val entityType: String,
    @ColumnInfo(name = "entity_id")
    val entityId: String,
    @ColumnInfo(name = "op_type")
    val opType: String,
    @ColumnInfo(name = "payload_json")
    val payloadJson: String,
    @ColumnInfo(name = "base_row_version")
    val baseRowVersion: Long?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "error")
    val error: String?,
    /** Cloud company stamp (M23 C1): null before an imported link exists. */
    @ColumnInfo(name = "company_id")
    val companyId: String? = null,
    /** Number of transport attempts already made (backoff input). */
    @ColumnInfo(name = "attempt_count", defaultValue = "0")
    val attemptCount: Int = 0,
    /** Earliest millis at which a FAILED row is eligible again (0 = now). */
    @ColumnInfo(name = "next_attempt_at", defaultValue = "0")
    val nextAttemptAt: Long = 0L,
)
