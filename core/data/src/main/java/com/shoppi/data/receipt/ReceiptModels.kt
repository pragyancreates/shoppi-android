package com.shoppi.data.receipt

import com.shoppi.model.receipt.DebtKind

/**
 * Receipt write models (M13 spec section 6.3): the create input a
 * form assembles (web create_receipt_voucher payload semantics,
 * mig 00050 in Shoppi v-1.01), the success result the saved panel
 * renders, and the typed failure mirroring InvoiceErrorCode /
 * InvoiceResult. Money is paise; [paymentMode] is a free string
 * (blank defaults to "Cash" inside the transaction); [note] is
 * trimmed-or-null inside the transaction.
 */
data class ReceiptCreateInput(
    val partyId: String,
    val receiptDateIso: String,
    val amountPaise: Long,
    val paymentMode: String,
    val note: String?,
    val idempotencyKey: String,
)

/** One oldest-first application of a receipt, as returned to callers. */
data class ReceiptResultAllocation(
    val kind: DebtKind,
    val invoiceId: String?,
    val invoiceNo: String?,
    val amountPaise: Long,
)

/**
 * Successful create (or idempotent replay): [duplicate] marks a
 * replay of the stored receipt, whose money was applied once; on
 * that path [totalDebtAfterPaise] is recomputed live from a fresh
 * debt snapshot (spec section 6.3 step 3), never stored.
 */
data class ReceiptResult(
    val receiptId: String,
    val receiptNo: String,
    val receiptDateIso: String,
    val amountPaise: Long,
    val paymentMode: String,
    val note: String?,
    val allocations: List<ReceiptResultAllocation>,
    val totalDebtAfterPaise: Long,
    val duplicate: Boolean,
)

/** Receipt write failure kinds, mirroring InvoiceErrorCode. */
enum class ReceiptErrorCode { PERMISSION_DENIED, NOT_FOUND, VALIDATION, CONFLICT }

/**
 * Result of a create. There is deliberately no STORAGE kind:
 * storage exceptions propagate after the transaction rolls back
 * (house precedent, InvoiceRepository KDoc).
 */
sealed interface ReceiptCreateResult {
    data class Success(val result: ReceiptResult) : ReceiptCreateResult
    data class Error(val code: ReceiptErrorCode, val message: String) : ReceiptCreateResult
}

/**
 * One invoice whose paid amount a reverse restored (spec section
 * 6.4, mirroring the web DeleteReceiptResult restored rows in
 * delete_receipt_voucher, mig 00050 in Shoppi v-1.01):
 * [amountPaise] is the allocation amount given back.
 */
data class RestoredInvoice(
    val invoiceId: String,
    val invoiceNo: String,
    val amountPaise: Long,
)

/**
 * Result of a reverse. There is deliberately no STORAGE kind:
 * storage exceptions propagate after the transaction rolls back
 * (house precedent, InvoiceRepository KDoc).
 */
sealed interface ReverseReceiptResult {
    data class Success(val restored: List<RestoredInvoice>) : ReverseReceiptResult
    data class Error(val code: ReceiptErrorCode, val message: String) : ReverseReceiptResult
}

/** One receipts-list row (spec section 6.6); snapshot fields only. */
data class ReceiptListItem(
    val id: String,
    val receiptNo: String,
    val receiptDateIso: String,
    val partyName: String,
    val partyPhone: String?,
    val amountPaise: Long,
    val paymentMode: String,
)

/**
 * One stored allocation on the detail read. Display labels are
 * the UI's derivation: "Opening balance" for OPENING rows (where
 * [invoiceId]/[invoiceNo] are null), else [invoiceNo].
 */
data class ReceiptDetailAllocation(
    val kind: DebtKind,
    val invoiceId: String?,
    val invoiceNo: String?,
    val amountPaise: Long,
)

/** Snapshot-faithful receipt detail (spec section 6.6). */
data class ReceiptDetail(
    val id: String,
    val receiptNo: String,
    val receiptDateIso: String,
    val partyId: String,
    val partyName: String,
    val partyPhone: String?,
    val amountPaise: Long,
    val paymentMode: String,
    val note: String?,
    val allocations: List<ReceiptDetailAllocation>,
)

/** One live invoice due of a party, oldest first (spec section 6.6). */
data class InvoiceDue(
    val invoiceId: String,
    val invoiceNo: String,
    val dateIso: String,
    val balancePaise: Long,
)

/**
 * Live outstanding debt of one party (spec section 6.6):
 * [openingDuePaise] derived from the party row minus opening
 * allocations, plus per-invoice dues; [totalDebtPaise] is their
 * sum. Tally invoices never enter either term (deviation Dv14).
 */
data class PartyOutstanding(
    val openingDuePaise: Long,
    val invoiceDues: List<InvoiceDue>,
    val totalDebtPaise: Long,
)
