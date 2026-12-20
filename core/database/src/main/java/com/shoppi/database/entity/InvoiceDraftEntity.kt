package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The single unfinished invoice editor draft per company (spec
 * section 7.4; web keeps drafts in memory only, spec Dv12 persists
 * one across process death). payloadJson is editor state built by
 * the feature layer; idempotencyKey is generated once per draft
 * session and persisted here so a resumed retry MATCHes. Local-
 * only working state: no outbox row and no deleted_at tombstone —
 * saving an invoice deletes the draft row in the save transaction.
 */
@Entity(
    tableName = "invoice_drafts",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["company_id"], unique = true),
    ],
)
data class InvoiceDraftEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "payload_json")
    val payloadJson: String,
    @ColumnInfo(name = "idempotency_key")
    val idempotencyKey: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
)
