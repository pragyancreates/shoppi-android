package com.shoppi.feature.ledgers.document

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
import kotlin.math.roundToInt

private const val RULE_WIDTH_PT: Float = 0.75f
// A4 page size in points (595.28x841.89 rounded, M12 invoice precedent).
private const val PAGE_WIDTH_POINTS: Int = 595
private const val PAGE_HEIGHT_POINTS: Int = 842

private val InkColor: Int = Color.BLACK
private val ShadedRowColor: Int = 0xFFF5F5F5.toInt()

private fun lineHeightPt(fontSizePt: Float): Float =
    fontSizePt * StatementLayout.LINE_HEIGHT_FACTOR

/**
 * PDF renderer (M14 Task 8, spec section 8/Dv10; adapted from M13
 * ReceiptPdfRenderer): draws exactly what the Task 7 plan charged,
 * in sheet order — title band, first header (company letterhead +
 * As-of, then the customer "To" block) or continuation band,
 * opening strip (only when planned), invoices table with its
 * header repeated per plan, payments section with its header
 * charged per plan, the indivisible totals block, and the footer
 * (company contact on its own line above the two footer sentences,
 * then `Page n of m`) on every page. Row-text builders
 * ([statementDateLabel], [statementAsOfText],
 * [statementCompanyContact], [statementCustomerMeta],
 * [statementOpeningLabel], [statementTotalsWordsText]) are reused
 * from the plan file so PDF and sheet can never drift on strings;
 * money is ₹ Indian-grouped via [Money.formatInr].
 *
 * Never-discard invariant (M13 precedent): the cursor advances by
 * max(planned, laidOut) at every block — the planned heights come
 * from the [StatementPagePlan] (header, opening, each wrap-counted
 * row, totals) and laid-out heights from [StaticLayout] at the
 * planned column widths, so a money cell wider than its column
 * (e.g. ₹1cr+ in the 70pt Total column) wraps and expands its row
 * instead of clipping or overprinting. Text goes through
 * [StaticLayout] with Geist typefaces from designsystem resources,
 * so Indic scripts without Geist glyphs fall back to platform
 * fonts.
 */
object StatementPdfRenderer {

    /**
     * Writes the requested [pageIndices] of [plan] as an A4 PDF
     * (595x842pt pages) to [output]. Never closes [output] (the
     * caller owns the stream); the [PdfDocument] is closed in
     * `finally`. Cancellation is checked between pages.
     */
    fun writePdfTo(
        context: Context,
        document: StatementDocument,
        plan: List<StatementPagePlan>,
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
    ) {
        require(pageIndices.isNotEmpty()) { "At least one statement page is required." }
        require(pageIndices.all { it in plan.indices }) {
            "Requested statement page out of range."
        }
        val fonts = StatementFonts(context)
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
                    StatementPageDrawer(page.canvas, fonts).drawPage(document, plan[index])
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
private class StatementFonts(context: Context) {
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

private class StatementPageDrawer(
    private val canvas: Canvas,
    private val fonts: StatementFonts,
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

    fun drawPage(document: StatementDocument, page: StatementPagePlan) {
        canvas.drawColor(Color.WHITE)
        val left = StatementLayout.MARGIN_PT
        val right = left + StatementLayout.CONTENT_WIDTH_PT
        val innerLeft = left + StatementLayout.INNER_PADDING_PT
        val innerRight = right - StatementLayout.RIGHT_INSET_PT
        var y = StatementLayout.MARGIN_PT
        // Never-discard-laid-out-height invariant: every block below
        // returns max(allottedHeight, laidOutHeight) and the cursor
        // advances by it.
        y += drawTitleBand(page, left, y, right)
        if (page.isFirst) {
            y += drawFirstHeader(document, page, left, y, right, innerLeft, innerRight)
        } else {
            y += drawContinuationBand(document, page, left, y, right, innerLeft, innerRight)
        }
        if (page.showsOpening && document.opening != null) {
            y += drawOpeningStrip(
                document.opening, page, left, y, right, innerLeft, innerRight,
            )
        }
        if (page.showsInvoicesHeader) {
            y += drawInvoiceHeader(left, y, right, innerLeft, innerRight)
            page.invoiceIndexes.forEachIndexed { position, index ->
                y += drawInvoiceRow(
                    invoice = document.invoices[index],
                    plannedRowHeightPt = page.invoiceRowHeightsPt.getOrElse(position) {
                        StatementLayout.ROW_HEIGHT_PT
                    },
                    left = left,
                    top = y,
                    right = right,
                    innerLeft = innerLeft,
                    innerRight = innerRight,
                )
            }
        }
        if (page.showsPaymentsHeader) {
            y += drawPaymentsHeader(innerLeft, y)
            page.paymentIndexes.forEachIndexed { position, index ->
                y += drawPaymentRow(
                    payment = document.payments[index],
                    plannedRowHeightPt = page.paymentRowHeightsPt.getOrElse(position) {
                        StatementLayout.ROW_HEIGHT_PT
                    },
                    left = left,
                    top = y,
                    right = right,
                    innerLeft = innerLeft,
                    innerRight = innerRight,
                )
            }
        }
        if (page.showsTotals) {
            y += drawTotalsBlock(document, page, left, y, right, innerLeft)
        }
        drawFooter(document, page, left, right, innerLeft)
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
        layout.lineCount * style.sizePt * StatementLayout.LINE_HEIGHT_FACTOR

    private fun buildLayout(text: String, widthPt: Float, style: PdfTextStyle): StaticLayout {
        val widthPx = widthPt.roundToInt().coerceAtLeast(1)
        val paint = textPaint(style)
        val metrics = paint.fontMetrics
        val extra = style.sizePt * StatementLayout.LINE_HEIGHT_FACTOR -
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

    // -- Title + headers ----------------------------------------------

    /** Returns max(planned 24pt band, laid-out title line). */
    private fun drawTitleBand(
        page: StatementPagePlan,
        left: Float,
        top: Float,
        right: Float,
    ): Float {
        val title = if (page.isFirst) {
            "STATEMENT OF ACCOUNT"
        } else {
            "STATEMENT OF ACCOUNT (CONTINUED)"
        }
        val style = PdfTextStyle(
            StatementLayout.TITLE_FONT_SIZE_PT,
            fonts.bold,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )
        val laid = measureTextBlockHeight(title, StatementLayout.CONTENT_WIDTH_PT, style)
        val bandHeight = maxOf(StatementLayout.TITLE_HEIGHT_PT, laid)
        borderRect(left, top, right, top + bandHeight)
        drawTextBlock(
            title, left, top + (bandHeight - laid) / 2f,
            StatementLayout.CONTENT_WIDTH_PT, style,
        )
        return bandHeight
    }

    /**
     * Returns max(planned header below the title, laid-out company
     * block + gap + customer block). The plan's computed first
     * header (`page.headerHeightPt` minus the title band) is the
     * planned height; company/customer sub-stacks lay out inside it
     * and expand it when they wrap past the plan's wrap model.
     */
    private fun drawFirstHeader(
        document: StatementDocument,
        page: StatementPagePlan,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val pad = StatementLayout.BLOCK_VERTICAL_PADDING_PT
        val companyNameStyle = PdfTextStyle(StatementLayout.COMPANY_NAME_FONT_SIZE_PT, fonts.bold)
        val companyTextStyle = PdfTextStyle(StatementLayout.COMPANY_TEXT_FONT_SIZE_PT, fonts.regular)
        val companyGstinStyle =
            PdfTextStyle(StatementLayout.COMPANY_TEXT_FONT_SIZE_PT, fonts.semibold)
        val asOfStyle = PdfTextStyle(
            StatementLayout.AS_OF_FONT_SIZE_PT, fonts.semibold,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val companySegments = mutableListOf<Pair<String, PdfTextStyle>>()
        if (document.company.name.isNotBlank()) {
            companySegments += document.company.name to companyNameStyle
        }
        document.company.addressLines.forEach { row -> companySegments += row to companyTextStyle }
        document.company.gstin?.let { gstin ->
            companySegments += "GSTIN: $gstin" to companyGstinStyle
        }
        val contact = statementCompanyContact(document)
        if (contact.isNotEmpty()) {
            companySegments += contact to companyTextStyle
        }
        val companyLaid = maxOf(
            stackHeight(companySegments, StatementLayout.COMPANY_COLUMN_WIDTH_PT),
            maxOf(
                lineHeightPt(StatementLayout.AS_OF_FONT_SIZE_PT),
                measureTextBlockHeight(
                    statementAsOfText(document),
                    StatementLayout.AS_OF_COLUMN_WIDTH_PT, asOfStyle,
                ),
            ),
        ) + 2 * pad

        val customerSegments = mutableListOf<Pair<String, PdfTextStyle>>()
        if (document.customer.name.isNotBlank()) {
            customerSegments += "To: ${document.customer.name}" to PdfTextStyle(
                StatementLayout.CUSTOMER_NAME_FONT_SIZE_PT, fonts.bold,
            )
        }
        val joinedAddress = document.customer.addressLines.joinToString(", ")
        if (joinedAddress.isNotEmpty()) {
            customerSegments += joinedAddress to PdfTextStyle(
                StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT, fonts.regular,
            )
        }
        document.customer.phone?.let { phone ->
            customerSegments += "Phone: $phone" to PdfTextStyle(
                StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT, fonts.regular,
            )
        }
        val meta = statementCustomerMeta(document)
        if (meta.isNotEmpty()) {
            customerSegments += meta to PdfTextStyle(
                StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT, fonts.regular,
            )
        }
        val customerLaid = stackHeight(customerSegments, StatementLayout.CUSTOMER_COLUMN_WIDTH_PT)
        val laidTotal = companyLaid + StatementLayout.HEADER_SECTION_GAP_PT + customerLaid
        val plannedBelowTitle = (page.headerHeightPt - StatementLayout.TITLE_HEIGHT_PT)
            .coerceAtLeast(0f)
        val blockHeight = maxOf(plannedBelowTitle, laidTotal)
        horizontalBottomRule(left, right, top + blockHeight)
        drawStack(companySegments, innerLeft, top + pad, StatementLayout.COMPANY_COLUMN_WIDTH_PT)
        drawTextBlock(
            statementAsOfText(document),
            innerRight - StatementLayout.AS_OF_COLUMN_WIDTH_PT, top + pad,
            StatementLayout.AS_OF_COLUMN_WIDTH_PT, asOfStyle,
        )
        drawStack(
            customerSegments,
            innerLeft, top + companyLaid + StatementLayout.HEADER_SECTION_GAP_PT,
            StatementLayout.CUSTOMER_COLUMN_WIDTH_PT,
        )
        return blockHeight
    }

    /** Returns max(planned continuation band, laid-out name/As-of + padding). */
    private fun drawContinuationBand(
        document: StatementDocument,
        page: StatementPagePlan,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val pad = StatementLayout.BLOCK_VERTICAL_PADDING_PT
        val nameStyle = PdfTextStyle(StatementLayout.CONTINUATION_NAME_FONT_SIZE_PT, fonts.bold)
        val asOfStyle = PdfTextStyle(
            StatementLayout.AS_OF_FONT_SIZE_PT, fonts.regular,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val nameLaid = measureTextBlockHeight(
            document.customer.name, StatementLayout.CONTINUATION_NAME_WIDTH_PT, nameStyle,
        )
        val asOfLaid = measureTextBlockHeight(
            statementAsOfText(document), StatementLayout.CONTINUATION_AS_OF_WIDTH_PT, asOfStyle,
        )
        val laid = maxOf(nameLaid, asOfLaid)
        val plannedBelowTitle = (page.headerHeightPt - StatementLayout.TITLE_HEIGHT_PT)
            .coerceAtLeast(0f)
        val bandHeight = maxOf(
            StatementLayout.CONTINUATION_HEADER_HEIGHT_PT,
            plannedBelowTitle,
            laid + 2 * pad,
        )
        horizontalBottomRule(left, right, top + bandHeight)
        val textTop = top + (bandHeight - laid) / 2f
        drawTextBlock(
            document.customer.name, innerLeft, textTop,
            StatementLayout.CONTINUATION_NAME_WIDTH_PT, nameStyle,
        )
        drawTextBlock(
            statementAsOfText(document),
            innerRight - StatementLayout.CONTINUATION_AS_OF_WIDTH_PT, textTop,
            StatementLayout.CONTINUATION_AS_OF_WIDTH_PT, asOfStyle,
        )
        return bandHeight
    }

    // -- Opening strip --------------------------------------------------

    /** Returns max(planned opening height, laid-out label/note stack + padding). */
    private fun drawOpeningStrip(
        opening: StatementOpeningRow,
        page: StatementPagePlan,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val pad = StatementLayout.BLOCK_VERTICAL_PADDING_PT
        val labelStyle = PdfTextStyle(StatementLayout.OPENING_LABEL_FONT_SIZE_PT, fonts.semibold)
        val noteStyle = PdfTextStyle(StatementLayout.OPENING_NOTE_FONT_SIZE_PT, fonts.regular)
        val amountStyle = labelStyle.copy(alignment = Layout.Alignment.ALIGN_OPPOSITE)
        val amountText = Money(opening.amountPaise).formatInr()
        val amountLaid = measureTextBlockHeight(
            amountText, StatementLayout.OPENING_AMOUNT_WIDTH_PT, amountStyle,
        )
        val textSegments = mutableListOf<Pair<String, PdfTextStyle>>(
            statementOpeningLabel(opening) to labelStyle,
        )
        opening.note?.let { note -> textSegments += note to noteStyle }
        val textStack = stackHeight(textSegments, StatementLayout.OPENING_TEXT_WIDTH_PT)
        val laidHeight = maxOf(
            textStack,
            maxOf(lineHeightPt(StatementLayout.OPENING_LABEL_FONT_SIZE_PT), amountLaid),
        ) + 2 * pad
        val stripHeight = maxOf(page.openingHeightPt, StatementLayout.OPENING_HEIGHT_PT, laidHeight)
        fillRect(left, top, right, top + stripHeight)
        borderRect(left, top, right, top + stripHeight)
        // Sheet parity: label/note column and amount are each
        // vertically centered in the strip.
        drawStack(
            textSegments, innerLeft, top + (stripHeight - textStack) / 2f,
            StatementLayout.OPENING_TEXT_WIDTH_PT,
        )
        val amountHeight = maxOf(lineHeightPt(StatementLayout.OPENING_LABEL_FONT_SIZE_PT), amountLaid)
        drawTextBlock(
            amountText,
            innerRight - StatementLayout.OPENING_AMOUNT_WIDTH_PT,
            top + (stripHeight - amountHeight) / 2f,
            StatementLayout.OPENING_AMOUNT_WIDTH_PT, amountStyle,
        )
        return stripHeight
    }

    // -- Invoices table -------------------------------------------------

    /** Returns max(planned 18pt header height, tallest laid-out label). */
    private fun drawInvoiceHeader(
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val end = Layout.Alignment.ALIGN_OPPOSITE
        val style = PdfTextStyle(StatementLayout.TABLE_HEADER_FONT_SIZE_PT, fonts.semibold)
        val cells = listOf(
            Triple("Date", innerLeft, StatementLayout.INVOICE_DATE_WIDTH_PT),
            Triple(
                "Invoice No", innerLeft + StatementLayout.INVOICE_DATE_WIDTH_PT,
                StatementLayout.INVOICE_NO_WIDTH_PT,
            ),
            Triple(
                "Invoice Total",
                innerLeft + StatementLayout.INVOICE_DATE_WIDTH_PT +
                    StatementLayout.INVOICE_NO_WIDTH_PT,
                StatementLayout.INVOICE_TOTAL_WIDTH_PT,
            ),
            Triple(
                "Paid",
                innerLeft + StatementLayout.INVOICE_DATE_WIDTH_PT +
                    StatementLayout.INVOICE_NO_WIDTH_PT +
                    StatementLayout.INVOICE_TOTAL_WIDTH_PT,
                StatementLayout.INVOICE_PAID_WIDTH_PT,
            ),
            Triple(
                "Balance Due",
                innerLeft + StatementLayout.INVOICE_DATE_WIDTH_PT +
                    StatementLayout.INVOICE_NO_WIDTH_PT +
                    StatementLayout.INVOICE_TOTAL_WIDTH_PT +
                    StatementLayout.INVOICE_PAID_WIDTH_PT,
                StatementLayout.INVOICE_BALANCE_WIDTH_PT,
            ),
        )
        val alignments = listOf(
            Layout.Alignment.ALIGN_NORMAL, Layout.Alignment.ALIGN_NORMAL, end, end, end,
        )
        val laidHeights = cells.mapIndexed { index, (_, _, width) ->
            measureTextBlockHeight(cells[index].first, width, style.copy(alignment = alignments[index]))
        }
        val headerHeight = maxOf(
            StatementLayout.TABLE_HEADER_HEIGHT_PT,
            laidHeights.maxOrNull() ?: 0f,
        )
        fillRect(left, top, right, top + headerHeight)
        borderRect(left, top, right, top + headerHeight)
        cells.forEachIndexed { index, (text, x, width) ->
            val cellStyle = style.copy(alignment = alignments[index])
            val laid = laidHeights[index]
            drawTextBlock(text, x, top + (headerHeight - laid) / 2f, width, cellStyle)
        }
        return headerHeight
    }

    /**
     * Returns max(planned wrap-counted row height, ROW_HEIGHT_PT,
     * tallest laid-out cell at its column width). Laying money out
     * at its own column width (70pt for Total) is the never-discard
     * ruling: a ≥₹1cr amount wraps to two lines and expands the row
     * instead of clipping at one line.
     */
    private fun drawInvoiceRow(
        invoice: StatementInvoiceRow,
        plannedRowHeightPt: Float,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val end = Layout.Alignment.ALIGN_OPPOSITE
        val normal = PdfTextStyle(StatementLayout.TABLE_FONT_SIZE_PT, fonts.regular)
        val semibold = PdfTextStyle(StatementLayout.TABLE_FONT_SIZE_PT, fonts.semibold)
        data class Cell(val text: String, val x: Float, val width: Float, val style: PdfTextStyle)

        val dateX = innerLeft
        val invoiceNoX = dateX + StatementLayout.INVOICE_DATE_WIDTH_PT
        val totalX = invoiceNoX + StatementLayout.INVOICE_NO_WIDTH_PT
        val paidX = totalX + StatementLayout.INVOICE_TOTAL_WIDTH_PT
        val balanceX = paidX + StatementLayout.INVOICE_PAID_WIDTH_PT
        val cells = listOf(
            Cell(statementDateLabel(invoice.dateIso), dateX, StatementLayout.INVOICE_DATE_WIDTH_PT, normal),
            Cell(invoice.invoiceNo, invoiceNoX, StatementLayout.INVOICE_NO_WIDTH_PT, semibold),
            Cell(
                Money(invoice.totalPaise).formatInr(), totalX,
                StatementLayout.INVOICE_TOTAL_WIDTH_PT, normal.copy(alignment = end),
            ),
            Cell(
                Money(invoice.paidPaise).formatInr(), paidX,
                StatementLayout.INVOICE_PAID_WIDTH_PT, normal.copy(alignment = end),
            ),
            Cell(
                Money(invoice.duePaise).formatInr(), balanceX,
                StatementLayout.INVOICE_BALANCE_WIDTH_PT, semibold.copy(alignment = end),
            ),
        )
        val laidHeights = cells.map { cell -> measureTextBlockHeight(cell.text, cell.width, cell.style) }
        val rowHeight = maxOf(
            plannedRowHeightPt,
            StatementLayout.ROW_HEIGHT_PT,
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

    // -- Payments section -----------------------------------------------

    /** Returns max(planned 20pt header height, tallest laid-out label). */
    private fun drawPaymentsHeader(innerLeft: Float, top: Float): Float {
        val rowWidth = StatementLayout.TOTALS_TEXT_WIDTH_PT
        val leftStyle = PdfTextStyle(StatementLayout.PAYMENTS_HEADER_FONT_SIZE_PT, fonts.bold)
        val captionStyle = PdfTextStyle(
            StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT, fonts.regular,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val captionWidth = measureTextWidth(STATEMENT_PAYMENTS_CAPTION, captionStyle)
        val leftWidth = (rowWidth - captionWidth - 6f).coerceAtLeast(1f)
        val leftLaid = measureTextBlockHeight(
            "Payments received (reference)", leftWidth, leftStyle,
        )
        val captionLaid = measureTextBlockHeight(
            STATEMENT_PAYMENTS_CAPTION, rowWidth, captionStyle,
        )
        val headerHeight = maxOf(
            StatementLayout.PAYMENTS_HEADER_HEIGHT_PT,
            maxOf(lineHeightPt(StatementLayout.PAYMENTS_HEADER_FONT_SIZE_PT), leftLaid),
            maxOf(lineHeightPt(StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT), captionLaid),
        )
        drawTextBlock(
            "Payments received (reference)", innerLeft,
            top + (headerHeight - maxOf(lineHeightPt(StatementLayout.PAYMENTS_HEADER_FONT_SIZE_PT), leftLaid)) / 2f,
            leftWidth, leftStyle,
        )
        drawTextBlock(
            STATEMENT_PAYMENTS_CAPTION, innerLeft,
            top + (headerHeight - maxOf(lineHeightPt(StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT), captionLaid)) / 2f,
            rowWidth, captionStyle,
        )
        return headerHeight
    }

    /**
     * Returns max(planned wrap-counted row height, ROW_HEIGHT_PT,
     * tallest laid-out cell at its column width).
     */
    private fun drawPaymentRow(
        payment: StatementPaymentRow,
        plannedRowHeightPt: Float,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val end = Layout.Alignment.ALIGN_OPPOSITE
        val normal = PdfTextStyle(StatementLayout.TABLE_FONT_SIZE_PT, fonts.regular)
        val semibold = PdfTextStyle(StatementLayout.TABLE_FONT_SIZE_PT, fonts.semibold)
        data class Cell(val text: String, val x: Float, val width: Float, val style: PdfTextStyle)

        val dateX = innerLeft
        val receiptX = dateX + StatementLayout.PAYMENT_DATE_WIDTH_PT
        val modeX = receiptX + StatementLayout.PAYMENT_RECEIPT_WIDTH_PT
        val appliedX = modeX + StatementLayout.PAYMENT_MODE_WIDTH_PT
        val amountX = appliedX + StatementLayout.APPLIED_TO_WIDTH_PT
        val cells = listOf(
            Cell(statementDateLabel(payment.dateIso), dateX, StatementLayout.PAYMENT_DATE_WIDTH_PT, normal),
            Cell(payment.receiptNo, receiptX, StatementLayout.PAYMENT_RECEIPT_WIDTH_PT, semibold),
            Cell(payment.mode ?: "-", modeX, StatementLayout.PAYMENT_MODE_WIDTH_PT, normal),
            Cell(
                payment.appliedTo.joinToString(", "), appliedX,
                StatementLayout.APPLIED_TO_WIDTH_PT, normal,
            ),
            Cell(
                Money(payment.amountPaise).formatInr(), amountX,
                StatementLayout.PAYMENT_AMOUNT_WIDTH_PT, semibold.copy(alignment = end),
            ),
        )
        val laidHeights = cells.map { cell -> measureTextBlockHeight(cell.text, cell.width, cell.style) }
        val rowHeight = maxOf(
            plannedRowHeightPt,
            StatementLayout.ROW_HEIGHT_PT,
            laidHeights.maxOrNull() ?: 0f,
        )
        horizontalBottomRule(left, right, top + rowHeight)
        cells.forEachIndexed { index, cell ->
            val laid = laidHeights[index]
            drawTextBlock(cell.text, cell.x, top + (rowHeight - laid) / 2f, cell.width, cell.style)
        }
        return rowHeight
    }

    // -- Totals block -----------------------------------------------------

    /**
     * Returns max(planned totals height, laid-out stack + padding).
     * The amount in each label/amount row lays out at the full
     * totals text width (right-aligned), the label at the remainder
     * — the M13 amount-box precedent — so a large total never wraps
     * into the label; the label instead wraps and expands the block.
     */
    private fun drawTotalsBlock(
        document: StatementDocument,
        page: StatementPagePlan,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
    ): Float {
        val pad = StatementLayout.BLOCK_VERTICAL_PADDING_PT
        val rowWidth = StatementLayout.TOTALS_TEXT_WIDTH_PT
        horizontalTopRule(left, right, top)
        var y = top + pad

        fun drawLabelAmountRow(label: String, amountText: String, fontSizePt: Float, bold: Boolean) {
            val typeface = if (bold) fonts.bold else fonts.regular
            val labelStyle = PdfTextStyle(fontSizePt, typeface)
            val amountStyle = labelStyle.copy(alignment = Layout.Alignment.ALIGN_OPPOSITE)
            val amountWidth = measureTextWidth(amountText, amountStyle)
            val labelWidth = (rowWidth - amountWidth).coerceAtLeast(1f)
            val rowHeight = maxOf(
                lineHeightPt(fontSizePt),
                measureTextBlockHeight(label, labelWidth, labelStyle),
                measureTextBlockHeight(amountText, rowWidth, amountStyle),
            )
            drawTextBlock(label, innerLeft, y, labelWidth, labelStyle)
            drawTextBlock(amountText, innerLeft, y, rowWidth, amountStyle)
            y += rowHeight
        }

        if (!document.hasOutstanding) {
            val style = PdfTextStyle(StatementLayout.TOTALS_FONT_SIZE_PT, fonts.semibold)
            val laid = drawTextBlock("No outstanding dues.", innerLeft, y, rowWidth, style)
            y += maxOf(lineHeightPt(StatementLayout.TOTALS_FONT_SIZE_PT), laid)
        }
        if (document.adjustmentPaise != 0L) {
            drawLabelAmountRow(
                "Other balance adjustment",
                Money(document.adjustmentPaise).formatInr(),
                StatementLayout.TOTALS_FONT_SIZE_PT, bold = false,
            )
        }
        drawLabelAmountRow(
            "Total outstanding",
            Money(document.totalDuePaise).formatInr(),
            StatementLayout.TOTALS_TOTAL_FONT_SIZE_PT, bold = true,
        )
        val wordsStyle = PdfTextStyle(StatementLayout.TOTALS_FONT_SIZE_PT, fonts.regular)
        val wordsLaid = drawTextBlock(
            statementTotalsWordsText(document), innerLeft, y, rowWidth, wordsStyle,
        )
        y += maxOf(lineHeightPt(StatementLayout.TOTALS_FONT_SIZE_PT), wordsLaid)
        val noteStyle = PdfTextStyle(StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT, fonts.regular)
        val noteLaid = drawTextBlock(STATEMENT_TOTALS_NOTE, innerLeft, y, rowWidth, noteStyle)
        y += maxOf(lineHeightPt(StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT), noteLaid)
        return maxOf(page.totalsHeightPt, (y - top) + pad)
    }

    // -- Footer -----------------------------------------------------------

    /**
     * Footer anchored at the bottom margin (sheet parity): rule,
     * then the company contact (phone · email, when present) on its
     * OWN line above the two footer sentences — no clipping, it
     * wraps at the text width — then the footer sentence with the
     * page label, then the Tally sentence, stacked bottom-up so the
     * last line always ends at the margin regardless of wrapping.
     */
    private fun drawFooter(
        document: StatementDocument,
        page: StatementPagePlan,
        left: Float,
        right: Float,
        innerLeft: Float,
    ) {
        val rowWidth = StatementLayout.TOTALS_TEXT_WIDTH_PT
        val footerStyle = PdfTextStyle(StatementLayout.FOOTER_FONT_SIZE_PT, fonts.regular)
        val pageStyle = PdfTextStyle(
            StatementLayout.FOOTER_PAGE_FONT_SIZE_PT, fonts.regular,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val contact = listOfNotNull(document.company.phone, document.company.email)
            .joinToString(" · ")
        val contactHeight = if (contact.isEmpty()) {
            0f
        } else {
            maxOf(
                lineHeightPt(StatementLayout.FOOTER_FONT_SIZE_PT),
                measureTextBlockHeight(contact, rowWidth, footerStyle),
            )
        }
        val pageText = "Page ${page.pageNumber} of ${page.pageCount}"
        val pageHeight = maxOf(
            lineHeightPt(StatementLayout.FOOTER_FONT_SIZE_PT),
            lineHeightPt(StatementLayout.FOOTER_PAGE_FONT_SIZE_PT),
            measureTextBlockHeight(STATEMENT_FOOTER_TEXT, rowWidth, footerStyle),
        )
        val tallyHeight = maxOf(
            lineHeightPt(StatementLayout.FOOTER_FONT_SIZE_PT),
            measureTextBlockHeight(STATEMENT_TALLY_FOOTER_TEXT, rowWidth, footerStyle),
        )
        val gap = 4f
        val bottom = StatementLayout.PAGE_HEIGHT_PT - StatementLayout.MARGIN_PT
        val tallyTop = bottom - tallyHeight
        val footerTop = tallyTop - gap - pageHeight
        val contactTop = if (contact.isEmpty()) footerTop else footerTop - gap - contactHeight
        val ruleY = contactTop - gap
        horizontalRule(left, right, ruleY)
        if (contact.isNotEmpty()) {
            drawTextBlock(contact, innerLeft, contactTop, rowWidth, footerStyle)
        }
        val pageWidth = measureTextWidth(pageText, pageStyle)
        val footerWidth = (rowWidth - pageWidth - 6f).coerceAtLeast(1f)
        drawTextBlock(STATEMENT_FOOTER_TEXT, innerLeft, footerTop, footerWidth, footerStyle)
        drawTextBlock(pageText, innerLeft, footerTop, rowWidth, pageStyle)
        drawTextBlock(STATEMENT_TALLY_FOOTER_TEXT, innerLeft, tallyTop, rowWidth, footerStyle)
    }
}
