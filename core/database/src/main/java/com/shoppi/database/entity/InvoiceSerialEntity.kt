package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One serial number captured on an invoice line (spec section
 * 7.3). serialNumber is the trimmed/collapsed display form
 * (writer-enforced, at most 120 chars); serialNormalized is the
 * writer-computed trim().uppercase() key (M10 name_key precedent).
 * Uniqueness is per line (web parity), not company-wide:
 * company-wide duplicates save with a warning, never a rejection.
 */
@Entity(
    tableName = "invoice_serials",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = InvoiceEntity::class,
            parentColumns = ["id"],
            childColumns = ["invoice_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = InvoiceLineEntity::class,
            parentColumns = ["id"],
            childColumns = ["invoice_line_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["invoice_line_id", "serial_normalized"], unique = true),
        Index(value = ["invoice_id"]),
        Index(value = ["company_id", "serial_normalized"]),
    ],
)
data class InvoiceSerialEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "invoice_id")
    val invoiceId: String,
    @ColumnInfo(name = "invoice_line_id")
    val invoiceLineId: String,
    @ColumnInfo(name = "serial_number")
    val serialNumber: String,
    @ColumnInfo(name = "serial_normalized")
    val serialNormalized: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
