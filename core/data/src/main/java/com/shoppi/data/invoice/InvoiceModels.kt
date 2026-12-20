package com.shoppi.data.invoice

/**
 * Buyer snapshot inputs for invoice save (M11 spec section 9): the
 * editor's header fields, carried as form strings. The repository
 * trims them, coalesces a blank name to "Cash Customer" (web mig
 * 00043 walk-in), falls the buyer state / place of supply back to
 * the company state for storage exactly like the web RPC, and
 * treats the "+91-"/"+91" phone sentinels as blank for the party
 * create/refresh paths. Money is paise; quantities are Int units
 * (stored as milli, spec Dv6).
 */
data class InvoiceBuyerInput(
    val name: String,
    val phone: String,
    val address: String,
    val gstin: String,
    val stateName: String,
    val stateCode: String,
    val placeOfSupplyName: String,
    val placeOfSupplyCode: String,
)

/**
 * One editor line as passed to save. The repository recomputes tax
 * from these inputs (spec Dv3) — client-computed totals are never
 * accepted. [isService] is editor-only detection state (spec
 * section 8): it feeds the tracked-line count but is not persisted;
 * persisted service lines carry `is_stock_tracked = false`.
 * [isStockTracked] is the line flag and stays authoritative for the
 * stock decrement even if the linked item's flag flipped after
 * linking (web RPC payload-flag semantics).
 */
data class InvoiceLineInput(
    val itemId: String?,
    val description: String,
    val modelNo: String?,
    val hsnSac: String?,
    val quantity: Int,
    val unit: String,
    val rateInclusivePaise: Long,
    val gstRatePercent: Int,
    val discountBps: Int,
    val serials: List<String>,
    val isStockTracked: Boolean,
    val isService: Boolean,
    val serviceNote: String?,
)

/**
 * Full save input (spec section 9): header, buyer, lines and the
 * per-draft-session [idempotencyKey]. [draftId] names the local
 * editor draft row to delete inside the save transaction (null
 * when there is none). [manualInvoiceNo] blank means auto-number
 * allocation in-transaction.
 */
data class InvoiceSaveInput(
    val draftId: String?,
    val idempotencyKey: String,
    val invoiceDateIso: String,
    val manualInvoiceNo: String?,
    val paymentTerms: String,
    val amountPaidPaise: Long,
    val buyer: InvoiceBuyerInput,
    val selectedPartyId: String?,
    val lines: List<InvoiceLineInput>,
)

/** Derived payment status (spec Dv10): never stored, always derived from amount paid vs grand total. */
enum class PaymentStatus { PAID, PARTIAL, UNPAID }

/** Invoice write failure kinds, mirroring PartyFailure/ItemFailure. */
enum class InvoiceErrorCode { PERMISSION_DENIED, NOT_FOUND, VALIDATION, CONFLICT, DUPLICATE_INVOICE_NO, HAS_HISTORY }

/**
 * Result of a save. Success carries everything the caller needs to
 * compose the web-parity message with the :core:model formatters
 * (composition stays the caller's job): [negativeDetail] is the
 * formatted per-line negative detail or null, [duplicateSerials]
 * the company-wide duplicate-serial warnings, [duplicate] marks an
 * idempotency MATCH (warnings zeroed, web parity). There is
 * deliberately no STORAGE kind: storage exceptions propagate after
 * the transaction rolls back (PartyRepository precedent).
 */
sealed interface InvoiceResult {
    data class Success(
        val invoiceId: String,
        val invoiceNo: String,
        val paymentStatus: PaymentStatus,
        val balanceDuePaise: Long,
        val trackedLineCount: Int,
        val negativeDetail: String?,
        val duplicateSerials: List<String>,
        val partyCreated: Boolean,
        val duplicate: Boolean,
    ) : InvoiceResult

    data class Error(val code: InvoiceErrorCode, val message: String) : InvoiceResult
}


/**
 * One list row (M11 spec section 11): header snapshot fields with
 * balance/status derived at read (Dv10), never stored.
 */
data class InvoiceListRow(
    val id: String,
    val invoiceNo: String,
    val invoiceDateIso: String,
    val buyerName: String,
    val grandTotalPaise: Long,
    val amountPaidPaise: Long,
    val balanceDuePaise: Long,
    val paymentStatus: PaymentStatus,
)

/** One stored line as read back for detail (serials grouped, capture order). */
data class StoredInvoiceLine(
    val id: String,
    val position: Int,
    val itemId: String?,
    val description: String,
    val modelNo: String?,
    val hsnSac: String?,
    val quantityMilli: Long,
    val unit: String,
    val rateInclusivePaise: Long,
    val gstRatePercent: Int,
    val discountBps: Int,
    val taxableAmountPaise: Long,
    val cgstAmountPaise: Long,
    val sgstAmountPaise: Long,
    val igstAmountPaise: Long,
    val lineTotalPaise: Long,
    val serials: List<String>,
    val isStockTracked: Boolean,
    val serviceNote: String?,
)

/**
 * Snapshot-faithful detail read (spec section 11): the list row,
 * buyer snapshot as [InvoiceBuyerInput] (absent fields read as
 * empty strings), stored tax heads, party link, seller snapshot
 * (sellerAddressLines = non-blank address line1/line2/city/state/
 * pincode in that order), the structured seller fields (blank
 * when the snapshot column is null) and lines in position order.
 */
data class InvoiceDetail(
    val invoice: InvoiceListRow,
    val buyer: InvoiceBuyerInput,
    val paymentTerms: String,
    val taxableSubtotalPaise: Long,
    val cgstTotalPaise: Long,
    val sgstTotalPaise: Long,
    val igstTotalPaise: Long,
    val roundOffPaise: Long,
    val partyId: String?,
    val sellerName: String,
    val sellerGstin: String,
    val sellerAddressLines: List<String>,
    val sellerStateName: String,
    val sellerCity: String = "",
    val sellerStateCode: String = "",
    val sellerPincode: String = "",
    val sellerPhone: String = "",
    val sellerEmail: String = "",
    val sellerBankName: String = "",
    val sellerBankAccountHolder: String = "",
    val sellerBankAccountNumber: String = "",
    val sellerBankBranch: String = "",
    val sellerBankIfsc: String = "",
    val lines: List<StoredInvoiceLine>,
)

/** Result of the admin-only delete transaction (spec section 10). */
sealed interface DeleteInvoiceResult {
    data class Success(val invoiceNo: String) : DeleteInvoiceResult
    data class Error(val code: InvoiceErrorCode, val message: String) : DeleteInvoiceResult
}

/**
 * Result of the locally-only renumber transaction (M23 Wave #4, spec §6.5/C9):
 * updates the local invoice number and returns a collision CONFLICT create op
 * to PENDING so Retry / Sync now re-pushes the create with the new number.
 */
sealed interface RenumberInvoiceResult {
    data class Success(val invoiceNo: String) : RenumberInvoiceResult
    data class Error(val code: InvoiceErrorCode, val message: String) : RenumberInvoiceResult
}
