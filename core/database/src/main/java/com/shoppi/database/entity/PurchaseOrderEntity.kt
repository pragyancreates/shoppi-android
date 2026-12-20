package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One purchase order header (spec Dv1, schema v8). Mirrors web
 * `00045_purchase_orders.sql` adapted to house conventions: Long
 * paise in `total_cost_paise`, epoch-millis timestamps, house sync
 * columns, and no DB CHECK constraints (status enum and ranges are
 * repository-owned, per StockMovementEntity precedent).
 *
 * `supplier_id` is plain TEXT with no FK (spec Dv1): SQLite cannot
 * express web's composite `(id, company_id)` FK without a unique
 * `(id, company_id)` target on parties (M8 D4 precedent —
 * StockItemEntity.supplierId is plain TEXT for the same reason).
 * Tenant safety is repository-enforced; `supplier_name` is the
 * snapshot that carries display truth. `deleted_at` stays null in
 * practice (no delete flow), but live reads filter it per house
 * convention.
 */
@Entity(
    tableName = "purchase_orders",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["company_id", "po_number"], unique = true),
        Index(value = ["company_id", "idempotency_key"], unique = true),
        Index(value = ["company_id", "created_at"]),
        Index(value = ["company_id", "status"]),
        Index(value = ["company_id", "supplier_id"]),
    ],
)
data class PurchaseOrderEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "po_number")
    val poNumber: String,
    @ColumnInfo(name = "idempotency_key")
    val idempotencyKey: String?,
    @ColumnInfo(name = "supplier_id")
    val supplierId: String,
    @ColumnInfo(name = "supplier_name")
    val supplierName: String,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "expected_delivery_date")
    val expectedDeliveryDate: String?,
    @ColumnInfo(name = "notes")
    val notes: String?,
    @ColumnInfo(name = "total_cost_paise")
    val totalCostPaise: Long,
    @ColumnInfo(name = "received_at")
    val receivedAt: Long?,
    @ColumnInfo(name = "cancelled_at")
    val cancelledAt: Long?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
