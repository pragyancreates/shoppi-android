package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One line of a purchase-order receipt (spec Dv1, schema v8).
 * Mirrors web `00045_purchase_orders.sql` adapted to house
 * conventions: Long milli quantity and Long paise money, house sync
 * columns, and no DB CHECK constraints (repository-owned rules).
 *
 * `purchase_order_item_id` is plain TEXT with no FK (spec Dv1, same
 * composite-FK reason as PurchaseOrderEntity.supplierId); unit cost
 * is the snapshot from the PO line at receive time. Rows are
 * immutable once written; reads order by `rowid` (insertion order),
 * pinned in PurchaseOrderReceiptItemDao.
 */
@Entity(
    tableName = "purchase_order_receipt_items",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = PurchaseOrderReceiptEntity::class,
            parentColumns = ["id"],
            childColumns = ["receipt_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["receipt_id"]),
    ],
)
data class PurchaseOrderReceiptItemEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "receipt_id")
    val receiptId: String,
    @ColumnInfo(name = "purchase_order_item_id")
    val purchaseOrderItemId: String,
    @ColumnInfo(name = "quantity_milli")
    val quantityMilli: Long,
    @ColumnInfo(name = "unit_cost_paise")
    val unitCostPaise: Long,
    @ColumnInfo(name = "line_total_paise")
    val lineTotalPaise: Long,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
