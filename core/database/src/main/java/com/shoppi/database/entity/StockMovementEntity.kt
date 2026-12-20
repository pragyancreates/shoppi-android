package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One append-only stock ledger row, mirroring web stock_movements
 * (mig 00016, item_id nullable + ON DELETE SET NULL since mig 00021
 * so ledger history survives item removal). movementType is one of
 * opening|sale|purchase|return|adjustment|invoice_reversal (web
 * check constraint; Room cannot express CHECK in entity-generated
 * schema, so the items repository owns the enum and only
 * opening/adjustment are written in M8).
 *
 * referenceId is kept (nullable plain TEXT) mirroring the web column
 * and its (company_id, reference_id) index: M11/M16 sale/purchase
 * movements will key rows by invoice/PO id. M8 opening/adjustment
 * writes leave it null and use referenceType/referenceNo instead
 * (web: manual / "Item created").
 *
 * Sync columns follow the master-data convention, but the DAO exposes
 * no update/delete: rows are written once with updatedAt = createdAt,
 * rowVersion = 1, deletedAt = null and never change afterwards.
 */
@Entity(
    tableName = "stock_movements",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = StockItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["company_id", "item_id", "created_at"]),
        Index(value = ["company_id", "reference_id"]),
    ],
)
data class StockMovementEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "item_id")
    val itemId: String?,
    @ColumnInfo(name = "movement_type")
    val movementType: String,
    @ColumnInfo(name = "quantity_delta_milli")
    val quantityDeltaMilli: Long,
    @ColumnInfo(name = "reference_type")
    val referenceType: String?,
    @ColumnInfo(name = "reference_id")
    val referenceId: String?,
    @ColumnInfo(name = "reference_no")
    val referenceNo: String?,
    @ColumnInfo(name = "notes")
    val notes: String?,
    @ColumnInfo(name = "performed_by")
    val performedBy: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
