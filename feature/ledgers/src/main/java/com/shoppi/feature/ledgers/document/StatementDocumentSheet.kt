package com.shoppi.feature.ledgers.document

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
    lineHeight = ptSp(sizePt * StatementLayout.LINE_HEIGHT_FACTOR),
)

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

/** Top-edge rule drawn inside the bounds (adds no layout height). */
@Composable
private fun Modifier.insideTopRule(ptDp: (Float) -> Dp): Modifier {
    val strokePx = with(LocalDensity.current) { ptDp(RULE_WIDTH_PT).toPx() }
    return drawBehind {
        drawLine(
            color = Ink,
            start = Offset(0f, strokePx / 2f),
            end = Offset(size.width, strokePx / 2f),
            strokeWidth = strokePx,
        )
    }
}

/**
 * Compose A4 preview of a planned statement document (M14 Task 7,
 * spec section 8; adapted from M13 ReceiptDocumentSheet): each
 * planned page renders as a paper-white sheet (white/black ink in
 * both themes, no dynamic color) scaled from the available width
 * (scale = sheetWidthDp / 595.28). Every planned block carries its
 * [StatementPagePlan] height as a minimum (header, opening strip,
 * each table row, totals) so laid-out content expands it instead
 * of being discarded, and table cells pin the
 * [StatementLayout] column widths at zero horizontal cell padding
 * (rules drawn inside cell bounds), so preview wraps exactly
 * where the plan budgeted. Dates render `dd MMM yyyy` in both
 * renderers (spec B5); money is Indian-grouped ₹ via
 * [Money.formatInr]; payment mode falls back to "-" and applied-to
 * joins with ", " (web statement-pdf.ts:407-408).
 */
@Composable
fun StatementDocumentSheet(
    document: StatementDocument,
    plan: List<StatementPagePlan>,
    modifier: Modifier = Modifier,
    zoomState: ShoppiDocumentZoomState = rememberShoppiDocumentZoomState(),
    showResetChrome: Boolean = true,
) {
    val canonical = rememberShoppiDocumentScale()
    val ptDp = canonical.ptDp
    val ptSp = canonical.ptSp
    // D9: canonical real-sp content; fit/zoom is a UI transform only.
    val pageCount = plan.size.coerceAtLeast(1)
    val contentHeight = StatementLayout.PAGE_HEIGHT_PT.dp * pageCount + 16.dp * (pageCount - 1)
    ShoppiDocumentPreview(
        contentWidth = StatementLayout.PAGE_WIDTH_PT.dp,
        contentHeight = contentHeight,
        modifier = modifier.fillMaxWidth(),
        description = "Statement document preview",
        zoomState = zoomState,
        showResetChrome = showResetChrome,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            plan.forEach { page ->
                StatementDocumentPage(document, page, ptDp, ptSp)
            }
        }
    }
}

@Composable
private fun StatementDocumentPage(
    document: StatementDocument,
    page: StatementPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Box(
        modifier = Modifier
            .width(StatementLayout.PAGE_WIDTH_PT.dp)
            .height(ptDp(StatementLayout.PAGE_HEIGHT_PT))
            .background(Color.White)
            .border(1.dp, SheetEdge)
            .testTag("statementDocumentPage-${page.pageNumber}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = ptDp(StatementLayout.MARGIN_PT),
                    vertical = ptDp(StatementLayout.MARGIN_PT),
                ),
        ) {
            TitleBand(page, ptDp, ptSp)
            if (page.isFirst) {
                FirstHeader(document, page, ptDp, ptSp)
            } else {
                ContinuationBand(document, page, ptDp, ptSp)
            }
            if (page.showsOpening && document.opening != null) {
                OpeningStrip(document.opening, page, ptDp, ptSp)
            }
            if (page.showsInvoicesHeader) {
                InvoiceHeaderRow(ptDp, ptSp)
                page.invoiceIndexes.forEachIndexed { position, index ->
                    InvoiceRow(
                        invoice = document.invoices[index],
                        plannedRowHeightPt = page.invoiceRowHeightsPt.getOrElse(position) {
                            StatementLayout.ROW_HEIGHT_PT
                        },
                        ptDp = ptDp,
                        ptSp = ptSp,
                    )
                }
            }
            if (page.showsPaymentsHeader) {
                PaymentsHeaderRow(ptDp, ptSp)
                page.paymentIndexes.forEachIndexed { position, index ->
                    PaymentRow(
                        payment = document.payments[index],
                        plannedRowHeightPt = page.paymentRowHeightsPt.getOrElse(position) {
                            StatementLayout.ROW_HEIGHT_PT
                        },
                        ptDp = ptDp,
                        ptSp = ptSp,
                    )
                }
            }
            if (page.showsTotals) {
                TotalsBlock(document, page, ptDp, ptSp)
            }
        }
        PageFooter(
            document = document,
            page = page,
            ptDp = ptDp,
            ptSp = ptSp,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun TitleBand(
    page: StatementPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ptDp(StatementLayout.TITLE_HEIGHT_PT))
            .border(ptDp(RULE_WIDTH_PT), Ink),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (page.isFirst) {
                "STATEMENT OF ACCOUNT"
            } else {
                "STATEMENT OF ACCOUNT (CONTINUED)"
            },
            style = sheetTextStyle(ptSp, StatementLayout.TITLE_FONT_SIZE_PT, FontWeight.Bold),
            color = Ink,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * First-page header: company letterhead block, one section gap,
 * then the customer block — the whole column carries the plan's
 * computed header height (below the title) as its minimum.
 */
@Composable
private fun FirstHeader(
    document: StatementDocument,
    page: StatementPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(
                min = ptDp(page.headerHeightPt - StatementLayout.TITLE_HEIGHT_PT),
            )
            .insideBottomRule(ptDp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = ptDp(StatementLayout.INNER_PADDING_PT),
                    vertical = ptDp(StatementLayout.BLOCK_VERTICAL_PADDING_PT),
                ),
        ) {
            Column(modifier = Modifier.width(ptDp(StatementLayout.COMPANY_COLUMN_WIDTH_PT))) {
                if (document.company.name.isNotBlank()) {
                    Text(
                        text = document.company.name,
                        style = sheetTextStyle(
                            ptSp, StatementLayout.COMPANY_NAME_FONT_SIZE_PT, FontWeight.Bold,
                        ),
                        color = Ink,
                    )
                }
                document.company.addressLines.forEach { row ->
                    Text(
                        text = row,
                        style = sheetTextStyle(
                            ptSp, StatementLayout.COMPANY_TEXT_FONT_SIZE_PT, FontWeight.Normal,
                        ),
                        color = Ink,
                    )
                }
                document.company.gstin?.let { gstin ->
                    Text(
                        text = "GSTIN: $gstin",
                        style = sheetTextStyle(
                            ptSp, StatementLayout.COMPANY_TEXT_FONT_SIZE_PT, FontWeight.SemiBold,
                        ),
                        color = Ink,
                    )
                }
                val contact = statementCompanyContact(document)
                if (contact.isNotEmpty()) {
                    Text(
                        text = contact,
                        style = sheetTextStyle(
                            ptSp, StatementLayout.COMPANY_TEXT_FONT_SIZE_PT, FontWeight.Normal,
                        ),
                        color = Ink,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = statementAsOfText(document),
                style = sheetTextStyle(
                    ptSp, StatementLayout.AS_OF_FONT_SIZE_PT, FontWeight.SemiBold,
                ),
                color = Ink,
                textAlign = TextAlign.End,
                modifier = Modifier.width(ptDp(StatementLayout.AS_OF_COLUMN_WIDTH_PT)),
            )
        }
        Spacer(modifier = Modifier.height(ptDp(StatementLayout.HEADER_SECTION_GAP_PT)))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ptDp(StatementLayout.INNER_PADDING_PT)),
        ) {
            if (document.customer.name.isNotBlank()) {
                Text(
                    text = "To: ${document.customer.name}",
                    style = sheetTextStyle(
                        ptSp, StatementLayout.CUSTOMER_NAME_FONT_SIZE_PT, FontWeight.Bold,
                    ),
                    color = Ink,
                    modifier = Modifier.width(ptDp(StatementLayout.CUSTOMER_COLUMN_WIDTH_PT)),
                )
            }
            val joinedAddress = document.customer.addressLines.joinToString(", ")
            if (joinedAddress.isNotEmpty()) {
                Text(
                    text = joinedAddress,
                    style = sheetTextStyle(
                        ptSp, StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                    modifier = Modifier.width(ptDp(StatementLayout.CUSTOMER_COLUMN_WIDTH_PT)),
                )
            }
            document.customer.phone?.let { phone ->
                Text(
                    text = "Phone: $phone",
                    style = sheetTextStyle(
                        ptSp, StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                    modifier = Modifier.width(ptDp(StatementLayout.CUSTOMER_COLUMN_WIDTH_PT)),
                )
            }
            val meta = statementCustomerMeta(document)
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = sheetTextStyle(
                        ptSp, StatementLayout.CUSTOMER_TEXT_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                    modifier = Modifier.width(ptDp(StatementLayout.CUSTOMER_COLUMN_WIDTH_PT)),
                )
            }
        }
    }
}

@Composable
private fun ContinuationBand(
    document: StatementDocument,
    page: StatementPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(
                min = ptDp(
                    page.headerHeightPt - StatementLayout.TITLE_HEIGHT_PT,
                ),
            )
            .insideBottomRule(ptDp)
            .padding(
                horizontal = ptDp(StatementLayout.INNER_PADDING_PT),
                vertical = ptDp(StatementLayout.BLOCK_VERTICAL_PADDING_PT),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = document.customer.name,
            style = sheetTextStyle(
                ptSp, StatementLayout.CONTINUATION_NAME_FONT_SIZE_PT, FontWeight.Bold,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.CONTINUATION_NAME_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = statementAsOfText(document),
            style = sheetTextStyle(
                ptSp, StatementLayout.AS_OF_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.CONTINUATION_AS_OF_WIDTH_PT)),
        )
    }
}

@Composable
private fun OpeningStrip(
    opening: StatementOpeningRow,
    page: StatementPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(page.openingHeightPt))
            .background(ShadedRow)
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .padding(
                start = ptDp(StatementLayout.INNER_PADDING_PT),
                end = ptDp(StatementLayout.RIGHT_INSET_PT),
                top = ptDp(StatementLayout.BLOCK_VERTICAL_PADDING_PT),
                bottom = ptDp(StatementLayout.BLOCK_VERTICAL_PADDING_PT),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.width(ptDp(StatementLayout.OPENING_TEXT_WIDTH_PT))) {
            Text(
                text = statementOpeningLabel(opening),
                style = sheetTextStyle(
                    ptSp, StatementLayout.OPENING_LABEL_FONT_SIZE_PT, FontWeight.SemiBold,
                ),
                color = Ink,
            )
            opening.note?.let { note ->
                Text(
                    text = note,
                    style = sheetTextStyle(
                        ptSp, StatementLayout.OPENING_NOTE_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = Money(opening.amountPaise).formatInr(),
            style = sheetTextStyle(
                ptSp, StatementLayout.OPENING_LABEL_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.OPENING_AMOUNT_WIDTH_PT)),
        )
    }
}

@Composable
private fun InvoiceHeaderRow(ptDp: (Float) -> Dp, ptSp: (Float) -> TextUnit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(StatementLayout.TABLE_HEADER_HEIGHT_PT))
            .background(ShadedRow)
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .padding(
                start = ptDp(StatementLayout.INNER_PADDING_PT),
                end = ptDp(StatementLayout.RIGHT_INSET_PT),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Date",
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_DATE_WIDTH_PT)),
        )
        Text(
            text = "Invoice No",
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_NO_WIDTH_PT)),
        )
        Text(
            text = "Invoice Total",
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_TOTAL_WIDTH_PT)),
        )
        Text(
            text = "Paid",
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_PAID_WIDTH_PT)),
        )
        Text(
            text = "Balance Due",
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_BALANCE_WIDTH_PT)),
        )
    }
}

@Composable
private fun InvoiceRow(
    invoice: StatementInvoiceRow,
    plannedRowHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Plan's wrap-counted row height as the minimum: laid-out
            // content can still expand the row, but a wrapped
            // invoice number budgets exactly what pagination reserved.
            .heightIn(min = ptDp(plannedRowHeightPt))
            .insideBottomRule(ptDp)
            .padding(
                start = ptDp(StatementLayout.INNER_PADDING_PT),
                end = ptDp(StatementLayout.RIGHT_INSET_PT),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = statementDateLabel(invoice.dateIso),
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_DATE_WIDTH_PT)),
        )
        Text(
            text = invoice.invoiceNo,
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_NO_WIDTH_PT)),
        )
        Text(
            text = Money(invoice.totalPaise).formatInr(),
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_TOTAL_WIDTH_PT)),
        )
        Text(
            text = Money(invoice.paidPaise).formatInr(),
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_PAID_WIDTH_PT)),
        )
        Text(
            text = Money(invoice.duePaise).formatInr(),
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.INVOICE_BALANCE_WIDTH_PT)),
        )
    }
}

@Composable
private fun PaymentsHeaderRow(ptDp: (Float) -> Dp, ptSp: (Float) -> TextUnit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(StatementLayout.PAYMENTS_HEADER_HEIGHT_PT))
            .padding(horizontal = ptDp(StatementLayout.INNER_PADDING_PT)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Payments received (reference)",
            style = sheetTextStyle(
                ptSp, StatementLayout.PAYMENTS_HEADER_FONT_SIZE_PT, FontWeight.Bold,
            ),
            color = Ink,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = STATEMENT_PAYMENTS_CAPTION,
            style = sheetTextStyle(
                ptSp, StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun PaymentRow(
    payment: StatementPaymentRow,
    plannedRowHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(plannedRowHeightPt))
            .insideBottomRule(ptDp)
            .padding(
                start = ptDp(StatementLayout.INNER_PADDING_PT),
                end = ptDp(StatementLayout.RIGHT_INSET_PT),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = statementDateLabel(payment.dateIso),
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.PAYMENT_DATE_WIDTH_PT)),
        )
        Text(
            text = payment.receiptNo,
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.PAYMENT_RECEIPT_WIDTH_PT)),
        )
        Text(
            text = payment.mode ?: "-",
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.PAYMENT_MODE_WIDTH_PT)),
        )
        Text(
            text = payment.appliedTo.joinToString(", "),
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            modifier = Modifier.width(ptDp(StatementLayout.APPLIED_TO_WIDTH_PT)),
        )
        Text(
            text = Money(payment.amountPaise).formatInr(),
            style = sheetTextStyle(
                ptSp, StatementLayout.TABLE_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(StatementLayout.PAYMENT_AMOUNT_WIDTH_PT)),
        )
    }
}

/**
 * Indivisible totals block (final page): the no-outstanding line
 * when `!hasOutstanding`, the adjustment row only when
 * `adjustmentPaise != 0`, the bold total, the amount in words
 * (always), and the reference note — at the plan's computed height
 * as its minimum.
 */
@Composable
private fun TotalsBlock(
    document: StatementDocument,
    page: StatementPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(page.totalsHeightPt))
            .insideTopRule(ptDp)
            .padding(
                horizontal = ptDp(StatementLayout.INNER_PADDING_PT),
                vertical = ptDp(StatementLayout.BLOCK_VERTICAL_PADDING_PT),
            ),
    ) {
        if (!document.hasOutstanding) {
            Text(
                text = "No outstanding dues.",
                style = sheetTextStyle(
                    ptSp, StatementLayout.TOTALS_FONT_SIZE_PT, FontWeight.SemiBold,
                ),
                color = Ink,
            )
        }
        if (document.adjustmentPaise != 0L) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Other balance adjustment",
                    style = sheetTextStyle(
                        ptSp, StatementLayout.TOTALS_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = Money(document.adjustmentPaise).formatInr(),
                    style = sheetTextStyle(
                        ptSp, StatementLayout.TOTALS_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Total outstanding",
                style = sheetTextStyle(
                    ptSp, StatementLayout.TOTALS_TOTAL_FONT_SIZE_PT, FontWeight.Bold,
                ),
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = Money(document.totalDuePaise).formatInr(),
                style = sheetTextStyle(
                    ptSp, StatementLayout.TOTALS_TOTAL_FONT_SIZE_PT, FontWeight.Bold,
                ),
                color = Ink,
                modifier = Modifier.testTag("statementDocumentTotal"),
            )
        }
        Text(
            text = statementTotalsWordsText(document),
            style = sheetTextStyle(
                ptSp, StatementLayout.TOTALS_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
        )
        Text(
            text = STATEMENT_TOTALS_NOTE,
            style = sheetTextStyle(
                ptSp, StatementLayout.PAYMENTS_CAPTION_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
        )
    }
}

@Composable
private fun PageFooter(
    document: StatementDocument,
    page: StatementPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = ptDp(StatementLayout.MARGIN_PT),
                end = ptDp(StatementLayout.MARGIN_PT),
                bottom = ptDp(StatementLayout.MARGIN_PT),
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ptDp(RULE_WIDTH_PT))
                .background(Ink),
        )
        // Company contact on its OWN line above the two footer
        // sentences (Task 8 sheet↔PDF consistency; the PDF footer
        // draws the same composition). No maxLines clip: a long
        // phone/email wraps instead of truncating.
        val contact = listOfNotNull(document.company.phone, document.company.email)
            .joinToString(" · ")
        if (contact.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = ptDp(StatementLayout.INNER_PADDING_PT),
                        vertical = ptDp(2f),
                    ),
            ) {
                Text(
                    text = contact,
                    style = sheetTextStyle(
                        ptSp, StatementLayout.FOOTER_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = ptDp(StatementLayout.INNER_PADDING_PT),
                    vertical = ptDp(2f),
                ),
        ) {
            Text(
                text = STATEMENT_FOOTER_TEXT,
                style = sheetTextStyle(
                    ptSp, StatementLayout.FOOTER_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "Page ${page.pageNumber} of ${page.pageCount}",
                style = sheetTextStyle(
                    ptSp, StatementLayout.FOOTER_PAGE_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = ptDp(StatementLayout.INNER_PADDING_PT),
                    vertical = ptDp(2f),
                ),
        ) {
            Text(
                text = STATEMENT_TALLY_FOOTER_TEXT,
                style = sheetTextStyle(
                    ptSp, StatementLayout.FOOTER_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
