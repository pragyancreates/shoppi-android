package com.shoppi.feature.daybook.document

import com.shoppi.model.Money
import com.shoppi.model.daybook.daybookDisplayDate

/**
 * One planned A4 Daybook page. [entryIndexes] indexes
 * [DaybookDocument.entries]; concatenating the indexes of every page
 * reproduces every entry exactly once, in document order.
 * [entryRowHeightsPt] is aligned with [entryIndexes]: the wrap-counted
 * height of each row (the 16pt minimum, or more when a cell wraps at
 * its column cap), so renderers consume exactly the heights the
 * pagination budgeted. [showsTableHeader] repeats on every page (web
 * draws the header band unconditionally, daybook-pdf.ts:129,164-175);
 * [showsTotals] is true only on the final page, which holds the
 * indivisible 78pt totals block whole.
 */
data class DaybookPagePlan(
    val pageNumber: Int,
    val pageCount: Int,
    val isFirst: Boolean,
    val entryIndexes: List<Int>,
    val entryRowHeightsPt: List<Float>,
    val showsTableHeader: Boolean,
    val showsTotals: Boolean,
)

/**
 * The shared pagination result consumed by both renderers (Task 10).
 * [firstHeaderHeightPt] is title + meta + table header, where meta is
 * the dynamic wrap-counted height from [metaHeightPt] (floored at the
 * [DaybookLayout.META_HEIGHT_PT] 68pt baseline, so 112 exactly for
 * short letterheads and larger for long company/address meta); the
 * first-page rows top is therefore `MARGIN + firstHeaderHeightPt`
 * (148 at the baseline, i.e. [DaybookLayout.FIRST_ROWS_TOP_PT]).
 * Continuation pages use title + continuation period + table header
 * = 64, i.e. rows top [DaybookLayout.CONTINUATION_ROWS_TOP_PT].
 * [totalsHeightPt] is the whole, never-split totals block billed on
 * the final page only.
 */
data class DaybookPlan(
    val pages: List<DaybookPagePlan>,
    val firstHeaderHeightPt: Float,
    val totalsHeightPt: Float,
)

/**
 * Wrap cap in chars for [fontSizePt] in a [widthPt]-wide column:
 * floor(width / (fontSize x 0.60)) with the shared M12 body char-width
 * factor ([DaybookLayout.BODY_CHAR_WIDTH_FACTOR]); truncation of the
 * positive quotient is the floor. Derivations at body 7.5pt
 * (denominator 4.5): type 48pt -> 10, voucher 72pt -> 16, party 94pt
 * -> 20, particulars 109pt -> 24; money 70pt at 8pt (denominator 4.8)
 * -> 14. (The date column's arithmetic cap would be 10, but the date
 * cell is budgeted as exactly 1 line — ruling T9-a, see
 * [entryRowHeightPt].)
 */
private fun wrapCapChars(widthPt: Float, fontSizePt: Float): Int =
    maxOf(1, (widthPt / (fontSizePt * DaybookLayout.BODY_CHAR_WIDTH_FACTOR)).toInt())

/**
 * Greedy word-wrap line count at [maxChars] (same semantics as the
 * builder's wrap: words keep order, overlong words hard-chunk), at
 * least 1. Copied from `feature/receipts` ReceiptLayoutPlan's
 * `wrappedLineCount` (M13, ReceiptLayoutPlan.kt:67-89, itself copied
 * from M12 InvoiceLayoutPlan with attribution there; M14 carries the
 * identical third copy at StatementLayoutPlan.kt:160-182) — fourth
 * copy per spec §11 M4-hoist tripwire: the shipped copies stay
 * byte-identical and hoisting to `:core:model` remains the deferred
 * carry; do not edit the other copies here.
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

// Meta-block geometry mirroring the drawn widths/pads both renderers
// use (sheet DaybookDocumentSheet META_* constants and PDF
// DaybookPdfRenderer META_* constants, web daybook-pdf.ts:151-162):
// left column fit width 260pt, right column 245.64pt wide starting
// one name-line (13pt) below the stack top, 4pt pad above and below
// the stacks. Line height is fontSize x 1.3 (the sheet/PDF
// LINE_HEIGHT_FACTOR; at the 8pt meta size this is exactly
// DaybookLayout.LINE_HEIGHT_PT 10.4, at the 10pt name size 13.0).
private const val META_LEFT_WIDTH_PT: Float = 260f
private const val META_RIGHT_WIDTH_PT: Float = 245.64f
private const val META_RIGHT_OFFSET_BELOW_NAME_PT: Float = 13f
private const val META_STACK_TOP_PAD_PT: Float = 4f
private const val META_LINE_HEIGHT_FACTOR: Float = 1.3f

/**
 * Dynamic first-page meta height from the exact strings both
 * renderers draw (M12 InvoiceLayoutPlan.metaHeightPt /
 * StatementLayoutPlan.firstHeaderHeightPt precedent: wrap-count the
 * drawn letterhead strings, the taller side wins, plus block
 * padding — never a fixed allowance the renderers can expand past):
 * company name (or the `SHOPPI` fallback both renderers draw for a
 * blank name) at 10pt over the 260pt left-column width, each packed
 * address row plus the `GSTIN: …` / `Phone: …` lines at 8pt over
 * 260pt, and `Period: …` (semibold) + `Generated: …` (the ISO label
 * through [daybookDisplayDate], exactly as drawn) at 8pt over the
 * 245.64pt right column. Billed as
 * `max(META_HEIGHT_PT, 2x4pt pads + max(leftStack, rightStack + 13pt
 * below-name offset))` — the renderers' own block-height formula
 * (DaybookPdfRenderer.drawMetaBlock), floored at the 68pt baseline
 * [DaybookLayout.META_HEIGHT_PT] so short letterheads keep the
 * baseline 112pt first header unchanged.
 */
private fun metaHeightPt(document: DaybookDocument): Float {
    val nameLinePt = DaybookLayout.COMPANY_NAME_FONT_SIZE_PT * META_LINE_HEIGHT_FACTOR
    val metaLinePt = DaybookLayout.META_FONT_SIZE_PT * META_LINE_HEIGHT_FACTOR
    val nameCapChars = wrapCapChars(
        META_LEFT_WIDTH_PT,
        DaybookLayout.COMPANY_NAME_FONT_SIZE_PT,
    )
    val metaCapChars = wrapCapChars(META_LEFT_WIDTH_PT, DaybookLayout.META_FONT_SIZE_PT)
    val rightCapChars = wrapCapChars(META_RIGHT_WIDTH_PT, DaybookLayout.META_FONT_SIZE_PT)
    val leftStackPt = wrappedLineCount(
        document.companyName.ifBlank { "SHOPPI" },
        nameCapChars,
    ) * nameLinePt + document.companyAddressRows.sumOf { row ->
        wrappedLineCount(row, metaCapChars) * metaLinePt.toDouble()
    }.toFloat() + (document.companyGstin?.let { gstin ->
        wrappedLineCount("GSTIN: $gstin", metaCapChars) * metaLinePt
    } ?: 0f) + (document.companyPhone?.let { phone ->
        wrappedLineCount("Phone: $phone", metaCapChars) * metaLinePt
    } ?: 0f)
    val rightStackPt = wrappedLineCount(
        "Period: ${document.periodLabel}",
        rightCapChars,
    ) * metaLinePt + wrappedLineCount(
        "Generated: ${daybookDisplayDate(document.generatedDateLabel)}",
        rightCapChars,
    ) * metaLinePt
    return maxOf(
        DaybookLayout.META_HEIGHT_PT,
        META_STACK_TOP_PAD_PT +
            maxOf(leftStackPt, rightStackPt + META_RIGHT_OFFSET_BELOW_NAME_PT) +
            META_STACK_TOP_PAD_PT,
    )
}

/**
 * Budgeted height of one Daybook row: the tallest of the seven printed
 * cells wrap-counted, billed as
 * `max(ROW_MIN_HEIGHT_PT, maxCellLines x LINE_HEIGHT_PT +
 * ROW_ELEMENTS x ROW_ALLOWANCE_PT)` — 1 line = 18.45pt, 2 lines =
 * 28.85pt. Type/voucher/party/particulars count at body 7.5pt in their
 * column widths and debit/credit money strings at 8pt in the 70pt
 * money column, per the brief formula. Money cells count the exact
 * `Money.formatInr(paise)` strings the renderers draw, so a Rs 1-crore
 * amount (`₹1,00,00,000.00`, 15 chars, one token) hard-chunks to 2
 * lines at the 14-char cap and budgets 28.85pt instead of clipping; a
 * blank (null) money side counts as one empty line.
 *
 * Date exception (controller ruling T9-a): the date cell is budgeted
 * as exactly 1 line, unconditionally. Builder date labels are
 * fixed-format 11-char `dd-Mon-yyyy` tokens; at the date column's
 * cap-10 wrap width every builder-produced row would budget 2 lines
 * and the Task 10 renderer would have to split dates mid-token. Web
 * draws the date single-line (its 0.52 char factor yields cap 12).
 * Budget=draw contract for Task 10: the date is drawn single-line,
 * never wrapped — so the plan budgets it single-line here. Residual
 * (disclosed, deliberately not over-engineered): nonstandard
 * pass-through labels (`daybookDisplayDate` returns garbage input
 * unchanged) can exceed 11 chars; they still budget 1 line and draw
 * single-line under this ruling.
 */
private fun entryRowHeightPt(entry: DaybookDocumentEntry): Float {
    val bodyFontSizePt = DaybookLayout.BODY_FONT_SIZE_PT
    val moneyCapChars = wrapCapChars(
        DaybookLayout.MONEY_COLUMN_WIDTH_PT,
        DaybookLayout.MONEY_FONT_SIZE_PT,
    )
    val lines = maxOf(
        // Date: exactly 1 line always (ruling T9-a, see KDoc above) —
        // drawn single-line by Task 10, never wrap-counted at cap 10.
        1,
        wrappedLineCount(entry.voucherType, wrapCapChars(DaybookLayout.TYPE_WIDTH_PT, bodyFontSizePt)),
        wrappedLineCount(entry.voucherNo, wrapCapChars(DaybookLayout.VOUCHER_WIDTH_PT, bodyFontSizePt)),
        wrappedLineCount(entry.partyName, wrapCapChars(DaybookLayout.PARTY_WIDTH_PT, bodyFontSizePt)),
        wrappedLineCount(
            entry.particulars,
            wrapCapChars(DaybookLayout.PARTICULARS_WIDTH_PT, bodyFontSizePt),
        ),
        wrappedLineCount(entry.debitPaise?.let { Money(it).formatInr() } ?: "", moneyCapChars),
        wrappedLineCount(entry.creditPaise?.let { Money(it).formatInr() } ?: "", moneyCapChars),
    )
    return maxOf(
        DaybookLayout.ROW_MIN_HEIGHT_PT,
        lines * DaybookLayout.LINE_HEIGHT_PT +
            DaybookLayout.ROW_ELEMENTS * DaybookLayout.ROW_ALLOWANCE_PT,
    )
}

/** One pagination pass's raw page slice, before page numbers are stamped. */
private data class DaybookPageSpec(
    val isFirst: Boolean,
    val entryIndexes: List<Int>,
    val showsTotals: Boolean,
)

/**
 * Deterministic A4 pagination shared by the Compose preview and the
 * PDF renderer (Task 10): greedy fill of wrap-counted rows in document
 * order, generalizing web `planPages` (daybook-pdf.ts:232-251) with the
 * M13/M14 wrap-counted heights. First-page rows top at the dynamic
 * `MARGIN + firstHeaderHeightPt` (148 at the 68pt meta baseline, i.e.
 * [DaybookLayout.FIRST_ROWS_TOP_PT]; higher when [metaHeightPt]
 * expands for a long letterhead), continuation pages at
 * [DaybookLayout.CONTINUATION_ROWS_TOP_PT] (100); every page's rows
 * bottom is [DaybookLayout.ROWS_BOTTOM_PT] (781.89). The table header
 * repeats on every page. The 78pt totals block is whole and
 * indivisible on the final page only: placing the final entry must
 * leave room for it (`rowBottom + TOTALS_HEIGHT_PT <= ROWS_BOTTOM`),
 * so a final entry that would fit the rows area alone but not with
 * the totals moves to the next page. An empty document is exactly one
 * first page with zero rows, the table header, and the totals.
 *
 * Progress guard (disclosed; brief goldens do not cover it): a page
 * always takes its first row, mirroring the ReceiptLayoutPlan
 * `maxOf(1, countFitting(...))` precedent. A single pathological row
 * taller than a fresh page's capacity (with totals reserve, when it is
 * the final entry) is therefore still placed exactly once on that
 * fresh page — its totals follow on the same page — rather than
 * looping forever; ordinary rows never approach this bound.
 */
object DaybookLayoutPlan {
    fun plan(document: DaybookDocument): DaybookPlan {
        val metaHeightPt = metaHeightPt(document)
        val firstHeaderHeightPt = DaybookLayout.TITLE_HEIGHT_PT +
            metaHeightPt +
            DaybookLayout.TABLE_HEADER_HEIGHT_PT
        val dynamicFirstRowsTopPt = DaybookLayout.MARGIN_PT + firstHeaderHeightPt
        val rowHeightsPt = document.entries.map { entryRowHeightPt(it) }
        val total = document.entries.size

        val specs = mutableListOf<DaybookPageSpec>()
        if (total == 0) {
            specs += DaybookPageSpec(isFirst = true, entryIndexes = emptyList(), showsTotals = true)
        } else {
            var index = 0
            while (index < total) {
                val isFirst = specs.isEmpty()
                val rowsTopPt = if (isFirst) {
                    dynamicFirstRowsTopPt
                } else {
                    DaybookLayout.CONTINUATION_ROWS_TOP_PT
                }
                val entryIndexes = mutableListOf<Int>()
                var usedPt = 0f
                while (index < total) {
                    val rowHeightPt = rowHeightsPt[index]
                    // The final entry carries the whole totals block:
                    // it is placed only where rows + totals both fit.
                    val reservePt = if (index == total - 1) {
                        DaybookLayout.TOTALS_HEIGHT_PT
                    } else {
                        0f
                    }
                    // An empty page always takes its first row (progress
                    // guard above); a non-empty page closes before a
                    // row that would pass ROWS_BOTTOM (with reserve).
                    if (entryIndexes.isNotEmpty() &&
                        rowsTopPt + usedPt + rowHeightPt + reservePt > DaybookLayout.ROWS_BOTTOM_PT
                    ) {
                        break
                    }
                    entryIndexes += index
                    usedPt += rowHeightPt
                    index++
                }
                specs += DaybookPageSpec(
                    isFirst = isFirst,
                    entryIndexes = entryIndexes,
                    showsTotals = index == total,
                )
            }
        }

        val pageCount = specs.size
        return DaybookPlan(
            pages = specs.mapIndexed { pageIndex, spec ->
                DaybookPagePlan(
                    pageNumber = pageIndex + 1,
                    pageCount = pageCount,
                    isFirst = spec.isFirst,
                    entryIndexes = spec.entryIndexes,
                    entryRowHeightsPt = spec.entryIndexes.map { rowHeightsPt[it] },
                    showsTableHeader = true,
                    showsTotals = spec.showsTotals,
                )
            },
            firstHeaderHeightPt = firstHeaderHeightPt,
            totalsHeightPt = DaybookLayout.TOTALS_HEIGHT_PT,
        )
    }
}
