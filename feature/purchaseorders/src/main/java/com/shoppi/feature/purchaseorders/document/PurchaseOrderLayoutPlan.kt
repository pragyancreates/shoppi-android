package com.shoppi.feature.purchaseorders.document

/**
 * One planned A4 PO page. [lineIndexes] indexes
 * [PurchaseOrderDocument.lines]; concatenating the indexes of every
 * page reproduces every line exactly once, in document order.
 * [lineRowHeightsPt] is aligned with [lineIndexes]: the
 * wrap-counted height of each row (the 16pt minimum, or more when a
 * cell wraps at its column cap), so renderers consume exactly the
 * heights the pagination budgeted. [showsContinuationHeader] is
 * true on pages 2+ (the table header repeats there, spec Dv12);
 * [showsTotal] is true only on the final page, which holds the
 * whole totals block.
 */
data class PurchaseOrderPagePlan(
    val pageNumber: Int,
    val pageCount: Int,
    val isFirst: Boolean,
    val lineIndexes: List<Int>,
    val lineRowHeightsPt: List<Float>,
    val showsContinuationHeader: Boolean,
    val showsTotal: Boolean,
)

/**
 * The shared pagination result consumed by both renderers (Task 12).
 * [firstHeaderHeightPt] is title + meta + table header, where meta
 * is the dynamic wrap-counted height from `metaHeightPt` (floored
 * at the [PurchaseOrderLayout.META_HEIGHT_PT] 68pt baseline, so
 * 112.0 exactly for short letterheads and larger for long
 * company/address meta); the first-page rows top is therefore
 * `MARGIN + firstHeaderHeightPt` (148 at the baseline, i.e.
 * [PurchaseOrderLayout.FIRST_ROWS_TOP_PT]). Continuation pages use
 * title + table header = 44, i.e. rows top
 * [PurchaseOrderLayout.CONTINUATION_ROWS_TOP_PT] (80).
 * [totalsHeightPt] is the whole single-line totals block and
 * [notesHeightPt] the wrap-counted Notes block (0 when absent);
 * the final page holds rows + totals + notes entirely above
 * [PurchaseOrderLayout.ROWS_BOTTOM_PT] by construction (the
 * final-line reserve is their sum — fix round 1). The title band
 * carries `Purchase Order` + PO number single-line (see
 * [PurchaseOrderLayout] header-field contract); Status/Supplier
 * are counted in the meta right stack, so every drawn header
 * string sits in a counted band.
 */
data class PurchaseOrderPlan(
    val document: PurchaseOrderDocument,
    val firstHeaderHeightPt: Double,
    val pages: List<PurchaseOrderPagePlan>,
    val totalsHeightPt: Float,
    val notesHeightPt: Float,
)

/**
 * Wrap cap in chars for [fontSizePt] in a [widthPt]-wide column:
 * floor(width / (fontSize x 0.60)) with the shared M12 body
 * char-width factor ([PurchaseOrderLayout.BODY_CHAR_WIDTH_FACTOR]);
 * truncation of the positive quotient is the floor. Derivations:
 * item 195.28pt at body 7.5pt (denominator 4.5) -> 43, sku 120pt ->
 * 26; qty 68pt at money 8pt (denominator 4.8) -> 14, unit cost /
 * line total 70pt at 8pt -> 14 (the daybook money-cap shape).
 */
private fun wrapCapChars(widthPt: Float, fontSizePt: Float): Int =
    maxOf(1, (widthPt / (fontSizePt * PurchaseOrderLayout.BODY_CHAR_WIDTH_FACTOR)).toInt())

/**
 * Greedy word-wrap line count at [maxChars] (same semantics as the
 * builder's wrap: words keep order, overlong words hard-chunk), at
 * least 1. Copied from `feature/daybook` DaybookLayoutPlan's
 * `wrappedLineCount` (M15, itself copied from M13
 * ReceiptLayoutPlan with attribution there, originally M12
 * InvoiceLayoutPlan) — fifth copy per spec §11 M4-hoist tripwire:
 * the shipped copies stay byte-identical and hoisting to
 * `:core:model` remains the deferred carry; do not edit the other
 * copies here.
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

/**
 * Dynamic first-page meta height from the exact strings both
 * renderers draw (M15 fix-wave precedent over
 * DaybookLayoutPlan.metaHeightPt — never a fixed allowance the
 * renderers can expand past): company name (or the `SHOPPI`
 * fallback both renderers draw for a blank name) at 10pt over the
 * 260pt left-column width, each packed address row plus the
 * `GSTIN: …` / `Phone: …` lines at 8pt over 260pt, and the right
 * column `Status: …` / `Supplier: …` / `Created: …` /
 * `Expected: …` (when present) lines at 8pt over the 245.64pt
 * right column, starting one name-line (13pt) below the stack
 * top (fix round 1: Status/Supplier counted here, per the
 * [PurchaseOrderLayout] header-field contract). Billed as
 * `max(68, 4 + max(leftStack, rightStack + 13) + 4)` — the
 * renderers' block-height formula, floored at the 68pt baseline
 * [PurchaseOrderLayout.META_HEIGHT_PT] so short letterheads keep
 * the baseline 112pt first header unchanged. The state text rides
 * inside the packed address rows (counted there); [PurchaseOrderDocument.companyState]
 * is not drawn a second time in the meta block.
 */
private fun metaHeightPt(document: PurchaseOrderDocument): Float {
    val nameLinePt = PurchaseOrderLayout.COMPANY_NAME_FONT_SIZE_PT *
        PurchaseOrderLayout.LINE_HEIGHT_FACTOR
    val metaLinePt = PurchaseOrderLayout.META_FONT_SIZE_PT *
        PurchaseOrderLayout.LINE_HEIGHT_FACTOR
    val nameCapChars = wrapCapChars(
        PurchaseOrderLayout.META_LEFT_WIDTH_PT,
        PurchaseOrderLayout.COMPANY_NAME_FONT_SIZE_PT,
    )
    val metaCapChars = wrapCapChars(
        PurchaseOrderLayout.META_LEFT_WIDTH_PT,
        PurchaseOrderLayout.META_FONT_SIZE_PT,
    )
    val rightCapChars = wrapCapChars(
        PurchaseOrderLayout.META_RIGHT_WIDTH_PT,
        PurchaseOrderLayout.META_FONT_SIZE_PT,
    )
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
        "Status: ${document.statusLabel}",
        rightCapChars,
    ) * metaLinePt + wrappedLineCount(
        "Supplier: ${document.supplierName}",
        rightCapChars,
    ) * metaLinePt + wrappedLineCount(
        "Created: ${document.createdDisplay}",
        rightCapChars,
    ) * metaLinePt + (document.expectedDisplay?.let { expected ->
        wrappedLineCount("Expected: $expected", rightCapChars) * metaLinePt
    } ?: 0f)
    return maxOf(
        PurchaseOrderLayout.META_HEIGHT_PT,
        PurchaseOrderLayout.META_STACK_PAD_PT +
            maxOf(
                leftStackPt,
                rightStackPt + PurchaseOrderLayout.META_RIGHT_OFFSET_BELOW_NAME_PT,
            ) +
            PurchaseOrderLayout.META_STACK_PAD_PT,
    )
}

/**
 * Budgeted height of one PO row: the tallest of the five printed
 * cells wrap-counted at their column caps, billed as
 * `max(ROW_MIN_HEIGHT_PT, maxCellLines x LINE_HEIGHT_PT +
 * ROW_ELEMENTS x ROW_ALLOWANCE_PT)` — 1 line = 16.15pt, 2 lines =
 * 26.55pt. Item/SKU count at body 7.5pt in their column widths;
 * quantity and both money cells count their exact document display
 * strings at money 8pt in their single-purpose caps (qty 14, money
 * 14), so a 1-crore amount (`₹1,00,00,000.00`, 15 chars, one token)
 * hard-chunks to 2 lines at cap 14 and budgets 26.55pt instead of
 * clipping; nothing is ever truncated.
 */
private fun lineRowHeightPt(line: POPrintLine): Float {
    val bodyFontSizePt = PurchaseOrderLayout.BODY_FONT_SIZE_PT
    val moneyFontSizePt = PurchaseOrderLayout.MONEY_FONT_SIZE_PT
    val lines = maxOf(
        wrappedLineCount(line.itemName, wrapCapChars(PurchaseOrderLayout.ITEM_WIDTH_PT, bodyFontSizePt)),
        wrappedLineCount(
            line.skuOrModel,
            wrapCapChars(PurchaseOrderLayout.SKU_MODEL_WIDTH_PT, bodyFontSizePt),
        ),
        wrappedLineCount(
            line.quantityOrderedDisplay,
            wrapCapChars(PurchaseOrderLayout.QTY_WIDTH_PT, moneyFontSizePt),
        ),
        wrappedLineCount(
            line.unitCostDisplay,
            wrapCapChars(PurchaseOrderLayout.UNIT_COST_WIDTH_PT, moneyFontSizePt),
        ),
        wrappedLineCount(
            line.lineTotalDisplay,
            wrapCapChars(PurchaseOrderLayout.LINE_TOTAL_WIDTH_PT, moneyFontSizePt),
        ),
    )
    return maxOf(
        PurchaseOrderLayout.ROW_MIN_HEIGHT_PT,
        lines * PurchaseOrderLayout.LINE_HEIGHT_PT +
            PurchaseOrderLayout.ROW_ELEMENTS * PurchaseOrderLayout.ROW_ALLOWANCE_PT,
    )
}

/**
 * Budgeted height of the Notes block (fix round 1 — Critical):
 * the exact strings Task 12 draws whole on the final page under
 * the totals (web :144-149) — the `Notes` label line plus the
 * body wrap-counted at [PurchaseOrderLayout.NOTES_FONT_SIZE_PT]
 * (8pt, line 10.4pt) over [PurchaseOrderLayout.NOTES_WIDTH_PT]
 * (full content width, cap floor(523.28/4.8) = 109 chars/line),
 * with [PurchaseOrderLayout.NOTES_BLOCK_PAD_PT] above and below:
 * `4 + (1 + bodyLines) x 10.4 + 4`. Absent or blank notes bill
 * 0. A 500-char single-token note hard-chunks to 5 body lines
 * (109x4 = 436, remainder 64) and bills 4 + 6x10.4 + 4 = 70.4pt.
 * Whole-on-last-page is the chosen model (never split; bound: a
 * notes block taller than a fresh final page still places whole
 * once — progress-guard class, like an oversized row).
 */
private fun notesHeightPt(document: PurchaseOrderDocument): Float {
    val notes = document.notes?.takeIf { it.isNotBlank() } ?: return 0f
    val notesLinePt = PurchaseOrderLayout.NOTES_FONT_SIZE_PT *
        PurchaseOrderLayout.LINE_HEIGHT_FACTOR
    val capChars = wrapCapChars(
        PurchaseOrderLayout.NOTES_WIDTH_PT,
        PurchaseOrderLayout.NOTES_FONT_SIZE_PT,
    )
    val lines = 1 + wrappedLineCount(notes, capChars)
    return PurchaseOrderLayout.NOTES_BLOCK_PAD_PT +
        lines * notesLinePt +
        PurchaseOrderLayout.NOTES_BLOCK_PAD_PT
}

/** One pagination pass's raw page slice, before page numbers are stamped. */
private data class PurchaseOrderPageSpec(
    val isFirst: Boolean,
    val lineIndexes: List<Int>,
    val showsTotal: Boolean,
)

/**
 * Deterministic A4 pagination shared by the Compose preview and the
 * PDF renderer (Task 12): greedy fill of wrap-counted rows in
 * document order, generalizing the daybook plan with PO columns.
 * First-page rows top at the dynamic
 * `MARGIN + firstHeaderHeightPt` (148 at the 68pt meta baseline,
 * i.e. [PurchaseOrderLayout.FIRST_ROWS_TOP_PT]; higher when
 * `metaHeightPt` expands for a long letterhead), continuation
 * pages at [PurchaseOrderLayout.CONTINUATION_ROWS_TOP_PT] (80,
 * title + repeated table header); every page's rows bottom is
 * [PurchaseOrderLayout.ROWS_BOTTOM_PT] (781.89). Continuation
 * pages repeat the table header. The totals block **and the
 * Notes block** are whole and indivisible on the final page
 * only (fix round 1): placing the final line must leave room
 * for both (`rowBottom + TOTALS_HEIGHT_PT + notesHeightPt <=
 * ROWS_BOTTOM`), so a final line that would fit the rows area
 * alone but not with total + notes moves to the next page, and
 * notes never split or clip in the fixed-page PDF renderer. An
 * empty document is exactly one first page with zero rows, the
 * total, and the notes (same whole-on-page bound).
 *
 * Progress guard (daybook precedent): a page always takes its
 * first row. A single pathological row taller than a fresh page's
 * capacity (with totals + notes reserve, when it is the final
 * line) is therefore still placed exactly once on that fresh
 * page — its total and notes follow on the same page — rather
 * than looping forever; ordinary rows never approach this bound.
 *
 * Never-discard: plan heights only grow content downstream
 * (Task 12's sheet/renderer take `max(planned, laidOut)`).
 */
object PurchaseOrderLayoutPlan {
    fun compute(document: PurchaseOrderDocument): PurchaseOrderPlan {
        val metaHeightPt = metaHeightPt(document)
        val firstHeaderHeightPt = PurchaseOrderLayout.TITLE_HEIGHT_PT +
            metaHeightPt +
            PurchaseOrderLayout.TABLE_HEADER_HEIGHT_PT
        val dynamicFirstRowsTopPt = PurchaseOrderLayout.MARGIN_PT + firstHeaderHeightPt
        val notesHeightPt = notesHeightPt(document)
        val rowHeightsPt = document.lines.map { lineRowHeightPt(it) }
        val total = document.lines.size

        val specs = mutableListOf<PurchaseOrderPageSpec>()
        if (total == 0) {
            specs += PurchaseOrderPageSpec(isFirst = true, lineIndexes = emptyList(), showsTotal = true)
        } else {
            var index = 0
            while (index < total) {
                val isFirst = specs.isEmpty()
                val rowsTopPt = if (isFirst) {
                    dynamicFirstRowsTopPt
                } else {
                    PurchaseOrderLayout.CONTINUATION_ROWS_TOP_PT
                }
                val lineIndexes = mutableListOf<Int>()
                var usedPt = 0f
                while (index < total) {
                    val rowHeightPt = rowHeightsPt[index]
                    // The final line carries the whole totals block
                    // plus the whole Notes block (fix round 1): it
                    // is placed only where rows + total + notes
                    // both fit above ROWS_BOTTOM.
                    val reservePt = if (index == total - 1) {
                        PurchaseOrderLayout.TOTALS_HEIGHT_PT + notesHeightPt
                    } else {
                        0f
                    }
                    // An empty page always takes its first row
                    // (progress guard above); a non-empty page
                    // closes before a row that would pass
                    // ROWS_BOTTOM (with reserve).
                    if (lineIndexes.isNotEmpty() &&
                        rowsTopPt + usedPt + rowHeightPt + reservePt > PurchaseOrderLayout.ROWS_BOTTOM_PT
                    ) {
                        break
                    }
                    lineIndexes += index
                    usedPt += rowHeightPt
                    index++
                }
                specs += PurchaseOrderPageSpec(
                    isFirst = isFirst,
                    lineIndexes = lineIndexes,
                    showsTotal = index == total,
                )
            }
        }

        val pageCount = specs.size
        return PurchaseOrderPlan(
            document = document,
            firstHeaderHeightPt = firstHeaderHeightPt.toDouble(),
            totalsHeightPt = PurchaseOrderLayout.TOTALS_HEIGHT_PT,
            notesHeightPt = notesHeightPt,
            pages = specs.mapIndexed { pageIndex, spec ->
                PurchaseOrderPagePlan(
                    pageNumber = pageIndex + 1,
                    pageCount = pageCount,
                    isFirst = spec.isFirst,
                    lineIndexes = spec.lineIndexes,
                    lineRowHeightsPt = spec.lineIndexes.map { rowHeightsPt[it] },
                    showsContinuationHeader = !spec.isFirst,
                    showsTotal = spec.showsTotal,
                )
            },
        )
    }
}
