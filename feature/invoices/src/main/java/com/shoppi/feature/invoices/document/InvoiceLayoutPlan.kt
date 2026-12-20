package com.shoppi.feature.invoices.document

/** Exact declaration sentence 1 (spec section 7 item 8); renderers reuse this constant. */
const val DECLARATION_TEXT: String =
    "We declare that this invoice shows the actual price of the goods described and that all particulars are true and correct."

/** Exact declaration sentence 2 (spec section 7 item 8), rendered after [DECLARATION_TEXT]. */
const val DECLARATION_CUSTOMER_TEXT: String =
    "Customers are requested to check the goods before taking delivery."

/** Footer note (spec section 7 item 9); renderers reuse this constant. */
const val FOOTER_NOTE_TEXT: String = "This is a Computer Generated Invoice"

/**
 * One page's slice of an item row when [planInvoicePages] splits a row
 * across pages at detail-line granularity (spec section 6).
 * [detailFrom]..[detailTo] (exclusive) indexes
 * [DocumentLine.detailLines]: concatenating the slices of every
 * fragment for a line reproduces its detail lines exactly once.
 * Only the first fragment ([isFirstFragment]) carries the row's
 * [DocumentLine.descriptionLines] and its Sl/Qty/Rate/per/Disc/Amount
 * cells; continuation fragments carry description-column detail
 * lines only, so the description height counts on the first fragment
 * alone.
 *
 * [heightPt] is the maximum of the stacked description-column block
 * height (description lines at TABLE size on the first fragment,
 * plus this fragment's detail-line slice at DETAIL size) and the
 * first-fragment cell block (one TABLE line), with the
 * [InvoiceLayout.ROW_MIN_HEIGHT_PT] floor applied on the first
 * fragment only. Every line height is fontSize x
 * [InvoiceLayout.LINE_HEIGHT_FACTOR].
 */
data class RowFragment(
    val lineIndex: Int,
    val detailFrom: Int,
    val detailTo: Int,
    val isFirstFragment: Boolean,
    val heightPt: Float,
)

/**
 * One planned A4 page. [showsItemsHeader] is true on the first page
 * and on every continuation page that carries row fragments, and
 * false on a summary-only page (which gets the continuation band
 * only). [showsSummary] is true only on the final page, which holds
 * the indivisible spec section 7 items 5-9 summary block.
 */
data class InvoicePagePlan(
    val pageNumber: Int,
    val pageCount: Int,
    val isFirst: Boolean,
    val fragments: List<RowFragment>,
    val showsItemsHeader: Boolean,
    val showsSummary: Boolean,
)

/**
 * The shared pagination result consumed by both renderers.
 * [headerHeightPt] is the first-page title band plus seller/meta
 * block (wrapped seller lines stacked against the wrapped meta
 * lines, the taller side wins, plus block padding);
 * [buyerHeightPt] is the buyer block (wrapped buyer lines plus
 * block padding); [summaryHeightPt]
 * is the whole indivisible summary block reserved on the final page.
 */
data class InvoiceLayoutPlan(
    val pages: List<InvoicePagePlan>,
    val headerHeightPt: Float,
    val buyerHeightPt: Float,
    val summaryHeightPt: Float,
)

private fun lineHeightPt(fontSizePt: Float): Float =
    fontSizePt * InvoiceLayout.LINE_HEIGHT_FACTOR

private fun docLineFontSizePt(style: DocTextStyle): Float = when (style) {
    DocTextStyle.NAME -> InvoiceLayout.NAME_FONT_SIZE_PT
    DocTextStyle.BODY, DocTextStyle.BODY_BOLD -> InvoiceLayout.BODY_FONT_SIZE_PT
    DocTextStyle.LABEL -> InvoiceLayout.LABEL_FONT_SIZE_PT
    DocTextStyle.DETAIL, DocTextStyle.DETAIL_MONO -> InvoiceLayout.DETAIL_FONT_SIZE_PT
}

private fun docLineHeightPt(style: DocTextStyle): Float =
    lineHeightPt(docLineFontSizePt(style))

/**
 * Wrap cap in chars for [style] in a column [widthPt] wide:
 * floor(width / (fontSize x charFactor)) with the shared 0.60 body /
 * 0.62 mono char-width factors ([InvoiceLayout.BODY_CHAR_WIDTH_FACTOR]
 * / [InvoiceLayout.MONO_CHAR_WIDTH_FACTOR]); truncation of the
 * positive quotient is the floor. Derivations: half-content width
 * 523.28 / 2 = 261.64pt gives NAME 261.64/(12x0.60) = 36.3 -> 36,
 * BODY/BODY_BOLD 261.64/(10x0.60) = 43.6 -> 43, LABEL/DETAIL
 * 261.64/(9x0.60) = 48.4 -> 48 and DETAIL_MONO 261.64/(9x0.62) =
 * 46.9 -> 46; full content width 523.28pt gives NAME 72.6 -> 72,
 * BODY/BODY_BOLD 87.2 -> 87, LABEL/DETAIL 96.9 -> 96 and
 * DETAIL_MONO 93.9 -> 93.
 */
private fun wrapCapChars(style: DocTextStyle, widthPt: Float): Int {
    val charFactor = if (style == DocTextStyle.DETAIL_MONO) {
        InvoiceLayout.MONO_CHAR_WIDTH_FACTOR
    } else {
        InvoiceLayout.BODY_CHAR_WIDTH_FACTOR
    }
    return maxOf(1, (widthPt / (docLineFontSizePt(style) * charFactor)).toInt())
}

/**
 * Height of [lines] in a [widthPt]-wide column when each line
 * word-wraps at the cap for its style: a short line still counts
 * exactly one line at its style height, a long line counts every
 * wrapped line, so the plan never under-reserves a block the
 * renderers wrap inside their columns.
 */
private fun wrappedDocLinesHeightPt(lines: List<DocLine>, widthPt: Float): Float =
    lines.sumOf { line ->
        wrappedLineCount(line.text, wrapCapChars(line.style, widthPt)) *
            docLineHeightPt(line.style).toDouble()
    }.toFloat()

/**
 * Height of the meta block beside the seller box: the exact
 * strings both renderers draw (all at BODY 10pt), each word-wrapped
 * at the half-content BODY cap (43 chars), so a long invoice
 * number, date label or payment-terms value reserves its wrapped
 * lines instead of a fixed one line per meta entry.
 */
private fun metaHeightPt(document: InvoiceDocument): Float {
    val halfContentWidthPt = InvoiceLayout.CONTENT_WIDTH_PT / 2f
    val bodyLinePt = lineHeightPt(InvoiceLayout.BODY_FONT_SIZE_PT)
    val metaTexts = listOf(
        "Invoice No. : ${document.invoiceNo}",
        "Dated : ${document.dateLabel}",
        "Mode/Terms of Payment : ${document.paymentTermsLabel}",
    )
    return metaTexts.sumOf { text ->
        wrappedLineCount(text, wrapCapChars(DocTextStyle.BODY, halfContentWidthPt)) *
            bodyLinePt.toDouble()
    }.toFloat()
}

/**
 * Greedy word-wrap line count at [maxChars] (same semantics as the
 * builder's wrap: words keep order, overlong words hard-chunk), at
 * least 1. Used only for summary text-height estimates.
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
 * Height of one fragment of [line] covering detail lines
 * [detailFrom]..[detailTo] (see [RowFragment] for the formula).
 */
private fun fragmentHeightPt(line: DocumentLine, detailFrom: Int, detailTo: Int, isFirstFragment: Boolean): Float {
    val descriptionColumnPt = (if (isFirstFragment) {
        line.descriptionLines.size * lineHeightPt(InvoiceLayout.TABLE_FONT_SIZE_PT)
    } else {
        0f
    }) + (detailTo - detailFrom) * lineHeightPt(InvoiceLayout.DETAIL_FONT_SIZE_PT)
    return if (isFirstFragment) {
        maxOf(
            descriptionColumnPt,
            lineHeightPt(InvoiceLayout.TABLE_FONT_SIZE_PT),
            InvoiceLayout.ROW_MIN_HEIGHT_PT,
        )
    } else {
        descriptionColumnPt
    }
}

/**
 * Largest detail-line slice of the remaining row (from [detailFrom])
 * whose fragment height fits [spacePt], or -1 when even the empty
 * first-fragment slice (the description block alone) does not fit.
 */
private fun maxSliceThatFits(line: DocumentLine, detailFrom: Int, isFirstFragment: Boolean, spacePt: Float): Int {
    val remaining = line.detailLines.size - detailFrom
    for (slice in remaining downTo 0) {
        if (fragmentHeightPt(line, detailFrom, detailFrom + slice, isFirstFragment) <= spacePt) return slice
    }
    return -1
}

/**
 * Summary-block height (spec section 7 items 5-9 whole, indivisible):
 * totals rows (Total + tax rows + optional Round Off at TABLE line
 * height, Grand Total at GRAND line height) + amount-in-words lines
 * (wrapped at half-content body chars) + tax-analysis table (header
 * row + one row per analysis row + Total footer row at ANALYSIS line
 * height, then tax-in-words lines wrapped at full-content body
 * chars) + footer columns (max of the declaration column: heading
 * plus both declaration sentences wrapped at half-content chars, and
 * the bank+signature column: bank lines wrapped at half-content
 * caps plus "for {seller}" line,
 * [InvoiceLayout.SIGNATURE_SPACE_PT] signing space, and the
 * Authorised Signatory line) + footer note line, plus one
 * [InvoiceLayout.SUMMARY_SECTION_GAP_PT] gap between consecutive
 * sections (4 gaps for items 5-9).
 * Bound: assumed to fit one usable continuation page (content-bounded by distinct GST rates; a synthetic document with ~40 rich / ~44 minimal analysis rows would overflow -- revisit only if the builder admits that many rates).
 */
private fun summaryHeightPt(document: InvoiceDocument): Float {
    val tableLinePt = lineHeightPt(InvoiceLayout.TABLE_FONT_SIZE_PT)
    val bodyLinePt = lineHeightPt(InvoiceLayout.BODY_FONT_SIZE_PT)
    val analysisLinePt = lineHeightPt(InvoiceLayout.ANALYSIS_FONT_SIZE_PT)
    val totalsRowCount = 1 + document.taxRows.size + if (document.roundOff != null) 1 else 0
    val totalsPt = totalsRowCount * tableLinePt + lineHeightPt(InvoiceLayout.GRAND_FONT_SIZE_PT)
    val wordsPt = wrappedLineCount(
        "Amount Chargeable (in words): " + document.amountInWords,
        InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS,
    ) * bodyLinePt
    val analysisPt = analysisLinePt +
        (document.taxAnalysisRows.size + 1) * analysisLinePt +
        wrappedLineCount(
            "Tax Amount (in words) : " + document.taxInWords,
            InvoiceLayout.FULL_CONTENT_BODY_MAX_CHARS,
        ) * bodyLinePt
    val declarationPt = bodyLinePt + (
        wrappedLineCount(DECLARATION_TEXT, InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS) +
            wrappedLineCount(DECLARATION_CUSTOMER_TEXT, InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS)
        ) * bodyLinePt
    val bankSignaturePt = wrappedDocLinesHeightPt(
        document.bankLines,
        InvoiceLayout.CONTENT_WIDTH_PT / 2f,
    ) + bodyLinePt +
        InvoiceLayout.SIGNATURE_SPACE_PT + lineHeightPt(InvoiceLayout.LABEL_FONT_SIZE_PT)
    val footerColumnsPt = maxOf(declarationPt, bankSignaturePt)
    val footerNotePt = lineHeightPt(InvoiceLayout.FOOTER_FONT_SIZE_PT)
    return totalsPt + wordsPt + analysisPt + footerColumnsPt + footerNotePt +
        4 * InvoiceLayout.SUMMARY_SECTION_GAP_PT
}

/**
 * Deterministic A4 pagination shared by the Compose preview and the
 * PDF renderer (spec section 6, generalizing web planPages in
 * invoice-pdf-core.ts:258): greedy fill of rows/fragments down to
 * PAGE_HEIGHT - MARGIN, with the whole summary block reserved on
 * the final page. First-page items top = margin + title band +
 * seller/meta block + buyer block + items header; continuation
 * pages start below the continuation band plus the repeated items
 * header. Rows that do not fit the remaining page space split at
 * detail-line boundaries into [RowFragment]s; a fragment that fills
 * a whole page continues again on the next. A page that ends exactly
 * with the last row leaves a summary-only final page (continuation
 * band, no items header).
 */
fun planInvoicePages(document: InvoiceDocument): InvoiceLayoutPlan {
    val blockPaddingPt = InvoiceLayout.BLOCK_VERTICAL_PADDING_PT
    val halfContentWidthPt = InvoiceLayout.CONTENT_WIDTH_PT / 2f
    val sellerMetaBlockPt = maxOf(
        wrappedDocLinesHeightPt(document.sellerLines, halfContentWidthPt),
        metaHeightPt(document),
    ) + 2 * blockPaddingPt
    val headerHeightPt = InvoiceLayout.TITLE_BAND_HEIGHT_PT + sellerMetaBlockPt
    val buyerHeightPt = wrappedDocLinesHeightPt(document.buyerLines, InvoiceLayout.CONTENT_WIDTH_PT) +
        2 * blockPaddingPt
    val summaryHeightPt = summaryHeightPt(document)

    val bottomPt = InvoiceLayout.PAGE_HEIGHT_PT - InvoiceLayout.MARGIN_PT
    val firstItemsTopPt = InvoiceLayout.MARGIN_PT + headerHeightPt + buyerHeightPt +
        InvoiceLayout.ITEMS_HEADER_HEIGHT_PT
    val continuationItemsTopPt = InvoiceLayout.MARGIN_PT + InvoiceLayout.CONTINUATION_BAND_HEIGHT_PT +
        InvoiceLayout.ITEMS_HEADER_HEIGHT_PT

    data class PageSpec(val fragments: List<RowFragment>, val showsSummary: Boolean)

    val pageSpecs = mutableListOf<PageSpec>()
    fun toPlan(): InvoiceLayoutPlan {
        val pageCount = pageSpecs.size
        return InvoiceLayoutPlan(
            pages = pageSpecs.mapIndexed { index, spec ->
                InvoicePagePlan(
                    pageNumber = index + 1,
                    pageCount = pageCount,
                    isFirst = index == 0,
                    fragments = spec.fragments,
                    showsItemsHeader = spec.fragments.isNotEmpty(),
                    showsSummary = spec.showsSummary,
                )
            },
            headerHeightPt = headerHeightPt,
            buyerHeightPt = buyerHeightPt,
            summaryHeightPt = summaryHeightPt,
        )
    }

    if (document.lines.isEmpty()) {
        pageSpecs += PageSpec(emptyList(), showsSummary = true)
        return toPlan()
    }

    val wholeRowHeightsPt = document.lines.map { line ->
        fragmentHeightPt(line, 0, line.detailLines.size, isFirstFragment = true)
    }
    val suffixHeightsPt = FloatArray(document.lines.size + 1)
    for (index in document.lines.indices.reversed()) {
        suffixHeightsPt[index] = suffixHeightsPt[index + 1] + wholeRowHeightsPt[index]
    }

    var fragments = mutableListOf<RowFragment>()
    var yPt = firstItemsTopPt
    var summaryPlaced = false
    fun closePage(showsSummary: Boolean) {
        pageSpecs += PageSpec(fragments.toList(), showsSummary)
        fragments = mutableListOf()
    }

    var lineIndex = 0
    while (lineIndex < document.lines.size && !summaryPlaced) {
        val line = document.lines[lineIndex]
        var detailFrom = 0
        var isFirstFragment = true
        var lineDone = false
        while (!lineDone) {
            val remainingThisRowPt = fragmentHeightPt(
                line, detailFrom, line.detailLines.size, isFirstFragment,
            )
            val remainingAllPt = remainingThisRowPt + suffixHeightsPt[lineIndex + 1]
            if (yPt + remainingAllPt + summaryHeightPt <= bottomPt) {
                fragments += RowFragment(lineIndex, detailFrom, line.detailLines.size, isFirstFragment, remainingThisRowPt)
                yPt += remainingThisRowPt
                for (nextIndex in lineIndex + 1 until document.lines.size) {
                    val nextLine = document.lines[nextIndex]
                    val nextHeightPt = wholeRowHeightsPt[nextIndex]
                    fragments += RowFragment(
                        nextIndex, 0, nextLine.detailLines.size, isFirstFragment = true, nextHeightPt,
                    )
                    yPt += nextHeightPt
                }
                summaryPlaced = true
                lineDone = true
                break
            }
            val remainingSpacePt = bottomPt - yPt
            if (remainingThisRowPt <= remainingSpacePt) {
                fragments += RowFragment(lineIndex, detailFrom, line.detailLines.size, isFirstFragment, remainingThisRowPt)
                yPt += remainingThisRowPt
                lineDone = true
                break
            }
            val maxSlice = maxSliceThatFits(line, detailFrom, isFirstFragment, remainingSpacePt)
            when {
                maxSlice < 0 -> {
                    if (fragments.isNotEmpty()) {
                        closePage(showsSummary = false)
                        yPt = continuationItemsTopPt
                    } else {
                        val heightPt = fragmentHeightPt(line, detailFrom, detailFrom, isFirstFragment)
                        fragments += RowFragment(lineIndex, detailFrom, detailFrom, isFirstFragment, heightPt)
                        closePage(showsSummary = false)
                        yPt = continuationItemsTopPt
                        isFirstFragment = false
                        if (line.detailLines.isEmpty()) lineDone = true
                    }
                }
                maxSlice == 0 && isFirstFragment -> {
                    val heightPt = fragmentHeightPt(line, detailFrom, detailFrom, isFirstFragment = true)
                    fragments += RowFragment(lineIndex, detailFrom, detailFrom, isFirstFragment = true, heightPt)
                    closePage(showsSummary = false)
                    yPt = continuationItemsTopPt
                    isFirstFragment = false
                }
                maxSlice == 0 -> {
                    if (fragments.isNotEmpty()) {
                        closePage(showsSummary = false)
                        yPt = continuationItemsTopPt
                    } else {
                        val detailTo = detailFrom + 1
                        val heightPt = fragmentHeightPt(line, detailFrom, detailTo, isFirstFragment)
                        fragments += RowFragment(lineIndex, detailFrom, detailTo, isFirstFragment, heightPt)
                        detailFrom = detailTo
                        closePage(showsSummary = false)
                        yPt = continuationItemsTopPt
                        if (detailFrom >= line.detailLines.size) lineDone = true
                    }
                }
                else -> {
                    val detailTo = detailFrom + maxSlice
                    val heightPt = fragmentHeightPt(line, detailFrom, detailTo, isFirstFragment)
                    fragments += RowFragment(lineIndex, detailFrom, detailTo, isFirstFragment, heightPt)
                    detailFrom = detailTo
                    isFirstFragment = false
                    closePage(showsSummary = false)
                    yPt = continuationItemsTopPt
                    if (detailFrom >= line.detailLines.size) lineDone = true
                }
            }
        }
        lineIndex++
    }

    if (summaryPlaced) {
        closePage(showsSummary = true)
    } else {
        if (fragments.isNotEmpty()) closePage(showsSummary = false)
        pageSpecs += PageSpec(emptyList(), showsSummary = true)
    }
    return toPlan()
}