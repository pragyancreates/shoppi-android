package com.shoppi.data.ledger

import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.model.receipt.DebtKind

/** One ledger-list row: per-party counts/totals plus derived total debt (M14 spec Dv2/Dv3). */
data class LedgerListRow(
    val partyId: String,
    val name: String,
    val phone: String?,
    val salesCount: Long,
    val salesTotalPaise: Long,
    val receiptCount: Long,
    val receiptTotalPaise: Long,
    val totalDebtPaise: Long,
)

/** Company header totals over all live customers, filter- and page-independent (spec Dv4). */
data class LedgerHeaderTotals(
    val customerCount: Int,
    val totalDebtPaise: Long,
    val debtorCount: Int,
)

/** One open (due > 0) invoice on the ledger detail outstanding card (M14 spec section 4). */
data class LedgerOpenInvoice(
    val invoiceId: String,
    val invoiceNo: String,
    val dateIso: String,
    val grandTotalPaise: Long,
    val paidPaise: Long,
    val duePaise: Long,
)

/** Ledger detail: the delegated [CustomerDebtSummary] plus open invoices (spec Dv2/Dv8). */
data class LedgerDetail(
    val summary: CustomerDebtSummary,
    val openInvoices: List<LedgerOpenInvoice>,
)

/** One merged ledger-history row (spec Dv6/Dv7). */
sealed interface LedgerHistoryRow {
    val id: String
    val dateIso: String
    val imported: Boolean
}

/**
 * Sale history row. Imported rows (source != 'app') are reference-only
 * (web Dv7 rule): [paymentStatus] null and [duePaise] 0 — they never
 * borrow dues/status from a matching app invoice.
 */
data class LedgerSaleHistoryRow(
    override val id: String,
    override val dateIso: String,
    val invoiceNo: String,
    val grandTotalPaise: Long,
    val paymentStatus: PaymentStatus?,
    val duePaise: Long,
    override val imported: Boolean,
) : LedgerHistoryRow

/**
 * Receipt history row. Receipts have no source column, so [imported]
 * is pinned false until M26 (spec Dv7/B2).
 */
data class LedgerReceiptHistoryRow(
    override val id: String,
    override val dateIso: String,
    val receiptNo: String,
    val amountPaise: Long,
    val paymentMode: String,
    val note: String?,
    val allocations: List<LedgerAllocationRef>,
    override val imported: Boolean = false,
) : LedgerHistoryRow

/** One receipt allocation as labelled on a history row: "Opening balance" or the invoice-number snapshot. */
data class LedgerAllocationRef(
    val label: String,
    val amountPaise: Long,
)

/**
 * Statement-of-account source data (M14 spec section 4/Dv9): party
 * fields, the delegated summary's opening/total debt (authoritative
 * builder input), all party-linked app invoices (incl. fully paid —
 * the builder filters), and live party receipts with typed
 * allocations grouped per receipt.
 */
data class StatementData(
    val partyId: String,
    val name: String,
    val phone: String?,
    val email: String?,
    val address: String?,
    val city: String?,
    val state: String?,
    val stateCode: String?,
    val gstin: String?,
    val openingDuePaise: Long,
    val openingDateIso: String?,
    val openingNote: String?,
    val totalDebtPaise: Long,
    val invoices: List<StatementInvoiceSource>,
    val receipts: List<StatementReceiptSource>,
)

/** One statement invoice source row (due = grand - paid, computed by the builder). */
data class StatementInvoiceSource(
    val id: String,
    val invoiceNo: String,
    val dateIso: String,
    val grandTotalPaise: Long,
    val paidPaise: Long,
)

/** One statement receipt source row with its allocations in storage order. */
data class StatementReceiptSource(
    val id: String,
    val receiptNo: String,
    val dateIso: String,
    val paymentMode: String,
    val allocations: List<StatementAllocationSource>,
)

/** One typed statement allocation (opening rows carry null invoice fields). */
data class StatementAllocationSource(
    val kind: DebtKind,
    val invoiceId: String?,
    val invoiceNo: String?,
    val amountPaise: Long,
)
