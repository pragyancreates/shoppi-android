package com.shoppi.feature.receipts.document

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiDocumentPreview
import com.shoppi.designsystem.components.ShoppiDocumentZoomState
import com.shoppi.designsystem.components.rememberShoppiDocumentZoomState
import com.shoppi.designsystem.components.rememberShoppiDocumentScale
import com.shoppi.designsystem.theme.Geist
import com.shoppi.model.Money

private val Ink = Color.Black
private val ShadedRow = Color(0xFFF5F5F5)
private val SheetEdge = Color(0xFFE0E0E0)

private const val RULE_WIDTH_PT: Float = 0.75f

private fun sheetTextStyle(
    ptSp: (Float) -> TextUnit,
    sizePt: Float,
    weight: FontWeight,
): TextStyle = TextStyle(
    fontFamily = Geist,
    fontWeight = weight,
    fontSize = ptSp(sizePt),
    lineHeight = ptSp(sizePt * ReceiptLayout.LINE_HEIGHT_FACTOR),
)

// -- Planned block heights (mirror ReceiptLayoutPlan decomposition) --
// The plan exposes only the total headerHeightPt; the renderers
// re-derive the same per-block planned heights with the same
// wrap-count formulas (M12 renderer precedent) so every fixed-height
// block advances by max(planned, laidOut): heightIn(min = planned)
// here, natural laid-out height wins when it is taller.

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

/** Bottom-edge rule drawn inside the bounds (adds no layout height). */
@Composable
private fun Modifier.insideBottomRule(ptDp: (Float) -> Dp): Modifier {
    val strokePx = with(LocalDensity.current) { ptDp(RULE_WIDTH_PT).toPx() }
    return drawBehind {
        drawLine(
            color = Ink,
            start = Offset(0f, size.height - strokePx / 2f),
            end = Offset(size.width, size.height - strokePx / 2f),
            strokeWidth = strokePx,
        )
    }
}

/**
 * Compose A5 preview of a planned receipt document (M13 Task 9,
 * spec section 9; adapted from M12 InvoiceDocumentSheet): each
 * planned page renders as a paper-white sheet (white/black ink in
 * both themes, no dynamic color) scaled from the available width
 * (scale = sheetWidthDp / 419.53). Amount words are drawn
 * VERBATIM from [ReceiptPlan.amountWordsLines] at
 * [ReceiptPlan.amountWordsFontSizePt] (Task 8 review carry — the
 * greedy breaks are the plan's, never re-wrapped here), the
 * company contact renders at the shared
 * [ReceiptLayout.COMPANY_COLUMN_WIDTH_PT], and every fixed-height
 * block carries its planned height as a minimum so laid-out
 * content expands it instead of being discarded.
 */
@Composable
fun ReceiptDocumentSheet(
    document: ReceiptDocument,
    plan: ReceiptPlan,
    modifier: Modifier = Modifier,
    zoomState: ShoppiDocumentZoomState = rememberShoppiDocumentZoomState(),
    showResetChrome: Boolean = true,
) {
    val canonical = rememberShoppiDocumentScale()
    val ptDp = canonical.ptDp
    val ptSp = canonical.ptSp
    // D9: canonical real-sp content; fit/zoom is a UI transform only.
    val pageCount = plan.pages.size.coerceAtLeast(1)
    val contentHeight = ReceiptLayout.PAGE_HEIGHT_PT.dp * pageCount + 16.dp * (pageCount - 1)
    ShoppiDocumentPreview(
        contentWidth = ReceiptLayout.PAGE_WIDTH_PT.dp,
        contentHeight = contentHeight,
        modifier = modifier.fillMaxWidth(),
        description = "Receipt document preview",
        zoomState = zoomState,
        showResetChrome = showResetChrome,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            plan.pages.forEach { page ->
                ReceiptDocumentPage(document, plan, page, ptDp, ptSp)
            }
        }
    }
}

@Composable
private fun ReceiptDocumentPage(
    document: ReceiptDocument,
    plan: ReceiptPlan,
    page: ReceiptPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Box(
        modifier = Modifier
            .width(ReceiptLayout.PAGE_WIDTH_PT.dp)
            .height(ptDp(ReceiptLayout.PAGE_HEIGHT_PT))
            .background(Color.White)
            .border(1.dp, SheetEdge)
            .testTag("receiptDocumentPage-${page.pageNumber}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = ptDp(ReceiptLayout.MARGIN_PT),
                    vertical = ptDp(ReceiptLayout.MARGIN_PT),
                ),
        ) {
            TitleBand(ptDp, ptSp)
            if (page.isFirst) {
                LetterheadBlock(document, ptDp, ptSp)
                Spacer(modifier = Modifier.height(ptDp(ReceiptLayout.HEADER_SECTION_GAP_PT)))
                ReceivedBlock(document, ptDp, ptSp)
                Spacer(modifier = Modifier.height(ptDp(ReceiptLayout.HEADER_SECTION_GAP_PT)))
                AmountBox(document, plan, ptDp, ptSp)
                if (document.paymentMode != null || document.note != null) {
                    Spacer(modifier = Modifier.height(ptDp(ReceiptLayout.HEADER_SECTION_GAP_PT)))
                    MetaBlock(document, ptDp, ptSp)
                }
            } else {
                ContinuationBand(document, page, ptDp, ptSp)
            }
            if (page.showsTableHeader) {
                TableHeaderRow(ptDp, ptSp)
                page.allocationIndexes.forEachIndexed { position, index ->
                    AllocationRow(
                        allocation = document.allocations[index],
                        plannedRowHeightPt = page.allocationRowHeightsPt.getOrElse(position) {
                            ReceiptLayout.ALLOCATION_ROW_HEIGHT_PT
                        },
                        ptDp = ptDp,
                        ptSp = ptSp,
                    )
                }
            }
            if (page.showsSignature) {
                SignatureBlock(document, ptDp, ptSp)
            }
        }
        PageFooter(
            page = page,
            ptDp = ptDp,
            ptSp = ptSp,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun TitleBand(ptDp: (Float) -> Dp, ptSp: (Float) -> TextUnit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ptDp(ReceiptLayout.TITLE_HEIGHT_PT))
            .border(ptDp(RULE_WIDTH_PT), Ink),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "RECEIPT",
            style = sheetTextStyle(ptSp, ReceiptLayout.TITLE_FONT_SIZE_PT, FontWeight.Bold),
            color = Ink,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LetterheadBlock(
    document: ReceiptDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(letterheadPlannedHeightPt(document)))
            .insideBottomRule(ptDp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT),
                    vertical = ptDp(ReceiptLayout.BLOCK_VERTICAL_PADDING_PT),
                ),
        ) {
            Column(modifier = Modifier.width(ptDp(ReceiptLayout.COMPANY_COLUMN_WIDTH_PT))) {
                if (document.companyName.isNotBlank()) {
                    Text(
                        text = document.companyName,
                        style = sheetTextStyle(
                            ptSp, ReceiptLayout.COMPANY_NAME_FONT_SIZE_PT, FontWeight.Bold,
                        ),
                        color = Ink,
                    )
                }
                document.companyAddressRows.forEach { row ->
                    Text(
                        text = row,
                        style = sheetTextStyle(
                            ptSp, ReceiptLayout.COMPANY_ADDRESS_FONT_SIZE_PT, FontWeight.Normal,
                        ),
                        color = Ink,
                    )
                }
                val contact = contactLine(document)
                if (contact.isNotEmpty()) {
                    // Company contact at the shared 215pt column
                    // width (Task 8 review carry; the plan wrapped
                    // it there, web PDF fit it at 235pt).
                    Text(
                        text = contact,
                        style = sheetTextStyle(
                            ptSp, ReceiptLayout.CONTACT_FONT_SIZE_PT, FontWeight.Normal,
                        ),
                        color = Ink,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Column(modifier = Modifier.width(ptDp(ReceiptLayout.META_COLUMN_WIDTH_PT))) {
                Text(
                    text = "No. ${document.receiptNo}",
                    style = sheetTextStyle(
                        ptSp, ReceiptLayout.META_FONT_SIZE_PT, FontWeight.SemiBold,
                    ),
                    color = Ink,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Date: ${document.dateLabel}",
                    style = sheetTextStyle(
                        ptSp, ReceiptLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ReceivedBlock(
    document: ReceiptDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(receivedPlannedHeightPt(document)))
            .padding(horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT)),
    ) {
        Text(
            text = "Received with thanks from",
            style = sheetTextStyle(
                ptSp, ReceiptLayout.RECEIVED_LABEL_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
        )
        if (document.customerName.isNotBlank()) {
            Text(
                text = document.customerName,
                style = sheetTextStyle(
                    ptSp, ReceiptLayout.CUSTOMER_NAME_FONT_SIZE_PT, FontWeight.Bold,
                ),
                color = Ink,
            )
        }
        document.customerPhone?.let { phone ->
            Text(
                text = phone,
                style = sheetTextStyle(
                    ptSp, ReceiptLayout.CUSTOMER_PHONE_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
            )
        }
    }
}

@Composable
private fun AmountBox(
    document: ReceiptDocument,
    plan: ReceiptPlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(amountBoxPlannedHeightPt(plan)))
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .padding(
                horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT),
                vertical = ptDp(ReceiptLayout.BLOCK_VERTICAL_PADDING_PT),
            ),
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Amount received",
                style = sheetTextStyle(
                    ptSp, ReceiptLayout.META_FONT_SIZE_PT, FontWeight.SemiBold,
                ),
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = Money(document.amountPaise).formatInr(),
                style = sheetTextStyle(
                    ptSp, ReceiptLayout.AMOUNT_FONT_SIZE_PT, FontWeight.Bold,
                ),
                color = Ink,
                modifier = Modifier.testTag("receiptDocumentAmount"),
            )
        }
        // Amount words drawn verbatim from the plan lines at the
        // plan's chosen size — never re-wrapped or truncated.
        Column(modifier = Modifier.testTag("receiptDocumentWords")) {
            plan.amountWordsLines.forEach { line ->
                Text(
                    text = line,
                    style = sheetTextStyle(ptSp, plan.amountWordsFontSizePt, FontWeight.Normal),
                    color = Ink,
                )
            }
        }
    }
}

@Composable
private fun MetaBlock(
    document: ReceiptDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(metaPlannedHeightPt(document)))
            .padding(horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT)),
    ) {
        document.paymentMode?.let { mode ->
            Text(
                text = "Mode: $mode",
                style = sheetTextStyle(
                    ptSp, ReceiptLayout.MODE_NOTE_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
            )
        }
        document.note?.let { note ->
            Text(
                text = "Note: $note",
                style = sheetTextStyle(
                    ptSp, ReceiptLayout.MODE_NOTE_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
            )
        }
    }
}

@Composable
private fun ContinuationBand(
    document: ReceiptDocument,
    page: ReceiptPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(ReceiptLayout.CONTINUATION_HEADER_HEIGHT_PT))
            .insideBottomRule(ptDp)
            .padding(
                horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT),
                vertical = ptDp(ReceiptLayout.BLOCK_VERTICAL_PADDING_PT),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "RECEIPT ${document.receiptNo} (continued)",
            style = sheetTextStyle(
                ptSp, ReceiptLayout.CONTINUATION_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "Date: ${document.dateLabel}",
            style = sheetTextStyle(
                ptSp, ReceiptLayout.META_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
        )
    }
}

@Composable
private fun TableHeaderRow(ptDp: (Float) -> Dp, ptSp: (Float) -> TextUnit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(ReceiptLayout.TABLE_HEADER_HEIGHT_PT))
            .background(ShadedRow)
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .padding(horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Applied to",
            style = sheetTextStyle(
                ptSp, ReceiptLayout.TABLE_HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "Amount",
            style = sheetTextStyle(
                ptSp, ReceiptLayout.TABLE_HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
        )
    }
}

@Composable
private fun AllocationRow(
    allocation: ReceiptAllocationRow,
    plannedRowHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Plan's wrap-counted row height as the minimum: laid-out
            // content can still expand the row, but a wrapped label
            // budgets exactly what the pagination reserved.
            .heightIn(min = ptDp(plannedRowHeightPt))
            .insideBottomRule(ptDp)
            .padding(horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Label pinned to the PDF's nominal width
        // (ALLOCATION_LABEL_WIDTH_PT) so preview and PDF break
        // long labels identically (fix round 1, Important 1); the
        // weighted spacer pushes the amount to the right edge.
        Text(
            text = allocation.label,
            style = sheetTextStyle(
                ptSp, ReceiptLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(ReceiptLayout.ALLOCATION_LABEL_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = Money(allocation.amountPaise).formatInr(),
            style = sheetTextStyle(
                ptSp, ReceiptLayout.TABLE_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
        )
    }
}

@Composable
private fun SignatureBlock(
    document: ReceiptDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    val hasAllocations = document.allocations.isNotEmpty()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(ReceiptLayout.SIGNATURE_HEIGHT_PT))
            .padding(horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT)),
    ) {
        if (hasAllocations) {
            Spacer(modifier = Modifier.height(ptDp(8f)))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(ptDp(RULE_WIDTH_PT))
                    .background(Ink),
            )
            Spacer(modifier = Modifier.height(ptDp(7f)))
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Total applied to dues",
                    style = sheetTextStyle(
                        ptSp, ReceiptLayout.SIGNATURE_FONT_SIZE_PT, FontWeight.SemiBold,
                    ),
                    color = Ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = Money(document.appliedTotalPaise).formatInr(),
                    style = sheetTextStyle(
                        ptSp,
                        ReceiptLayout.SIGNATURE_TOTAL_AMOUNT_FONT_SIZE_PT,
                        FontWeight.Bold,
                    ),
                    color = Ink,
                )
            }
            Spacer(modifier = Modifier.height(ptDp(20f)))
        } else {
            Spacer(modifier = Modifier.height(ptDp(4f)))
        }
        Text(
            text = "For ${document.companyName}",
            style = sheetTextStyle(
                ptSp, ReceiptLayout.SIGNATURE_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(ptDp(15f)))
        Box(
            modifier = Modifier
                .align(Alignment.End)
                .width(ptDp(ReceiptLayout.SIGNATURE_RULE_WIDTH_PT))
                .height(ptDp(RULE_WIDTH_PT))
                .background(Ink),
        )
        Spacer(modifier = Modifier.height(ptDp(1f)))
        Text(
            text = "Authorised Signatory",
            style = sheetTextStyle(
                ptSp, ReceiptLayout.SIGNATURE_LABEL_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PageFooter(
    page: ReceiptPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = ptDp(ReceiptLayout.MARGIN_PT),
                end = ptDp(ReceiptLayout.MARGIN_PT),
                bottom = ptDp(ReceiptLayout.MARGIN_PT),
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ptDp(RULE_WIDTH_PT))
                .background(Ink),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = ptDp(ReceiptLayout.INNER_PADDING_PT),
                    vertical = ptDp(2f),
                ),
        ) {
            Text(
                text = RECEIPT_FOOTER_TEXT,
                style = sheetTextStyle(
                    ptSp, ReceiptLayout.FOOTER_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "Page ${page.pageNumber} of ${page.pageCount}",
                style = sheetTextStyle(
                    ptSp, ReceiptLayout.FOOTER_PAGE_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
            )
        }
    }
}
