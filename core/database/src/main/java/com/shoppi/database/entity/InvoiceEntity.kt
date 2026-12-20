package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One persisted sales invoice (web invoices, spec section 7.1).
 * Buyer and seller fields are snapshots copied at save time: buyer
 * from the editor/party, seller (spec Dv1) from the company row
 * inside the save transaction, so M12 reprints render faithfully
 * even after the company or party rows change.
 *
 * buyerNameKey is the writer-computed partyNameKey(buyerName)
 * normalized key (M10 precedent, ruling R2); it backs the
 * spend/history name-match predicate. paymentTerms is one of
 * Cash | Cash / UPI | Bank / UPI and source is app|tally (writer-
 * enforced; Room cannot express CHECK constraints in entity schema,
 * per StockMovementEntity). amountPaid range is repository-enforced
 * likewise. balance_due / payment_status are derived at read, never
 * stored (spec Dv10). voucherId stays null until M15 (no FK).
 * Invoices are hard-deleted (spec Dv2), freeing invoice_no for the
 * delete-and-recreate correction flow.
 */
@Entity(
    tableName = "invoices",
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
        Index(value = ["company_id", "invoice_no"], unique = true),
        Index(value = ["company_id", "idempotency_key"], unique = true),
        Index(value = ["company_id", "invoice_date", "invoice_no"]),
        Index(value = ["company_id", "party_id"]),
        Index(value = ["company_id", "buyer_name_key", "invoice_date"]),
    ],
)
data class InvoiceEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "invoice_no")
    val invoiceNo: String,
    @ColumnInfo(name = "invoice_date")
    val invoiceDate: String,
    @ColumnInfo(name = "buyer_name")
    val buyerName: String,
    @ColumnInfo(name = "buyer_name_key")
    val buyerNameKey: String,
    @ColumnInfo(name = "buyer_contact")
    val buyerContact: String?,
    @ColumnInfo(name = "buyer_address")
    val buyerAddress: String?,
    @ColumnInfo(name = "buyer_gstin")
    val buyerGstin: String?,
    @ColumnInfo(name = "buyer_state")
    val buyerState: String?,
    @ColumnInfo(name = "buyer_state_code")
    val buyerStateCode: String?,
    @ColumnInfo(name = "place_of_supply")
    val placeOfSupply: String?,
    @ColumnInfo(name = "place_of_supply_code")
    val placeOfSupplyCode: String?,
    @ColumnInfo(name = "payment_terms", defaultValue = "'Cash / UPI'")
    val paymentTerms: String,
    @ColumnInfo(name = "taxable_subtotal_paise")
    val taxableSubtotalPaise: Long,
    @ColumnInfo(name = "cgst_total_paise")
    val cgstTotalPaise: Long,
    @ColumnInfo(name = "sgst_total_paise")
    val sgstTotalPaise: Long,
    @ColumnInfo(name = "igst_total_paise")
    val igstTotalPaise: Long,
    @ColumnInfo(name = "grand_total_paise")
    val grandTotalPaise: Long,
    @ColumnInfo(name = "round_off_paise")
    val roundOffPaise: Long,
    @ColumnInfo(name = "amount_paid_paise")
    val amountPaidPaise: Long,
    @ColumnInfo(name = "party_id")
    val partyId: String?,
    @ColumnInfo(name = "seller_name")
    val sellerName: String,
    @ColumnInfo(name = "seller_gstin")
    val sellerGstin: String?,
    @ColumnInfo(name = "seller_address_line1")
    val sellerAddressLine1: String?,
    @ColumnInfo(name = "seller_address_line2")
    val sellerAddressLine2: String?,
    @ColumnInfo(name = "seller_city")
    val sellerCity: String?,
    @ColumnInfo(name = "seller_state")
    val sellerState: String?,
    @ColumnInfo(name = "seller_state_code")
    val sellerStateCode: String?,
    @ColumnInfo(name = "seller_pincode")
    val sellerPincode: String?,
    @ColumnInfo(name = "seller_phone")
    val sellerPhone: String?,
    @ColumnInfo(name = "seller_email")
    val sellerEmail: String?,
    @ColumnInfo(name = "seller_bank_name")
    val sellerBankName: String?,
    @ColumnInfo(name = "seller_bank_account_holder")
    val sellerBankAccountHolder: String?,
    @ColumnInfo(name = "seller_bank_account_number")
    val sellerBankAccountNumber: String?,
    @ColumnInfo(name = "seller_bank_branch")
    val sellerBankBranch: String?,
    @ColumnInfo(name = "seller_bank_ifsc")
    val sellerBankIfsc: String?,
    @ColumnInfo(name = "voucher_id")
    val voucherId: String?,
    @ColumnInfo(name = "idempotency_key")
    val idempotencyKey: String,
    @ColumnInfo(name = "payload_fingerprint")
    val payloadFingerprint: String,
    @ColumnInfo(name = "source", defaultValue = "'app'")
    val source: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
