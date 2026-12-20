package com.shoppi.feature.invoices.document

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiDocumentPreview
import com.shoppi.designsystem.components.ShoppiDocumentZoomState
import com.shoppi.designsystem.components.rememberShoppiDocumentZoomState
import com.shoppi.designsystem.components.rememberShoppiDocumentScale
import com.shoppi.designsystem.theme.Geist
import com.shoppi.designsystem.theme.GeistMono
import com.shoppi.model.Money
import java.util.Locale

private val Ink = Color.Black
private val LabelGray = Color(0xFF555555)
private val DetailGray = Color(0xFF444444)
private val ShadedRow = Color(0xFFF5F5F5)
private val SheetEdge = Color(0xFFE0E0E0)

private val ItemColumnWeights: List<Float> = listOf(
    InvoiceLayout.COLUMN_SL_WIDTH_PT,
    InvoiceLayout.COLUMN_DESCRIPTION_WIDTH_PT,
    InvoiceLayout.COLUMN_QUANTITY_WIDTH_PT,
    InvoiceLayout.COLUMN_RATE_INCL_WIDTH_PT,
    InvoiceLayout.COLUMN_RATE_TAXABLE_WIDTH_PT,
    InvoiceLayout.COLUMN_PER_WIDTH_PT,
    InvoiceLayout.COLUMN_DISCOUNT_WIDTH_PT,
    InvoiceLayout.COLUMN_AMOUNT_WIDTH_PT,
).map { it / InvoiceLayout.CONTENT_WIDTH_PT }

private fun sheetTextStyle(
    ptSp: (Float) -> TextUnit,
    sizePt: Float,
    weight: FontWeight,
    mono: Boolean = false,
): TextStyle = TextStyle(
    fontFamily = if (mono) GeistMono else Geist,
    fontWeight = weight,
    fontSize = ptSp(sizePt),
    lineHeight = ptSp(sizePt * InvoiceLayout.LINE_HEIGHT_FACTOR),
)

private fun docLineStyle(
    style: DocTextStyle,
    ptSp: (Float) -> TextUnit,
): Pair<TextStyle, Color> = when (style) {
    DocTextStyle.NAME -> sheetTextStyle(ptSp, InvoiceLayout.NAME_FONT_SIZE_PT, FontWeight.Bold) to Ink
    DocTextStyle.BODY -> sheetTextStyle(ptSp, InvoiceLayout.BODY_FONT_SIZE_PT, FontWeight.Normal) to Ink
    DocTextStyle.BODY_BOLD -> sheetTextStyle(ptSp, InvoiceLayout.BODY_FONT_SIZE_PT, FontWeight.SemiBold) to Ink
    DocTextStyle.LABEL -> sheetTextStyle(ptSp, InvoiceLayout.LABEL_FONT_SIZE_PT, FontWeight.Medium) to LabelGray
    DocTextStyle.DETAIL -> sheetTextStyle(ptSp, InvoiceLayout.DETAIL_FONT_SIZE_PT, FontWeight.Normal) to DetailGray
    DocTextStyle.DETAIL_MONO ->
        sheetTextStyle(ptSp, InvoiceLayout.DETAIL_FONT_SIZE_PT, FontWeight.Normal, mono = true) to DetailGray
}

@Composable
private fun DocLineText(line: DocLine, ptSp: (Float) -> TextUnit) {
    val (style, color) = docLineStyle(line.style, ptSp)
    Text(text = line.text, style = style, color = color)
}

private const val RULE_WIDTH_PT: Float = 0.75f

/**
 * Right-edge rule drawn INSIDE the bounds (Fix round 1 convention,
 * also binding Task 7): vertical separators never consume layout
 * width, so weighted cells keep their full pinned text width.
 */
@Composable
private fun Modifier.insideRightRule(ptDp: (Float) -> Dp): Modifier {
    val strokePx = with(LocalDensity.current) { ptDp(RULE_WIDTH_PT).toPx() }
    return drawBehind {
        drawLine(
            color = Ink,
            start = Offset(size.width - strokePx / 2f, 0f),
            end = Offset(size.width - strokePx / 2f, size.height),
            strokeWidth = strokePx,
        )
    }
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

@Composable
private fun RowScope.TableCell(
    weight: Float,
    ptDp: (Float) -> Dp,
    contentAlignment: Alignment = Alignment.TopStart,
    showRightRule: Boolean = true,
    content: @Composable () -> Unit,
) {
    // Zero horizontal padding (Fix round 1): cell text uses the full
    // pinned column width; the right-edge rule is drawn inside.
    val ruleModifier = if (showRightRule) Modifier.insideRightRule(ptDp) else Modifier
    Box(
        modifier = Modifier
            .weight(weight)
            .fillMaxHeight()
            .then(ruleModifier),
        contentAlignment = contentAlignment,
    ) {
        content()
    }
}

/**
 * Compose A4 preview of a planned invoice document (M12 Task 6,
 * spec sections 6-7, 9): each planned page renders as a paper-white
 * sheet (white/black ink in both themes, no dynamic color) scaled
 * from the available width (scale = sheetWidthDp / 595.28), drawing
 * within the planned block heights (block padding 6pt, fragment
 * heights from the plan, summary line heights + 6pt section gaps,
 * no extra padding). Stateless and public for :app screenshots.
 */
@Composable
fun InvoiceDocumentSheet(
    document: InvoiceDocument,
    plan: InvoiceLayoutPlan,
    modifier: Modifier = Modifier,
    zoomState: ShoppiDocumentZoomState = rememberShoppiDocumentZoomState(),
    showResetChrome: Boolean = true,
) {
    val canonical = rememberShoppiDocumentScale()
    val ptDp = canonical.ptDp
    val ptSp = canonical.ptSp
    // D9: the paper is composed at real sp resolution (no 5sp/fontScale-1
    // pinning). Fit-width and zoom are a UI-layer transform owned by
    // ShoppiDocumentPreview; no PDF/print metric is touched here.
    val pageCount = plan.pages.size.coerceAtLeast(1)
    val contentHeight = InvoiceLayout.PAGE_HEIGHT_PT.dp * pageCount + 16.dp * (pageCount - 1)
    ShoppiDocumentPreview(
        contentWidth = InvoiceLayout.PAGE_WIDTH_PT.dp,
        contentHeight = contentHeight,
        modifier = modifier.fillMaxWidth(),
        description = "Tax invoice document preview",
        zoomState = zoomState,
        showResetChrome = showResetChrome,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            plan.pages.forEach { page ->
                InvoiceDocumentPage(document, page, ptDp, ptSp)
            }
        }
    }
}

@Composable
private fun InvoiceDocumentPage(
    document: InvoiceDocument,
    page: InvoicePagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Box(
        modifier = Modifier
            .width(InvoiceLayout.PAGE_WIDTH_PT.dp)
            .height(ptDp(InvoiceLayout.PAGE_HEIGHT_PT))
            .background(Color.White)
            .border(1.dp, SheetEdge)
            .testTag("documentPage-${page.pageNumber}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = ptDp(InvoiceLayout.MARGIN_PT),
                    vertical = ptDp(InvoiceLayout.MARGIN_PT),
                ),
        ) {
            if (page.isFirst) {
                TitleBand(ptDp, ptSp)
                SellerMetaBlock(document, ptDp, ptSp)
                BuyerBlock(document, ptDp, ptSp)
            } else {
                ContinuationBand(document, page, ptDp, ptSp)
            }
            if (page.showsItemsHeader) {
                ItemsHeaderRow(ptDp, ptSp)
                page.fragments.forEach { fragment ->
                    FragmentRow(document.lines[fragment.lineIndex], fragment, ptDp, ptSp)
                }
            }
            if (page.showsSummary) {
                SummaryBlock(document, ptDp, ptSp)
            }
        }
    }
}

@Composable
private fun TitleBand(ptDp: (Float) -> Dp, ptSp: (Float) -> TextUnit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ptDp(InvoiceLayout.TITLE_BAND_HEIGHT_PT))
            .border(ptDp(RULE_WIDTH_PT), Ink),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "TAX INVOICE",
            style = sheetTextStyle(ptSp, InvoiceLayout.TITLE_FONT_SIZE_PT, FontWeight.Bold),
            color = Ink,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ContinuationBand(
    document: InvoiceDocument,
    page: InvoicePagePlan,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ptDp(InvoiceLayout.CONTINUATION_BAND_HEIGHT_PT))
            .border(ptDp(RULE_WIDTH_PT), Ink),
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "TAX INVOICE (CONTINUED)",
                style = sheetTextStyle(ptSp, InvoiceLayout.LABEL_FONT_SIZE_PT, FontWeight.SemiBold),
                color = Ink,
            )
            Text(
                text = "${document.invoiceNo} | ${document.dateLabel} | Page ${page.pageNumber} of ${page.pageCount}",
                style = sheetTextStyle(ptSp, InvoiceLayout.LABEL_FONT_SIZE_PT, FontWeight.Normal),
                color = Ink,
            )
        }
    }
}

@Composable
private fun MetaLine(
    label: String,
    value: String,
    bold: Boolean,
    ptSp: (Float) -> TextUnit,
) {
    Text(
        text = "$label $value",
        style = sheetTextStyle(
            ptSp,
            InvoiceLayout.BODY_FONT_SIZE_PT,
            if (bold) FontWeight.SemiBold else FontWeight.Normal,
        ),
        color = Ink,
    )
}

@Composable
private fun SellerMetaBlock(
    document: InvoiceDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .height(IntrinsicSize.Max),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .insideRightRule(ptDp)
                .padding(vertical = ptDp(InvoiceLayout.BLOCK_VERTICAL_PADDING_PT)),
        ) {
            document.sellerLines.forEach { line -> DocLineText(line, ptSp) }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(vertical = ptDp(InvoiceLayout.BLOCK_VERTICAL_PADDING_PT)),
        ) {
            MetaLine("Invoice No. :", document.invoiceNo, bold = true, ptSp = ptSp)
            MetaLine("Dated :", document.dateLabel, bold = false, ptSp = ptSp)
            MetaLine(
                "Mode/Terms of Payment :",
                document.paymentTermsLabel,
                bold = false,
                ptSp = ptSp,
            )
        }
    }
}

@Composable
private fun BuyerBlock(
    document: InvoiceDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .padding(vertical = ptDp(InvoiceLayout.BLOCK_VERTICAL_PADDING_PT)),
    ) {
        document.buyerLines.forEach { line -> DocLineText(line, ptSp) }
    }
}

@Composable
private fun ItemsHeaderRow(ptDp: (Float) -> Dp, ptSp: (Float) -> TextUnit) {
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ShadedRow)
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .heightIn(min = ptDp(InvoiceLayout.ITEMS_HEADER_HEIGHT_PT))
            .height(IntrinsicSize.Max)
            .padding(vertical = ptDp(InvoiceLayout.BLOCK_VERTICAL_PADDING_PT)),
    ) {
        labels.forEachIndexed { index, label ->
            val alignment = when (index) {
                1 -> Alignment.TopStart
                7 -> Alignment.TopEnd
                else -> Alignment.TopCenter
            }
            TableCell(ItemColumnWeights[index], ptDp, alignment, showRightRule = index < labels.lastIndex) {
                Text(
                    text = label,
                    style = sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.SemiBold),
                    color = Ink,
                    textAlign = when (index) {
                        1 -> TextAlign.Start
                        7 -> TextAlign.End
                        else -> TextAlign.Center
                    },
                )
            }
        }
    }
}

@Composable
private fun FragmentRow(
    line: DocumentLine,
    fragment: RowFragment,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    val tableStyle = sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal)
    val tableBoldStyle = sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.SemiBold)
    val monoStyle = sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal, mono = true)
    val monoBoldStyle = sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.Medium, mono = true)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(fragment.heightPt))
            .background(Color.White)
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .height(IntrinsicSize.Max),
    ) {
        TableCell(ItemColumnWeights[0], ptDp, Alignment.TopCenter) {
            if (fragment.isFirstFragment) {
                Text(text = "${line.index + 1}", style = tableStyle, color = Ink, textAlign = TextAlign.Center)
            }
        }
        TableCell(ItemColumnWeights[1], ptDp, Alignment.TopStart) {
            Column {
                if (fragment.isFirstFragment) {
                    line.descriptionLines.forEach { text ->
                        Text(text = text, style = tableBoldStyle, color = Ink)
                    }
                }
                line.detailLines
                    .subList(fragment.detailFrom, fragment.detailTo)
                    .forEach { detail -> DocLineText(detail, ptSp) }
            }
        }
        TableCell(ItemColumnWeights[2], ptDp, Alignment.TopCenter) {
            if (fragment.isFirstFragment) {
                Text(text = line.quantityLabel, style = tableBoldStyle, color = Ink, textAlign = TextAlign.Center)
            }
        }
        TableCell(ItemColumnWeights[3], ptDp, Alignment.TopEnd) {
            if (fragment.isFirstFragment) {
                Text(text = line.rateInclusiveLabel, style = monoStyle, color = Ink, textAlign = TextAlign.End)
            }
        }
        TableCell(ItemColumnWeights[4], ptDp, Alignment.TopEnd) {
            if (fragment.isFirstFragment) {
                Text(text = line.rateTaxableLabel, style = monoStyle, color = Ink, textAlign = TextAlign.End)
            }
        }
        TableCell(ItemColumnWeights[5], ptDp, Alignment.TopCenter) {
            if (fragment.isFirstFragment) {
                Text(text = line.perLabel, style = tableStyle, color = Ink, textAlign = TextAlign.Center)
            }
        }
        TableCell(ItemColumnWeights[6], ptDp, Alignment.TopCenter) {
            if (fragment.isFirstFragment) {
                Text(text = line.discountLabel, style = tableStyle, color = Ink, textAlign = TextAlign.Center)
            }
        }
        TableCell(ItemColumnWeights[7], ptDp, Alignment.TopEnd, showRightRule = false) {
            if (fragment.isFirstFragment) {
                Text(text = line.amountLabel, style = monoBoldStyle, color = Ink, textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun SummaryBlock(
    document: InvoiceDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        TotalsRows(document, ptDp, ptSp)
        Spacer(modifier = Modifier.height(ptDp(InvoiceLayout.SUMMARY_SECTION_GAP_PT)))
        WordsRow(document, ptSp)
        Spacer(modifier = Modifier.height(ptDp(InvoiceLayout.SUMMARY_SECTION_GAP_PT)))
        TaxAnalysisBlock(document, ptDp, ptSp)
        Spacer(modifier = Modifier.height(ptDp(InvoiceLayout.SUMMARY_SECTION_GAP_PT)))
        FooterColumns(document, ptDp, ptSp)
        Spacer(modifier = Modifier.height(ptDp(InvoiceLayout.SUMMARY_SECTION_GAP_PT)))
        Text(
            text = FOOTER_NOTE_TEXT,
            style = sheetTextStyle(ptSp, InvoiceLayout.FOOTER_FONT_SIZE_PT, FontWeight.Normal),
            color = LabelGray,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun TotalsRows(
    document: InvoiceDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        TotalsRow(
            label = "Total",
            quantityLabel = document.totalQuantityLabel,
            amountText = document.taxableSubtotal.formatInrPlain(),
            amountBold = true,
            grand = false,
            ptDp = ptDp,
            ptSp = ptSp,
        )
        document.taxRows.forEach { (label, amount) ->
            TotalsRow(
                label = label,
                quantityLabel = null,
                amountText = amount.formatInrPlain(),
                amountBold = false,
                grand = false,
                ptDp = ptDp,
                ptSp = ptSp,
            )
        }
        document.roundOff?.let { roundOff ->
            TotalsRow(
                label = "Round Off",
                quantityLabel = null,
                amountText = roundOff.formatInrPlain(),
                amountBold = false,
                grand = false,
                ptDp = ptDp,
                ptSp = ptSp,
            )
        }
        TotalsRow(
            label = "TOTAL",
            quantityLabel = document.totalQuantityLabel,
            amountText = formatGrandTotalLabel(document.grandTotal),
            amountBold = true,
            grand = true,
            amountTag = "documentGrandTotal",
            ptDp = ptDp,
            ptSp = ptSp,
        )
    }
}

@Composable
private fun TotalsRow(
    label: String,
    quantityLabel: String?,
    amountText: String,
    amountBold: Boolean,
    grand: Boolean,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
    amountTag: String? = null,
) {
    val rowHeightPt = if (grand) {
        InvoiceLayout.GRAND_FONT_SIZE_PT * InvoiceLayout.LINE_HEIGHT_FACTOR
    } else {
        InvoiceLayout.TABLE_FONT_SIZE_PT * InvoiceLayout.LINE_HEIGHT_FACTOR
    }
    val labelStyle = if (grand) {
        sheetTextStyle(ptSp, InvoiceLayout.GRAND_FONT_SIZE_PT, FontWeight.SemiBold)
    } else if (amountBold) {
        sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.SemiBold)
    } else {
        sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal)
    }
    val amountStyle = if (grand) {
        sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.Medium, mono = true)
    } else if (amountBold) {
        sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.Medium, mono = true)
    } else {
        sheetTextStyle(ptSp, InvoiceLayout.TABLE_FONT_SIZE_PT, FontWeight.Normal, mono = true)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(rowHeightPt))
            .background(if (grand) ShadedRow else Color.Transparent)
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .height(IntrinsicSize.Max),
    ) {
        TableCell(ItemColumnWeights[0], ptDp, Alignment.TopStart) {}
        TableCell(ItemColumnWeights[1], ptDp, Alignment.TopEnd) {
            Text(text = label, style = labelStyle, color = Ink, textAlign = TextAlign.End)
        }
        TableCell(ItemColumnWeights[2], ptDp, Alignment.TopCenter) {
            if (quantityLabel != null) {
                Text(
                    text = quantityLabel,
                    style = labelStyle,
                    color = Ink,
                    textAlign = TextAlign.Center,
                )
            }
        }
        TableCell(ItemColumnWeights[3], ptDp, Alignment.TopStart) {}
        TableCell(ItemColumnWeights[4], ptDp, Alignment.TopStart) {}
        TableCell(ItemColumnWeights[5], ptDp, Alignment.TopStart) {}
        TableCell(ItemColumnWeights[6], ptDp, Alignment.TopStart) {}
        TableCell(ItemColumnWeights[7], ptDp, Alignment.TopEnd, showRightRule = false) {
            Text(
                text = amountText,
                style = amountStyle,
                color = Ink,
                textAlign = TextAlign.End,
                modifier = if (amountTag != null) Modifier.testTag(amountTag) else Modifier,
            )
        }
    }
}

@Composable
private fun WordsRow(document: InvoiceDocument, ptSp: (Float) -> TextUnit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "Amount Chargeable (in words): ${document.amountInWords}",
            style = sheetTextStyle(ptSp, InvoiceLayout.BODY_FONT_SIZE_PT, FontWeight.SemiBold),
            color = Ink,
            modifier = Modifier
                .weight(1f)
                .testTag("documentWords"),
        )
        Text(
            text = "E. & O.E",
            style = sheetTextStyle(ptSp, InvoiceLayout.BODY_FONT_SIZE_PT, FontWeight.Normal),
            color = LabelGray,
        )
    }
}

@Composable
private fun TaxAnalysisBlock(
    document: InvoiceDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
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
    val weights = List(headers.size) { 1f / headers.size }
    val rows = document.taxAnalysisRows
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(ptDp(RULE_WIDTH_PT), Ink),
    ) {
        AnalysisRow(
            cells = headers,
            weights = weights,
            interState = document.interState,
            header = true,
            footer = false,
            ptDp = ptDp,
            ptSp = ptSp,
        )
        rows.forEach { row ->
            val cells = if (document.interState) {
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
            AnalysisRow(
                cells = cells,
                weights = weights,
                interState = document.interState,
                header = false,
                footer = false,
                ptDp = ptDp,
                ptSp = ptSp,
            )
        }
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
        AnalysisRow(
            cells = footerCells,
            weights = weights,
            interState = document.interState,
            header = false,
            footer = true,
            ptDp = ptDp,
            ptSp = ptSp,
        )
        Text(
            text = "Tax Amount (in words) : ${document.taxInWords}",
            style = sheetTextStyle(ptSp, InvoiceLayout.BODY_FONT_SIZE_PT, FontWeight.Normal),
            color = Ink,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AnalysisRow(
    cells: List<String>,
    weights: List<Float>,
    interState: Boolean,
    header: Boolean,
    footer: Boolean,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(InvoiceLayout.ANALYSIS_FONT_SIZE_PT * InvoiceLayout.LINE_HEIGHT_FACTOR))
            .background(if (header || footer) ShadedRow else Color.Transparent)
            .height(IntrinsicSize.Max)
            .insideBottomRule(ptDp),
    ) {
        cells.forEachIndexed { index, text ->
            val isMonoColumn = if (interState) {
                index != 1
            } else {
                index != 1 && index != 3
            }
            val style = when {
                header -> sheetTextStyle(ptSp, InvoiceLayout.ANALYSIS_FONT_SIZE_PT, FontWeight.SemiBold)
                footer -> sheetTextStyle(
                    ptSp,
                    InvoiceLayout.ANALYSIS_FONT_SIZE_PT,
                    FontWeight.Medium,
                    mono = true,
                )
                isMonoColumn -> sheetTextStyle(
                    ptSp,
                    InvoiceLayout.ANALYSIS_FONT_SIZE_PT,
                    FontWeight.Normal,
                    mono = true,
                )
                else -> sheetTextStyle(ptSp, InvoiceLayout.ANALYSIS_FONT_SIZE_PT, FontWeight.Normal)
            }
            val alignment = if (footer && index == 0) {
                Alignment.TopStart
            } else {
                Alignment.TopCenter
            }
            TableCell(weights[index], ptDp, alignment, showRightRule = index < cells.lastIndex) {
                Text(
                    text = text,
                    style = style,
                    color = Ink,
                    textAlign = if (footer && index == 0) TextAlign.Start else TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun FooterColumns(
    document: InvoiceDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .insideRightRule(ptDp),
        ) {
            val headingStyle = sheetTextStyle(
                ptSp,
                InvoiceLayout.BODY_FONT_SIZE_PT,
                FontWeight.SemiBold,
            ).copy(textDecoration = TextDecoration.Underline)
            Text(text = "Declaration", style = headingStyle, color = Ink)
            Text(
                text = DECLARATION_TEXT,
                style = sheetTextStyle(ptSp, InvoiceLayout.BODY_FONT_SIZE_PT, FontWeight.Normal),
                color = Ink,
            )
            Text(
                text = DECLARATION_CUSTOMER_TEXT,
                style = sheetTextStyle(ptSp, InvoiceLayout.BODY_FONT_SIZE_PT, FontWeight.Normal),
                color = Ink,
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            document.bankLines.forEach { line -> DocLineText(line, ptSp) }
            val signer = document.signatureSellerName.uppercase(Locale.ROOT)
            Text(
                text = if (signer.isEmpty()) "for" else "for $signer",
                style = sheetTextStyle(ptSp, InvoiceLayout.BODY_FONT_SIZE_PT, FontWeight.SemiBold),
                color = Ink,
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(ptDp(InvoiceLayout.SIGNATURE_SPACE_PT)))
            // Rule drawn inside the label line box (Fix round 1):
            // the plan allots only the LABEL line here, no extra height.
            Box(
                modifier = Modifier
                    .align(Alignment.End)
                    .width(ptDp(InvoiceLayout.SIGNATURE_RULE_WIDTH_PT))
                    .insideTopRule(ptDp),
            ) {
                Text(
                    text = "Authorised Signatory",
                    style = sheetTextStyle(ptSp, InvoiceLayout.LABEL_FONT_SIZE_PT, FontWeight.Medium),
                    color = LabelGray,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(ptDp(InvoiceLayout.SIGNATURE_RULE_WIDTH_PT)),
                )
            }
        }
    }
}
