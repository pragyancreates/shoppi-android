package com.shoppi.feature.receipts.document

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
// A5 page size in points (419.53x595.28 rounded, M12 595x842 precedent).
private const val PAGE_WIDTH_POINTS: Int = 420
private const val PAGE_HEIGHT_POINTS: Int = 595

private val InkColor: Int = Color.BLACK
private val ShadedRowColor: Int = 0xFFF5F5F5.toInt()

private fun lineHeightPt(fontSizePt: Float): Float =
    fontSizePt * ReceiptLayout.LINE_HEIGHT_FACTOR

// -- Planned block heights (mirror ReceiptLayoutPlan decomposition) --
// The plan exposes only the total headerHeightPt; this renderer
// re-derives the same per-block planned heights with the same
// wrap-count formulas (M12 renderer precedent) and advances the
// cursor by max(planned, laidOut) at every fixed-height block, so
// wraps expand blocks instead of overprinting. Amount words are
// drawn VERBATIM from ReceiptPlan.amountWordsLines (Task 8 review
// carry); the company contact renders at the shared 215pt column.

private fun wrapCapChars(widthPt: Float, fontSizePt: Float): Int =
    maxOf(1, (widthPt / (fontSizePt * ReceiptLayout.BODY_CHAR_WIDTH_FACTOR)).toInt())

/** Greedy word-wrap line count (identical semantics to the plan's). */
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

private fun textHeightPt(text: String, widthPt: Float, fontSizePt: Float): Float =
    wrappedLineCount(text, wrapCapChars(widthPt, fontSizePt)) *
        fontSizePt * ReceiptLayout.LINE_HEIGHT_FACTOR

/** Company contact line, built exactly as the plan builds it. */
private fun contactLine(document: ReceiptDocument): String = listOfNotNull(
    document.companyGstin?.let { "GSTIN: $it" },
    document.companyPhone,
    document.companyEmail,
).joinToString("  ")

private fun letterheadPlannedHeightPt(document: ReceiptDocument): Float {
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
    val contact = contactLine(document)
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

private fun receivedPlannedHeightPt(document: ReceiptDocument): Float {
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

private fun amountBoxPlannedHeightPt(plan: ReceiptPlan): Float =
    2f * ReceiptLayout.BLOCK_VERTICAL_PADDING_PT +
        ReceiptLayout.AMOUNT_FONT_SIZE_PT * ReceiptLayout.LINE_HEIGHT_FACTOR +
        plan.amountWordsLines.size *
        plan.amountWordsFontSizePt * ReceiptLayout.LINE_HEIGHT_FACTOR

private fun metaPlannedHeightPt(document: ReceiptDocument): Float {
    val modePt = document.paymentMode?.let { mode ->
        textHeightPt("Mode: $mode", ReceiptLayout.INNER_WIDTH_PT, ReceiptLayout.MODE_NOTE_FONT_SIZE_PT)
    } ?: 0f
    val notePt = document.note?.let { note ->
        textHeightPt("Note: $note", ReceiptLayout.INNER_WIDTH_PT, ReceiptLayout.MODE_NOTE_FONT_SIZE_PT)
    } ?: 0f
    return modePt + notePt
}

/**
 * PDF renderer (M13 Task 9, spec section 9 + Dv8/Dv15): draws
 * exactly the Task 8 plan content in web A5 order — RECEIPT title,
 * letterhead (company contact at the shared 215pt column) + No./
 * Date, received-with-thanks + customer, amount box (₹
 * Indian-grouped via [Money.formatInr], words verbatim from
 * [ReceiptPlan.amountWordsLines] at the plan size, never
 * truncated), Mode/Note, allocations table + Total applied
 * signature block, footer disclaimer + `Page n of m` on every
 * page. The cursor advances by max(planned, laidOut) at every
 * fixed-height block; text goes through [StaticLayout] with Geist
 * typefaces from designsystem resources, so Indic scripts
 * without Geist glyphs fall back to platform fonts.
 */
object ReceiptPdfRenderer {

    /**
     * Writes the requested [pageIndices] of [plan] as an A5 PDF
     * (420x595pt pages) to [output]. Never closes [output] (the
     * caller owns the stream); the [PdfDocument] is closed in
     * `finally`. Cancellation is checked between pages.
     */
    fun writePdfTo(
        context: Context,
        document: ReceiptDocument,
        plan: ReceiptPlan,
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
    ) {
        require(pageIndices.isNotEmpty()) { "At least one receipt page is required." }
        require(pageIndices.all { it in plan.pages.indices }) {
            "Requested receipt page out of range."
        }
        val fonts = ReceiptFonts(context)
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
                    ReceiptPageDrawer(page.canvas, fonts).drawPage(document, plan, plan.pages[index])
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
private class ReceiptFonts(context: Context) {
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

private class ReceiptPageDrawer(
    private val canvas: Canvas,
    private val fonts: ReceiptFonts,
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

    fun drawPage(document: ReceiptDocument, plan: ReceiptPlan, page: ReceiptPagePlan) {
        canvas.drawColor(Color.WHITE)
        val left = ReceiptLayout.MARGIN_PT
        val right = left + ReceiptLayout.CONTENT_WIDTH_PT
        val innerLeft = left + ReceiptLayout.INNER_PADDING_PT
        val innerRight = right - ReceiptLayout.INNER_PADDING_PT
        var y = ReceiptLayout.MARGIN_PT
        // Never-discard-laid-out-height invariant: every block below
        // returns max(allottedHeight, laidOutHeight) and the cursor
        // advances by it.
        y += drawTitleBand(left, y, right)
        if (page.isFirst) {
            y += drawLetterhead(document, left, y, right, innerLeft, innerRight)
            y += ReceiptLayout.HEADER_SECTION_GAP_PT
            y += drawReceived(document, innerLeft, y)
            y += ReceiptLayout.HEADER_SECTION_GAP_PT
            y += drawAmountBox(document, plan, left, y, right, innerLeft)
            if (document.paymentMode != null || document.note != null) {
                y += ReceiptLayout.HEADER_SECTION_GAP_PT
                y += drawMeta(document, innerLeft, y)
            }
            // Planned header height verbatim: the table starts no
            // higher than margin + plan.headerHeightPt.
            y = maxOf(y, ReceiptLayout.MARGIN_PT + plan.headerHeightPt)
        } else {
            y += drawContinuationBand(document, left, y, right, innerLeft, innerRight)
        }
        if (page.showsTableHeader) {
            y += drawTableHeader(left, y, right, innerLeft, innerRight)
            page.allocationIndexes.forEachIndexed { position, index ->
                y += drawAllocationRow(
                    allocation = document.allocations[index],
                    plannedRowHeightPt = page.allocationRowHeightsPt.getOrElse(position) {
                        ReceiptLayout.ALLOCATION_ROW_HEIGHT_PT
                    },
                    left = left,
                    top = y,
                    right = right,
                    innerLeft = innerLeft,
                    innerRight = innerRight,
                )
            }
        }
        if (page.showsSignature) {
            drawSignature(document, left, y, right, innerLeft, innerRight)
        }
        drawFooter(page, left, right, innerLeft, innerRight)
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
        layout.lineCount * style.sizePt * ReceiptLayout.LINE_HEIGHT_FACTOR

    private fun buildLayout(text: String, widthPt: Float, style: PdfTextStyle): StaticLayout {
        val widthPx = widthPt.roundToInt().coerceAtLeast(1)
        val paint = textPaint(style)
        val metrics = paint.fontMetrics
        val extra = style.sizePt * ReceiptLayout.LINE_HEIGHT_FACTOR -
            (metrics.descent - metrics.ascent + metrics.leading)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(style.alignment)
            .setLineSpacing(extra, 1.0f)
            .setIncludePad(false)
            .build()
    }

    private fun measureTextWidth(text: String, style: PdfTextStyle): Float =
        textPaint(style).measureText(text)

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

    // -- Header blocks ------------------------------------------------

    /** Returns max(planned 22pt band, laid-out title line). */
    private fun drawTitleBand(left: Float, top: Float, right: Float): Float {
        val style = PdfTextStyle(
            ReceiptLayout.TITLE_FONT_SIZE_PT,
            fonts.bold,
            alignment = Layout.Alignment.ALIGN_CENTER,
        )
        val laid = measureTextBlockHeight("RECEIPT", ReceiptLayout.CONTENT_WIDTH_PT, style)
        val bandHeight = maxOf(ReceiptLayout.TITLE_HEIGHT_PT, laid)
        borderRect(left, top, right, top + bandHeight)
        drawTextBlock(
            "RECEIPT", left, top + (bandHeight - laid) / 2f,
            ReceiptLayout.CONTENT_WIDTH_PT, style,
        )
        return bandHeight
    }

    /** Returns max(planned letterhead height, laid-out stacks + padding). */
    private fun drawLetterhead(
        document: ReceiptDocument,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val pad = ReceiptLayout.BLOCK_VERTICAL_PADDING_PT
        val nameStyle = PdfTextStyle(ReceiptLayout.COMPANY_NAME_FONT_SIZE_PT, fonts.bold)
        val addressStyle = PdfTextStyle(ReceiptLayout.COMPANY_ADDRESS_FONT_SIZE_PT, fonts.regular)
        val contactStyle = PdfTextStyle(ReceiptLayout.CONTACT_FONT_SIZE_PT, fonts.regular)
        val noStyle = PdfTextStyle(
            ReceiptLayout.META_FONT_SIZE_PT, fonts.semibold,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val dateStyle = PdfTextStyle(
            ReceiptLayout.META_FONT_SIZE_PT, fonts.regular,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val leftSegments = mutableListOf<Pair<String, PdfTextStyle>>()
        if (document.companyName.isNotBlank()) {
            leftSegments += document.companyName to nameStyle
        }
        document.companyAddressRows.forEach { row -> leftSegments += row to addressStyle }
        val contact = contactLine(document)
        if (contact.isNotEmpty()) {
            // Company contact at the shared 215pt column (Task 8
            // review carry; web PDF fit it at 235pt).
            leftSegments += contact to contactStyle
        }
        val rightSegments = listOf(
            "No. ${document.receiptNo}" to noStyle,
            "Date: ${document.dateLabel}" to dateStyle,
        )
        fun stackHeight(segments: List<Pair<String, PdfTextStyle>>, widthPt: Float): Float =
            segments.sumOf { (text, style) ->
                maxOf(lineHeightPt(style.sizePt), measureTextBlockHeight(text, widthPt, style))
                    .toDouble()
            }.toFloat()
        val leftStack = stackHeight(leftSegments, ReceiptLayout.COMPANY_COLUMN_WIDTH_PT)
        val rightStack = stackHeight(rightSegments, ReceiptLayout.META_COLUMN_WIDTH_PT)
        val blockHeight = maxOf(
            letterheadPlannedHeightPt(document),
            maxOf(leftStack, rightStack) + 2 * pad,
        )
        horizontalBottomRule(left, right, top + blockHeight)
        var lineTop = top + pad
        leftSegments.forEach { (text, style) ->
            val laid = drawTextBlock(text, innerLeft, lineTop, ReceiptLayout.COMPANY_COLUMN_WIDTH_PT, style)
            lineTop += maxOf(lineHeightPt(style.sizePt), laid)
        }
        val rightX = innerRight - ReceiptLayout.META_COLUMN_WIDTH_PT
        var rightTop = top + pad
        rightSegments.forEach { (text, style) ->
            val laid = drawTextBlock(text, rightX, rightTop, ReceiptLayout.META_COLUMN_WIDTH_PT, style)
            rightTop += maxOf(lineHeightPt(style.sizePt), laid)
        }
        return blockHeight
    }

    /** Returns max(planned received-block height, laid-out stack). */
    private fun drawReceived(document: ReceiptDocument, innerLeft: Float, top: Float): Float {
        val segments = mutableListOf<Pair<String, PdfTextStyle>>()
        segments += "Received with thanks from" to PdfTextStyle(
            ReceiptLayout.RECEIVED_LABEL_FONT_SIZE_PT, fonts.regular,
        )
        if (document.customerName.isNotBlank()) {
            segments += document.customerName to PdfTextStyle(
                ReceiptLayout.CUSTOMER_NAME_FONT_SIZE_PT, fonts.bold,
            )
        }
        document.customerPhone?.let { phone ->
            segments += phone to PdfTextStyle(
                ReceiptLayout.CUSTOMER_PHONE_FONT_SIZE_PT, fonts.regular,
            )
        }
        val laidStack = segments.sumOf { (text, style) ->
            maxOf(
                lineHeightPt(style.sizePt),
                measureTextBlockHeight(text, ReceiptLayout.INNER_WIDTH_PT, style),
            ).toDouble()
        }.toFloat()
        val blockHeight = maxOf(receivedPlannedHeightPt(document), laidStack)
        var lineTop = top
        segments.forEach { (text, style) ->
            val laid = drawTextBlock(text, innerLeft, lineTop, ReceiptLayout.INNER_WIDTH_PT, style)
            lineTop += maxOf(lineHeightPt(style.sizePt), laid)
        }
        return blockHeight
    }

    /** Returns max(planned amount-box height, laid-out content + padding). */
    private fun drawAmountBox(
        document: ReceiptDocument,
        plan: ReceiptPlan,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
    ): Float {
        val pad = ReceiptLayout.BLOCK_VERTICAL_PADDING_PT
        val labelStyle = PdfTextStyle(ReceiptLayout.META_FONT_SIZE_PT, fonts.semibold)
        val amountText = Money(document.amountPaise).formatInr()
        val amountStyle = PdfTextStyle(ReceiptLayout.AMOUNT_FONT_SIZE_PT, fonts.bold)
        val amountWidth = measureTextWidth(amountText, amountStyle)
        val labelWidth = (ReceiptLayout.INNER_WIDTH_PT - amountWidth).coerceAtLeast(1f)
        val amountRowHeight = maxOf(
            lineHeightPt(ReceiptLayout.AMOUNT_FONT_SIZE_PT),
            measureTextBlockHeight("Amount received", labelWidth, labelStyle),
            measureTextBlockHeight(amountText, ReceiptLayout.INNER_WIDTH_PT, amountStyle),
        )
        val wordsStyle = PdfTextStyle(plan.amountWordsFontSizePt, fonts.regular)
        // Words drawn verbatim from the plan lines; each line
        // advances by max(planned line height, laid-out height).
        val wordsHeight = plan.amountWordsLines.sumOf { line ->
            maxOf(
                lineHeightPt(wordsStyle.sizePt),
                measureTextBlockHeight(line, ReceiptLayout.INNER_WIDTH_PT, wordsStyle),
            ).toDouble()
        }.toFloat()
        val blockHeight = maxOf(
            amountBoxPlannedHeightPt(plan),
            2 * pad + amountRowHeight + wordsHeight,
        )
        borderRect(left, top, right, top + blockHeight)
        var lineTop = top + pad
        drawTextBlock("Amount received", innerLeft, lineTop, labelWidth, labelStyle)
        drawTextBlock(
            amountText, innerLeft, lineTop, ReceiptLayout.INNER_WIDTH_PT,
            amountStyle.copy(alignment = Layout.Alignment.ALIGN_OPPOSITE),
        )
        lineTop += amountRowHeight
        // Verbatim plan lines — never re-wrapped, never truncated.
        plan.amountWordsLines.forEach { line ->
            val laid = drawTextBlock(line, innerLeft, lineTop, ReceiptLayout.INNER_WIDTH_PT, wordsStyle)
            lineTop += maxOf(lineHeightPt(wordsStyle.sizePt), laid)
        }
        return blockHeight
    }

    /** Returns max(planned meta height, laid-out stack). */
    private fun drawMeta(document: ReceiptDocument, innerLeft: Float, top: Float): Float {
        val style = PdfTextStyle(ReceiptLayout.MODE_NOTE_FONT_SIZE_PT, fonts.regular)
        val segments = mutableListOf<String>()
        document.paymentMode?.let { segments += "Mode: $it" }
        document.note?.let { segments += "Note: $it" }
        val laidStack = segments.sumOf { text ->
            maxOf(
                lineHeightPt(style.sizePt),
                measureTextBlockHeight(text, ReceiptLayout.INNER_WIDTH_PT, style),
            ).toDouble()
        }.toFloat()
        val blockHeight = maxOf(metaPlannedHeightPt(document), laidStack)
        var lineTop = top
        segments.forEach { text ->
            val laid = drawTextBlock(text, innerLeft, lineTop, ReceiptLayout.INNER_WIDTH_PT, style)
            lineTop += maxOf(lineHeightPt(style.sizePt), laid)
        }
        return blockHeight
    }

    /** Returns max(planned 30pt band, laid-out header lines + padding). */
    private fun drawContinuationBand(
        document: ReceiptDocument,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val pad = ReceiptLayout.BLOCK_VERTICAL_PADDING_PT
        val leftText = "RECEIPT ${document.receiptNo} (continued)"
        val rightText = "Date: ${document.dateLabel}"
        val leftStyle = PdfTextStyle(ReceiptLayout.CONTINUATION_FONT_SIZE_PT, fonts.semibold)
        val rightStyle = PdfTextStyle(
            ReceiptLayout.META_FONT_SIZE_PT, fonts.regular,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val rightWidth = measureTextWidth(rightText, rightStyle)
        val leftWidth = (ReceiptLayout.INNER_WIDTH_PT - rightWidth).coerceAtLeast(1f)
        val laid = maxOf(
            measureTextBlockHeight(leftText, leftWidth, leftStyle),
            measureTextBlockHeight(rightText, ReceiptLayout.INNER_WIDTH_PT, rightStyle),
        )
        val bandHeight = maxOf(
            ReceiptLayout.CONTINUATION_HEADER_HEIGHT_PT,
            laid + 2 * pad,
        )
        horizontalBottomRule(left, right, top + bandHeight)
        val textTop = top + (bandHeight - laid) / 2f
        drawTextBlock(leftText, innerLeft, textTop, leftWidth, leftStyle)
        drawTextBlock(rightText, innerLeft, textTop, ReceiptLayout.INNER_WIDTH_PT, rightStyle)
        return bandHeight
    }

    // -- Allocations table -------------------------------------------

    /** Returns max(planned 16pt header height, laid-out label line). */
    private fun drawTableHeader(
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val style = PdfTextStyle(ReceiptLayout.TABLE_HEADER_FONT_SIZE_PT, fonts.semibold)
        val endStyle = style.copy(alignment = Layout.Alignment.ALIGN_OPPOSITE)
        val laid = measureTextBlockHeight("Applied to", ReceiptLayout.INNER_WIDTH_PT, style)
        val headerHeight = maxOf(ReceiptLayout.TABLE_HEADER_HEIGHT_PT, laid)
        fillRect(left, top, right, top + headerHeight)
        borderRect(left, top, right, top + headerHeight)
        val textTop = top + (headerHeight - laid) / 2f
        drawTextBlock("Applied to", innerLeft, textTop, ReceiptLayout.INNER_WIDTH_PT, style)
        drawTextBlock("Amount", innerLeft, textTop, ReceiptLayout.INNER_WIDTH_PT, endStyle)
        return headerHeight
    }

    /** Returns max(planned wrap-counted row height, tallest laid-out cell). */
    private fun drawAllocationRow(
        allocation: ReceiptAllocationRow,
        plannedRowHeightPt: Float,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        val labelStyle = PdfTextStyle(ReceiptLayout.TABLE_FONT_SIZE_PT, fonts.regular)
        val amountStyle = PdfTextStyle(
            ReceiptLayout.TABLE_FONT_SIZE_PT, fonts.semibold,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val amountText = Money(allocation.amountPaise).formatInr()
        val labelHeight = measureTextBlockHeight(
            allocation.label, ReceiptLayout.ALLOCATION_LABEL_WIDTH_PT, labelStyle,
        )
        val amountHeight = measureTextBlockHeight(
            amountText, ReceiptLayout.INNER_WIDTH_PT, amountStyle,
        )
        val rowHeight = maxOf(
            plannedRowHeightPt,
            ReceiptLayout.ALLOCATION_ROW_HEIGHT_PT,
            labelHeight,
            amountHeight,
        )
        horizontalBottomRule(left, right, top + rowHeight)
        // Center each cell by its OWN laid-out height (fix round
        // 1, Important 1): a label wrapped to two lines must sit
        // fully inside the expanded row, above the bottom rule —
        // centering by a single-line height struck the rule
        // through line 2 and spilled it into the next row.
        val labelTop = top + (rowHeight - labelHeight) / 2f
        val amountTop = top + (rowHeight - amountHeight) / 2f
        drawTextBlock(
            allocation.label, innerLeft, labelTop,
            ReceiptLayout.ALLOCATION_LABEL_WIDTH_PT, labelStyle,
        )
        drawTextBlock(amountText, innerLeft, amountTop, ReceiptLayout.INNER_WIDTH_PT, amountStyle)
        return rowHeight
    }

    // -- Signature + footer ------------------------------------------

    /** Returns max(planned 92pt reserve, laid-out signature stack). */
    private fun drawSignature(
        document: ReceiptDocument,
        left: Float,
        top: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ): Float {
        var y = top
        if (document.allocations.isNotEmpty()) {
            y += 8f
            horizontalRule(left, right, y)
            y += 7f
            val labelStyle = PdfTextStyle(ReceiptLayout.SIGNATURE_FONT_SIZE_PT, fonts.semibold)
            val amountStyle = PdfTextStyle(
                ReceiptLayout.SIGNATURE_TOTAL_AMOUNT_FONT_SIZE_PT, fonts.bold,
                alignment = Layout.Alignment.ALIGN_OPPOSITE,
            )
            val amountText = Money(document.appliedTotalPaise).formatInr()
            val rowHeight = maxOf(
                lineHeightPt(ReceiptLayout.SIGNATURE_FONT_SIZE_PT),
                lineHeightPt(ReceiptLayout.SIGNATURE_TOTAL_AMOUNT_FONT_SIZE_PT),
                measureTextBlockHeight(
                    "Total applied to dues", ReceiptLayout.INNER_WIDTH_PT, labelStyle,
                ),
                measureTextBlockHeight(amountText, ReceiptLayout.INNER_WIDTH_PT, amountStyle),
            )
            drawTextBlock("Total applied to dues", innerLeft, y, ReceiptLayout.INNER_WIDTH_PT, labelStyle)
            drawTextBlock(amountText, innerLeft, y, ReceiptLayout.INNER_WIDTH_PT, amountStyle)
            y += rowHeight + 20f
        } else {
            y += 4f
        }
        val forStyle = PdfTextStyle(
            ReceiptLayout.SIGNATURE_FONT_SIZE_PT, fonts.semibold,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val forLaid = drawTextBlock(
            "For ${document.companyName}", innerLeft, y,
            ReceiptLayout.INNER_WIDTH_PT, forStyle,
        )
        y += maxOf(lineHeightPt(ReceiptLayout.SIGNATURE_FONT_SIZE_PT), forLaid) + 15f
        val ruleLeft = innerRight - ReceiptLayout.SIGNATURE_RULE_WIDTH_PT
        horizontalRule(ruleLeft, innerRight, y)
        y += RULE_WIDTH_PT + 1f
        val labelStyle = PdfTextStyle(ReceiptLayout.SIGNATURE_LABEL_FONT_SIZE_PT, fonts.regular)
        val labelText = "Authorised Signatory"
        val labelLaid = drawTextBlock(
            labelText, innerLeft, y, ReceiptLayout.INNER_WIDTH_PT,
            labelStyle.copy(alignment = Layout.Alignment.ALIGN_OPPOSITE),
        )
        y += maxOf(lineHeightPt(ReceiptLayout.SIGNATURE_LABEL_FONT_SIZE_PT), labelLaid)
        return maxOf(ReceiptLayout.SIGNATURE_HEIGHT_PT, y - top)
    }

    private fun drawFooter(
        page: ReceiptPagePlan,
        left: Float,
        right: Float,
        innerLeft: Float,
        innerRight: Float,
    ) {
        val ruleY = ReceiptLayout.PAGE_HEIGHT_PT - ReceiptLayout.MARGIN_PT - 14f
        horizontalRule(left, right, ruleY)
        val textTop = ruleY + 3f
        val disclaimerStyle = PdfTextStyle(ReceiptLayout.FOOTER_FONT_SIZE_PT, fonts.regular)
        val pageStyle = PdfTextStyle(
            ReceiptLayout.FOOTER_PAGE_FONT_SIZE_PT, fonts.regular,
            alignment = Layout.Alignment.ALIGN_OPPOSITE,
        )
        val pageText = "Page ${page.pageNumber} of ${page.pageCount}"
        val pageWidth = measureTextWidth(pageText, pageStyle)
        val disclaimerWidth = (ReceiptLayout.INNER_WIDTH_PT - pageWidth - 6f).coerceAtLeast(1f)
        drawTextBlock(RECEIPT_FOOTER_TEXT, innerLeft, textTop, disclaimerWidth, disclaimerStyle)
        drawTextBlock(pageText, innerLeft, textTop, ReceiptLayout.INNER_WIDTH_PT, pageStyle)
    }
}
