package com.shoppi.feature.daybook.document

import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookTotals
import com.shoppi.model.daybook.creditPaise
import com.shoppi.model.daybook.daybookDisplayDate
import com.shoppi.model.daybook.daybookPaymentMode
import com.shoppi.model.daybook.daybookTotals
import com.shoppi.model.daybook.debitPaise
import com.shoppi.model.document.packAddressRows
import java.time.LocalDate

/**
 * One printable Daybook row, fully labelled by the builder (Task 9).
 * Money stays in paise in the model (`null` = blank side); renderers
 * format via `Money.formatInr()` at draw time (the layout plan formats
 * the same strings only to wrap-count the money cells).
 */
data class DaybookDocumentEntry(
    val dateLabel: String,
    val voucherType: String,
    val voucherNo: String,
    val partyName: String,
    val particulars: String,
    val debitPaise: Long?,
    val creditPaise: Long?,
    val paymentMode: String?,
)

/**
 * The whole printable Daybook statement (M12-M14 document-stack
 * precedent), built once so the Compose preview sheet and the
 * PdfDocument renderer (Task 10) draw identical content at identical
 * metrics. [companyAddressRows] are already packed to at most two rows
 * by the builder; [periodLabel]/[generatedDateLabel] are display-ready
 * strings (Task 10 formats the generated date for display).
 *
 * Deliberately carries NO from/to ISO fields: Task 10's save action
 * awaits the first non-null document+plan for one snapshot (controller
 * ruling R8), so the document must not let a stale range ride along.
 */
data class DaybookDocument(
    val companyName: String,
    val companyAddressRows: List<String>,
    val companyGstin: String?,
    val companyPhone: String?,
    val periodLabel: String,
    val generatedDateLabel: String,
    val entries: List<DaybookDocumentEntry>,
    val totals: DaybookTotals,
)

/** Trimmed-or-null (M13 `ReceiptDocumentBuilder` / M14 precedent). */
private fun String?.cleaned(): String? = this?.trim()?.ifEmpty { null }

/**
 * Builds the printable [DaybookDocument] from the filtered register
 * rows plus the live company header (M13/M14 builder precedent):
 *
 * - Company: name trimmed; address lines trimmed, blanks dropped, then
 *   packed with the shared `:core:model` [packAddressRows]
 *   (`DocumentFormat.kt:12`, port of web `document-format.ts`
 *   `packAddressRows`); GSTIN/phone trimmed-or-null. This mirrors the
 *   shipping `ReceiptDocumentBuilder` packing (`ReceiptDocument.kt:75-77`)
 *   and `StatementDocument` (`StatementDocument.kt:226-228`) exactly —
 *   the helper already lives in `:core:model`, so it is reused, not
 *   reinvented.
 * - Period: `"${fromIso ?: "beginning"} to ${toIso ?: "today"}"`
 *   (brief-pinned; web `periodLabel`, daybook-pdf.ts:90-94).
 * - Generated date: `today.toString()` (ISO local date via the injected
 *   clock seam). Web's UTC `toISOString().slice(0, 10)`
 *   (daybook-pdf.ts:96-98) is a known quirk, deliberately not copied
 *   (spec Dv9).
 * - Entries, in input order, via the Task 1 pure functions:
 *   [daybookDisplayDate] for the date label, [debitPaise]/[creditPaise]
 *   for the blank-side money cells, [daybookPaymentMode] for the mode.
 * - Totals: [daybookTotals] over the source entries, authoritative —
 *   never re-summed from the mapped document rows.
 */
object DaybookDocumentBuilder {
    fun build(
        companyName: String,
        companyAddressLines: List<String>,
        companyGstin: String?,
        companyPhone: String?,
        entries: List<DaybookEntry>,
        fromIso: String?,
        toIso: String?,
        today: LocalDate,
    ): DaybookDocument = DaybookDocument(
        companyName = companyName.trim(),
        companyAddressRows = packAddressRows(
            companyAddressLines.map { it.trim() }.filter { it.isNotEmpty() },
        ),
        companyGstin = companyGstin.cleaned(),
        companyPhone = companyPhone.cleaned(),
        periodLabel = "${fromIso ?: "beginning"} to ${toIso ?: "today"}",
        generatedDateLabel = today.toString(),
        entries = entries.map { entry ->
            DaybookDocumentEntry(
                dateLabel = daybookDisplayDate(entry.dateIso),
                voucherType = entry.voucherType,
                voucherNo = entry.voucherNumber,
                partyName = entry.partyName,
                particulars = entry.particulars,
                debitPaise = debitPaise(entry),
                creditPaise = creditPaise(entry),
                paymentMode = daybookPaymentMode(entry),
            )
        },
        totals = daybookTotals(entries),
    )
}
