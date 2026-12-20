package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One purchase-order line (spec Dv1, schema v8). Mirrors web
 * `00045_purchase_orders.sql` adapted to house conventions: Long
 * milli quantities and Long paise money, house sync columns, and no
 * DB CHECK constraints (repository-owned rules).
 *
 * `item_id` is plain TEXT with no FK (spec Dv1, same composite-FK
 * reason as PurchaseOrderEntity.supplierId); `item_name`/`sku`/
 * `model_no` are snapshots taken from the live item row at
 * create/edit time. Lines absent from an edit payload are
 * soft-removed (`removed_at` set), never deleted. There is no
 * position column (web parity): reads order by `rowid` (insertion
 * order), pinned in PurchaseOrderItemDao.
 */
@Entity(
    tableName = "purchase_order_items",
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
    ],
    indices = [
        Index(value = ["purchase_order_id"]),
    ],
)
data class PurchaseOrderItemEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "purchase_order_id")
    val purchaseOrderId: String,
    @ColumnInfo(name = "item_id")
    val itemId: String?,
    @ColumnInfo(name = "item_name")
    val itemName: String,
    @ColumnInfo(name = "sku")
    val sku: String?,
    @ColumnInfo(name = "model_no")
    val modelNo: String?,
    @ColumnInfo(name = "quantity_ordered_milli")
    val quantityOrderedMilli: Long,
    @ColumnInfo(name = "quantity_received_milli")
    val quantityReceivedMilli: Long,
    @ColumnInfo(name = "unit_cost_paise")
    val unitCostPaise: Long,
    @ColumnInfo(name = "line_total_paise")
    val lineTotalPaise: Long,
    @ColumnInfo(name = "removed_at")
    val removedAt: Long?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
