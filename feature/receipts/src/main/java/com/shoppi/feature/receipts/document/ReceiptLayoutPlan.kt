package com.shoppi.feature.receipts.document

/** Footer disclaimer on every page (spec section 9); renderers reuse this constant. */
const val RECEIPT_FOOTER_TEXT: String = "This is a receipt, not a tax invoice."

/**
 * One planned A5 page. [allocationIndexes] indexes
 * [ReceiptDocument.allocations] in order; concatenating the indexes of
 * every page reproduces all allocations exactly once.
 * [allocationRowHeightsPt] is aligned with [allocationIndexes]: the
 * wrap-counted height of each row on this page (the 16pt minimum, or
 * more when the label wraps at [ReceiptLayout.ALLOCATION_LABEL_WIDTH_PT]),
 * so renderers consume exactly the heights the pagination budgeted.
 * The signature block is reserved on the final page only
 * ([showsSignature]); the table header repeats on every page that
 * carries allocation rows. Renderers draw the footer text plus
 * `Page n of m` from [pageNumber]/[pageCount] on every page.
 */
data class ReceiptPagePlan(
    val pageNumber: Int,
    val pageCount: Int,
    val isFirst: Boolean,
    val allocationIndexes: List<Int>,
    val allocationRowHeightsPt: List<Float>,
    val showsTableHeader: Boolean,
    val showsSignature: Boolean,
)

/**
 * The shared pagination result consumed by both renderers.
 * [headerHeightPt] is the title bar plus the computed first header
 * (wrap-counted letterhead/customer/amount/meta blocks, Dv15 — no
 * fixed 190pt allowance); the first table top is therefore
 * `MARGIN + headerHeightPt + TABLE_HEADER_HEIGHT_PT` when allocations
 * are present. [amountWordsFontSizePt] and [amountWordsLines] are the
 * chosen shrink step and exact greedy-wrapped lines (joining them with
 * single spaces reproduces the words; nothing is ever truncated).
 */
data class ReceiptPlan(
    val pages: List<ReceiptPagePlan>,
    val headerHeightPt: Float,
    val amountWordsFontSizePt: Float,
    val amountWordsLines: List<String>,
)

private fun lineHeightPt(fontSizePt: Float): Float =
    fontSizePt * ReceiptLayout.LINE_HEIGHT_FACTOR

/**
 * Wrap cap in chars for [fontSizePt] in a [widthPt]-wide column:
 * floor(width / (fontSize x 0.60)) with the shared M12 body char-width
 * factor ([ReceiptLayout.BODY_CHAR_WIDTH_FACTOR]); truncation of the
 * positive quotient is the floor. Derivations: company column 215pt
 * gives 10pt -> 35 and 7.5pt -> 47; meta column 130pt gives 8pt -> 27;
 * inner width 347.53pt gives 7.5pt -> 77, 10pt -> 57 and 8pt -> 72.
 */
private fun wrapCapChars(widthPt: Float, fontSizePt: Float): Int =
    maxOf(1, (widthPt / (fontSizePt * ReceiptLayout.BODY_CHAR_WIDTH_FACTOR)).toInt())

/**
 * Greedy word-wrap line count at [maxChars] (same semantics as the
 * builder's wrap: words keep order, overlong words hard-chunk), at
 * least 1. Copied from `feature/invoices` InvoiceLayoutPlan's
 * `wrappedLineCount` (M12) with M12 attribution per ledger ruling R5 —
 * hoisting the helper shared is deferred; keep the semantics identical.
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
 * Greedy word wrap into lines at [maxChars] (same semantics as
 * [wrappedLineCount]: words keep order, an overlong word is
 * hard-chunked, no non-space character is dropped). Used for the
 * amount-words lines the renderers draw exactly as planned.
 */
private fun wrappedLines(text: String, maxChars: Int): List<String> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()
    val lines = mutableListOf<String>()
    var current = ""
    fun flush() {
        if (current.isNotEmpty()) {
            lines += current
            current = ""
        }
    }
    for (word in trimmed.split(Regex("\\s+"))) {
        if (word.length > maxChars) {
            flush()
            val chunks = word.chunked(maxChars)
            chunks.dropLast(1).forEach { lines += it }
            current = chunks.last()
        } else {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (candidate.length > maxChars) {
                flush()
                current = word
            } else {
                current = candidate
            }
        }
    }
    flush()
    return lines
}

/** Height of one text element: wrapped lines at its font's line height. */
private fun textHeightPt(text: String, widthPt: Float, fontSizePt: Float): Float =
    wrappedLineCount(text, wrapCapChars(widthPt, fontSizePt)) * lineHeightPt(fontSizePt)

/**
 * Budgeted height of one allocation row: the renderers' label style
 * ([ReceiptLayout.TABLE_FONT_SIZE_PT] 8pt, line height 8 x 1.3 = 10.4pt)
 * wrap-counted at the shared label-width cap
 * ([ReceiptLayout.ALLOCATION_LABEL_WIDTH_PT] = 239.53pt, cap
 * floor(239.53 / (8 x 0.60)) = 49 chars), floored at the fixed row
 * minimum. Short labels (<= 49 chars, one line) stay at exactly 16pt;
 * a two-line label budgets max(16, 2 x 10.4) = 20.8pt — the same
 * expansion the Sheet/PDF renderers apply to laid-out rows.
 */
private fun allocationRowHeightPt(label: String): Float = maxOf(
    ReceiptLayout.ALLOCATION_ROW_HEIGHT_PT,
    textHeightPt(
        label,
        ReceiptLayout.ALLOCATION_LABEL_WIDTH_PT,
        ReceiptLayout.TABLE_FONT_SIZE_PT,
    ),
)

/**
 * Letterhead block: left column (company name, packed address rows,
 * and the web contact line joining GSTIN/phone/email) stacked against
 * the right meta column (No. / Date), the taller side wins, plus block
 * padding — the M12 seller/meta pattern at A5 widths.
 */
private fun letterheadBlockHeightPt(document: ReceiptDocument): Float {
    val namePt = if (document.companyName.isBlank()) {
        0f
    } else {
        textHeightPt(
            document.companyName,
            ReceiptLayout.COMPANY_COLUMN_WIDTH_PT,
            ReceiptLayout.COMPANY_NAME_FONT_SIZE_PT,
        )
    }
    val addressPt = document.companyAddressRows.sumOf { row ->
        textHeightPt(
            row,
            ReceiptLayout.COMPANY_COLUMN_WIDTH_PT,
            ReceiptLayout.COMPANY_ADDRESS_FONT_SIZE_PT,
        ).toDouble()
    }.toFloat()
    // Web contact line: present parts joined with two spaces.
    val contact = listOfNotNull(
        document.companyGstin?.let { "GSTIN: $it" },
        document.companyPhone,
        document.companyEmail,
    ).joinToString("  ")
    val contactPt = if (contact.isEmpty()) {
        0f
    } else {
        textHeightPt(
            contact,
            ReceiptLayout.COMPANY_COLUMN_WIDTH_PT,
            ReceiptLayout.CONTACT_FONT_SIZE_PT,
        )
    }
    val leftPt = namePt + addressPt + contactPt
    val rightPt = textHeightPt(
        "No. ${document.receiptNo}",
        ReceiptLayout.META_COLUMN_WIDTH_PT,
        ReceiptLayout.META_FONT_SIZE_PT,
    ) + textHeightPt(
        "Date: ${document.dateLabel}",
        ReceiptLayout.META_COLUMN_WIDTH_PT,
        ReceiptLayout.META_FONT_SIZE_PT,
    )
    return maxOf(leftPt, rightPt) + 2f * ReceiptLayout.BLOCK_VERTICAL_PADDING_PT
}

/** Received-with-thanks block at full inner width (phone line raw, as drawn). */
private fun receivedBlockHeightPt(document: ReceiptDocument): Float {
    val labelPt = textHeightPt(
        "Received with thanks from",
        ReceiptLayout.INNER_WIDTH_PT,
        ReceiptLayout.RECEIVED_LABEL_FONT_SIZE_PT,
    )
    val namePt = if (document.customerName.isBlank()) {
        0f
    } else {
        textHeightPt(
            document.customerName,
            ReceiptLayout.INNER_WIDTH_PT,
            ReceiptLayout.CUSTOMER_NAME_FONT_SIZE_PT,
        )
    }
    val phonePt = document.customerPhone?.let { phone ->
        textHeightPt(phone, ReceiptLayout.INNER_WIDTH_PT, ReceiptLayout.CUSTOMER_PHONE_FONT_SIZE_PT)
    } ?: 0f
    return labelPt + namePt + phonePt
}

/**
 * Amount-words shrink choice (web `renderAmountWords` steps ported as
 * plan behavior): the largest size from 7.5 down to 5.5pt (0.5 steps)
 * whose greedy wrap at the inner width fits two lines; when even 5.5pt
 * needs more, 5.5pt with however many lines the wrap produces — the
 * words grow the amount box and are never truncated (Dv15, replacing
 * web's final `fit()` at 5.5pt).
 */
private fun amountWordsPlan(text: String): Pair<Float, List<String>> {
    var size = ReceiptLayout.AMOUNT_WORDS_MAX_FONT_SIZE_PT
    while (size >= ReceiptLayout.AMOUNT_WORDS_MIN_FONT_SIZE_PT) {
        val lines = wrappedLines(text, wrapCapChars(ReceiptLayout.INNER_WIDTH_PT, size))
        if (lines.size <= 2) return size to lines
        size -= ReceiptLayout.AMOUNT_WORDS_STEP_PT
    }
    val minSize = ReceiptLayout.AMOUNT_WORDS_MIN_FONT_SIZE_PT
    return minSize to wrappedLines(text, wrapCapChars(ReceiptLayout.INNER_WIDTH_PT, minSize))
}

/** Amount box: padding + the amount row (12pt governs) + chosen words lines. */
private fun amountBoxHeightPt(wordsFontSizePt: Float, wordsLineCount: Int): Float =
    2f * ReceiptLayout.BLOCK_VERTICAL_PADDING_PT +
        lineHeightPt(ReceiptLayout.AMOUNT_FONT_SIZE_PT) +
        wordsLineCount * lineHeightPt(wordsFontSizePt)

/** Mode/Note rows at full inner width; absent values contribute nothing. */
private fun metaHeightPt(document: ReceiptDocument): Float {
    val modePt = document.paymentMode?.let { mode ->
        textHeightPt("Mode: $mode", ReceiptLayout.INNER_WIDTH_PT, ReceiptLayout.MODE_NOTE_FONT_SIZE_PT)
    } ?: 0f
    val notePt = document.note?.let { note ->
        textHeightPt("Note: $note", ReceiptLayout.INNER_WIDTH_PT, ReceiptLayout.MODE_NOTE_FONT_SIZE_PT)
    } ?: 0f
    return modePt + notePt
}

/**
 * Deterministic A5 pagination shared by the Compose preview and the
 * PDF renderer (spec section 9, generalizing web `planReceiptPages`
 * in receipt-pdf.ts): greedy fill of wrap-counted allocation rows
 * ([allocationRowHeightPt] per row), with the signature block
 * reserved whole on the final page (a page
 * whose remaining rows fit the page but not the signature reserve
 * keeps its last rows for the signature page). First-page rows top =
 * margin + title + computed first header + table header; continuation
 * pages start below title + fixed continuation header + table header.
 * Bound: assumes the computed first header fits one page (real
 * letterheads do; a pathological wrap taller than a page would take
 * one row per page rather than loop — revisit only if such input is
 * admitted).
 */
object ReceiptLayoutPlan {
    fun calculate(document: ReceiptDocument): ReceiptPlan {
        val (wordsFontSizePt, wordsLines) = amountWordsPlan(document.amountInWords)
        val hasMeta = document.paymentMode != null || document.note != null
        val sectionGaps = if (hasMeta) 3 else 2
        val firstHeaderPt = letterheadBlockHeightPt(document) +
            receivedBlockHeightPt(document) +
            amountBoxHeightPt(wordsFontSizePt, wordsLines.size) +
            metaHeightPt(document) +
            sectionGaps * ReceiptLayout.HEADER_SECTION_GAP_PT
        val headerHeightPt = ReceiptLayout.TITLE_HEIGHT_PT + firstHeaderPt

        val rowsBottomPt = ReceiptLayout.PAGE_HEIGHT_PT - ReceiptLayout.MARGIN_PT -
            ReceiptLayout.FOOTER_HEIGHT_PT
        val firstRowsTopPt = ReceiptLayout.MARGIN_PT + headerHeightPt +
            ReceiptLayout.TABLE_HEADER_HEIGHT_PT
        val continuationRowsTopPt = ReceiptLayout.MARGIN_PT + ReceiptLayout.TITLE_HEIGHT_PT +
            ReceiptLayout.CONTINUATION_HEADER_HEIGHT_PT + ReceiptLayout.TABLE_HEADER_HEIGHT_PT

        val total = document.allocations.size
        val rowHeightsPt = document.allocations.map { allocationRowHeightPt(it.label) }
        val pageSpecs = mutableListOf<Pair<List<Int>, Boolean>>()
        if (total == 0) {
            pageSpecs += emptyList<Int>() to true
        } else {
            fun countFitting(from: Int, budgetPt: Float): Int {
                var used = 0f
                var count = 0
                while (from + count < total) {
                    val next = rowHeightsPt[from + count]
                    if (used + next > budgetPt) break
                    used += next
                    count++
                }
                return count
            }

            var index = 0
            while (index < total) {
                val first = pageSpecs.isEmpty()
                val rowsTopPt = if (first) firstRowsTopPt else continuationRowsTopPt
                val availablePt = rowsBottomPt - rowsTopPt
                val availableForLastPt = availablePt - ReceiptLayout.SIGNATURE_HEIGHT_PT
                val remaining = total - index
                val remainingHeightPt = rowHeightsPt.subList(index, total).sum()
                val take = when {
                    remainingHeightPt <= availableForLastPt -> remaining
                    remainingHeightPt <= availablePt ->
                        maxOf(1, minOf(remaining - 1, countFitting(index, availableForLastPt)))
                    else -> maxOf(1, countFitting(index, availablePt))
                }
                pageSpecs += (index until index + take).toList() to (index + take == total)
                index += take
            }
        }

        val pageCount = pageSpecs.size
        return ReceiptPlan(
            pages = pageSpecs.mapIndexed { pageIndex, (indexes, showsSignature) ->
                ReceiptPagePlan(
                    pageNumber = pageIndex + 1,
                    pageCount = pageCount,
                    isFirst = pageIndex == 0,
                    allocationIndexes = indexes,
                    allocationRowHeightsPt = indexes.map { rowHeightsPt[it] },
                    showsTableHeader = indexes.isNotEmpty(),
                    showsSignature = showsSignature,
                )
            },
            headerHeightPt = headerHeightPt,
            amountWordsFontSizePt = wordsFontSizePt,
            amountWordsLines = wordsLines,
        )
    }
}
