package com.shoppi.feature.ledgers.document

import com.shoppi.model.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Footer statement sentence on every page (web statement-pdf.ts:448); renderers reuse this constant. */
const val STATEMENT_FOOTER_TEXT: String =
    "This is a statement of outstanding dues, not a tax invoice."

/** Second footer sentence (web statement-pdf.ts:450); renderers reuse this constant. */
const val STATEMENT_TALLY_FOOTER_TEXT: String =
    "Paid imported Tally history is not shown."

/** Payments-section caption (web statement-pdf.ts:394); renderers reuse this constant. */
const val STATEMENT_PAYMENTS_CAPTION: String =
    "Already reflected above; not subtracted again"

/** Totals reference note (web statement-pdf.ts:437); renderers reuse this constant. */
const val STATEMENT_TOTALS_NOTE: String =
    "Payments received are shown for reference only."

/**
 * Budget-only rounding allowance, charged once per independently
 * rounded layout element (per text line, per Dp size/padding/gap)
 * during pagination. It is never added to the exposed block/row
 * heights the renderers draw: pagination simply reserves this much
 * extra per element, so a packed page's cumulative laid-out height
 * stays at or below capacity in the Compose sheet.
 *
 * Derivation: the sheet converts each pt size to px at
 * scale = sheetWidthDp * density / 595.28 and rounds to nearest
 * per element (each Text line height, each heightIn/padding/
 * spacer Dp), so one element can round by at most 0.5px. In
 * production contexts -- preview sheet at least 320dp wide at
 * density >= 2 -- the conversion is at least
 * 320 * 2 / 595.28 = 1.075px/pt, so worst-case rounding is at
 * most 0.5 / 1.075 = 0.465pt per element; larger sheets and
 * higher densities convert at more px/pt and need less. The
 * 1.15pt charged here therefore bounds production-context
 * rounding with headroom (>2x at the smallest production
 * context). The PDF renderer draws exact pt and inherits the
 * conservative breaks.
 *
 * The shipped Roborazzi rich baselines are narrower test
 * framings (180dp phone / 168dp tablet at density 1.0 in
 * StatementDocumentScreenshotTest, capped so all three pages
 * fit the capture window), where the same worst-case bound
 * would be ~1.65pt / ~1.77pt per element -- above 1.15pt, so
 * the production bound above does not cover them. Those
 * baseline contexts are instead verified visually (clean
 * baselines, no footer encroachment), and sheets narrower
 * than the production contexts above are excluded from this
 * allowance guarantee. The allowance was introduced after a
 * Task 10 defect measurement: on the defective baseline the
 * laid-out page-1 bottom overshot plan by ~6.5px (~15pt):
 * header lines/paddings ~4.4px, opening strip content 14px vs
 * float 13.76px (~+0.2px), 3-line row ~1.4px, the rest
 * row/table-header min-height rounding -- all within the
 * per-element bound at that measured scale.
 */
internal const val ROUNDING_ELEMENT_ALLOWANCE_PT: Float = 1.15f

/**
 * One planned A4 statement page. [invoiceIndexes]/[paymentIndexes]
 * index [StatementDocument.invoices]/[StatementDocument.payments];
 * concatenating them across pages reproduces every row exactly
 * once. [invoiceRowHeightsPt]/[paymentRowHeightsPt] are aligned
 * with the indexes: the wrap-counted height of each row (the 16pt
 * minimum, or more when a cell wraps at its column cap), so
 * renderers consume exactly the heights the pagination budgeted.
 * [showsInvoicesHeader] repeats on every page carrying invoice
 * rows (never when the invoices table is absent â€” spec Dv10);
 * [showsPaymentsHeader] is charged once per page containing
 * payments; [showsTotals] is true only on the final page, which
 * holds the indivisible totals block. [headerHeightPt] is the
 * title bar plus the page header (computed first header, or the
 * continuation band): a page's rows top is therefore
 * `MARGIN + headerHeightPt` plus any opening/table-header charges.
 * [openingHeightPt]/[totalsHeightPt] are the planned block heights
 * when shown, else 0.
 */
data class StatementPagePlan(
    val pageNumber: Int,
    val pageCount: Int,
    val isFirst: Boolean,
    val invoiceIndexes: List<Int>,
    val invoiceRowHeightsPt: List<Float>,
    val paymentIndexes: List<Int>,
    val paymentRowHeightsPt: List<Float>,
    val showsOpening: Boolean,
    val showsInvoicesHeader: Boolean,
    val showsPaymentsHeader: Boolean,
    val showsTotals: Boolean,
    val headerHeightPt: Float,
    val openingHeightPt: Float,
    val totalsHeightPt: Float,
)

/**
 * Document date label `dd MMM yyyy` (spec B5: both Android
 * renderers use the padded-day form, web `formatDocumentDate`
 * parity). Malformed stored values pass through raw rather than
 * failing the plan (the sheet/PDF draw the same label).
 */
internal fun statementDateLabel(isoDate: String): String = try {
    LocalDate.parse(isoDate)
        .format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH))
} catch (e: RuntimeException) {
    isoDate
}

/** "As of" line text, built once for plan and renderers. */
internal fun statementAsOfText(document: StatementDocument): String =
    "As of ${statementDateLabel(document.asOfIso)}"

/** Company contact line (web PDF: phone + email joined with two spaces). */
internal fun statementCompanyContact(document: StatementDocument): String =
    listOfNotNull(document.company.phone, document.company.email).joinToString("  ")

/** Customer meta line (web PDF: GSTIN and state joined with "  |  "). */
internal fun statementCustomerMeta(document: StatementDocument): String =
    listOfNotNull(
        document.customer.gstin?.let { "GSTIN: $it" },
        document.customer.stateLine,
    ).joinToString("  |  ")

internal fun statementOpeningLabel(opening: StatementOpeningRow): String =
    "Opening balance${opening.dateIso?.let { " (${statementDateLabel(it)})" } ?: ""}"

internal fun statementTotalsWordsText(document: StatementDocument): String =
    "Amount in words: ${document.amountInWords}"

private fun lineHeightPt(fontSizePt: Float): Float =
    fontSizePt * StatementLayout.LINE_HEIGHT_FACTOR

/**
 * Wrap cap in chars for [fontSizePt] in a [widthPt]-wide column:
 * floor(width / (fontSize x 0.60)) with the shared M12 body
 * char-width factor ([StatementLayout.BODY_CHAR_WIDTH_FACTOR]);
 * truncation of the positive quotient is the floor. Derivations:
 * 150pt at 8pt -> 31; 194.28pt at 8pt -> 40; 403.28pt at 8pt -> 84
 * and at 7pt -> 96; 300pt at 10pt -> 50 and at 8pt -> 62; 213.28pt
 * at 8pt -> 44; 380pt at 9pt -> 70 and at 8pt -> 79; 330pt at 9pt
 * -> 61; 511.28pt at 8pt -> 106 and at 7pt -> 121.
 */
private fun wrapCapChars(widthPt: Float, fontSizePt: Float): Int =
    maxOf(1, (widthPt / (fontSizePt * StatementLayout.BODY_CHAR_WIDTH_FACTOR)).toInt())

/**
 * Greedy word-wrap line count at [maxChars] (same semantics as the
 * builder's wrap: words keep order, overlong words hard-chunk), at
 * least 1. Copied from `feature/receipts` ReceiptLayoutPlan's
 * `wrappedLineCount` (M13, itself copied from M12 InvoiceLayoutPlan
 * with attribution there) â€” third copy per spec B1/Dv10: the
 * shipped copies stay byte-identical and hoisting to `:core:model`
 * remains the deferred M4 carry; do not edit the other copies here.
 */
private fun wrappedLineCount(text: String, maxChars: Int): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 1
    var lines = 1
    var currentLength = 0
    for (word in trimmed.split(Regex("\\s+"))) {
        if (word.length > maxChars) {
            if (currentLength > 0) lines++
            val chunks = (word.length + maxChars - 1) / maxChars
            lines += chunks - 1
            currentLength = word.length - (chunks - 1) * maxChars
        } else {
            val candidate = if (currentLength == 0) word.length else currentLength + 1 + word.length
            if (candidate > maxChars) {
                lines++
                currentLength = word.length
            } else {
                currentLength = candidate
            }
        }
    }
    return lines
}

/** Wrapped line count of one text element at its font's column cap. */
private fun textLineCount(text: String, widthPt: Float, fontSizePt: Float): Int =
    wrappedLineCount(text, wrapCapChars(widthPt, fontSizePt))

/**
 * Budgeted height of one invoice row: the tallest cell
 * (date/invoice-no/total/paid/due) wrap-counted at
 * [StatementLayout.TABLE_FONT_SIZE_PT] (line height 8 x 1.3 =
 * 10.4pt) in its column width, floored at the fixed row
 * minimum. A 64-char invoice number at the 150pt cap
 * (31 chars) hard-chunks to 3 lines, budgeting max(16, 3 x 10.4) =
 * 31.2pt â€” the same expansion the renderers apply to laid-out rows.
 * The money cells ([Money.formatInr] strings) are counted the
 * same way at their own column caps, so a 1-crore Total
 * (15 chars incl. rupee sign, one token) at the 70pt cap
 * (floor(70 / 4.8) = 14 chars) hard-chunks to 2 lines and
 * budgets max(16, 2 x 10.4) = 20.8pt instead of encroaching
 * the footer reserve on a packed page. The returned line
 * count (tallest cell) is the row's rounding-element count,
 * so the wrapped money line carries the same per-element
 * allowance as every other cell.
 */
private fun invoiceRowHeightPt(row: StatementInvoiceRow): Pair<Float, Int> {
    val fontSizePt = StatementLayout.TABLE_FONT_SIZE_PT
    val lines = maxOf(
        wrappedLineCount(
            statementDateLabel(row.dateIso),
            wrapCapChars(StatementLayout.INVOICE_DATE_WIDTH_PT, fontSizePt),
        ),
        wrappedLineCount(
            row.invoiceNo,
            wrapCapChars(StatementLayout.INVOICE_NO_WIDTH_PT, fontSizePt),
        ),
        wrappedLineCount(
            Money(row.totalPaise).formatInr(),
            wrapCapChars(StatementLayout.INVOICE_TOTAL_WIDTH_PT, fontSizePt),
        ),
        wrappedLineCount(
            Money(row.paidPaise).formatInr(),
            wrapCapChars(StatementLayout.INVOICE_PAID_WIDTH_PT, fontSizePt),
        ),
        wrappedLineCount(
            Money(row.duePaise).formatInr(),
            wrapCapChars(StatementLayout.INVOICE_BALANCE_WIDTH_PT, fontSizePt),
        ),
    )
    val heightPt = maxOf(
        StatementLayout.ROW_HEIGHT_PT,
        lines * lineHeightPt(fontSizePt),
    )
    // Second: tallest-cell line count = independently rounded text
    // lines the sheet lays out (one allowance element per line; a
    // single-line row's element is its min-height rounding).
    return heightPt to lines
}

/**
 * Budgeted height of one payment row: the tallest cell
 * (date/receipt-no/mode/applied-to/amount) wrap-counted at
 * [StatementLayout.TABLE_FONT_SIZE_PT] in its column width,
 * floored at the row minimum. The amount money cell
 * ([Money.formatInr]) is counted at the 70pt Amount cap
 * (14 chars), so a 1-crore payment (15 chars, one token)
 * budgets 2 lines / 20.8pt like the invoice Total cell, and
 * the returned tallest-cell line count charges it the same
 * per-element rounding allowance. Mode falls back to "-" (web
 * statement-pdf.ts:407) and applied-to joins with ", " (:408)
 * before wrapping â€” exactly the strings the renderers draw.
 */
private fun paymentRowHeightPt(row: StatementPaymentRow): Pair<Float, Int> {
    val fontSizePt = StatementLayout.TABLE_FONT_SIZE_PT
    val lines = maxOf(
        wrappedLineCount(
            statementDateLabel(row.dateIso),
            wrapCapChars(StatementLayout.PAYMENT_DATE_WIDTH_PT, fontSizePt),
        ),
        wrappedLineCount(
            row.receiptNo,
            wrapCapChars(StatementLayout.PAYMENT_RECEIPT_WIDTH_PT, fontSizePt),
        ),
        wrappedLineCount(
            row.mode ?: "-",
            wrapCapChars(StatementLayout.PAYMENT_MODE_WIDTH_PT, fontSizePt),
        ),
        wrappedLineCount(
            row.appliedTo.joinToString(", "),
            wrapCapChars(StatementLayout.APPLIED_TO_WIDTH_PT, fontSizePt),
        ),
        wrappedLineCount(
            Money(row.amountPaise).formatInr(),
            wrapCapChars(StatementLayout.PAYMENT_AMOUNT_WIDTH_PT, fontSizePt),
        ),
    )
    val heightPt = maxOf(StatementLayout.ROW_HEIGHT_PT, lines * lineHeightPt(fontSizePt))
    // Second: tallest-cell line count (see invoiceRowHeightPt).
    return heightPt to lines
}

/**
 * Opening-strip height: stacked label + note lines plus block
 * padding, floored at the web 26pt strip. Second: allowance
 * elements = label/note lines + the two vertical paddings.
 */
private fun openingHeightPt(opening: StatementOpeningRow): Pair<Float, Int> {
    val labelLines = textLineCount(
        statementOpeningLabel(opening),
        StatementLayout.OPENING_TEXT_WIDTH_PT,
        StatementLayout.OPENING_LABEL_FONT_SIZE_PT,
    )
    val noteLines = opening.note?.let { note ->
        textLineCount(
            note,
            StatementLayout.OPENING_TEXT_WIDTH_PT,
            StatementLayout.OPENING_NOTE_FONT_SIZE_PT,
        )
    } ?: 0
    val contentPt = labelLines * lineHeightPt(StatementLayout.OPENING_LABEL_FONT_SIZE_PT) +
        noteLines * lineHeightPt(StatementLayout.OPENING_NOTE_FONT_SIZE_PT) +
        2f * StatementLayout.BLOCK_VERTICAL_PADDING_PT
    val heightPt = maxOf(StatementLayout.OPENING_HEIGHT_PT, contentPt)
    return heightPt to (labelLines + noteLines + 2)
}

/**
 * Totals-block height (whole, indivisible, final page only â€” the
 * M12 summary precedent): block padding + the no-outstanding row
 * when `!hasOutstanding` + the adjustment row when
 * `adjustmentPaise != 0` (each at [StatementLayout.TOTALS_FONT_SIZE_PT])
 * + the total row at [StatementLayout.TOTALS_TOTAL_FONT_SIZE_PT] +
 * the always-rendered words lines + the reference note, each
 * wrap-counted at [StatementLayout.TOTALS_TEXT_WIDTH_PT]. Never
 * web's fixed 102pt (Dv10).
 */
private fun totalsHeightPt(document: StatementDocument): Pair<Float, Int> {
    var heightPt = 2f * StatementLayout.BLOCK_VERTICAL_PADDING_PT
    // Allowance elements: both vertical paddings, then one per
    // stacked line (the adjustment row's side-by-side texts round
    // as the single taller line).
    var elements = 2
    if (!document.hasOutstanding) {
        heightPt += lineHeightPt(StatementLayout.TOTALS_FONT_SIZE_PT)
        elements += 1
    }
    if (document.adjustmentPaise != 0L) {
        heightPt += lineHeightPt(StatementLayout.TOTALS_FONT_SIZE_PT)
        elements += 1
    }
    heightPt += lineHeightPt(StatementLayout.TOTALS_TOTAL_FONT_SIZE_PT)
    elements += 1
    val wordsLines = textLineCount(
        statementTotalsWordsText(document),
        StatementLayout.TOTALS_TEXT_WIDTH_PT,
        StatementLayout.TOTALS_FONT_SIZE_PT,
    )
    heightPt += wordsLines * lineHeightPt(StatementLayout.TOTALS_FONT_SIZE_PT)
    elements += wordsLines
    val noteLines = textLineCount(
        STATEMENT_TOTALS_NOTE,
        StatementLayout.TOTALS_TEXT_WIDTH_PT,
        StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT,
    )
    heightPt += noteLines * lineHeightPt(StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT)
    elements += noteLines
    return heightPt to elements
}

/**
 * Company letterhead block: left column (name, packed address
 * rows, GSTIN line, contact line) stacked against the right As-of
 * column, the taller side wins, plus block padding â€” the M12/M13
 * seller/meta pattern at A4 statement widths. Company address rows
 * arrive already packed (â‰¤2 rows from the builder); each row is
 * still wrap-counted at the company column, never truncated.
 */
private fun companyBlockHeightPt(document: StatementDocument): Pair<Float, Int> {
    val company = document.company
    val nameLines = if (company.name.isBlank()) {
        0
    } else {
        textLineCount(
            company.name,
            StatementLayout.COMPANY_COLUMN_WIDTH_PT,
            StatementLayout.COMPANY_NAME_FONT_SIZE_PT,
        )
    }
    val namePt = nameLines * lineHeightPt(StatementLayout.COMPANY_NAME_FONT_SIZE_PT)
    // The sheet emits one Text per packed address row, so lines
    // (not rows) are the rounded elements.
    val addressLinesList = company.addressLines.map { row ->
        textLineCount(
            row,
            StatementLayout.COMPANY_COLUMN_WIDTH_PT,
            StatementLayout.COMPANY_TEXT_FONT_SIZE_PT,
        )
    }
    val addressPt = addressLinesList.sum() * lineHeightPt(StatementLayout.COMPANY_TEXT_FONT_SIZE_PT)
    val gstinLines = company.gstin?.let { gstin ->
        textLineCount(
            "GSTIN: $gstin",
            StatementLayout.COMPANY_COLUMN_WIDTH_PT,
            StatementLayout.COMPANY_TEXT_FONT_SIZE_PT,
        )
    } ?: 0
    val gstinPt = gstinLines * lineHeightPt(StatementLayout.COMPANY_TEXT_FONT_SIZE_PT)
    val contact = statementCompanyContact(document)
    val contactLines = if (contact.isEmpty()) {
        0
    } else {
        textLineCount(
            contact,
            StatementLayout.COMPANY_COLUMN_WIDTH_PT,
            StatementLayout.COMPANY_TEXT_FONT_SIZE_PT,
        )
    }
    val contactPt = contactLines * lineHeightPt(StatementLayout.COMPANY_TEXT_FONT_SIZE_PT)
    val leftPt = namePt + addressPt + gstinPt + contactPt
    val leftLines = nameLines + addressLinesList.sum() + gstinLines + contactLines
    val rightLines = textLineCount(
        statementAsOfText(document),
        StatementLayout.AS_OF_COLUMN_WIDTH_PT,
        StatementLayout.AS_OF_FONT_SIZE_PT,
    )
    val rightPt = rightLines * lineHeightPt(StatementLayout.AS_OF_FONT_SIZE_PT)
    val heightPt = maxOf(leftPt, rightPt) + 2f * StatementLayout.BLOCK_VERTICAL_PADDING_PT
    // Row height is the taller side's rounded lines plus both
    // paddings (side-by-side texts do not add), so elements are
    // the taller side's line count plus the two paddings.
    val elements = maxOf(leftLines, rightLines) + 2
    return heightPt to elements
}

/**
 * Customer "To" block: name line, the joined address lines (the
 * micro-fixed [StatementDocument] customer lines are deduped and
 * uncapped â€” joined with ", " they wrap at the customer column,
 * never truncated), phone line, and meta line.
 */
private fun customerBlockHeightPt(document: StatementDocument): Pair<Float, Int> {
    val customer = document.customer
    val nameLines = if (customer.name.isBlank()) {
        0
    } else {
        textLineCount(
            "To: ${customer.name}",
            StatementLayout.CUSTOMER_COLUMN_WIDTH_PT,
            StatementLayout.CUSTOMER_NAME_FONT_SIZE_PT,
        )
    }
    val namePt = nameLines * lineHeightPt(StatementLayout.CUSTOMER_NAME_FONT_SIZE_PT)
    val joinedAddress = customer.addressLines.joinToString(", ")
    val addressLines = if (joinedAddress.isEmpty()) {
        0
    } else {
        textLineCount(
            joinedAddress,
            StatementLayout.CUSTOMER_COLUMN_WIDTH_PT,
            StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT,
        )
    }
    val addressPt = addressLines * lineHeightPt(StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT)
    val phoneLines = customer.phone?.let { phone ->
        textLineCount(
            "Phone: $phone",
            StatementLayout.CUSTOMER_COLUMN_WIDTH_PT,
            StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT,
        )
    } ?: 0
    val phonePt = phoneLines * lineHeightPt(StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT)
    val meta = statementCustomerMeta(document)
    val metaLines = if (meta.isEmpty()) {
        0
    } else {
        textLineCount(
            meta,
            StatementLayout.CUSTOMER_COLUMN_WIDTH_PT,
            StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT,
        )
    }
    val metaPt = metaLines * lineHeightPt(StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT)
    val heightPt = namePt + addressPt + phonePt + metaPt
    // Stacked Texts: every line rounds independently.
    return heightPt to (nameLines + addressLines + phoneLines + metaLines)
}

/** Computed first header below the title (company block, one gap, customer block) â€” never web's fixed 128pt (Dv10). */
private fun firstHeaderHeightPt(document: StatementDocument): Pair<Float, Int> {
    val (companyHeightPt, companyElements) = companyBlockHeightPt(document)
    val (customerHeightPt, customerLines) = customerBlockHeightPt(document)
    val heightPt = companyHeightPt + StatementLayout.HEADER_SECTION_GAP_PT + customerHeightPt
    // Company elements plus the gap spacer plus stacked customer lines.
    return heightPt to (companyElements + 1 + customerLines)
}

/**
 * Continuation band height: the web 28pt band carrying the
 * customer name and As-of, grown when a long name wraps at the
 * continuation column (never below the web band, never truncated).
 */
private fun continuationHeaderHeightPt(document: StatementDocument): Pair<Float, Int> {
    val nameLines = if (document.customer.name.isBlank()) {
        0
    } else {
        textLineCount(
            document.customer.name,
            StatementLayout.CONTINUATION_NAME_WIDTH_PT,
            StatementLayout.CONTINUATION_NAME_FONT_SIZE_PT,
        )
    }
    val namePt = nameLines * lineHeightPt(StatementLayout.CONTINUATION_NAME_FONT_SIZE_PT)
    val asOfLines = textLineCount(
        statementAsOfText(document),
        StatementLayout.CONTINUATION_AS_OF_WIDTH_PT,
        StatementLayout.AS_OF_FONT_SIZE_PT,
    )
    val asOfPt = asOfLines * lineHeightPt(StatementLayout.AS_OF_FONT_SIZE_PT)
    val heightPt = maxOf(
        StatementLayout.CONTINUATION_HEADER_HEIGHT_PT,
        maxOf(namePt, asOfPt) + 2f * StatementLayout.BLOCK_VERTICAL_PADDING_PT,
    )
    // Side-by-side texts: taller side's rounded lines plus both paddings.
    return heightPt to (maxOf(nameLines, asOfLines) + 2)
}

/**
 * Footer reserve for [document]: the stacked bottom-anchored
 * composition every page carries (sheet PageFooter / PDF
 * drawFooter parity: rule, contact line, footer-sentence +
 * page-label line, tally line, each row with 2pt vertical
 * padding -- the PDF's 4pt inter-block gaps are the same
 * paddings shared between adjacent rows).
 * [StatementLayout.FOOTER_HEIGHT_PT] (40.7) is that stack with a
 * present one-line contact: 0.75 rule + 13.1 contact row
 * (4 padding + 9.1 line) + 13.75 footer/page row (4 + max(9.1,
 * 9.75)) + 13.1 tally row. An absent contact drops its whole
 * row (27.6); a contact wrapping past one line at the totals
 * text width adds 9.1pt per extra line (both renderers wrap it,
 * never clip). The footer sentence (61 chars) and tally line
 * (44 chars) are one line at every relevant width (cap 121
 * chars at 511.28pt/7pt; the sheet/PDF page label beside the
 * footer sentence still leaves ~107 chars), so only the contact
 * line count varies.
 */
private fun footerReserveHeightPt(document: StatementDocument): Float {
    val contact = listOfNotNull(document.company.phone, document.company.email)
        .joinToString(" \u00B7 ")
    val contactRowHeightPt = 4f + lineHeightPt(StatementLayout.FOOTER_FONT_SIZE_PT)
    if (contact.isEmpty()) {
        return StatementLayout.FOOTER_HEIGHT_PT - contactRowHeightPt
    }
    val contactLines = textLineCount(
        contact,
        StatementLayout.TOTALS_TEXT_WIDTH_PT,
        StatementLayout.FOOTER_FONT_SIZE_PT,
    )
    return StatementLayout.FOOTER_HEIGHT_PT +
        (contactLines - 1) * lineHeightPt(StatementLayout.FOOTER_FONT_SIZE_PT)
}

/** One paginable item in document order, with its wrap-counted height. */
private sealed interface StatementPlanItem {
    val heightPt: Float

    /** Independently rounded layout elements charged the rounding allowance. */
    val roundingElements: Int

    data class Opening(
        override val heightPt: Float,
        override val roundingElements: Int,
    ) : StatementPlanItem

    data class Invoice(
        val index: Int,
        override val heightPt: Float,
        val lines: Int,
    ) : StatementPlanItem {
        override val roundingElements: Int get() = lines
    }

    data class Payment(
        val index: Int,
        override val heightPt: Float,
        val lines: Int,
    ) : StatementPlanItem {
        override val roundingElements: Int get() = lines
    }

    data class Totals(
        override val heightPt: Float,
        override val roundingElements: Int,
    ) : StatementPlanItem
}

/** One pagination pass's raw page slice, before page numbers are stamped. */
private data class StatementPageSpec(
    val isFirst: Boolean,
    val invoiceIndexes: List<Int>,
    val paymentIndexes: List<Int>,
    val showsOpening: Boolean,
    val showsTotals: Boolean,
)

/**
 * Deterministic A4 pagination shared by the Compose preview and
 * the PDF renderer (spec section 8, generalizing web
 * `planStatementPages` in statement-pagination.ts): greedy fill of
 * wrap-counted items in document order â€” opening strip, invoice
 * rows, payment rows, then the indivisible totals block â€” with
 * each page's rows bottom at page height - margin - footer - 6pt
 * gap (web ROWS_BOTTOM). The invoices table header is charged on
 * every page carrying invoice rows (repeating while the table
 * continues) and the payments header once per payments-bearing
 * page. A page too tight for even one block still takes that block
 * (progress bound, web precedent); ordinary statements never hit
 * it. Bound: assumes the computed first header plus the totals
 * block fit one page (real letterheads do).
 *
 * Pagination charges are budget-only: every item is charged its
 * true height plus [ROUNDING_ELEMENT_ALLOWANCE_PT] per
 * independently rounded element (text lines, block paddings,
 * header/table-header min-heights), and capacity is reduced by
 * the page header's allowance (its elements plus top margin and
 * title). Exposed [StatementPagePlan] heights stay true, so
 * renderers draw exactly the pre-allowance geometry while packed
 * pages keep cumulative laid-out height within capacity.
 */
fun planStatementPages(document: StatementDocument): List<StatementPagePlan> {
    val plannedOpening = document.opening?.let { openingHeightPt(it) }
    val plannedOpeningHeightPt = plannedOpening?.first ?: 0f
    val plannedOpeningElements = plannedOpening?.second ?: 0
    val (plannedTotalsHeightPt, plannedTotalsElements) = totalsHeightPt(document)
    val invoiceRows = document.invoices.map { invoiceRowHeightPt(it) }
    val paymentRows = document.payments.map { paymentRowHeightPt(it) }

    val (firstHeaderHeightPt, firstHeaderElements) = firstHeaderHeightPt(document)
    val (continuationBandHeightPt, continuationBandElements) =
        continuationHeaderHeightPt(document)
    val firstPageHeaderHeightPt = StatementLayout.TITLE_HEIGHT_PT + firstHeaderHeightPt
    val continuationHeaderHeightPt =
        StatementLayout.TITLE_HEIGHT_PT + continuationBandHeightPt
    // Rows bottom sits 6pt above the footer reserve's top on
    // every page (the footer repeats per page and encroaches on
    // packed interim pages exactly as on the final totals page).
    val rowsBottomPt = StatementLayout.PAGE_HEIGHT_PT - StatementLayout.MARGIN_PT -
        footerReserveHeightPt(document) - 6f

    val items = mutableListOf<StatementPlanItem>()
    if (document.opening != null) {
        items += StatementPlanItem.Opening(plannedOpeningHeightPt, plannedOpeningElements)
    }
    document.invoices.indices.forEach { index ->
        val (heightPt, lines) = invoiceRows[index]
        items += StatementPlanItem.Invoice(index, heightPt, lines)
    }
    document.payments.indices.forEach { index ->
        val (heightPt, lines) = paymentRows[index]
        items += StatementPlanItem.Payment(index, heightPt, lines)
    }
    items += StatementPlanItem.Totals(plannedTotalsHeightPt, plannedTotalsElements)

    val specs = mutableListOf<StatementPageSpec>()
    var index = 0
    while (index < items.size) {
        val first = specs.isEmpty()
        val headerHeightPt = if (first) firstPageHeaderHeightPt else continuationHeaderHeightPt
        val headerElements = if (first) firstHeaderElements else continuationBandElements
        // Budget-only rounding reserve for everything above the
        // rows: the header block's own elements plus the top
        // margin padding and the title height (two more rounded
        // Dp sizes). Exposed heights stay unwidened; only the
        // usable capacity shrinks (see the allowance constant).
        val headerAllowancePt =
            (headerElements + 2) * ROUNDING_ELEMENT_ALLOWANCE_PT
        val capacityPt = rowsBottomPt - (StatementLayout.MARGIN_PT + headerHeightPt) -
            headerAllowancePt
        var usedPt = 0f
        var pageHasInvoices = false
        var pageHasPayments = false
        val invoiceIndexes = mutableListOf<Int>()
        val paymentIndexes = mutableListOf<Int>()
        var showsOpening = false
        var showsTotals = false
        while (index < items.size) {
            val item = items[index]
            var chargePt = item.heightPt +
                item.roundingElements * ROUNDING_ELEMENT_ALLOWANCE_PT
            if (item is StatementPlanItem.Invoice && !pageHasInvoices) {
                // Table header: one rounded min-height element
                // (its single-line texts sit side by side under it).
                chargePt += StatementLayout.TABLE_HEADER_HEIGHT_PT +
                    ROUNDING_ELEMENT_ALLOWANCE_PT
            }
            if (item is StatementPlanItem.Payment && !pageHasPayments) {
                chargePt += StatementLayout.PAYMENTS_HEADER_HEIGHT_PT +
                    ROUNDING_ELEMENT_ALLOWANCE_PT
            }
            // A block that does not fit the remaining page space
            // closes the page (the totals block therefore lands
            // whole on the final page); an empty page always takes
            // its first block so pagination makes progress.
            if (usedPt > 0f && usedPt + chargePt > capacityPt) break
            usedPt += chargePt
            when (item) {
                is StatementPlanItem.Opening -> showsOpening = true
                is StatementPlanItem.Invoice -> {
                    invoiceIndexes += item.index
                    pageHasInvoices = true
                }
                is StatementPlanItem.Payment -> {
                    paymentIndexes += item.index
                    pageHasPayments = true
                }
                is StatementPlanItem.Totals -> showsTotals = true
            }
            index++
        }
        specs += StatementPageSpec(first, invoiceIndexes, paymentIndexes, showsOpening, showsTotals)
    }

    val pageCount = specs.size
    return specs.mapIndexed { pageIndex, spec ->
        StatementPagePlan(
            pageNumber = pageIndex + 1,
            pageCount = pageCount,
            isFirst = spec.isFirst,
            invoiceIndexes = spec.invoiceIndexes,
            invoiceRowHeightsPt = spec.invoiceIndexes.map { invoiceRows[it].first },
            paymentIndexes = spec.paymentIndexes,
            paymentRowHeightsPt = spec.paymentIndexes.map { paymentRows[it].first },
            showsOpening = spec.showsOpening,
            showsInvoicesHeader = spec.invoiceIndexes.isNotEmpty(),
            showsPaymentsHeader = spec.paymentIndexes.isNotEmpty(),
            showsTotals = spec.showsTotals,
            headerHeightPt = if (spec.isFirst) firstPageHeaderHeightPt else continuationHeaderHeightPt,
            openingHeightPt = if (spec.showsOpening) plannedOpeningHeightPt else 0f,
            totalsHeightPt = if (spec.showsTotals) plannedTotalsHeightPt else 0f,
        )
    }
}
