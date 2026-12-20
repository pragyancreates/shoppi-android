package com.shoppi.feature.daybook.document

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
import com.shoppi.model.daybook.daybookDisplayDate
import java.io.OutputStream
import kotlin.math.roundToInt

private const val RULE_WIDTH_PT: Float = 0.75f
// A4 page size in points (595.28x841.89 rounded, M14 statement precedent).
private const val PAGE_WIDTH_POINTS: Int = 595
private const val PAGE_HEIGHT_POINTS: Int = 842

// Renderer-only metrics (web daybook-pdf.ts renderer literals that
// DaybookLayout does not carry): the shared line-height factor (the
// plan's LINE_HEIGHT_PT 10.4 = 8pt x 1.3, M13/M14 renderer
// precedent) and the totals heading/amount size (web addTotals
// draws both at 8.5pt bold).
private const val LINE_HEIGHT_FACTOR: Float = 1.3f
private const val TOTALS_HEADING_FONT_SIZE_PT: Float = 8.5f
private const val TOTALS_AMOUNT_FONT_SIZE_PT: Float = 8.5f

// Web first-header geometry (daybook-pdf.ts:151-162): stacked meta
// lines inset 8pt from the margin, left column fit width 260, right
// column starting at pageWidth/2 + 8 one name-line lower; the
// continuation period line sits in the 20pt band under the title.
private const val META_INSET_PT: Float = 8f
private const val META_LEFT_WIDTH_PT: Float = 260f
private const val META_RIGHT_OFFSET_BELOW_NAME_PT: Float = 13f
private const val META_STACK_TOP_PAD_PT: Float = 4f

private val InkColor: Int = Color.BLACK
private val ShadedRowColor: Int = 0xFFF5F5F5.toInt()

private fun lineHeightPt(fontSizePt: Float): Float = fontSizePt * LINE_HEIGHT_FACTOR

/**
 * PDF renderer (M15 Task 10; adapted from M14 StatementPdfRenderer
 * / M13 ReceiptPdfRenderer): draws exactly what the Task 9 plan
 * charged, in web order (daybook-pdf.ts) — DAYBOOK STATEMENT title,
 * first-page company meta block (name or `SHOPPI`, packed address
 * rows, GSTIN, Phone; Period + Generated on the right, the ISO
 * generated label display-formatted with `daybookDisplayDate`) or
 * the continuation period band, the table header repeated per plan
 * flag, the entry rows, the indivisible 78pt totals block on the
 * final page, and `Page n of m` centered under its rule on every
 * page. Money is ₹ Indian-grouped via [Money.formatInr] (blank side
 * drawn `-`, web parity); `paymentMode` is NOT drawn and NOT
 * appended to particulars (particulars verbatim).
 *
 * Budget=draw (Task 9 contract): the date cell is drawn
 * single-line, never wrapped (laid out at a width that cannot wrap
 * a realistic label); every other cell wraps at its planned column
 * width via [StaticLayout]. Never-discard invariant (M13/M14):
 * every block returns max(planned, laidOut) and the cursor advances
 * by it, each table cell centered by its OWN laid-out height. Text
 * goes through [StaticLayout] with Geist typefaces from
 * designsystem resources, so Indic scripts without Geist glyphs
 * fall back to platform fonts.
 */
object DaybookPdfRenderer {

    /**
     * Writes the requested [pageIndices] of [plan] as an A4 PDF
     * (595x842pt pages) to [output]. Invalid indices are filtered
     * out and never throw (controller ruling; deviation from the
     * M13 `require` precedent) — an all-invalid (or empty) request
     * writes nothing. Never closes [output] (the caller owns the
     * stream); the [PdfDocument] is closed in `finally`.
     * Cancellation is checked between pages.
     */
    fun writePdfTo(
        context: Context,
        document: DaybookDocument,
        plan: DaybookPlan,
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
    ) {
        val validIndices = pageIndices.filter { it in plan.pages.indices }
        if (validIndices.isEmpty()) return
        val fonts = DaybookFonts(context)
        val pdfDocument = PdfDocument()
        try {
            for (index in validIndices) {
                cancellationSignal?.throwIfCanceled()
                val pageInfo = PdfDocument.PageInfo.Builder(
                    PAGE_WIDTH_POINTS,
                    PAGE_HEIGHT_POINTS,
                    index,
                ).create()
                val page = pdfDocument.startPage(pageInfo)
                try {
                    DaybookPageDrawer(page.canvas, fonts)
                        .drawPage(document, plan, plan.pages[index])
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
 * Loads fail loud (requireNotNull): a missing Geist face must
 * never silently degrade to a default typeface in printed output.
 */
private class DaybookFonts(context: Context) {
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
}

private data class PdfTextStyle(
    val sizePt: Float,
    val typeface: Typeface,
    val color: Int = InkColor,
    val alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
)

private class DaybookPageDrawer(
    private val canvas: Canvas,
    private val fonts: DaybookFonts,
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

    fun drawPage(document: DaybookDocument, plan: DaybookPlan, page: DaybookPagePlan) {
        canvas.drawColor(Color.WHITE)
        val left = DaybookLayout.MARGIN_PT
        val right = left + DaybookLayout.CONTENT_WIDTH_PT
        var y = DaybookLayout.MARGIN_PT
        // Never-discard-laid-out-height invariant: every block below
        // returns max(allottedHeight, laidOutHeight) and the cursor
        // advances by it.
        y += drawTitleBand(page, left, y, right)
        if (page.isFirst) {
            // Dynamic planned meta from the plan's first header
            // (= TITLE + meta + TABLE_HEADER): the meta block is
            // allotted at least this height, never a fixed 68pt.
            val plannedMetaHeightPt = maxOf(
                DaybookLayout.META_HEIGHT_PT,
                plan.firstHeaderHeightPt -
                    DaybookLayout.TITLE_HEIGHT_PT -
                    DaybookLayout.TABLE_HEADER_HEIGHT_PT,
            )
            y += drawMetaBlock(document, left, y, right, plannedMetaHeightPt)
        } else {
            y += drawContinuationPeriod(document, left, y, right)
        }
        // Planned header heights verbatim: the table header starts
        // no higher than the plan's rows top minus the header band.
        // The first page consumes the plan's dynamic first header
        // (rows top = MARGIN + firstHeaderHeightPt, baseline 148);
        // a laid-out title/meta taller than planned still wins via
        // the max() cursor floor (never-discard retained).
        val plannedHeaderTopPt = if (page.isFirst) {
            DaybookLayout.MARGIN_PT + plan.firstHeaderHeightPt
        } else {
            DaybookLayout.CONTINUATION_ROWS_TOP_PT
        } - DaybookLayout.TABLE_HEADER_HEIGHT_PT
        y = maxOf(y, plannedHeaderTopPt)
        if (page.showsTableHeader) {
            y += drawTableHeader(left, y, right)
            page.entryIndexes.forEachIndexed { position, index ->
                y += drawEntryRow(
                    entry = document.entries[index],
                    plannedRowHeightPt = page.entryRowHeightsPt.getOrElse(position) {
                        DaybookLayout.ROW_MIN_HEIGHT_PT
                    },
                    left = left,
                    top = y,
                    right = right,
                )
            }
        }
        if (page.showsTotals) {
            y += drawTotals(document, left, y, right)
        }
        drawFooter(page, left, right)
    }

    // -- Text helpers -------------------------------------------------

    private fun textPaint(style: PdfTextStyle): TextPaint = TextPaint().apply {
        isAntiAlias = true
        color = style.color
        textSize = style.sizePt
        typeface = style.typeface
    }

    /**
     * Draws [text] wrapped at [widthPt] with [StaticLayout] at
     * ([x], [y]) and returns the laid-out height, tuned so each
     * line advances by fontSize x LINE_HEIGHT_FACTOR.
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

    /** Laid-out height of [text] at [widthPt] without drawing. */
    private fun measureTextBlockHeight(text: String, widthPt: Float, style: PdfTextStyle): Float {
        if (text.isEmpty()) return 0f
        return laidOutHeightPt(buildLayout(text, widthPt, style), style)
    }

    private fun laidOutHeightPt(layout: StaticLayout, style: PdfTextStyle): Float =
        layout.lineCount * style.sizePt * LINE_HEIGHT_FACTOR

    private fun buildLayout(text: String, widthPt: Float, style: PdfTextStyle): StaticLayout {
        val widthPx = widthPt.roundToInt().coerceAtLeast(1)
        val paint = textPaint(style)
        val metrics = paint.fontMetrics
        val extra = style.sizePt * LINE_HEIGHT_FACTOR -
            (metrics.descent - metrics.ascent + metrics.leading)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(style.alignment)
            .setLineSpacing(extra, 1.0f)
            .setIncludePad(false)
            .build()
    }

    private fun measureTextWidth(text: String, style: PdfTextStyle): Float =
        textPaint(style).measureText(text)

    /** Sum of max(line height, laid-out height) per segment at [widthPt]. */
    private fun stackHeight(segments: List<Pair<String, PdfTextStyle>>, widthPt: Float): Float =
        segments.sumOf { (text, style) ->
            maxOf(lineHeightPt(style.sizePt), measureTextBlockHeight(text, widthPt, style))
                .toDouble()
        }.toFloat()

    /** Draws stacked segments; advances by max(line height, laid-out) each. */
    private fun drawStack(
        segments: List<Pair<String, PdfTextStyle>>,
        x: Float,
        top: Float,
        widthPt: Float,
    ) {
        var lineTop = top
        segments.forEach { (text, style) ->
            val laid = drawTextBlock(text, x, lineTop, widthPt, style)
            lineTop += maxOf(lineHeightPt(style.sizePt), laid)
        }
    }

    // -- Rule / fill helpers (all drawn inside allotted bounds) -----

    private fun fillRect(left: Float, top: Float, right: Float, bottom: Float) {
        canvas.drawRect(left, top, right, bottom, shadedPaint)
    }

    private fun borderRect(left: Float, top: Float, right: Float, bottom: Float) {
        val half = RULE_WIDTH_PT / 2f
        canvas.drawRect(left + half, top + half, right - half, bottom - half, rulePaint)
    }

    private fun horizontalRule(left: Float, right: Float, y: Float) {
        canvas.drawLine(left, y, right, y, rulePaint)
    }

    private fun horizontalBottomRule(left: Float, right: Float, bottomEdge: Float) {
        horizontalRule(left, right, bottomEdge - RULE_WIDTH_PT / 2f)
    }

    private fun horizontalTopRule(left: Float, right: Float, topEdge: Float) {
        horizontalRule(left, right, topEdge + RULE_WIDTH_PT / 2f)
    }

    // -- Title + meta / continuation ----------------------------------

    /** Returns max(planned 24pt band, laid-out title line). */
    private fun drawTitleBand(
        page: DaybookPagePlan,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val title = if (page.isFirst) {
            "DAYBOOK STATEMENT"
        } else {
            "DAYBOOK STATEMENT (CONTINUED)"
        }
        val style = PdfTextStyle(
            DaybookLayout.TITLE_FONT_SIZE_PT,
            fonts.bold,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )
        val laid = measureTextBlockHeight(title, DaybookLayout.CONTENT_WIDTH_PT, style)
        val bandHeight = maxOf(DaybookLayout.TITLE_HEIGHT_PT, laid)
        borderRect(left, top, right, top + bandHeight)
        drawTextBlock(
            title, left, top + (bandHeight - laid) / 2f,
            DaybookLayout.CONTENT_WIDTH_PT, style,
        )
        return bandHeight
    }

    /**
     * Returns max(planned dynamic meta band, 68pt baseline, laid-out
     * left/right stacks). Left column (web): company name or `SHOPPI`
     * fallback at 10pt bold, packed address rows at 8pt, `GSTIN: …`,
     * `Phone: …`. Right column one name-line lower: `Period: …`
     * semibold, `Generated: …` with the ISO label display-formatted
     * via [daybookDisplayDate]. [plannedMetaHeightPt] is the plan's
     * wrap-counted meta (DaybookLayoutPlan.metaHeightPt carried in
     * firstHeaderHeightPt), so the block is allotted exactly the
     * height pagination budgeted; wider/laid-out stacks still win.
     */
    private fun drawMetaBlock(
        document: DaybookDocument,
        left: Float,
        top: Float,
        right: Float,
        plannedMetaHeightPt: Float,
    ): Float {
        val nameStyle = PdfTextStyle(DaybookLayout.COMPANY_NAME_FONT_SIZE_PT, fonts.bold)
        val metaStyle = PdfTextStyle(DaybookLayout.META_FONT_SIZE_PT, fonts.regular)
        val gstinStyle = PdfTextStyle(DaybookLayout.META_FONT_SIZE_PT, fonts.semibold)
        val periodStyle = PdfTextStyle(DaybookLayout.META_FONT_SIZE_PT, fonts.semibold)
        val leftSegments = mutableListOf<Pair<String, PdfTextStyle>>()
        leftSegments += (document.companyName.ifBlank { "SHOPPI" }) to nameStyle
        document.companyAddressRows.forEach { row -> leftSegments += row to metaStyle }
        document.companyGstin?.let { gstin ->
            leftSegments += "GSTIN: $gstin" to gstinStyle
        }
        document.companyPhone?.let { phone ->
            leftSegments += "Phone: $phone" to metaStyle
        }
        val rightX = DaybookLayout.PAGE_WIDTH_PT / 2f + META_INSET_PT
        val rightWidth = (right - META_INSET_PT - rightX).coerceAtLeast(1f)
        val rightSegments = listOf(
            "Period: ${document.periodLabel}" to periodStyle,
            "Generated: ${daybookDisplayDate(document.generatedDateLabel)}" to metaStyle,
        )
        val leftStack = stackHeight(leftSegments, META_LEFT_WIDTH_PT)
        val rightStack = stackHeight(rightSegments, rightWidth)
        val blockHeight = maxOf(
            plannedMetaHeightPt,
            DaybookLayout.META_HEIGHT_PT,
            META_STACK_TOP_PAD_PT +
                maxOf(leftStack, rightStack + META_RIGHT_OFFSET_BELOW_NAME_PT) +
                META_STACK_TOP_PAD_PT,
        )
        horizontalBottomRule(left, right, top + blockHeight)
        drawStack(leftSegments, left + META_INSET_PT, top + META_STACK_TOP_PAD_PT, META_LEFT_WIDTH_PT)
        drawStack(
            rightSegments, rightX,
            top + META_STACK_TOP_PAD_PT + META_RIGHT_OFFSET_BELOW_NAME_PT,
            rightWidth,
        )
        return blockHeight
    }

    /** Returns max(planned 20pt period band, laid-out period line + padding). */
    private fun drawContinuationPeriod(
        document: DaybookDocument,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val style = PdfTextStyle(DaybookLayout.META_FONT_SIZE_PT, fonts.regular)
        val text = "Period: ${document.periodLabel}"
        val widthPt = DaybookLayout.CONTENT_WIDTH_PT - 2 * META_INSET_PT
        val laid = measureTextBlockHeight(text, widthPt, style)
        val bandHeight = maxOf(
            DaybookLayout.CONTINUATION_PERIOD_HEIGHT_PT,
            laid + 2 * META_STACK_TOP_PAD_PT,
        )
        horizontalBottomRule(left, right, top + bandHeight)
        drawTextBlock(
            text, left + META_INSET_PT,
            top + (bandHeight - laid) / 2f,
            widthPt, style,
        )
        return bandHeight
    }

    // -- Table header + entry rows ------------------------------------

    private data class Cell(
        val text: String,
        val x: Float,
        val width: Float,
        val style: PdfTextStyle,
    )

    private fun tableHeaderCells(): List<Cell> {
        val style = PdfTextStyle(DaybookLayout.HEADER_FONT_SIZE_PT, fonts.semibold)
        val end = Layout.Alignment.ALIGN_OPPOSITE
        val moneyWidth = DaybookLayout.MONEY_COLUMN_WIDTH_PT
        return listOf(
            Cell("Date", DaybookLayout.DATE_X_PT, DaybookLayout.DATE_WIDTH_PT, style),
            Cell("Type", DaybookLayout.TYPE_X_PT, DaybookLayout.TYPE_WIDTH_PT, style),
            Cell("Voucher No", DaybookLayout.VOUCHER_X_PT, DaybookLayout.VOUCHER_WIDTH_PT, style),
            Cell("Party", DaybookLayout.PARTY_X_PT, DaybookLayout.PARTY_WIDTH_PT, style),
            Cell(
                "Particulars", DaybookLayout.PARTICULARS_X_PT,
                DaybookLayout.PARTICULARS_WIDTH_PT, style,
            ),
            Cell(
                "Debit (Rs.)", DaybookLayout.DEBIT_RIGHT_X_PT - moneyWidth, moneyWidth,
                style.copy(alignment = end),
            ),
            Cell(
                "Credit (Rs.)", DaybookLayout.CREDIT_RIGHT_X_PT - moneyWidth, moneyWidth,
                style.copy(alignment = end),
            ),
        )
    }

    /** Returns max(planned 20pt header height, tallest laid-out label). */
    private fun drawTableHeader(left: Float, top: Float, right: Float): Float {
        val cells = tableHeaderCells()
        val laidHeights = cells.map { cell -> measureTextBlockHeight(cell.text, cell.width, cell.style) }
        val headerHeight = maxOf(
            DaybookLayout.TABLE_HEADER_HEIGHT_PT,
            laidHeights.maxOrNull() ?: 0f,
        )
        fillRect(left, top, right, top + headerHeight)
        borderRect(left, top, right, top + headerHeight)
        cells.forEachIndexed { index, cell ->
            val laid = laidHeights[index]
            drawTextBlock(cell.text, cell.x, top + (headerHeight - laid) / 2f, cell.width, cell.style)
        }
        return headerHeight
    }

    /**
     * Returns max(planned wrap-counted row height,
     * ROW_MIN_HEIGHT_PT, tallest laid-out cell). Budget=draw: the
     * date cell is laid out at a width that keeps it single-line
     * (never wrapped); every other cell wraps at its planned column
     * width (money cells at the fixed 70pt columns, blank side `-`
     * per web). Particulars are drawn verbatim — `paymentMode` is
     * never appended in the document.
     */
    private fun drawEntryRow(
        entry: DaybookDocumentEntry,
        plannedRowHeightPt: Float,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val end = Layout.Alignment.ALIGN_OPPOSITE
        val body = PdfTextStyle(DaybookLayout.BODY_FONT_SIZE_PT, fonts.regular)
        val bodySemibold = PdfTextStyle(DaybookLayout.BODY_FONT_SIZE_PT, fonts.semibold)
        val money = PdfTextStyle(
            DaybookLayout.MONEY_FONT_SIZE_PT, fonts.regular, alignment = end,
        )
        val moneyWidth = DaybookLayout.MONEY_COLUMN_WIDTH_PT
        val cells = listOf(
            // Date: single-line by contract — the generous width
            // guarantees no realistic label wraps; the row height
            // still advances by max(planned, laidOut) below.
            Cell(
                entry.dateLabel, DaybookLayout.DATE_X_PT,
                DaybookLayout.CREDIT_RIGHT_X_PT - DaybookLayout.DATE_X_PT, body,
            ),
            Cell(entry.voucherType, DaybookLayout.TYPE_X_PT, DaybookLayout.TYPE_WIDTH_PT, bodySemibold),
            Cell(entry.voucherNo, DaybookLayout.VOUCHER_X_PT, DaybookLayout.VOUCHER_WIDTH_PT, bodySemibold),
            Cell(entry.partyName, DaybookLayout.PARTY_X_PT, DaybookLayout.PARTY_WIDTH_PT, body),
            Cell(
                entry.particulars, DaybookLayout.PARTICULARS_X_PT,
                DaybookLayout.PARTICULARS_WIDTH_PT, body,
            ),
            Cell(
                entry.debitPaise?.let { Money(it).formatInr() } ?: "-",
                DaybookLayout.DEBIT_RIGHT_X_PT - moneyWidth, moneyWidth, money,
            ),
            Cell(
                entry.creditPaise?.let { Money(it).formatInr() } ?: "-",
                DaybookLayout.CREDIT_RIGHT_X_PT - moneyWidth, moneyWidth, money,
            ),
        )
        val laidHeights = cells.map { cell -> measureTextBlockHeight(cell.text, cell.width, cell.style) }
        val rowHeight = maxOf(
            plannedRowHeightPt,
            DaybookLayout.ROW_MIN_HEIGHT_PT,
            laidHeights.maxOrNull() ?: 0f,
        )
        horizontalBottomRule(left, right, top + rowHeight)
        // Center each cell by its OWN laid-out height (M13 fix): a
        // wrapped cell sits fully inside the expanded row.
        cells.forEachIndexed { index, cell ->
            val laid = laidHeights[index]
            drawTextBlock(cell.text, cell.x, top + (rowHeight - laid) / 2f, cell.width, cell.style)
        }
        return rowHeight
    }

    // -- Totals block ---------------------------------------------------

    /**
     * Returns max(planned 78pt totals height, laid-out stack +
     * padding): top rule, `Totals for filtered view` heading, then
     * Total Debit / Total Credit / Voucher Count label-amount rows
     * (amounts ₹ Indian-grouped via [Money.formatInr], laid out at
     * the full text width right-aligned so a large total wraps the
     * label instead of clipping — M14 totals precedent). In
     * practice the stack (~60pt) always fits the fixed 78pt box the
     * plan reserved whole on the final page.
     */
    private fun drawTotals(
        document: DaybookDocument,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val innerLeft = left + 6f
        val rowWidth = DaybookLayout.CONTENT_WIDTH_PT - 12f
        horizontalTopRule(left, right, top)
        var y = top + 6f

        val headingStyle = PdfTextStyle(TOTALS_HEADING_FONT_SIZE_PT, fonts.bold)
        val headingLaid = drawTextBlock(
            "Totals for filtered view", innerLeft, y, rowWidth, headingStyle,
        )
        y += maxOf(lineHeightPt(TOTALS_HEADING_FONT_SIZE_PT), headingLaid) + 4f

        fun drawLabelAmountRow(label: String, amountText: String) {
            val labelStyle = PdfTextStyle(DaybookLayout.META_FONT_SIZE_PT, fonts.semibold)
            val amountStyle = PdfTextStyle(
                TOTALS_AMOUNT_FONT_SIZE_PT, fonts.bold,
                alignment = Layout.Alignment.ALIGN_OPPOSITE,
            )
            val amountWidth = measureTextWidth(amountText, amountStyle)
            val labelWidth = (rowWidth - amountWidth).coerceAtLeast(1f)
            val rowHeight = maxOf(
                lineHeightPt(DaybookLayout.META_FONT_SIZE_PT),
                lineHeightPt(TOTALS_AMOUNT_FONT_SIZE_PT),
                measureTextBlockHeight(label, labelWidth, labelStyle),
                measureTextBlockHeight(amountText, rowWidth, amountStyle),
            )
            drawTextBlock(label, innerLeft, y, labelWidth, labelStyle)
            drawTextBlock(amountText, innerLeft, y, rowWidth, amountStyle)
            y += rowHeight + 3f
        }

        drawLabelAmountRow("Total Debit:", Money(document.totals.debitPaise).formatInr())
        drawLabelAmountRow("Total Credit:", Money(document.totals.creditPaise).formatInr())
        drawLabelAmountRow("Voucher Count:", document.totals.voucherCount.toString())
        return maxOf(DaybookLayout.TOTALS_HEIGHT_PT, (y - top) + 3f)
    }

    // -- Footer -----------------------------------------------------------

    /**
     * Footer at the web anchor (daybook-pdf.ts addFooter): rule at
     * pageHeight - margin - 10, `Page n of m` centered beneath it.
     */
    private fun drawFooter(page: DaybookPagePlan, left: Float, right: Float) {
        val ruleY = DaybookLayout.PAGE_HEIGHT_PT - DaybookLayout.MARGIN_PT - 10f
        horizontalRule(left, right, ruleY)
        val style = PdfTextStyle(
            DaybookLayout.HEADER_FONT_SIZE_PT, fonts.regular,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )
        drawTextBlock(
            "Page ${page.pageNumber} of ${page.pageCount}",
            left, ruleY + 3f, DaybookLayout.CONTENT_WIDTH_PT, style,
        )
    }
}
