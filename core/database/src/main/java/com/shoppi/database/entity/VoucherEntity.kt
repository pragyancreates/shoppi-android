package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One persisted Daybook voucher (spec Dv1, schema v7). Mirrors the web
 * server shape (`supabase/schema.sql` vouchers) adapted to house
 * conventions: Long paise in `total_amount_paise`, house sync columns,
 * and a company-scoped party backlink.
 *
 * Vouchers are written transactionally by their creating flow and
 * hard-deleted with it (spec Dv3): invoice delete/receipt reverse remove
 * the voucher row. `deleted_at` therefore stays null in practice, per
 * the sync-column convention (same as ReceiptEntity), but live reads
 * still filter `deleted_at IS NULL`.
 *
 * `voucher_type` and `source` are writer-enforced enums (`app`|`tally`,
 * and Sales/Receipt/Purchase/Payment/Debit Note/...); there are no CHECK
 * constraints (StockMovementEntity precedent) so fresh-install and
 * upgrade DDL match. `party_name` is a snapshot so imported tally rows
 * without a party link still render; `party_id` is SET NULL on party
 * delete (web supplier guard normally blocks that delete first, Dv4).
 * `voucher_number` is not unique by schema: web mig 00043 writes
 * `invoice_no`/`receipt_no`, and the future Tally import may legitimately
 * repeat numbers across sources; the `(company_id, voucher_type,
 * voucher_number)` index backs the backfill adoption lookup.
 */
@Entity(
    tableName = "vouchers",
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
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["company_id", "voucher_date"]),
        Index(value = ["company_id", "party_id"]),
        Index(value = ["company_id", "voucher_type", "voucher_number"]),
    ],
)
data class VoucherEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "voucher_number")
    val voucherNumber: String,
    @ColumnInfo(name = "voucher_type")
    val voucherType: String,
    @ColumnInfo(name = "voucher_date")
    val voucherDate: String,
    @ColumnInfo(name = "party_id")
    val partyId: String?,
    @ColumnInfo(name = "party_name")
    val partyName: String,
    @ColumnInfo(name = "total_amount_paise")
    val totalAmountPaise: Long,
    @ColumnInfo(name = "narration")
    val narration: String,
    @ColumnInfo(name = "state_name")
    val stateName: String?,
    @ColumnInfo(name = "payment_mode")
    val paymentMode: String?,
    @ColumnInfo(name = "source", defaultValue = "'app'")
    val source: String,
    @ColumnInfo(name = "tally_guid")
    val tallyGuid: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)