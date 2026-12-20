package com.shoppi.feature.invoices.document

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.CancellationSignal
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.shoppi.designsystem.R as DesignSystemR
import com.shoppi.model.Money
import java.io.OutputStream
import java.util.Locale
import kotlin.math.roundToInt

private const val RULE_WIDTH_PT: Float = 0.75f
private const val PAGE_WIDTH_POINTS: Int = 595
private const val PAGE_HEIGHT_POINTS: Int = 842

private val InkColor: Int = Color.BLACK
private val LabelGrayColor: Int = 0xFF555555.toInt()
private val DetailGrayColor: Int = 0xFF444444.toInt()
private val ShadedRowColor: Int = 0xFFF5F5F5.toInt()

private val ItemColumnWidthsPt: List<Float> = listOf(
    InvoiceLayout.COLUMN_SL_WIDTH_PT,
    InvoiceLayout.COLUMN_DESCRIPTION_WIDTH_PT,
    InvoiceLayout.COLUMN_QUANTITY_WIDTH_PT,
    InvoiceLayout.COLUMN_RATE_INCL_WIDTH_PT,
    InvoiceLayout.COLUMN_RATE_TAXABLE_WIDTH_PT,
    InvoiceLayout.COLUMN_PER_WIDTH_PT,
    InvoiceLayout.COLUMN_DISCOUNT_WIDTH_PT,
    InvoiceLayout.COLUMN_AMOUNT_WIDTH_PT,
)

private fun itemColumnLeftPt(index: Int): Float =
    InvoiceLayout.MARGIN_PT + ItemColumnWidthsPt.take(index).sum()

private fun lineHeightPt(fontSizePt: Float): Float =
    fontSizePt * InvoiceLayout.LINE_HEIGHT_FACTOR

private fun docLineSizePt(style: DocTextStyle): Float = when (style) {
    DocTextStyle.NAME -> InvoiceLayout.NAME_FONT_SIZE_PT
    DocTextStyle.BODY, DocTextStyle.BODY_BOLD -> InvoiceLayout.BODY_FONT_SIZE_PT
    DocTextStyle.LABEL -> InvoiceLayout.LABEL_FONT_SIZE_PT
    DocTextStyle.DETAIL, DocTextStyle.DETAIL_MONO -> InvoiceLayout.DETAIL_FONT_SIZE_PT
}

private fun docLinesHeightPt(lines: List<DocLine>): Float =
    lines.sumOf { lineHeightPt(docLineSizePt(it.style)).toDouble() }.toFloat()

/**
 * Greedy word-wrap line count at [maxChars] (same semantics as the
 * layout plan's summary estimates): words keep order, overlong words
 * hard-chunk, at least 1. The renderer advances the summary cursor
 * by these planned subsection heights exactly, mirroring the plan.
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

/** Planned height of the tax-analysis block (plan summaryHeightPt decomposition). */
private fun analysisBlockHeightPt(document: InvoiceDocument): Float {
    val analysisLinePt = lineHeightPt(InvoiceLayout.ANALYSIS_FONT_SIZE_PT)
    return analysisLinePt +
        (document.taxAnalysisRows.size + 1) * analysisLinePt +
        wrappedLineCount(
            "Tax Amount (in words) : " + document.taxInWords,
            InvoiceLayout.FULL_CONTENT_BODY_MAX_CHARS,
        ) * lineHeightPt(InvoiceLayout.BODY_FONT_SIZE_PT)
}

/** Planned height of the declaration/bank-signature columns (plan decomposition). */
private fun footerColumnsHeightPt(document: InvoiceDocument): Float {
    val bodyLinePt = lineHeightPt(InvoiceLayout.BODY_FONT_SIZE_PT)
    val declarationPt = bodyLinePt + (
        wrappedLineCount(DECLARATION_TEXT, InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS) +
            wrappedLineCount(DECLARATION_CUSTOMER_TEXT, InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS)
        ) * bodyLinePt
    val bankSignaturePt = docLinesHeightPt(document.bankLines) + bodyLinePt +
        InvoiceLayout.SIGNATURE_SPACE_PT + lineHeightPt(InvoiceLayout.LABEL_FONT_SIZE_PT)
    return maxOf(declarationPt, bankSignaturePt)
}

/**
 * PDF renderer (M12 Task 7, spec sections 6, 7, 10): draws exactly
 * the Task 6 Compose sheet content from the shared
 * [InvoiceLayoutPlan] -- same strings and order, shaded rows
 * #F5F5F5, black rules, zero horizontal padding inside cells, rules
 * drawn inside allotted bounds, and the cursor advancing by
 * max(planned, laid-out) heights (header/buyer block heights,
 * fragment heights, items header, summary subsection heights) so
 * wraps expand rows instead of overprinting. The continuation band
 * is keyed off [InvoicePagePlan.isFirst], the items header repeats
 * iff [InvoicePagePlan.showsItemsHeader], and the summary draws only
 * where [InvoicePagePlan.showsSummary]. Text goes through
 * [StaticLayout] with Geist typefaces from designsystem resources
 * (mono for DETAIL_MONO/account-number lines and the sheet's mono
 * amount/rate cells), so Indic scripts without Geist glyphs fall
 * back to platform fonts.
 */
object InvoicePdfRenderer {

    /**
     * Writes the requested [pageIndices] of [plan] as an A4 PDF
     * (595x842pt pages) to [output]. Never closes [output] (the
     * caller owns the stream); the [PdfDocument] is closed in
     * `finally`. Cancellation is checked between pages.
     */
    fun writePdfTo(
        context: Context,
        document: InvoiceDocument,
        plan: InvoiceLayoutPlan,
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
    ) {
        require(pageIndices.isNotEmpty()) { "At least one invoice page is required." }
        require(pageIndices.all { it in plan.pages.indices }) {
            "Requested invoice page out of range."
        }
        val fonts = InvoiceFonts(context)
        val pdfDocument = PdfDocument()
        try {
            for (index in pageIndices) {
                cancellationSignal?.throwIfCanceled()
                val pageInfo = PdfDocument.PageInfo.Builder(
                    PAGE_WIDTH_POINTS,
                    PAGE_HEIGHT_POINTS,
                    index,
                ).create()
                val page = pdfDocument.startPage(pageInfo)
                try {
                    InvoicePageDrawer(page.canvas, fonts).drawPage(document, plan, plan.pages[index])
                } finally {
                    pdfDocument.finishPage(page)
                }
            }
            pdfDocument.writeTo(output)
            output.flush()
        } finally {
            pdfDocument.close()
        }
    }
}

/**
 * Geist typefaces (designsystem R.font) loaded once per write.
 * Loads fail loud (requireNotNull): a missing Geist face must never
 * silently degrade to a default typeface in printed output.
 */
private class InvoiceFonts(context: Context) {
    val regular: Typeface = requireNotNull(
        ResourcesCompat.getFont(context, DesignSystemR.font.geist_regular),
    ) { "Failed to load Geist Regular font resource." }
    val medium: Typeface = requireNotNull(
        ResourcesCompat.getFont(context, DesignSystemR.font.geist_medium),
    ) { "Failed to load Geist Medium font resource." }
    val semibold: Typeface = requireNotNull(
        ResourcesCompat.getFont(context, DesignSystemR.font.geist_semibold),
    ) { "Failed to load Geist SemiBold font resource." }
    val bold: Typeface = requireNotNull(
        ResourcesCompat.getFont(context, DesignSystemR.font.geist_bold),
    ) { "Failed to load Geist Bold font resource." }
    val monoRegular: Typeface = requireNotNull(
        ResourcesCompat.getFont(context, DesignSystemR.font.geist_mono_regular),
    ) { "Failed to load Geist Mono Regular font resource." }
    val monoMedium: Typeface = requireNotNull(
        ResourcesCompat.getFont(context, DesignSystemR.font.geist_mono_medium),
    ) { "Failed to load Geist Mono Medium font resource." }
}

private data class PdfTextStyle(
    val sizePt: Float,
    val typeface: Typeface,
    val color: Int,
    val alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    val underline: Boolean = false,
)

private data class TotalsRowSpec(
    val label: String,
    val quantityLabel: String?,
    val amountText: String,
    val amountBold: Boolean,
    val grand: Boolean,
)

private data class FragmentCellSpec(
    val text: String,
    val columnIndex: Int,
    val style: PdfTextStyle,
)

private class InvoicePageDrawer(
    private val canvas: Canvas,
    private val fonts: InvoiceFonts,
) {
    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = InkColor
        strokeWidth = RULE_WIDTH_PT
    }
    private val shadedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ShadedRowColor
    }

    fun drawPage(document: InvoiceDocument, plan: InvoiceLayoutPlan, page: InvoicePagePlan) {
        canvas.drawColor(Color.WHITE)
        val left = InvoiceLayout.MARGIN_PT
        val right = left + InvoiceLayout.CONTENT_WIDTH_PT
        var y = InvoiceLayout.MARGIN_PT
        // Never-discard-laid-out-height invariant: every block below
        // returns max(allottedHeight, laidOutHeight) and the cursor
        // advances by it, so a wrap expands its row/block (sheet
        // parity) instead of overprinting what follows.
        if (page.isFirst) {
            y += drawTitleBand(left, y, right)
            val sellerMetaHeightPt = plan.headerHeightPt - InvoiceLayout.TITLE_BAND_HEIGHT_PT
            y += drawSellerMetaBlock(document, left, y, right, sellerMetaHeightPt)
            y += drawBuyerBlock(document, left, y, right, plan.buyerHeightPt)
        } else {
            y += drawContinuationBand(document, page, left, y, right)
        }
        if (page.showsItemsHeader) {
            y += drawItemsHeader(left, y, right)
            page.fragments.forEach { fragment ->
                y += drawFragment(document.lines[fragment.lineIndex], fragment, left, y)
            }
        }
        if (page.showsSummary) {
            drawSummary(document, left, y, right)
        }
    }

    // -- Text helpers -------------------------------------------------

    private fun textPaint(style: PdfTextStyle): TextPaint = TextPaint().apply {
        isAntiAlias = true
        color = style.color
        textSize = style.sizePt
        typeface = style.typeface
        isUnderlineText = style.underline
    }

    /**
     * Draws [text] wrapped at [widthPt] with [StaticLayout] at
     * ([x], [y]) and returns the laid-out height. Line spacing is
     * tuned so each line advances by fontSize x LINE_HEIGHT_FACTOR,
     * matching the plan's line heights.
     */
    private fun drawTextBlock(
        text: String,
        x: Float,
        y: Float,
        widthPt: Float,
        style: PdfTextStyle,
    ): Float {
        if (text.isEmpty()) return 0f
        val layout = buildLayout(text, widthPt, style)
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return laidOutHeightPt(layout, style)
    }

    /**
     * Laid-out height of [text] at [widthPt] without drawing
     * (expansion pre-measure). Uses lineCount x target line height
     * rather than the Int-rounded layout height, so a single line
     * never phantom-expands by sub-point rounding (15.6 -> 16).
     */
    private fun measureTextBlockHeight(text: String, widthPt: Float, style: PdfTextStyle): Float {
        if (text.isEmpty()) return 0f
        return laidOutHeightPt(buildLayout(text, widthPt, style), style)
    }

    private fun laidOutHeightPt(layout: StaticLayout, style: PdfTextStyle): Float =
        layout.lineCount * style.sizePt * InvoiceLayout.LINE_HEIGHT_FACTOR

    private fun buildLayout(text: String, widthPt: Float, style: PdfTextStyle): StaticLayout {
        val widthPx = widthPt.roundToInt().coerceAtLeast(1)
        val paint = textPaint(style)
        val metrics = paint.fontMetrics
        val extra = style.sizePt * InvoiceLayout.LINE_HEIGHT_FACTOR -
            (metrics.descent - metrics.ascent + metrics.leading)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(style.alignment)
            .setLineSpacing(extra, 1.0f)
            .setIncludePad(false)
            .build()
    }

    private fun measureTextWidth(text: String, style: PdfTextStyle): Float =
        textPaint(style).measureText(text)

    private fun docLineStyle(style: DocTextStyle): PdfTextStyle = when (style) {
        DocTextStyle.NAME -> PdfTextStyle(InvoiceLayout.NAME_FONT_SIZE_PT, fonts.bold, InkColor)
        DocTextStyle.BODY -> PdfTextStyle(InvoiceLayout.BODY_FONT_SIZE_PT, fonts.regular, InkColor)
        DocTextStyle.BODY_BOLD ->
            PdfTextStyle(InvoiceLayout.BODY_FONT_SIZE_PT, fonts.semibold, InkColor)
        DocTextStyle.LABEL ->
            PdfTextStyle(InvoiceLayout.LABEL_FONT_SIZE_PT, fonts.medium, LabelGrayColor)
        DocTextStyle.DETAIL ->
            PdfTextStyle(InvoiceLayout.DETAIL_FONT_SIZE_PT, fonts.regular, DetailGrayColor)
        DocTextStyle.DETAIL_MONO ->
            PdfTextStyle(InvoiceLayout.DETAIL_FONT_SIZE_PT, fonts.monoRegular, DetailGrayColor)
    }

    /** Draws one doc line; advances by max(planned line height, laid-out height). */
    private fun drawDocLine(line: DocLine, x: Float, y: Float, widthPt: Float): Float {
        val laidOutHeight = drawTextBlock(line.text, x, y, widthPt, docLineStyle(line.style))
        return maxOf(lineHeightPt(docLineSizePt(line.style)), laidOutHeight)
    }

    // -- Rule / fill helpers (all drawn inside allotted bounds) -----

    private fun fillRect(left: Float, top: Float, right: Float, bottom: Float) {
        canvas.drawRect(left, top, right, bottom, shadedPaint)
    }

    private fun borderRect(left: Float, top: Float, right: Float, bottom: Float) {
        val half = RULE_WIDTH_PT / 2f
        canvas.drawRect(left + half, top + half, right - half, bottom - half, rulePaint)
    }

    private fun verticalRule(rightEdge: Float, top: Float, bottom: Float) {
        val x = rightEdge - RULE_WIDTH_PT / 2f
        canvas.drawLine(x, top, x, bottom, rulePaint)
    }

    private fun horizontalBottomRule(left: Float, right: Float, bottomEdge: Float) {
        val y = bottomEdge - RULE_WIDTH_PT / 2f
        canvas.drawLine(left, y, right, y, rulePaint)
    }

    private fun horizontalTopRule(left: Float, right: Float, topEdge: Float) {
        val y = topEdge + RULE_WIDTH_PT / 2f
        canvas.drawLine(left, y, right, y, rulePaint)
    }

    // -- Header blocks ------------------------------------------------

    /** Returns max(allotted band height, laid-out text + padding). */
    private fun drawTitleBand(left: Float, top: Float, right: Float): Float {
        val style = PdfTextStyle(
            InvoiceLayout.TITLE_FONT_SIZE_PT,
            fonts.bold,
            InkColor,
            Layout.Alignment.ALIGN_CENTER,
        )
        val laidOutHeight = measureTextBlockHeight(
            "TAX INVOICE", InvoiceLayout.CONTENT_WIDTH_PT, style,
        )
        val bandHeight = maxOf(
            InvoiceLayout.TITLE_BAND_HEIGHT_PT,
            laidOutHeight + 2 * InvoiceLayout.BLOCK_VERTICAL_PADDING_PT,
        )
        borderRect(left, top, right, top + bandHeight)
        val textTop = top + (bandHeight - laidOutHeight) / 2f
        drawTextBlock("TAX INVOICE", left, textTop, InvoiceLayout.CONTENT_WIDTH_PT, style)
        return bandHeight
    }

    /** Returns max(allotted band height, laid-out text + padding). */
    private fun drawContinuationBand(
        document: InvoiceDocument,
        page: InvoicePagePlan,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val leftText = "TAX INVOICE (CONTINUED)"
        val rightText =
            "${document.invoiceNo} | ${document.dateLabel} | Page ${page.pageNumber} of ${page.pageCount}"
        val rightStyle = PdfTextStyle(
            InvoiceLayout.LABEL_FONT_SIZE_PT,
            fonts.regular,
            InkColor,
            Layout.Alignment.ALIGN_OPPOSITE,
        )
        val rightWidth = measureTextWidth(rightText, rightStyle)
        val leftStyle = PdfTextStyle(
            InvoiceLayout.LABEL_FONT_SIZE_PT,
            fonts.semibold,
            InkColor,
        )
        val leftWidth = (InvoiceLayout.CONTENT_WIDTH_PT - rightWidth).coerceAtLeast(1f)
        val laidOutHeight = maxOf(
            measureTextBlockHeight(leftText, leftWidth, leftStyle),
            measureTextBlockHeight(rightText, InvoiceLayout.CONTENT_WIDTH_PT, rightStyle),
        )
        val bandHeight = maxOf(
            InvoiceLayout.CONTINUATION_BAND_HEIGHT_PT,
            laidOutHeight + 2 * InvoiceLayout.BLOCK_VERTICAL_PADDING_PT,
        )
        borderRect(left, top, right, top + bandHeight)
        val textTop = top + (bandHeight - laidOutHeight) / 2f
        drawTextBlock(leftText, left, textTop, leftWidth, leftStyle)
        drawTextBlock(rightText, left, textTop, InvoiceLayout.CONTENT_WIDTH_PT, rightStyle)
        return bandHeight
    }

    /** Returns max(allotted block height, laid-out stacks + padding). */
    private fun drawSellerMetaBlock(
        document: InvoiceDocument,
        left: Float,
        top: Float,
        right: Float,
        heightPt: Float,
    ): Float {
        val halfWidthPt = InvoiceLayout.CONTENT_WIDTH_PT / 2f
        val mid = left + halfWidthPt
        val metaSpecs = listOf(
            "Invoice No. : ${document.invoiceNo}" to PdfTextStyle(
                InvoiceLayout.BODY_FONT_SIZE_PT, fonts.semibold, InkColor,
            ),
            "Dated : ${document.dateLabel}" to PdfTextStyle(
                InvoiceLayout.BODY_FONT_SIZE_PT, fonts.regular, InkColor,
            ),
            "Mode/Terms of Payment : ${document.paymentTermsLabel}" to PdfTextStyle(
                InvoiceLayout.BODY_FONT_SIZE_PT, fonts.regular, InkColor,
            ),
        )
        val sellerStackPt = document.sellerLines.sumOf { line ->
            maxOf(
                lineHeightPt(docLineSizePt(line.style)),
                measureTextBlockHeight(line.text, halfWidthPt, docLineStyle(line.style)),
            ).toDouble()
        }.toFloat()
        val metaStackPt = metaSpecs.sumOf { (text, style) ->
            maxOf(
                lineHeightPt(InvoiceLayout.BODY_FONT_SIZE_PT),
                measureTextBlockHeight(text, halfWidthPt, style),
            ).toDouble()
        }.toFloat()
        val blockHeightPt = maxOf(
            heightPt,
            maxOf(sellerStackPt, metaStackPt) + 2 * InvoiceLayout.BLOCK_VERTICAL_PADDING_PT,
        )
        val bottom = top + blockHeightPt
        borderRect(left, top, right, bottom)
        verticalRule(mid, top, bottom)
        var lineTop = top + InvoiceLayout.BLOCK_VERTICAL_PADDING_PT
        document.sellerLines.forEach { line ->
            lineTop += drawDocLine(line, left, lineTop, halfWidthPt)
        }
        var metaTop = top + InvoiceLayout.BLOCK_VERTICAL_PADDING_PT
        metaSpecs.forEach { (text, style) ->
            val laidOut = drawTextBlock(text, mid, metaTop, halfWidthPt, style)
            metaTop += maxOf(lineHeightPt(InvoiceLayout.BODY_FONT_SIZE_PT), laidOut)
        }
        return blockHeightPt
    }

    /** Returns max(allotted block height, laid-out stack + padding). */
    private fun drawBuyerBlock(
        document: InvoiceDocument,
        left: Float,
        top: Float,
        right: Float,
        heightPt: Float,
    ): Float {
        val stackPt = document.buyerLines.sumOf { line ->
            maxOf(
                lineHeightPt(docLineSizePt(line.style)),
                measureTextBlockHeight(
                    line.text, InvoiceLayout.CONTENT_WIDTH_PT, docLineStyle(line.style),
                ),
            ).toDouble()
        }.toFloat()
        val blockHeightPt = maxOf(
            heightPt,
            stackPt + 2 * InvoiceLayout.BLOCK_VERTICAL_PADDING_PT,
        )
        borderRect(left, top, right, top + blockHeightPt)
        var lineTop = top + InvoiceLayout.BLOCK_VERTICAL_PADDING_PT
        document.buyerLines.forEach { line ->
            lineTop += drawDocLine(line, left, lineTop, InvoiceLayout.CONTENT_WIDTH_PT)
        }
        return blockHeightPt
    }

    // -- Items table --------------------------------------------------

    /**
     * Returns max(planned 38pt header height, tallest laid-out
     * label stack + 2x6 padding), so a label wrapping past two
     * lines expands the header (sheet heightIn(min=38) parity)
     * instead of overprinting the first fragment row. Current
     * labels lay out at exactly two lines: laidOut == 38pt.
     */
    private fun drawItemsHeader(left: Float, top: Float, right: Float): Float {
        val labels = listOf(
            "Sl.No",
            "Description of Goods",
            "Quantity",
            "Rate (Incl. of Tax)",
            "Rate",
            "per",
            "Disc.%",
            "Amount",
        )
        val styles = labels.indices.map { index ->
            val alignment = when (index) {
                1 -> Layout.Alignment.ALIGN_NORMAL
                7 -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_CENTER
            }
            PdfTextStyle(
                InvoiceLayout.TABLE_FONT_SIZE_PT,
                fonts.semibold,
                InkColor,
                alignment,
            )
        }
        val laidOutHeightPt = labels.indices.maxOf { index ->
            measureTextBlockHeight(labels[index], ItemColumnWidthsPt[index], styles[index])
        }
        val headerHeightPt = maxOf(
            InvoiceLayout.ITEMS_HEADER_HEIGHT_PT,
            laidOutHeightPt + 2 * InvoiceLayout.BLOCK_VERTICAL_PADDING_PT,
        )
        val bottom = top + headerHeightPt
        fillRect(left, top, right, bottom)
        borderRect(left, top, right, bottom)
        for (index in 0 until ItemColumnWidthsPt.lastIndex) {
            verticalRule(itemColumnLeftPt(index) + ItemColumnWidthsPt[index], top, bottom)
        }
        labels.forEachIndexed { index, label ->
            // Labels wrap inside their column (two 13pt lines
            // inside 2x6 padding at the planned 38pt); drawn in
            // full, never clipped.
            drawTextBlock(
                label,
                itemColumnLeftPt(index),
                top + InvoiceLayout.BLOCK_VERTICAL_PADDING_PT,
                ItemColumnWidthsPt[index],
                styles[index],
            )
        }
        return headerHeightPt
    }

    /**
     * Returns max(planned fragment height, tallest laid-out cell,
     * description-column stack): a wrapped cell (e.g. a lakh-scale
     * rate in a 60pt column) expands the row instead of spinning
     * overprinting the next row.
     */
    private fun drawFragment(
        line: DocumentLine,
        fragment: RowFragment,
        left: Float,
        top: Float,
    ): Float {
        val right = left + InvoiceLayout.CONTENT_WIDTH_PT
        val descLeft = itemColumnLeftPt(1)
        val descWidth = ItemColumnWidthsPt[1]
        val center = Layout.Alignment.ALIGN_CENTER
        val end = Layout.Alignment.ALIGN_OPPOSITE
        val tablePt = InvoiceLayout.TABLE_FONT_SIZE_PT
        val cells: List<FragmentCellSpec> = if (fragment.isFirstFragment) {
            listOf(
                FragmentCellSpec(
                    "${line.index + 1}", 0,
                    PdfTextStyle(tablePt, fonts.regular, InkColor, center),
                ),
                FragmentCellSpec(
                    line.quantityLabel, 2,
                    PdfTextStyle(tablePt, fonts.semibold, InkColor, center),
                ),
                FragmentCellSpec(
                    line.rateInclusiveLabel, 3,
                    PdfTextStyle(tablePt, fonts.monoRegular, InkColor, end),
                ),
                FragmentCellSpec(
                    line.rateTaxableLabel, 4,
                    PdfTextStyle(tablePt, fonts.monoRegular, InkColor, end),
                ),
                FragmentCellSpec(
                    line.perLabel, 5,
                    PdfTextStyle(tablePt, fonts.regular, InkColor, center),
                ),
                FragmentCellSpec(
                    line.discountLabel, 6,
                    PdfTextStyle(tablePt, fonts.regular, InkColor, center),
                ),
                FragmentCellSpec(
                    line.amountLabel, 7,
                    PdfTextStyle(tablePt, fonts.monoMedium, InkColor, end),
                ),
            )
        } else {
            emptyList()
        }
        val descStyle = PdfTextStyle(tablePt, fonts.semibold, InkColor)
        val detailSlice = line.detailLines.subList(fragment.detailFrom, fragment.detailTo)
        var descStackPt = 0f
        if (fragment.isFirstFragment) {
            line.descriptionLines.forEach { text ->
                descStackPt += maxOf(
                    lineHeightPt(tablePt),
                    measureTextBlockHeight(text, descWidth, descStyle),
                )
            }
        }
        detailSlice.forEach { detail ->
            descStackPt += maxOf(
                lineHeightPt(docLineSizePt(detail.style)),
                measureTextBlockHeight(detail.text, descWidth, docLineStyle(detail.style)),
            )
        }
        val maxCellPt = cells.maxOfOrNull { cell ->
            measureTextBlockHeight(cell.text, ItemColumnWidthsPt[cell.columnIndex], cell.style)
        } ?: 0f
        val rowHeightPt = maxOf(fragment.heightPt, maxCellPt, descStackPt)
        val bottom = top + rowHeightPt
        borderRect(left, top, right, bottom)
        for (index in 0 until ItemColumnWidthsPt.lastIndex) {
            verticalRule(itemColumnLeftPt(index) + ItemColumnWidthsPt[index], top, bottom)
        }
        cells.forEach { cell ->
            drawTextBlock(
                cell.text,
                itemColumnLeftPt(cell.columnIndex),
                top,
                ItemColumnWidthsPt[cell.columnIndex],
                cell.style,
            )
        }
        var descTop = top
        if (fragment.isFirstFragment) {
            line.descriptionLines.forEach { text ->
                val laidOut = drawTextBlock(text, descLeft, descTop, descWidth, descStyle)
                descTop += maxOf(lineHeightPt(tablePt), laidOut)
            }
        }
        detailSlice.forEach { detail ->
            descTop += drawDocLine(detail, descLeft, descTop, descWidth)
        }
        return rowHeightPt
    }

    // -- Summary (spec section 7 items 5-9) ---------------------------

    private fun drawSummary(document: InvoiceDocument, left: Float, top: Float, right: Float) {
        var y = top
        val totalsRows = mutableListOf(
            TotalsRowSpec(
                label = "Total",
                quantityLabel = document.totalQuantityLabel,
                amountText = document.taxableSubtotal.formatInrPlain(),
                amountBold = true,
                grand = false,
            ),
        )
        document.taxRows.forEach { (label, amount) ->
            totalsRows += TotalsRowSpec(label, null, amount.formatInrPlain(), amountBold = false, grand = false)
        }
        document.roundOff?.let { roundOff ->
            totalsRows += TotalsRowSpec(
                "Round Off", null, roundOff.formatInrPlain(), amountBold = false, grand = false,
            )
        }
        totalsRows += TotalsRowSpec(
            label = "TOTAL",
            quantityLabel = document.totalQuantityLabel,
            amountText = formatGrandTotalLabel(document.grandTotal),
            amountBold = true,
            grand = true,
        )
        totalsRows.forEach { row ->
            y += drawTotalsRow(row, left, y, right)
        }
        y += InvoiceLayout.SUMMARY_SECTION_GAP_PT

        // Amount in words (planned height at half-content wrap) + E. & O.E.
        val wordsText = "Amount Chargeable (in words): ${document.amountInWords}"
        val wordsHeightPt = wrappedLineCount(
            wordsText,
            InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS,
        ) * lineHeightPt(InvoiceLayout.BODY_FONT_SIZE_PT)
        val eoeStyle = PdfTextStyle(InvoiceLayout.BODY_FONT_SIZE_PT, fonts.regular, LabelGrayColor)
        val eoeWidth = measureTextWidth("E. & O.E", eoeStyle)
        val wordsStyle = PdfTextStyle(
            InvoiceLayout.BODY_FONT_SIZE_PT, fonts.semibold, InkColor,
        )
        val wordsWidthPt = InvoiceLayout.CONTENT_WIDTH_PT - eoeWidth
        val wordsLaidOutPt = measureTextBlockHeight(wordsText, wordsWidthPt, wordsStyle)
        val eoeLaidOutPt = measureTextBlockHeight("E. & O.E", eoeWidth, eoeStyle)
        drawTextBlock(wordsText, left, y, wordsWidthPt, wordsStyle)
        drawTextBlock("E. & O.E", left + wordsWidthPt, y, eoeWidth, eoeStyle)
        y += maxOf(wordsHeightPt, wordsLaidOutPt, eoeLaidOutPt) +
            InvoiceLayout.SUMMARY_SECTION_GAP_PT

        val analysisHeightPt = analysisBlockHeightPt(document)
        y += drawTaxAnalysisBlock(document, left, y, right, analysisHeightPt) +
            InvoiceLayout.SUMMARY_SECTION_GAP_PT

        val footerHeightPt = footerColumnsHeightPt(document)
        y += drawFooterColumns(document, left, y, right, footerHeightPt) +
            InvoiceLayout.SUMMARY_SECTION_GAP_PT

        drawTextBlock(
            FOOTER_NOTE_TEXT, left, y, InvoiceLayout.CONTENT_WIDTH_PT,
            PdfTextStyle(
                InvoiceLayout.FOOTER_FONT_SIZE_PT,
                fonts.regular,
                LabelGrayColor,
                Layout.Alignment.ALIGN_CENTER,
            ),
        )
    }

    /**
     * Returns max(allotted row height, tallest laid-out cell). The
     * grand amount renders at TABLE 10pt mono like every other
     * amount (spec Dv12); the grand row allotment stays the GRAND
     * line height from the plan.
     */
    private fun drawTotalsRow(row: TotalsRowSpec, left: Float, top: Float, right: Float): Float {
        val allottedPt = if (row.grand) {
            lineHeightPt(InvoiceLayout.GRAND_FONT_SIZE_PT)
        } else {
            lineHeightPt(InvoiceLayout.TABLE_FONT_SIZE_PT)
        }
        val labelTypeface = if (row.grand || row.amountBold) fonts.semibold else fonts.regular
        val labelSize = if (row.grand) {
            InvoiceLayout.GRAND_FONT_SIZE_PT
        } else {
            InvoiceLayout.TABLE_FONT_SIZE_PT
        }
        val amountTypeface = if (row.grand || row.amountBold) fonts.monoMedium else fonts.monoRegular
        val labelStyle = PdfTextStyle(
            labelSize, labelTypeface, InkColor, Layout.Alignment.ALIGN_OPPOSITE,
        )
        val quantityStyle = labelStyle.copy(alignment = Layout.Alignment.ALIGN_CENTER)
        val amountStyle = PdfTextStyle(
            InvoiceLayout.TABLE_FONT_SIZE_PT, amountTypeface, InkColor, Layout.Alignment.ALIGN_OPPOSITE,
        )
        val laidOutPt = maxOf(
            measureTextBlockHeight(row.label, ItemColumnWidthsPt[1], labelStyle),
            row.quantityLabel?.let { quantity ->
                measureTextBlockHeight(quantity, ItemColumnWidthsPt[2], quantityStyle)
            } ?: 0f,
            measureTextBlockHeight(row.amountText, ItemColumnWidthsPt[7], amountStyle),
        )
        val rowHeightPt = maxOf(allottedPt, laidOutPt)
        val bottom = top + rowHeightPt
        if (row.grand) fillRect(left, top, right, bottom)
        borderRect(left, top, right, bottom)
        for (index in 0 until ItemColumnWidthsPt.lastIndex) {
            verticalRule(itemColumnLeftPt(index) + ItemColumnWidthsPt[index], top, bottom)
        }
        drawTextBlock(row.label, itemColumnLeftPt(1), top, ItemColumnWidthsPt[1], labelStyle)
        row.quantityLabel?.let { quantity ->
            drawTextBlock(quantity, itemColumnLeftPt(2), top, ItemColumnWidthsPt[2], quantityStyle)
        }
        drawTextBlock(row.amountText, itemColumnLeftPt(7), top, ItemColumnWidthsPt[7], amountStyle)
        return rowHeightPt
    }

    /**
     * Returns max(allotted block height, laid-out rows + tax-words
     * line): a wrapped analysis cell expands its row and the block
     * border instead of overprinting the next row.
     */
    private fun drawTaxAnalysisBlock(
        document: InvoiceDocument,
        left: Float,
        top: Float,
        right: Float,
        heightPt: Float,
    ): Float {
        val headers = if (document.interState) {
            listOf("Taxable Value", "IGST Rate", "IGST Amount", "Total Tax")
        } else {
            listOf(
                "Taxable Value",
                "CGST Rate",
                "CGST Amount",
                "SGST Rate",
                "SGST Amount",
                "Total Tax",
            )
        }
        val cellWidthPt = InvoiceLayout.CONTENT_WIDTH_PT / headers.size
        val dataRowsCells: List<List<String>> = document.taxAnalysisRows.map { row ->
            if (document.interState) {
                listOf(
                    row.taxable.formatInrPlain(),
                    row.rateLabel,
                    row.igst.formatInrPlain(),
                    row.totalTax.formatInrPlain(),
                )
            } else {
                listOf(
                    row.taxable.formatInrPlain(),
                    row.rateLabel,
                    row.cgst.formatInrPlain(),
                    row.rateLabel,
                    row.sgst.formatInrPlain(),
                    row.totalTax.formatInrPlain(),
                )
            }
        }
        val rows = document.taxAnalysisRows
        val totalTaxable = Money(rows.sumOf { it.taxable.paise })
        val totalCgst = Money(rows.sumOf { it.cgst.paise })
        val totalSgst = Money(rows.sumOf { it.sgst.paise })
        val totalIgst = Money(rows.sumOf { it.igst.paise })
        val totalTax = Money(rows.sumOf { it.totalTax.paise })
        val footerCells = if (document.interState) {
            listOf(
                "Total ${totalTaxable.formatInrPlain()}",
                "\u2014",
                totalIgst.formatInrPlain(),
                totalTax.formatInrPlain(),
            )
        } else {
            listOf(
                "Total ${totalTaxable.formatInrPlain()}",
                "\u2014",
                totalCgst.formatInrPlain(),
                "\u2014",
                totalSgst.formatInrPlain(),
                totalTax.formatInrPlain(),
            )
        }
        fun rowHeightFor(cells: List<String>, header: Boolean, footer: Boolean): Float =
            maxOf(
                lineHeightPt(InvoiceLayout.ANALYSIS_FONT_SIZE_PT),
                cells.indices.maxOf { index ->
                    measureTextBlockHeight(
                        cells[index],
                        cellWidthPt,
                        analysisCellStyle(index, document.interState, header, footer),
                    )
                },
            )
        val headerHeightPt = rowHeightFor(headers, header = true, footer = false)
        val dataRowHeightsPt = dataRowsCells.map { cells ->
            rowHeightFor(cells, header = false, footer = false)
        }
        val footerRowHeightPt = rowHeightFor(footerCells, header = false, footer = true)
        val taxWordsText = "Tax Amount (in words) : ${document.taxInWords}"
        val taxWordsStyle = PdfTextStyle(
            InvoiceLayout.BODY_FONT_SIZE_PT, fonts.regular, InkColor,
        )
        val taxWordsHeightPt = measureTextBlockHeight(
            taxWordsText, InvoiceLayout.CONTENT_WIDTH_PT, taxWordsStyle,
        )
        val contentHeightPt = headerHeightPt + dataRowHeightsPt.sum() +
            footerRowHeightPt + taxWordsHeightPt
        val blockHeightPt = maxOf(heightPt, contentHeightPt)
        borderRect(left, top, right, top + blockHeightPt)
        var rowTop = top
        drawAnalysisRow(
            headers, left, rowTop, cellWidthPt, document.interState,
            header = true, footer = false, rowHeightPt = headerHeightPt,
        )
        rowTop += headerHeightPt
        dataRowsCells.forEachIndexed { index, cells ->
            drawAnalysisRow(
                cells, left, rowTop, cellWidthPt, document.interState,
                header = false, footer = false, rowHeightPt = dataRowHeightsPt[index],
            )
            rowTop += dataRowHeightsPt[index]
        }
        drawAnalysisRow(
            footerCells, left, rowTop, cellWidthPt, document.interState,
            header = false, footer = true, rowHeightPt = footerRowHeightPt,
        )
        rowTop += footerRowHeightPt
        drawTextBlock(taxWordsText, left, rowTop, InvoiceLayout.CONTENT_WIDTH_PT, taxWordsStyle)
        return blockHeightPt
    }

    private fun analysisCellStyle(
        index: Int,
        interState: Boolean,
        header: Boolean,
        footer: Boolean,
    ): PdfTextStyle {
        val isMonoColumn = if (interState) {
            index != 1
        } else {
            index != 1 && index != 3
        }
        val typeface = when {
            header -> fonts.semibold
            footer -> fonts.monoMedium
            isMonoColumn -> fonts.monoRegular
            else -> fonts.regular
        }
        return PdfTextStyle(InvoiceLayout.ANALYSIS_FONT_SIZE_PT, typeface, InkColor)
    }

    private fun drawAnalysisRow(
        cells: List<String>,
        left: Float,
        top: Float,
        cellWidthPt: Float,
        interState: Boolean,
        header: Boolean,
        footer: Boolean,
        rowHeightPt: Float,
    ) {
        val right = left + cellWidthPt * cells.size
        val bottom = top + rowHeightPt
        if (header || footer) fillRect(left, top, right, bottom)
        horizontalBottomRule(left, right, bottom)
        for (index in 0 until cells.lastIndex) {
            verticalRule(left + (index + 1) * cellWidthPt, top, bottom)
        }
        cells.forEachIndexed { index, text ->
            val alignment = if (footer && index == 0) {
                Layout.Alignment.ALIGN_NORMAL
            } else {
                Layout.Alignment.ALIGN_CENTER
            }
            drawTextBlock(
                text, left + index * cellWidthPt, top, cellWidthPt,
                analysisCellStyle(index, interState, header, footer).copy(alignment = alignment),
            )
        }
    }

    /**
     * Returns max(allotted height, taller laid-out column stack):
     * a wrapped bank/declaration line expands the footer columns
     * (and the mid rule) instead of overprinting the footer note.
     */
    private fun drawFooterColumns(
        document: InvoiceDocument,
        left: Float,
        top: Float,
        right: Float,
        heightPt: Float,
    ): Float {
        val halfWidthPt = InvoiceLayout.CONTENT_WIDTH_PT / 2f
        val mid = left + halfWidthPt
        val bodyLinePt = lineHeightPt(InvoiceLayout.BODY_FONT_SIZE_PT)
        val headingStyle = PdfTextStyle(
            InvoiceLayout.BODY_FONT_SIZE_PT,
            fonts.semibold,
            InkColor,
            underline = true,
        )
        val declStyle = PdfTextStyle(
            InvoiceLayout.BODY_FONT_SIZE_PT, fonts.regular, InkColor,
        )
        val signer = document.signatureSellerName.uppercase(Locale.ROOT)
        val signerText = if (signer.isEmpty()) "for" else "for $signer"
        val signerStyle = PdfTextStyle(
            InvoiceLayout.BODY_FONT_SIZE_PT,
            fonts.semibold,
            InkColor,
            Layout.Alignment.ALIGN_OPPOSITE,
        )
        val signatureStyle = PdfTextStyle(
            InvoiceLayout.LABEL_FONT_SIZE_PT,
            fonts.medium,
            LabelGrayColor,
            Layout.Alignment.ALIGN_CENTER,
        )
        val declStackPt = maxOf(
            bodyLinePt,
            measureTextBlockHeight("Declaration", halfWidthPt, headingStyle),
        ) + maxOf(
            wrappedLineCount(DECLARATION_TEXT, InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS) * bodyLinePt,
            measureTextBlockHeight(DECLARATION_TEXT, halfWidthPt, declStyle),
        ) + maxOf(
            wrappedLineCount(
                DECLARATION_CUSTOMER_TEXT, InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS,
            ) * bodyLinePt,
            measureTextBlockHeight(DECLARATION_CUSTOMER_TEXT, halfWidthPt, declStyle),
        )
        var bankStackPt = document.bankLines.sumOf { line ->
            maxOf(
                lineHeightPt(docLineSizePt(line.style)),
                measureTextBlockHeight(line.text, halfWidthPt, docLineStyle(line.style)),
            ).toDouble()
        }.toFloat()
        bankStackPt += maxOf(
            bodyLinePt,
            measureTextBlockHeight(signerText, halfWidthPt, signerStyle),
        ) + InvoiceLayout.SIGNATURE_SPACE_PT + maxOf(
            lineHeightPt(InvoiceLayout.LABEL_FONT_SIZE_PT),
            measureTextBlockHeight(
                "Authorised Signatory", InvoiceLayout.SIGNATURE_RULE_WIDTH_PT, signatureStyle,
            ),
        )
        val blockHeightPt = maxOf(heightPt, maxOf(declStackPt, bankStackPt))
        verticalRule(mid, top, top + blockHeightPt)

        var declTop = top
        declTop += maxOf(
            bodyLinePt,
            drawTextBlock("Declaration", left, declTop, halfWidthPt, headingStyle),
        )
        declTop += maxOf(
            wrappedLineCount(DECLARATION_TEXT, InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS) * bodyLinePt,
            drawTextBlock(DECLARATION_TEXT, left, declTop, halfWidthPt, declStyle),
        )
        declTop += maxOf(
            wrappedLineCount(DECLARATION_CUSTOMER_TEXT, InvoiceLayout.HALF_CONTENT_BODY_MAX_CHARS) * bodyLinePt,
            drawTextBlock(DECLARATION_CUSTOMER_TEXT, left, declTop, halfWidthPt, declStyle),
        )

        var bankTop = top
        document.bankLines.forEach { line ->
            bankTop += drawDocLine(line, mid, bankTop, halfWidthPt)
        }
        bankTop += maxOf(
            bodyLinePt,
            drawTextBlock(signerText, mid, bankTop, halfWidthPt, signerStyle),
        )
        bankTop += InvoiceLayout.SIGNATURE_SPACE_PT
        val ruleLeft = right - InvoiceLayout.SIGNATURE_RULE_WIDTH_PT
        horizontalTopRule(ruleLeft, right, bankTop)
        drawTextBlock(
            "Authorised Signatory", ruleLeft, bankTop,
            InvoiceLayout.SIGNATURE_RULE_WIDTH_PT, signatureStyle,
        )
        return blockHeightPt
    }
}