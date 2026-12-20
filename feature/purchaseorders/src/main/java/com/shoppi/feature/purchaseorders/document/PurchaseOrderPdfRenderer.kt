package com.shoppi.feature.purchaseorders.document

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
import java.io.OutputStream
import kotlin.math.roundToInt

private const val RULE_WIDTH_PT: Float = 0.75f
// A4 page size in points (595.28x841.89 rounded, daybook precedent).
private const val PAGE_WIDTH_POINTS: Int = 595
private const val PAGE_HEIGHT_POINTS: Int = 842

// Renderer-only metric (shared line-height factor: the plan's
// LINE_HEIGHT_PT 10.4 = 8pt x 1.3, M13-M15 renderer precedent).
// Meta geometry constants live in PurchaseOrderLayout (pinned by
// Task 11 so this renderer draws at exactly the widths the plan
// wrap-counts); only the 8pt stack inset, which the plan does
// not count, stays renderer-local (daybook precedent).
private const val LINE_HEIGHT_FACTOR: Float = 1.3f
private const val META_INSET_PT: Float = 8f

private val InkColor: Int = Color.BLACK
private val ShadedRowColor: Int = 0xFFF5F5F5.toInt()

private fun lineHeightPt(fontSizePt: Float): Float = fontSizePt * LINE_HEIGHT_FACTOR

/**
 * PDF renderer (M16 Task 12; cloned from M15 DaybookPdfRenderer
 * adapted from M14 StatementPdfRenderer / M13
 * ReceiptPdfRenderer): draws exactly what the Task 11 plan
 * charged, in web order (`POPrintView.tsx` A4 branch) — title
 * band (`Purchase Order` left, PO number right, one 12pt
 * line), first-page company meta block (name or `SHOPPI`,
 * packed address rows, GSTIN, Phone; Status / Supplier /
 * Created / Expected on the right), the table header repeated
 * per plan (first page inside the dynamic first header,
 * continuation pages repeating it), the line rows, the
 * indivisible single-line full-width totals block (stored
 * header total verbatim) and the whole Notes block on the
 * final page, and the `Printed from Shoppi · {generated}`
 * footer under its rule on every page. No payment state is
 * drawn (web PO print has none). Received quantities and
 * receipts are not in the document (web print parity).
 *
 * Budget=draw (Task 11 contracts): every cell wraps at its
 * planned column width via [StaticLayout]; the totals amount
 * is laid out single-line at full content width (never in the
 * 70pt Line Total column); notes are drawn through
 * [normalizedPurchaseOrderNotes], matching the plan's
 * whitespace-collapsing line count exactly. Never-discard
 * invariant (M13-M15): every block returns max(planned,
 * laidOut) and the cursor advances by it, each table cell
 * centered by its OWN laid-out height; the header cursor is
 * floored at `MARGIN + plan.firstHeaderHeightPt` (daybook
 * fix-wave shape) so a laid-out title/meta can only push
 * content down, never up past the planned rows top. Text goes
 * through [StaticLayout] with Geist typefaces from
 * designsystem resources, so Indic scripts without Geist
 * glyphs fall back to platform fonts.
 */
object PurchaseOrderPdfRenderer {

    /**
     * Writes the requested [pageIndices] of [plan] as an A4 PDF
     * (595x842pt pages) to [output]. Invalid indices are
     * filtered out and never throw (daybook controller ruling)
     * — an all-invalid (or empty) request writes nothing.
     * Never closes [output] (the caller owns the stream); the
     * [PdfDocument] is closed in `finally`. Cancellation is
     * checked between pages.
     */
    fun writePdfTo(
        context: Context,
        document: PurchaseOrderDocument,
        plan: PurchaseOrderPlan,
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
    ) {
        val validIndices = pageIndices.filter { it in plan.pages.indices }
        if (validIndices.isEmpty()) return
        val fonts = PurchaseOrderFonts(context)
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
                    PurchaseOrderPageDrawer(page.canvas, fonts)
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
 * never silently degrade to a default typeface in printed
 * output.
 */
private class PurchaseOrderFonts(context: Context) {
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

private class PurchaseOrderPageDrawer(
    private val canvas: Canvas,
    private val fonts: PurchaseOrderFonts,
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

    fun drawPage(document: PurchaseOrderDocument, plan: PurchaseOrderPlan, page: PurchaseOrderPagePlan) {
        canvas.drawColor(Color.WHITE)
        val left = PurchaseOrderLayout.MARGIN_PT
        val right = left + PurchaseOrderLayout.CONTENT_WIDTH_PT
        var y = PurchaseOrderLayout.MARGIN_PT
        // Never-discard-laid-out-height invariant: every block
        // below returns max(allottedHeight, laidOutHeight) and
        // the cursor advances by it.
        y += drawTitleBand(document, left, y, right)
        if (page.isFirst) {
            // Dynamic planned meta from the plan's first header
            // (= TITLE + meta + TABLE_HEADER): the meta block
            // is allotted at least this height, never a fixed
            // 68pt.
            val plannedMetaHeightPt = maxOf(
                PurchaseOrderLayout.META_HEIGHT_PT,
                (plan.firstHeaderHeightPt -
                    PurchaseOrderLayout.TITLE_HEIGHT_PT -
                    PurchaseOrderLayout.TABLE_HEADER_HEIGHT_PT).toFloat(),
            )
            y += drawMetaBlock(document, left, y, right, plannedMetaHeightPt)
        }
        // Planned header heights verbatim: the table header
        // starts no higher than the plan's rows top minus the
        // header band. The first page consumes the plan's
        // dynamic first header (rows top = MARGIN +
        // firstHeaderHeightPt, baseline 148); a laid-out
        // title/meta taller than planned still wins via the
        // max() cursor floor (never-discard retained).
        val plannedHeaderTopPt = if (page.isFirst) {
            PurchaseOrderLayout.MARGIN_PT + plan.firstHeaderHeightPt.toFloat()
        } else {
            PurchaseOrderLayout.CONTINUATION_ROWS_TOP_PT
        } - PurchaseOrderLayout.TABLE_HEADER_HEIGHT_PT
        y = maxOf(y, plannedHeaderTopPt)
        // The table header repeats on every page (spec Dv12):
        // first page inside the dynamic first header,
        // continuation pages at CONTINUATION_ROWS_TOP_PT.
        y += drawTableHeader(left, y, right)
        page.lineIndexes.forEachIndexed { position, index ->
            y += drawLineRow(
                line = document.lines[index],
                plannedRowHeightPt = page.lineRowHeightsPt.getOrElse(position) {
                    PurchaseOrderLayout.ROW_MIN_HEIGHT_PT
                },
                left = left,
                top = y,
                right = right,
            )
        }
        if (page.showsTotal) {
            y += drawTotals(document, plan.totalsHeightPt, left, y, right)
            y += drawNotes(document, plan.notesHeightPt, left, y, right)
        }
        drawFooter(document, left, right)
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

    // -- Title + meta ---------------------------------------------------

    /**
     * Returns max(planned 24pt band, laid-out title line). The
     * band carries exactly one 12pt line (Task 11 header-field
     * contract): `Purchase Order` left, the PO number right,
     * both single-line at full content width — never
     * wrap-counted (builder poNumbers are `PO/<digits>`).
     */
    private fun drawTitleBand(
        document: PurchaseOrderDocument,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val style = PdfTextStyle(
            PurchaseOrderLayout.TITLE_FONT_SIZE_PT,
            fonts.bold,
        )
        val laid = measureTextBlockHeight(
            "Purchase Order", PurchaseOrderLayout.CONTENT_WIDTH_PT, style,
        )
        val bandHeight = maxOf(PurchaseOrderLayout.TITLE_HEIGHT_PT, laid)
        borderRect(left, top, right, top + bandHeight)
        drawTextBlock(
            "Purchase Order", left, top + (bandHeight - laid) / 2f,
            PurchaseOrderLayout.CONTENT_WIDTH_PT, style,
        )
        val rightStyle = style.copy(alignment = Layout.Alignment.ALIGN_OPPOSITE)
        drawTextBlock(
            document.poNumber, left, top + (bandHeight - laid) / 2f,
            PurchaseOrderLayout.CONTENT_WIDTH_PT, rightStyle,
        )
        return bandHeight
    }

    /**
     * Returns max(planned dynamic meta band, 68pt baseline,
     * laid-out left/right stacks). Left column: company name
     * or `SHOPPI` fallback at 10pt bold, packed address rows
     * at 8pt, `GSTIN: …`, `Phone: …`. Right column one
     * name-line lower: `Status: …` semibold, `Supplier: …`,
     * `Created: …`, `Expected: …` (when present) at 8pt — the
     * exact strings the plan wrap-counts
     * ([PurchaseOrderLayoutPlan] metaHeightPt), at the exact
     * pinned widths ([PurchaseOrderLayout] meta geometry).
     * [plannedMetaHeightPt] is the plan's wrap-counted meta
     * carried in firstHeaderHeightPt, so the block is
     * allotted exactly the height pagination budgeted;
     * wider/laid-out stacks still win.
     */
    private fun drawMetaBlock(
        document: PurchaseOrderDocument,
        left: Float,
        top: Float,
        right: Float,
        plannedMetaHeightPt: Float,
    ): Float {
        val nameStyle = PdfTextStyle(PurchaseOrderLayout.COMPANY_NAME_FONT_SIZE_PT, fonts.bold)
        val metaStyle = PdfTextStyle(PurchaseOrderLayout.META_FONT_SIZE_PT, fonts.regular)
        val gstinStyle = PdfTextStyle(PurchaseOrderLayout.META_FONT_SIZE_PT, fonts.semibold)
        val statusStyle = PdfTextStyle(PurchaseOrderLayout.META_FONT_SIZE_PT, fonts.semibold)
        val leftSegments = mutableListOf<Pair<String, PdfTextStyle>>()
        leftSegments += (document.companyName.ifBlank { "SHOPPI" }) to nameStyle
        document.companyAddressRows.forEach { row -> leftSegments += row to metaStyle }
        document.companyGstin?.let { gstin ->
            leftSegments += "GSTIN: $gstin" to gstinStyle
        }
        document.companyPhone?.let { phone ->
            leftSegments += "Phone: $phone" to metaStyle
        }
        val rightX = PurchaseOrderLayout.PAGE_WIDTH_PT / 2f + META_INSET_PT
        val rightWidth = PurchaseOrderLayout.META_RIGHT_WIDTH_PT
        val rightSegments = mutableListOf<Pair<String, PdfTextStyle>>()
        rightSegments += "Status: ${document.statusLabel}" to statusStyle
        rightSegments += "Supplier: ${document.supplierName}" to metaStyle
        rightSegments += "Created: ${document.createdDisplay}" to metaStyle
        document.expectedDisplay?.let { expected ->
            rightSegments += "Expected: $expected" to metaStyle
        }
        val leftStack = stackHeight(leftSegments, PurchaseOrderLayout.META_LEFT_WIDTH_PT)
        val rightStack = stackHeight(rightSegments, rightWidth)
        val blockHeight = maxOf(
            plannedMetaHeightPt,
            PurchaseOrderLayout.META_HEIGHT_PT,
            PurchaseOrderLayout.META_STACK_PAD_PT +
                maxOf(
                    leftStack,
                    rightStack + PurchaseOrderLayout.META_RIGHT_OFFSET_BELOW_NAME_PT,
                ) +
                PurchaseOrderLayout.META_STACK_PAD_PT,
        )
        horizontalBottomRule(left, right, top + blockHeight)
        drawStack(
            leftSegments, left + META_INSET_PT, top + PurchaseOrderLayout.META_STACK_PAD_PT,
            PurchaseOrderLayout.META_LEFT_WIDTH_PT,
        )
        drawStack(
            rightSegments, rightX,
            top + PurchaseOrderLayout.META_STACK_PAD_PT +
                PurchaseOrderLayout.META_RIGHT_OFFSET_BELOW_NAME_PT,
            rightWidth,
        )
        return blockHeight
    }

    // -- Table header + line rows ------------------------------------

    private data class Cell(
        val text: String,
        val x: Float,
        val width: Float,
        val style: PdfTextStyle,
    )

    private fun tableHeaderCells(): List<Cell> {
        val style = PdfTextStyle(PurchaseOrderLayout.HEADER_FONT_SIZE_PT, fonts.semibold)
        val end = Layout.Alignment.ALIGN_OPPOSITE
        return listOf(
            Cell("Item", PurchaseOrderLayout.ITEM_X_PT, PurchaseOrderLayout.ITEM_WIDTH_PT, style),
            Cell(
                "SKU / Model", PurchaseOrderLayout.SKU_MODEL_X_PT,
                PurchaseOrderLayout.SKU_MODEL_WIDTH_PT, style,
            ),
            Cell(
                "Qty Ordered", PurchaseOrderLayout.QTY_X_PT,
                PurchaseOrderLayout.QTY_WIDTH_PT, style.copy(alignment = end),
            ),
            Cell(
                "Unit Cost", PurchaseOrderLayout.UNIT_COST_X_PT,
                PurchaseOrderLayout.UNIT_COST_WIDTH_PT, style.copy(alignment = end),
            ),
            Cell(
                "Line Total", PurchaseOrderLayout.LINE_TOTAL_X_PT,
                PurchaseOrderLayout.LINE_TOTAL_WIDTH_PT, style.copy(alignment = end),
            ),
        )
    }

    /** Returns max(planned 20pt header height, tallest laid-out label). */
    private fun drawTableHeader(left: Float, top: Float, right: Float): Float {
        val cells = tableHeaderCells()
        val laidHeights = cells.map { cell -> measureTextBlockHeight(cell.text, cell.width, cell.style) }
        val headerHeight = maxOf(
            PurchaseOrderLayout.TABLE_HEADER_HEIGHT_PT,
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
     * ROW_MIN_HEIGHT_PT, tallest laid-out cell). Every cell
     * wraps at its planned column width (qty/money
     * right-aligned; display strings verbatim from the
     * builder — stored paise, trimmed milli quantity).
     */
    private fun drawLineRow(
        line: POPrintLine,
        plannedRowHeightPt: Float,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val end = Layout.Alignment.ALIGN_OPPOSITE
        val body = PdfTextStyle(PurchaseOrderLayout.BODY_FONT_SIZE_PT, fonts.regular)
        val money = PdfTextStyle(
            PurchaseOrderLayout.MONEY_FONT_SIZE_PT, fonts.regular, alignment = end,
        )
        val cells = listOf(
            Cell(line.itemName, PurchaseOrderLayout.ITEM_X_PT, PurchaseOrderLayout.ITEM_WIDTH_PT, body),
            Cell(
                line.skuOrModel, PurchaseOrderLayout.SKU_MODEL_X_PT,
                PurchaseOrderLayout.SKU_MODEL_WIDTH_PT, body,
            ),
            Cell(
                line.quantityOrderedDisplay, PurchaseOrderLayout.QTY_X_PT,
                PurchaseOrderLayout.QTY_WIDTH_PT, money,
            ),
            Cell(
                line.unitCostDisplay, PurchaseOrderLayout.UNIT_COST_X_PT,
                PurchaseOrderLayout.UNIT_COST_WIDTH_PT, money,
            ),
            Cell(
                line.lineTotalDisplay, PurchaseOrderLayout.LINE_TOTAL_X_PT,
                PurchaseOrderLayout.LINE_TOTAL_WIDTH_PT, money,
            ),
        )
        val laidHeights = cells.map { cell -> measureTextBlockHeight(cell.text, cell.width, cell.style) }
        val rowHeight = maxOf(
            plannedRowHeightPt,
            PurchaseOrderLayout.ROW_MIN_HEIGHT_PT,
            laidHeights.maxOrNull() ?: 0f,
        )
        horizontalBottomRule(left, right, top + rowHeight)
        // Center each cell by its OWN laid-out height (M13 fix):
        // a wrapped cell sits fully inside the expanded row.
        cells.forEachIndexed { index, cell ->
            val laid = laidHeights[index]
            drawTextBlock(cell.text, cell.x, top + (rowHeight - laid) / 2f, cell.width, cell.style)
        }
        return rowHeight
    }

    // -- Totals + notes blocks -----------------------------------------

    /**
     * Returns max(planned totals height, laid-out single line +
     * named pads). Single-line full-width contract (Task 11):
     * top rule, then `Total` left and the stored header amount
     * right-aligned at the content edge on ONE money line
     * within [PurchaseOrderLayout.TOTALS_RULE_HEIGHT_PT] +
     * [PurchaseOrderLayout.TOTALS_TOP_PAD_PT] + one 10.4pt line
     * + [PurchaseOrderLayout.TOTALS_BOTTOM_PAD_PT] = the
     * planned 26pt [plannedTotalsHeightPt] — never inside the
     * 70pt Line Total column, so a crore total fits one line
     * by construction (cap 109 chars at full width).
     */
    private fun drawTotals(
        document: PurchaseOrderDocument,
        plannedTotalsHeightPt: Float,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        horizontalTopRule(left, right, top)
        val labelStyle = PdfTextStyle(PurchaseOrderLayout.MONEY_FONT_SIZE_PT, fonts.semibold)
        val amountStyle = PdfTextStyle(
            PurchaseOrderLayout.MONEY_FONT_SIZE_PT, fonts.bold,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val lineTop = top +
            PurchaseOrderLayout.TOTALS_RULE_HEIGHT_PT +
            PurchaseOrderLayout.TOTALS_TOP_PAD_PT
        val laidLabel = drawTextBlock(
            "Total", left, lineTop, PurchaseOrderLayout.CONTENT_WIDTH_PT, labelStyle,
        )
        val laidAmount = drawTextBlock(
            document.totalDisplay, left, lineTop,
            PurchaseOrderLayout.CONTENT_WIDTH_PT, amountStyle,
        )
        val laid = PurchaseOrderLayout.TOTALS_RULE_HEIGHT_PT +
            PurchaseOrderLayout.TOTALS_TOP_PAD_PT +
            maxOf(
                lineHeightPt(PurchaseOrderLayout.MONEY_FONT_SIZE_PT),
                laidLabel,
                laidAmount,
            ) +
            PurchaseOrderLayout.TOTALS_BOTTOM_PAD_PT
        return maxOf(plannedTotalsHeightPt, laid)
    }

    /**
     * Returns max(planned notes height, laid-out block) — 0
     * when notes are absent/blank. Drawn whole on the final
     * page under the totals (Task 11 contract):
     * [PurchaseOrderLayout.NOTES_BLOCK_PAD_PT] above, the
     * `Notes` label line, the normalized body
     * ([normalizedPurchaseOrderNotes]) wrap-counted at 8pt
     * over the full content width, pad below. Normalization
     * makes the drawn line count identical to the plan's
     * whitespace-collapsing count ([plannedNotesHeightPt]).
     */
    private fun drawNotes(
        document: PurchaseOrderDocument,
        plannedNotesHeightPt: Float,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val notes = normalizedPurchaseOrderNotes(document.notes) ?: return 0f
        val labelStyle = PdfTextStyle(PurchaseOrderLayout.NOTES_FONT_SIZE_PT, fonts.semibold)
        val bodyStyle = PdfTextStyle(PurchaseOrderLayout.NOTES_FONT_SIZE_PT, fonts.regular)
        val widthPt = PurchaseOrderLayout.NOTES_WIDTH_PT
        val padPt = PurchaseOrderLayout.NOTES_BLOCK_PAD_PT
        val laidLabel = measureTextBlockHeight("Notes", widthPt, labelStyle)
        val laidBody = measureTextBlockHeight(notes, widthPt, bodyStyle)
        drawTextBlock("Notes", left, top + padPt, widthPt, labelStyle)
        drawTextBlock(
            notes, left,
            top + padPt + maxOf(lineHeightPt(labelStyle.sizePt), laidLabel),
            widthPt, bodyStyle,
        )
        val laid = padPt +
            maxOf(lineHeightPt(labelStyle.sizePt), laidLabel) +
            maxOf(lineHeightPt(bodyStyle.sizePt), laidBody) +
            padPt
        return maxOf(plannedNotesHeightPt, laid)
    }

    // -- Footer -----------------------------------------------------------

    /**
     * Footer at the fixed daybook anchor (daybook-pdf.ts
     * addFooter): rule at pageHeight - margin - 10,
     * `Printed from Shoppi · {generated}` centered beneath it
     * on every page (web `POPrintView.tsx:151-153` content).
     */
    private fun drawFooter(document: PurchaseOrderDocument, left: Float, right: Float) {
        val ruleY = PurchaseOrderLayout.PAGE_HEIGHT_PT - PurchaseOrderLayout.MARGIN_PT - 10f
        horizontalRule(left, right, ruleY)
        val style = PdfTextStyle(
            PurchaseOrderLayout.HEADER_FONT_SIZE_PT, fonts.regular,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )
        drawTextBlock(
            "Printed from Shoppi · ${document.generatedDisplay}",
            left, ruleY + 3f, PurchaseOrderLayout.CONTENT_WIDTH_PT, style,
        )
    }
}
