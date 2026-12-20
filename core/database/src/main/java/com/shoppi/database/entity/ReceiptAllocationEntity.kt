package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One oldest-first application of a receipt to a debt (spec
 * section 6.1). allocationType is invoice|opening, repo-enforced
 * pairing with invoiceId (null exactly when opening; no CHECK
 * constraints, per StockMovementEntity precedent). invoiceNo is a
 * snapshot written on invoice rows (spec Dv9) and null on opening
 * rows, so document labels stay stable after invoice renames.
 * Rows hard-delete with their receipt (FK CASCADE, spec Dv2);
 * amountPaise > 0 is repository-enforced.
 */
@Entity(
    tableName = "receipt_allocations",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ReceiptEntity::class,
            parentColumns = ["id"],
            childColumns = ["receipt_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = InvoiceEntity::class,
            parentColumns = ["id"],
            childColumns = ["invoice_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["company_id", "receipt_id"]),
        Index(value = ["company_id", "invoice_id"]),
        Index(value = ["company_id", "allocation_type"]),
    ],
)
data class ReceiptAllocationEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "receipt_id")
    val receiptId: String,
    @ColumnInfo(name = "invoice_id")
    val invoiceId: String?,
    @ColumnInfo(name = "allocation_type")
    val allocationType: String,
    @ColumnInfo(name = "invoice_no")
    val invoiceNo: String?,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
