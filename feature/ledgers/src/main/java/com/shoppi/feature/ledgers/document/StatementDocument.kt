package com.shoppi.feature.ledgers.document

import com.shoppi.data.ledger.StatementData
import com.shoppi.model.Money
import com.shoppi.model.document.formatAddressLines
import com.shoppi.model.document.packAddressRows
import com.shoppi.model.gst.numberToWordsInr
import com.shoppi.model.receipt.DebtKind
import kotlin.math.abs

/** Opening-balance strip row (web `OpeningBalanceRow`, statement-model.ts:7-11). */
data class StatementOpeningRow(
    val dateIso: String?,
    val note: String?,
    val amountPaise: Long,
)

/** One still-outstanding invoice row (web `StatementInvoiceRow`, statement-model.ts:13-20). */
data class StatementInvoiceRow(
    val id: String,
    val invoiceNo: String,
    val dateIso: String,
    val totalPaise: Long,
    val paidPaise: Long,
    val duePaise: Long,
)

/**
 * One informational payment row (web `StatementPaymentRow`,
 * statement-model.ts:22-30): the amount is already reflected in the dues
 * above and is never subtracted again.
 */
data class StatementPaymentRow(
    val id: String,
    val receiptNo: String,
    val dateIso: String,
    val mode: String?,
    val appliedTo: List<String>,
    val amountPaise: Long,
)

/** Company letterhead (web `DocumentCompany`, document-types.ts:8-14). */
data class StatementCompanyHeader(
    val name: String,
    val addressLines: List<String>,
    val gstin: String?,
    val phone: String?,
    val email: String?,
)

/**
 * Customer "To" block as the web statement renderers draw it
 * (`CustomerStatementDocument.tsx:32-52`, `ThermalStatementDocument.tsx:47-53`):
 * name, joined address lines, phone, GSTIN, and the state segment. The web
 * `DocumentCustomer` (document-types.ts:16-24) also carries the customer
 * email, but no statement renderer draws it, so it is not modelled here;
 * state/stateCode collapse into [stateLine] exactly as both renderers
 * derive it (state name, plus ` (code)` when a code is present).
 */
data class StatementCustomerBlock(
    val name: String,
    val addressLines: List<String>,
    val phone: String?,
    val gstin: String?,
    val stateLine: String?,
)

/**
 * The whole printable statement (web `CustomerStatement`, statement-model.ts:32-44),
 * built once so the Compose preview and the PDF renderer draw identical
 * content. [totalDuePaise] is the authoritative ledger debt passed in via
 * [StatementData.totalDebtPaise], never re-summed from the itemized rows.
 */
data class StatementDocument(
    val asOfIso: String,
    val company: StatementCompanyHeader,
    val customer: StatementCustomerBlock,
    val opening: StatementOpeningRow?,
    val invoices: List<StatementInvoiceRow>,
    val payments: List<StatementPaymentRow>,
    val adjustmentPaise: Long,
    val totalDuePaise: Long,
    val amountInWords: String,
    val hasOutstanding: Boolean,
)

/** Trimmed-or-null (web `cleanOrNull`, document-types.ts:38-41). */
private fun String?.cleaned(): String? = this?.trim()?.ifEmpty { null }

/**
 * Builds the statement from [StatementData] plus the live company header.
 *
 * Rule-for-rule port of web `buildCustomerStatement`
 * (statement-model.ts:110-194), in exact paise (spec Dv5): the web float
 * epsilons (`MONEY_EPSILON` 0.005, `ADJUSTMENT_EPSILON` 0.01 rupees, lines
 * 55-57) become paise rules — inclusion iff amount > 0 paise, adjustment
 * zeroed unless |adjustment| > 1 paise (mirrors the web zeroing at line 189
 * after `round2`, i.e. a drift of 2+ paise displays).
 *
 * - Opening (:111-119): row iff openingDue > 0, amount = the due, with the
 *   stored date/note passed through.
 * - Invoices (:121-131): due = grandTotalPaise - paidPaise (the Android
 *   source row carries grand/paid only; locally this is the stored
 *   balance due), included iff due > 0, sorted (date, invoiceNo, id) —
 *   the web `compareRows` order (:100-102) as plain string compare.
 *   Open-item maps (:133-134) keep rows with a non-empty id/number key;
 *   on a duplicate key the last row in sorted order wins, as in the web
 *   `Map` construction.
 * - Payments (:137-171): informational only. The web `isAppReceipt`
 *   source filter (:138, receipt-model.ts:40-44) has no Android analogue —
 *   there is no payload source, and all local receipts are app receipts,
 *   so [StatementData.receipts] are taken as-is. Non-positive allocations
 *   are dropped first (`readAllocations`, :82-98, esp. line 90). An
 *   opening portion counts iff the opening row exists (label
 *   `Opening balance`); an invoice portion counts iff the invoice is among
 *   the included rows, matched by invoiceId then invoiceNo (:149-152),
 *   labelled with the matched row's invoice number (an empty invoice
 *   number makes the web label falsy and drops the portion, :154).
 *   Amounts sum over matched portions; labels dedup preserving first-seen
 *   order; the receipt is listed iff the matched sum > 0; mode is
 *   trimmed-or-null (:161-166); sorted (date, receiptNo, id). Fully-paid
 *   items' payments therefore vanish from the statement — deliberate web
 *   behaviour, ported as-is.
 * - Totals (:173-192): itemized = opening amount + Σ invoice dues;
 *   totalDue = the authoritative input, never recomputed; adjustment =
 *   totalDue - itemized, zeroed unless |adjustment| > 1 paise;
 *   hasOutstanding = totalDue > 0; words always computed via the shipped
 *   `:core:model` [numberToWordsInr] (zero -> `INR Zero Only`, matching web
 *   `number-to-words.ts:5`). The helper rejects negative amounts; a
 *   negative totalDebt is a data defect (web comment :176-178) that the
 *   local summary derivation cannot produce, so it is not clamped here.
 *
 * Header blocks mirror web `document-types.ts:43-69`
 * (`companyToDocumentHeader` / `partyToDocumentCustomer`). The customer
 * address lines come from the shipped `:core:model` [formatAddressLines]
 * port (`partyToDocumentCustomer` feeds the same web formatter) —
 * cleaned, deduplicated and uncapped, exactly as the web renderers join
 * them; the Task-7 sheet wraps. Other fields are trimmed-or-null. The
 * company pass-through keeps the shipped M12/M13 two-row header packing
 * ([packAddressRows], `ReceiptDocumentBuilder` precedent); normalization
 * is idempotent for a caller that already cleaned its header. (The
 * M12/M13 invoice/receipt builders still predate the `formatAddressLines`
 * port — migrating them is a recorded carry, intentionally untouched
 * here.)
 */
fun buildStatement(
    data: StatementData,
    company: StatementCompanyHeader,
    asOfIso: String,
): StatementDocument {
    val opening = if (data.openingDuePaise > 0L) {
        StatementOpeningRow(
            dateIso = data.openingDateIso,
            note = data.openingNote,
            amountPaise = data.openingDuePaise,
        )
    } else {
        null
    }

    val invoices = data.invoices
        .map { source ->
            StatementInvoiceRow(
                id = source.id,
                invoiceNo = source.invoiceNo,
                dateIso = source.dateIso,
                totalPaise = source.grandTotalPaise,
                paidPaise = source.paidPaise,
                duePaise = source.grandTotalPaise - source.paidPaise,
            )
        }
        .filter { it.duePaise > 0L }
        .sortedWith(compareBy({ it.dateIso }, { it.invoiceNo }, { it.id }))

    val openById = invoices.filter { it.id.isNotEmpty() }.associateBy { it.id }
    val openByNumber = invoices.filter { it.invoiceNo.isNotEmpty() }.associateBy { it.invoiceNo }

    val payments = mutableListOf<StatementPaymentRow>()
    for (receipt in data.receipts) {
        var amountPaise = 0L
        val appliedTo = mutableListOf<String>()
        for (allocation in receipt.allocations) {
            if (allocation.amountPaise <= 0L) continue
            val label = when (allocation.kind) {
                DebtKind.OPENING -> if (opening != null) "Opening balance" else null
                DebtKind.INVOICE -> {
                    val matched =
                        allocation.invoiceId?.takeIf { it.isNotEmpty() }?.let { openById[it] }
                            ?: allocation.invoiceNo?.takeIf { it.isNotEmpty() }
                                ?.let { openByNumber[it] }
                    matched?.invoiceNo?.takeIf { it.isNotEmpty() }
                }
            } ?: continue
            amountPaise += allocation.amountPaise
            if (label !in appliedTo) appliedTo += label
        }
        if (amountPaise <= 0L) continue
        payments += StatementPaymentRow(
            id = receipt.id,
            receiptNo = receipt.receiptNo,
            dateIso = receipt.dateIso,
            mode = receipt.paymentMode.cleaned(),
            appliedTo = appliedTo,
            amountPaise = amountPaise,
        )
    }
    payments.sortWith(compareBy({ it.dateIso }, { it.receiptNo }, { it.id }))

    val itemizedPaise = (opening?.amountPaise ?: 0L) + invoices.sumOf { it.duePaise }
    val totalDuePaise = data.totalDebtPaise
    val rawAdjustmentPaise = totalDuePaise - itemizedPaise
    val adjustmentPaise = if (abs(rawAdjustmentPaise) > 1L) rawAdjustmentPaise else 0L

    val state = data.state.cleaned()
    val stateCode = data.stateCode.cleaned()
    val customer = StatementCustomerBlock(
        name = data.name.trim(),
        addressLines = formatAddressLines(data.address, data.city, data.state),
        phone = data.phone.cleaned(),
        gstin = data.gstin.cleaned(),
        stateLine = state?.let { if (stateCode != null) "$it ($stateCode)" else it },
    )

    val companyHeader = StatementCompanyHeader(
        name = company.name.trim(),
        addressLines = packAddressRows(
            company.addressLines.map { it.trim() }.filter { it.isNotEmpty() },
        ),
        gstin = company.gstin.cleaned(),
        phone = company.phone.cleaned(),
        email = company.email.cleaned(),
    )

    return StatementDocument(
        asOfIso = asOfIso,
        company = companyHeader,
        customer = customer,
        opening = opening,
        invoices = invoices,
        payments = payments,
        adjustmentPaise = adjustmentPaise,
        totalDuePaise = totalDuePaise,
        amountInWords = numberToWordsInr(Money(totalDuePaise)),
        hasOutstanding = totalDuePaise > 0L,
    )
}
