package com.shoppi.feature.daybook.document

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
import com.shoppi.model.daybook.daybookDisplayDate

private val Ink = Color.Black
private val ShadedRow = Color(0xFFF5F5F5)
private val SheetEdge = Color(0xFFE0E0E0)

private const val RULE_WIDTH_PT: Float = 0.75f

// Renderer-only metrics mirroring DaybookPdfRenderer (web
// daybook-pdf.ts literals DaybookLayout does not carry): the shared
// line-height factor (plan LINE_HEIGHT_PT 10.4 = 8pt x 1.3) and the
// totals heading/amount size (web 8.5pt bold).
private const val LINE_HEIGHT_FACTOR: Float = 1.3f
private const val TOTALS_HEADING_FONT_SIZE_PT: Float = 8.5f
private const val TOTALS_AMOUNT_FONT_SIZE_PT: Float = 8.5f

// Web geometry (daybook-pdf.ts:44-50,151-162): first cell inset 6pt
// from the content edge; 2pt gaps between text columns; meta left
// column fit width 260 with the right column at pageWidth/2 + 8
// (245.64pt wide) one name-line (13pt) lower.
private const val DATE_INSET_PT: Float = 6f
private const val META_INSET_PT: Float = 8f
private const val META_LEFT_WIDTH_PT: Float = 260f
private const val META_RIGHT_WIDTH_PT: Float = 245.64f
private const val META_RIGHT_OFFSET_BELOW_NAME_PT: Float = 13f
private const val META_STACK_TOP_PAD_PT: Float = 4f

// Debit/credit money columns share one box: debit's fixed 70pt
// column starts 2pt after particulars; credit's right edge sits
// 4pt inside the content edge. The two 70pt columns overlap by
// 6.72pt in the web absolute geometry, so they are overlaid in a
// Box (debit start-aligned, credit end-aligned) instead of laid
// out sequentially — each still wraps at its planned 70pt width.
private const val MONEY_BOX_WIDTH_PT: Float =
    DaybookLayout.CREDIT_RIGHT_X_PT -
        (DaybookLayout.DEBIT_RIGHT_X_PT - DaybookLayout.MONEY_COLUMN_WIDTH_PT)

private fun sheetTextStyle(
    ptSp: (Float) -> TextUnit,
    sizePt: Float,
    weight: FontWeight,
): TextStyle = TextStyle(
    fontFamily = Geist,
    fontWeight = weight,
    fontSize = ptSp(sizePt),
    lineHeight = ptSp(sizePt * LINE_HEIGHT_FACTOR),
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
 * Compose A4 preview of a planned daybook document (M15 Task 10;
 * adapted from M14 StatementDocumentSheet / M13
 * ReceiptDocumentSheet): each planned page renders as a paper-white
 * sheet (white/black ink in both themes, no dynamic color) scaled
 * from the available width (scale = sheetWidthDp / 595.28). Every
 * planned block carries its planned height as a minimum (title,
 * meta/continuation band, table header, each wrap-counted row,
 * totals) so laid-out content expands it instead of being
 * discarded; cells pin the [DaybookLayout] column widths at zero
 * horizontal cell padding, so preview wraps exactly where the plan
 * budgeted. Budget=draw: the date cell is single-line (never
 * wrapped); other cells wrap at their planned widths; the fixed
 * 70pt money columns are overlaid in one box (see
 * [MONEY_BOX_WIDTH_PT]); particulars render verbatim —
 * `paymentMode` is never drawn or appended; money is ₹ via
 * [Money.formatInr] with `-` on the blank side (web parity).
 */
@Composable
fun DaybookDocumentSheet(
    document: DaybookDocument,
    plan: DaybookPlan,
    modifier: Modifier = Modifier,
    zoomState: ShoppiDocumentZoomState = rememberShoppiDocumentZoomState(),
    showResetChrome: Boolean = true,
) {
    val canonical = rememberShoppiDocumentScale()
    val ptDp = canonical.ptDp
    val ptSp = canonical.ptSp
    // D9: canonical real-sp content; fit/zoom is a UI transform only.
    // Dynamic planned meta carried in firstHeaderHeightPt
    // (= TITLE + meta + TABLE_HEADER, floored at the 68pt
    // baseline): the sheet's MetaBlock minimum is this planned
    // meta, never a fixed 68pt, so a long letterhead pushes the
    // first-page rows to exactly the top the plan paginated from.
    val plannedMetaHeightPt = maxOf(
        DaybookLayout.META_HEIGHT_PT,
        plan.firstHeaderHeightPt -
            DaybookLayout.TITLE_HEIGHT_PT -
            DaybookLayout.TABLE_HEADER_HEIGHT_PT,
    )
    val pageCount = plan.pages.size.coerceAtLeast(1)
    val contentHeight = DaybookLayout.PAGE_HEIGHT_PT.dp * pageCount + 16.dp * (pageCount - 1)
    ShoppiDocumentPreview(
        contentWidth = DaybookLayout.PAGE_WIDTH_PT.dp,
        contentHeight = contentHeight,
        modifier = modifier.fillMaxWidth(),
        description = "Daybook document preview",
        zoomState = zoomState,
        showResetChrome = showResetChrome,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            plan.pages.forEach { page ->
                DaybookDocumentPage(document, page, plannedMetaHeightPt, ptDp, ptSp)
            }
        }
    }
}

@Composable
private fun DaybookDocumentPage(
    document: DaybookDocument,
    page: DaybookPagePlan,
    plannedMetaHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Box(
        modifier = Modifier
            .width(DaybookLayout.PAGE_WIDTH_PT.dp)
            .height(ptDp(DaybookLayout.PAGE_HEIGHT_PT))
            .background(Color.White)
            .border(1.dp, SheetEdge)
            .testTag("daybookDocumentPage-${page.pageNumber}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = ptDp(DaybookLayout.MARGIN_PT),
                    vertical = ptDp(DaybookLayout.MARGIN_PT),
                ),
        ) {
            TitleBand(page, ptDp, ptSp)
            if (page.isFirst) {
                MetaBlock(document, plannedMetaHeightPt, ptDp, ptSp)
            } else {
                ContinuationBand(document, ptDp, ptSp)
            }
            if (page.showsTableHeader) {
                TableHeaderRow(ptDp, ptSp)
                page.entryIndexes.forEachIndexed { position, index ->
                    EntryRow(
                        entry = document.entries[index],
                        plannedRowHeightPt = page.entryRowHeightsPt.getOrElse(position) {
                            DaybookLayout.ROW_MIN_HEIGHT_PT
                        },
                        ptDp = ptDp,
                        ptSp = ptSp,
                    )
                }
            }
            if (page.showsTotals) {
                TotalsBlock(document, ptDp, ptSp)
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
private fun TitleBand(
    page: DaybookPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(DaybookLayout.TITLE_HEIGHT_PT))
            .border(ptDp(RULE_WIDTH_PT), Ink),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (page.isFirst) {
                "DAYBOOK STATEMENT"
            } else {
                "DAYBOOK STATEMENT (CONTINUED)"
            },
            style = sheetTextStyle(ptSp, DaybookLayout.TITLE_FONT_SIZE_PT, FontWeight.Bold),
            color = Ink,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun MetaBlock(
    document: DaybookDocument,
    plannedMetaHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Planned dynamic meta as the minimum (never fixed 68pt):
            // laid-out letterhead content can still expand the block,
            // but nothing the plan budgeted is ever discarded.
            .heightIn(min = ptDp(plannedMetaHeightPt))
            .insideBottomRule(ptDp)
            .padding(
                start = ptDp(META_INSET_PT),
                end = ptDp(META_INSET_PT),
                top = ptDp(META_STACK_TOP_PAD_PT),
                bottom = ptDp(META_STACK_TOP_PAD_PT),
            ),
    ) {
        Column(modifier = Modifier.width(ptDp(META_LEFT_WIDTH_PT))) {
            Text(
                text = document.companyName.ifBlank { "SHOPPI" },
                style = sheetTextStyle(
                    ptSp, DaybookLayout.COMPANY_NAME_FONT_SIZE_PT, FontWeight.Bold,
                ),
                color = Ink,
            )
            document.companyAddressRows.forEach { row ->
                Text(
                    text = row,
                    style = sheetTextStyle(
                        ptSp, DaybookLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                )
            }
            document.companyGstin?.let { gstin ->
                Text(
                    text = "GSTIN: $gstin",
                    style = sheetTextStyle(
                        ptSp, DaybookLayout.META_FONT_SIZE_PT, FontWeight.SemiBold,
                    ),
                    color = Ink,
                )
            }
            document.companyPhone?.let { phone ->
                Text(
                    text = "Phone: $phone",
                    style = sheetTextStyle(
                        ptSp, DaybookLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Column(
            modifier = Modifier
                .width(ptDp(META_RIGHT_WIDTH_PT))
                .padding(top = ptDp(META_RIGHT_OFFSET_BELOW_NAME_PT)),
        ) {
            Text(
                text = "Period: ${document.periodLabel}",
                style = sheetTextStyle(
                    ptSp, DaybookLayout.META_FONT_SIZE_PT, FontWeight.SemiBold,
                ),
                color = Ink,
            )
            Text(
                text = "Generated: ${daybookDisplayDate(document.generatedDateLabel)}",
                style = sheetTextStyle(
                    ptSp, DaybookLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
            )
        }
    }
}

@Composable
private fun ContinuationBand(
    document: DaybookDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(DaybookLayout.CONTINUATION_PERIOD_HEIGHT_PT))
            .insideBottomRule(ptDp)
            .padding(horizontal = ptDp(META_INSET_PT)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Period: ${document.periodLabel}",
            style = sheetTextStyle(
                ptSp, DaybookLayout.META_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
        )
    }
}

/**
 * The overlaid fixed-70pt money columns (see [MONEY_BOX_WIDTH_PT]):
 * debit right-aligned ending at DEBIT_RIGHT_X, credit right-aligned
 * ending at CREDIT_RIGHT_X, each wrapping at its own 70pt width.
 */
@Composable
private fun MoneyPair(
    debitText: String,
    creditText: String,
    style: TextStyle,
    ptDp: (Float) -> Dp,
) {
    Box(modifier = Modifier.width(ptDp(MONEY_BOX_WIDTH_PT))) {
        Text(
            text = debitText,
            style = style,
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(ptDp(DaybookLayout.MONEY_COLUMN_WIDTH_PT)),
        )
        Text(
            text = creditText,
            style = style,
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(ptDp(DaybookLayout.MONEY_COLUMN_WIDTH_PT)),
        )
    }
}

@Composable
private fun TableHeaderRow(ptDp: (Float) -> Dp, ptSp: (Float) -> TextUnit) {
    val style = sheetTextStyle(
        ptSp, DaybookLayout.HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(DaybookLayout.TABLE_HEADER_HEIGHT_PT))
            .background(ShadedRow)
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .padding(start = ptDp(DATE_INSET_PT)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Date", style = style, color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.DATE_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        Text(
            text = "Type", style = style, color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.TYPE_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        Text(
            text = "Voucher No", style = style, color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.VOUCHER_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        Text(
            text = "Party", style = style, color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.PARTY_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        Text(
            text = "Particulars", style = style, color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.PARTICULARS_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        MoneyPair("Debit (Rs.)", "Credit (Rs.)", style, ptDp)
    }
}

@Composable
private fun EntryRow(
    entry: DaybookDocumentEntry,
    plannedRowHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    val body = sheetTextStyle(ptSp, DaybookLayout.BODY_FONT_SIZE_PT, FontWeight.Normal)
    val bodySemibold = sheetTextStyle(
        ptSp, DaybookLayout.BODY_FONT_SIZE_PT, FontWeight.SemiBold,
    )
    val money = sheetTextStyle(ptSp, DaybookLayout.MONEY_FONT_SIZE_PT, FontWeight.Normal)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Plan's wrap-counted row height as the minimum: laid-out
            // content can still expand the row, but nothing the plan
            // budgeted is ever discarded.
            .heightIn(min = ptDp(plannedRowHeightPt))
            .insideBottomRule(ptDp)
            .padding(start = ptDp(DATE_INSET_PT)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Date single-line by contract (budget=draw): never wrapped.
        Text(
            text = entry.dateLabel,
            style = body,
            color = Ink,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(ptDp(DaybookLayout.DATE_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        Text(
            text = entry.voucherType,
            style = bodySemibold,
            color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.TYPE_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        Text(
            text = entry.voucherNo,
            style = bodySemibold,
            color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.VOUCHER_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        Text(
            text = entry.partyName,
            style = body,
            color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.PARTY_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        // Particulars verbatim: paymentMode is NOT appended here
        // (documents carry no mode column; list rows keep theirs).
        Text(
            text = entry.particulars,
            style = body,
            color = Ink,
            modifier = Modifier.width(ptDp(DaybookLayout.PARTICULARS_WIDTH_PT)),
        )
        Spacer(modifier = Modifier.width(ptDp(DaybookLayout.COLUMN_GAP_PT)))
        MoneyPair(
            debitText = entry.debitPaise?.let { Money(it).formatInr() } ?: "-",
            creditText = entry.creditPaise?.let { Money(it).formatInr() } ?: "-",
            style = money,
            ptDp = ptDp,
        )
    }
}

/**
 * Indivisible totals block (final page, planned 78pt minimum): top
 * rule, heading, then Total Debit / Total Credit / Voucher Count
 * label-amount rows. The stack (~60pt) fits the fixed 78pt box the
 * plan reserved whole.
 */
@Composable
private fun TotalsBlock(
    document: DaybookDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(DaybookLayout.TOTALS_HEIGHT_PT))
            .insideTopRule(ptDp)
            .padding(
                horizontal = ptDp(6f),
                vertical = ptDp(6f),
            ),
    ) {
        Text(
            text = "Totals for filtered view",
            style = sheetTextStyle(ptSp, TOTALS_HEADING_FONT_SIZE_PT, FontWeight.Bold),
            color = Ink,
        )
        Spacer(modifier = Modifier.height(ptDp(4f)))
        TotalsRow(
            label = "Total Debit:",
            amountText = Money(document.totals.debitPaise).formatInr(),
            ptDp = ptDp,
            ptSp = ptSp,
        )
        Spacer(modifier = Modifier.height(ptDp(3f)))
        TotalsRow(
            label = "Total Credit:",
            amountText = Money(document.totals.creditPaise).formatInr(),
            ptDp = ptDp,
            ptSp = ptSp,
        )
        Spacer(modifier = Modifier.height(ptDp(3f)))
        TotalsRow(
            label = "Voucher Count:",
            amountText = document.totals.voucherCount.toString(),
            ptDp = ptDp,
            ptSp = ptSp,
        )
    }
}

@Composable
private fun TotalsRow(
    label: String,
    amountText: String,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = sheetTextStyle(
                ptSp, DaybookLayout.META_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = amountText,
            style = sheetTextStyle(ptSp, TOTALS_AMOUNT_FONT_SIZE_PT, FontWeight.Bold),
            color = Ink,
        )
    }
}

@Composable
private fun PageFooter(
    page: DaybookPagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = ptDp(DaybookLayout.MARGIN_PT),
                end = ptDp(DaybookLayout.MARGIN_PT),
                bottom = ptDp(DaybookLayout.MARGIN_PT),
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ptDp(RULE_WIDTH_PT))
                .background(Ink),
        )
        Text(
            text = "Page ${page.pageNumber} of ${page.pageCount}",
            style = sheetTextStyle(
                ptSp, DaybookLayout.HEADER_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = ptDp(2f)),
        )
    }
}
