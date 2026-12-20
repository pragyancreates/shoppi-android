package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One line of a sales invoice (spec section 7.2). position is the
 * 1-based editor order: the stock loop and negative-warning order
 * depend on it. Taxable/tax/total columns are stored computed
 * values written by the repository recomputation (spec section 8);
 * gstRatePercent is a slab (0/5/12/18/28) and discountBps is
 * 0..10000, both repository-enforced (no CHECK constraints, per
 * StockMovementEntity). serialNo is the ", "-joined compatibility
 * string; InvoiceSerial rows are the source of truth (spec Dv9).
 * itemId FK is SET NULL like stock_movements so invoice history
 * survives catalog removal; the save path validates a linked item
 * is live before writing (spec Dv13).
 */
@Entity(
    tableName = "invoice_lines",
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
            entity = StockItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["invoice_id", "position"]),
        Index(value = ["company_id", "item_id"]),
    ],
)
data class InvoiceLineEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "invoice_id")
    val invoiceId: String,
    @ColumnInfo(name = "item_id")
    val itemId: String?,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "model_no")
    val modelNo: String?,
    @ColumnInfo(name = "hsn_sac")
    val hsnSac: String?,
    @ColumnInfo(name = "quantity_milli")
    val quantityMilli: Long,
    @ColumnInfo(name = "unit", defaultValue = "'Nos'")
    val unit: String,
    @ColumnInfo(name = "rate_inclusive_paise")
    val rateInclusivePaise: Long,
    @ColumnInfo(name = "gst_rate_percent")
    val gstRatePercent: Int,
    @ColumnInfo(name = "discount_bps")
    val discountBps: Int,
    @ColumnInfo(name = "taxable_amount_paise")
    val taxableAmountPaise: Long,
    @ColumnInfo(name = "cgst_amount_paise")
    val cgstAmountPaise: Long,
    @ColumnInfo(name = "sgst_amount_paise")
    val sgstAmountPaise: Long,
    @ColumnInfo(name = "igst_amount_paise")
    val igstAmountPaise: Long,
    @ColumnInfo(name = "line_total_paise")
    val lineTotalPaise: Long,
    @ColumnInfo(name = "serial_no", defaultValue = "''")
    val serialNo: String,
    @ColumnInfo(name = "is_stock_tracked", defaultValue = "0")
    val isStockTracked: Boolean,
    @ColumnInfo(name = "service_note")
    val serviceNote: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
