package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One goods receipt against a purchase order (spec Dv1, schema v8).
 * Mirrors web `00045_purchase_orders.sql` adapted to house
 * conventions: Long paise in `total_amount_paise`, house sync
 * columns, and no DB CHECK constraints (repository-owned rules).
 *
 * Rows are immutable once written (`updated_at` never changes after
 * insert); `deleted_at` stays null in practice but live reads filter
 * it per house convention. `voucher_id` is SET NULL on voucher
 * delete (web parity). The `(company_id, idempotency_key)` unique is
 * the receive dedupe record (spec Dv6/B1: the Purchase voucher row
 * carries no idempotency key locally). SQLite exempts NULL keys from
 * the unique index, matching web's partial unique index.
 */
@Entity(
    tableName = "purchase_order_receipts",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = PurchaseOrderEntity::class,
            parentColumns = ["id"],
            childColumns = ["purchase_order_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = VoucherEntity::class,
            parentColumns = ["id"],
            childColumns = ["voucher_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["purchase_order_id", "receipt_number"], unique = true),
        Index(value = ["company_id", "idempotency_key"], unique = true),
        Index(value = ["company_id", "purchase_order_id"]),
    ],
)
data class PurchaseOrderReceiptEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "purchase_order_id")
    val purchaseOrderId: String,
    @ColumnInfo(name = "receipt_number")
    val receiptNumber: Int,
    @ColumnInfo(name = "voucher_id")
    val voucherId: String?,
    @ColumnInfo(name = "idempotency_key")
    val idempotencyKey: String?,
    @ColumnInfo(name = "total_amount_paise")
    val totalAmountPaise: Long,
    @ColumnInfo(name = "notes")
    val notes: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
