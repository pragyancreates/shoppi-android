package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One persisted money receipt (spec section 6.1). Append-only for the
 * user flows: no edit path, and reversal hard-deletes the row
 * (spec Dv2), so reads still filter deleted_at IS NULL per the
 * sync-column convention but rows are always written live. The only
 * update is the M15 `voucher_id` backlink write (ReceiptDao.update,
 * spec Dv2/Dv3), which never changes money columns.
 *
 * partyName / partyPhone are snapshots copied from the party row
 * inside the create transaction (spec Dv9, M11 seller-snapshot
 * precedent), so reprints render faithfully after the party row
 * changes. amountPaise > 0, the RCPT/YYYYMMDD/NNN receiptNo format
 * and the paymentMode default are repository-enforced (no CHECK
 * constraints, per StockMovementEntity precedent).
 */
@Entity(
    tableName = "receipts",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = PartyEntity::class,
            parentColumns = ["id"],
            childColumns = ["party_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["company_id", "receipt_no"], unique = true),
        Index(value = ["company_id", "idempotency_key"], unique = true),
        Index(value = ["company_id", "party_id", "receipt_date"]),
    ],
)
data class ReceiptEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "receipt_no")
    val receiptNo: String,
    @ColumnInfo(name = "receipt_date")
    val receiptDate: String,
    @ColumnInfo(name = "party_id")
    val partyId: String,
    @ColumnInfo(name = "party_name")
    val partyName: String,
    @ColumnInfo(name = "party_phone")
    val partyPhone: String?,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long,
    @ColumnInfo(name = "payment_mode")
    val paymentMode: String,
    @ColumnInfo(name = "note")
    val note: String?,
    @ColumnInfo(name = "idempotency_key")
    val idempotencyKey: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
    /**
     * Schema-v7 Daybook backlink (spec Dv3). Null on pre-M15 rows
     * until the startup backfill adopts them; no FK because the
     * voucher row lives in the same transaction and is hard-deleted
     * with this creator.
     */
    @ColumnInfo(name = "voucher_id")
    val voucherId: String? = null,
)
