@file:OptIn(ExperimentalLayoutApi::class)

package com.shoppi.feature.purchaseorders.document

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiDocumentResetButton
import com.shoppi.designsystem.components.ShoppiDocumentPreview
import com.shoppi.designsystem.components.ShoppiDocumentZoomState
import com.shoppi.designsystem.components.rememberShoppiDocumentZoomState
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.rememberShoppiDocumentScale
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion
import com.shoppi.designsystem.theme.Geist
import com.shoppi.designsystem.theme.ShoppiSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private val Ink = Color.Black
private val ShadedRow = Color(0xFFF5F5F5)
private val SheetEdge = Color(0xFFE0E0E0)

private const val RULE_WIDTH_PT: Float = 0.75f

// Renderer-only metric mirroring PurchaseOrderPdfRenderer (the
// shared line-height factor: plan LINE_HEIGHT_PT 10.4 = 8pt x
// 1.3, M13-M15 sheet precedent).
private const val LINE_HEIGHT_FACTOR: Float = 1.3f

// Web geometry (POPrintView.tsx): meta stacks inset 8pt from
// the content edges; meta column widths/pads are the pinned
// PurchaseOrderLayout constants the plan wrap-counts.
private const val META_INSET_PT: Float = 8f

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
 * Compose A4 preview of a planned PO document (M16 Task 12;
 * cloned from M15 DaybookDocumentSheet adapted from M14
 * StatementDocumentSheet / M13 ReceiptDocumentSheet): each
 * planned page renders as a paper-white sheet (white/black ink
 * in both themes, no dynamic color) scaled from the available
 * width (scale = sheetWidthDp / 595.28). Every planned block
 * carries its planned height as a minimum (title, meta,
 * table header repeated on continuation pages, each
 * wrap-counted row, totals + notes) so laid-out content
 * expands it instead of being discarded — never-discard
 * `max(planned, laidOut)`; cells pin the
 * [PurchaseOrderLayout] column widths at zero horizontal cell
 * padding, so preview wraps exactly where the plan budgeted.
 * Budget=draw: the title band is single-line (`Purchase
 * Order` + PO number); totals are single-line at full content
 * width within the named pads; notes are drawn through
 * [normalizedPurchaseOrderNotes] so the block occupies exactly
 * the lines the plan counted (blank lines collapse, see the
 * helper KDoc). Money cells are the builder's stored-paise
 * display strings verbatim.
 */
@Composable
fun PurchaseOrderDocumentSheet(
    document: PurchaseOrderDocument,
    plan: PurchaseOrderPlan,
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
        PurchaseOrderLayout.META_HEIGHT_PT,
        (plan.firstHeaderHeightPt -
            PurchaseOrderLayout.TITLE_HEIGHT_PT -
            PurchaseOrderLayout.TABLE_HEADER_HEIGHT_PT).toFloat(),
    )
    val pageCount = plan.pages.size.coerceAtLeast(1)
    val contentHeight = PurchaseOrderLayout.PAGE_HEIGHT_PT.dp * pageCount + 16.dp * (pageCount - 1)
    ShoppiDocumentPreview(
        contentWidth = PurchaseOrderLayout.PAGE_WIDTH_PT.dp,
        contentHeight = contentHeight,
        modifier = modifier.fillMaxWidth(),
        description = "Purchase order document preview",
        zoomState = zoomState,
        showResetChrome = showResetChrome,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            plan.pages.forEach { page ->
                PurchaseOrderDocumentPage(
                    document, page, plannedMetaHeightPt, plan.totalsHeightPt,
                    plan.notesHeightPt, ptDp, ptSp,
                )
            }
        }
    }
}

@Composable
private fun PurchaseOrderDocumentPage(
    document: PurchaseOrderDocument,
    page: PurchaseOrderPagePlan,
    plannedMetaHeightPt: Float,
    plannedTotalsHeightPt: Float,
    plannedNotesHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Box(
        modifier = Modifier
            .width(PurchaseOrderLayout.PAGE_WIDTH_PT.dp)
            .height(ptDp(PurchaseOrderLayout.PAGE_HEIGHT_PT))
            .background(Color.White)
            .border(1.dp, SheetEdge)
            .testTag("purchaseOrderDocumentPage-${page.pageNumber}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = ptDp(PurchaseOrderLayout.MARGIN_PT),
                    vertical = ptDp(PurchaseOrderLayout.MARGIN_PT),
                ),
        ) {
            TitleBand(document, ptDp, ptSp)
            if (page.isFirst) {
                MetaBlock(document, plannedMetaHeightPt, ptDp, ptSp)
            }
            // Continuation pages carry no extra band (PO rows
            // top = MARGIN + TITLE + TABLE_HEADER): the table
            // header row repeats directly under the title band.
            TableHeaderRow(ptDp, ptSp)
            page.lineIndexes.forEachIndexed { position, index ->
                LineRow(
                    line = document.lines[index],
                    plannedRowHeightPt = page.lineRowHeightsPt.getOrElse(position) {
                        PurchaseOrderLayout.ROW_MIN_HEIGHT_PT
                    },
                    ptDp = ptDp,
                    ptSp = ptSp,
                )
            }
            if (page.showsTotal) {
                TotalsBlock(document, plannedTotalsHeightPt, ptDp, ptSp)
                NotesBlock(document, plannedNotesHeightPt, ptDp, ptSp)
            }
        }
        PageFooter(
            document = document,
            ptDp = ptDp,
            ptSp = ptSp,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun TitleBand(
    document: PurchaseOrderDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    // One 12pt line (Task 11 header-field contract, never
    // wrap-counted): title left, PO number right.
    val style = sheetTextStyle(ptSp, PurchaseOrderLayout.TITLE_FONT_SIZE_PT, FontWeight.Bold)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(PurchaseOrderLayout.TITLE_HEIGHT_PT))
            .border(ptDp(RULE_WIDTH_PT), Ink)
            .padding(horizontal = ptDp(6f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Purchase Order",
            style = style,
            color = Ink,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = document.poNumber,
            style = style,
            color = Ink,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun MetaBlock(
    document: PurchaseOrderDocument,
    plannedMetaHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Planned dynamic meta as the minimum (never fixed
            // 68pt): laid-out letterhead content can still
            // expand the block, but nothing the plan budgeted
            // is ever discarded.
            .heightIn(min = ptDp(plannedMetaHeightPt))
            .insideBottomRule(ptDp)
            .padding(
                start = ptDp(META_INSET_PT),
                end = ptDp(META_INSET_PT),
                top = ptDp(PurchaseOrderLayout.META_STACK_PAD_PT),
                bottom = ptDp(PurchaseOrderLayout.META_STACK_PAD_PT),
            ),
    ) {
        Column(modifier = Modifier.width(ptDp(PurchaseOrderLayout.META_LEFT_WIDTH_PT))) {
            Text(
                text = document.companyName.ifBlank { "SHOPPI" },
                style = sheetTextStyle(
                    ptSp, PurchaseOrderLayout.COMPANY_NAME_FONT_SIZE_PT, FontWeight.Bold,
                ),
                color = Ink,
            )
            document.companyAddressRows.forEach { row ->
                Text(
                    text = row,
                    style = sheetTextStyle(
                        ptSp, PurchaseOrderLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                )
            }
            document.companyGstin?.let { gstin ->
                Text(
                    text = "GSTIN: $gstin",
                    style = sheetTextStyle(
                        ptSp, PurchaseOrderLayout.META_FONT_SIZE_PT, FontWeight.SemiBold,
                    ),
                    color = Ink,
                )
            }
            document.companyPhone?.let { phone ->
                Text(
                    text = "Phone: $phone",
                    style = sheetTextStyle(
                        ptSp, PurchaseOrderLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Column(
            modifier = Modifier
                .width(ptDp(PurchaseOrderLayout.META_RIGHT_WIDTH_PT))
                .padding(top = ptDp(PurchaseOrderLayout.META_RIGHT_OFFSET_BELOW_NAME_PT)),
        ) {
            Text(
                text = "Status: ${document.statusLabel}",
                style = sheetTextStyle(
                    ptSp, PurchaseOrderLayout.META_FONT_SIZE_PT, FontWeight.SemiBold,
                ),
                color = Ink,
            )
            Text(
                text = "Supplier: ${document.supplierName}",
                style = sheetTextStyle(
                    ptSp, PurchaseOrderLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
            )
            Text(
                text = "Created: ${document.createdDisplay}",
                style = sheetTextStyle(
                    ptSp, PurchaseOrderLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                ),
                color = Ink,
            )
            document.expectedDisplay?.let { expected ->
                Text(
                    text = "Expected: $expected",
                    style = sheetTextStyle(
                        ptSp, PurchaseOrderLayout.META_FONT_SIZE_PT, FontWeight.Normal,
                    ),
                    color = Ink,
                )
            }
        }
    }
}

@Composable
private fun TableHeaderRow(ptDp: (Float) -> Dp, ptSp: (Float) -> TextUnit) {
    val style = sheetTextStyle(
        ptSp, PurchaseOrderLayout.HEADER_FONT_SIZE_PT, FontWeight.SemiBold,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(PurchaseOrderLayout.TABLE_HEADER_HEIGHT_PT))
            .background(ShadedRow)
            .border(ptDp(RULE_WIDTH_PT), Ink),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Item", style = style, color = Ink,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.ITEM_WIDTH_PT)),
        )
        Text(
            text = "SKU / Model", style = style, color = Ink,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.SKU_MODEL_WIDTH_PT)),
        )
        Text(
            text = "Qty Ordered", style = style, color = Ink, textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.QTY_WIDTH_PT)),
        )
        Text(
            text = "Unit Cost", style = style, color = Ink, textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.UNIT_COST_WIDTH_PT)),
        )
        Text(
            text = "Line Total", style = style, color = Ink, textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.LINE_TOTAL_WIDTH_PT)),
        )
    }
}

@Composable
private fun LineRow(
    line: POPrintLine,
    plannedRowHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    val body = sheetTextStyle(ptSp, PurchaseOrderLayout.BODY_FONT_SIZE_PT, FontWeight.Normal)
    val money = sheetTextStyle(ptSp, PurchaseOrderLayout.MONEY_FONT_SIZE_PT, FontWeight.Normal)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Plan's wrap-counted row height as the minimum:
            // laid-out content can still expand the row, but
            // nothing the plan budgeted is ever discarded.
            .heightIn(min = ptDp(plannedRowHeightPt))
            .insideBottomRule(ptDp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = line.itemName,
            style = body,
            color = Ink,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.ITEM_WIDTH_PT)),
        )
        Text(
            text = line.skuOrModel,
            style = body,
            color = Ink,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.SKU_MODEL_WIDTH_PT)),
        )
        Text(
            text = line.quantityOrderedDisplay,
            style = money,
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.QTY_WIDTH_PT)),
        )
        Text(
            text = line.unitCostDisplay,
            style = money,
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.UNIT_COST_WIDTH_PT)),
        )
        Text(
            text = line.lineTotalDisplay,
            style = money,
            color = Ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(ptDp(PurchaseOrderLayout.LINE_TOTAL_WIDTH_PT)),
        )
    }
}

/**
 * Indivisible single-line totals block (final page, planned
 * minimum from [PurchaseOrderPlan.totalsHeightPt]): top rule,
 * then `Total` left and the stored header amount right-aligned
 * at the content edge on one money line, within the named pads
 * ([PurchaseOrderLayout.TOTALS_RULE_HEIGHT_PT] +
 * [PurchaseOrderLayout.TOTALS_TOP_PAD_PT] above the line,
 * [PurchaseOrderLayout.TOTALS_BOTTOM_PAD_PT] below) — never
 * inside the 70pt Line Total column (Task 11 contract).
 */
@Composable
private fun TotalsBlock(
    document: PurchaseOrderDocument,
    plannedTotalsHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(plannedTotalsHeightPt))
            .insideTopRule(ptDp)
            .padding(
                top = ptDp(
                    PurchaseOrderLayout.TOTALS_RULE_HEIGHT_PT +
                        PurchaseOrderLayout.TOTALS_TOP_PAD_PT,
                ),
                bottom = ptDp(PurchaseOrderLayout.TOTALS_BOTTOM_PAD_PT),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Total",
            style = sheetTextStyle(
                ptSp, PurchaseOrderLayout.MONEY_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = document.totalDisplay,
            style = sheetTextStyle(
                ptSp, PurchaseOrderLayout.MONEY_FONT_SIZE_PT, FontWeight.Bold,
            ),
            color = Ink,
            textAlign = TextAlign.End,
        )
    }
}

/**
 * Whole Notes block on the final page under the totals
 * (planned minimum from [PurchaseOrderPlan.notesHeightPt]):
 * `Notes` label + body at 8pt over the full content width,
 * [PurchaseOrderLayout.NOTES_BLOCK_PAD_PT] above/below. The
 * body is drawn through [normalizedPurchaseOrderNotes] —
 * whitespace runs (blank lines included) collapse to single
 * spaces — so the laid-out block matches the plan's
 * whitespace-collapsing count exactly and can only expand
 * past the planned minimum, never under-fill it.
 */
@Composable
private fun NotesBlock(
    document: PurchaseOrderDocument,
    plannedNotesHeightPt: Float,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
) {
    val notes = normalizedPurchaseOrderNotes(document.notes) ?: return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ptDp(plannedNotesHeightPt))
            .padding(vertical = ptDp(PurchaseOrderLayout.NOTES_BLOCK_PAD_PT)),
    ) {
        Text(
            text = "Notes",
            style = sheetTextStyle(
                ptSp, PurchaseOrderLayout.NOTES_FONT_SIZE_PT, FontWeight.SemiBold,
            ),
            color = Ink,
        )
        Text(
            text = notes,
            style = sheetTextStyle(
                ptSp, PurchaseOrderLayout.NOTES_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
        )
    }
}

@Composable
private fun PageFooter(
    document: PurchaseOrderDocument,
    ptDp: (Float) -> Dp,
    ptSp: (Float) -> TextUnit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = ptDp(PurchaseOrderLayout.MARGIN_PT),
                end = ptDp(PurchaseOrderLayout.MARGIN_PT),
                bottom = ptDp(PurchaseOrderLayout.MARGIN_PT),
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ptDp(RULE_WIDTH_PT))
                .background(Ink),
        )
        Text(
            text = "Printed from Shoppi · ${document.generatedDisplay}",
            style = sheetTextStyle(
                ptSp, PurchaseOrderLayout.HEADER_FONT_SIZE_PT, FontWeight.Normal,
            ),
            color = Ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = ptDp(2f)),
        )
    }
}

private const val DOCUMENT_PRINT_UNAVAILABLE = "Printing is not available on this device."
private const val DOCUMENT_PRINT_FAILURE = "Could not print the purchase order. Please try again."
private const val DOCUMENT_SHARE_NO_APP = "No app available to share the purchase order."
private const val DOCUMENT_SHARE_FAILURE = "Could not share the purchase order. Please try again."
private const val DOCUMENT_SAVE_FAILURE = "Could not save the purchase order. Please try again."
private const val DOCUMENT_SAVE_AWAIT_TIMEOUT_MS = 10_000L

/**
 * PO PDF preview sheet (M16 Task 12; adapted from M15
 * DaybookPreviewSheet): hosts the planned A4
 * [PurchaseOrderDocumentSheet] pages over the
 * [PurchaseOrderDocumentViewModel] snapshot with Print /
 * Share / Save actions (test tags `purchaseOrderPreview*Button`,
 * mirroring the daybook `daybookPreview*Button` naming).
 *
 * Print/Share/Save are nullable no-arg seams (daybook shape):
 * a supplied callback replaces its action entirely (device
 * tests capture them), and a null callback runs the real
 * default inside this sheet — PrintManager via
 * [PurchaseOrderPrintAdapter.printPurchaseOrder] (job
 * `Purchase order {poNumber}`, ISO A4 / no-margins print
 * attributes), cache-file share via FileProvider +
 * [purchaseOrderShareIntent] chooser ("Share purchase
 * order"), and SAF `CreateDocument("application/pdf")` save
 * under the derived [purchaseOrderPdfFileName] (derived from
 * the loaded document itself — no bounds identity to thread
 * like the daybook). The save result awaits the reload
 * before writing (post-process-death race;
 * [awaitPurchaseOrderDocument] throws on timeout, shown as
 * the in-sheet error card — never a crash). Buttons render
 * enabled once document + plan are loaded and no share/save
 * generation is in flight; failures render the
 * `purchaseOrderPreviewActionError` card and return to idle.
 * The card sits in the fixed header column (not the scroll
 * viewport), so a long preview can never squeeze it (Task 7
 * toast discipline).
 *
 * The pending save file name lives in saveable state
 * (daybook pattern) so recreation between picker launch and
 * result cannot lose which name the chosen URI belongs to.
 */
@Composable
fun PurchaseOrderPreviewSheet(
    viewModel: PurchaseOrderDocumentViewModel,
    onDismiss: () -> Unit,
    onPrint: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onSave: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val document = state.document
    val plan = state.plan
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var actionError by remember { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var pendingSaveFileName by rememberSaveable { mutableStateOf<String?>(null) }
    val currentDocument by rememberUpdatedState(document)
    val currentPlan by rememberUpdatedState(plan)
    // D10: host-owned so reset chrome stays outside the scrolling document.
    val zoomState = rememberShoppiDocumentZoomState()

    val writeSavedPdf: suspend (PurchaseOrderDocument, PurchaseOrderPlan, Uri) -> Unit =
        { doc, pl, uri ->
            withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("No output stream for save URI")
                stream.use { output ->
                    PurchaseOrderPdfRenderer.writePdfTo(
                        context = context,
                        document = doc,
                        plan = pl,
                        output = output,
                        pageIndices = pl.pages.indices.toList(),
                    )
                }
            }
        }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri ->
        val doc = currentDocument
        val pl = currentPlan
        val pendingName = pendingSaveFileName
        pendingSaveFileName = null
        // Null URI is the user cancelling the picker: silent.
        if (uri == null) return@rememberLauncherForActivityResult
        when {
            doc != null && pl != null -> {
                scope.launch {
                    actionBusy = true
                    try {
                        writeSavedPdf(doc, pl, uri)
                        actionError = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        actionError = DOCUMENT_SAVE_FAILURE
                    } finally {
                        actionBusy = false
                    }
                }
            }
            pendingName != null -> {
                // Process death while the picker was open: the
                // pending name survived but the ViewModel is
                // still reloading, so document/plan are null.
                // Await the reload (bounded) instead of failing
                // a valid user choice; the failure card shows
                // only if it never arrives (await timeout
                // throws TimeoutCancellationException, caught
                // specifically before CancellationException).
                scope.launch {
                    actionBusy = true
                    actionError = null
                    try {
                        val awaited = awaitPurchaseOrderDocument(
                            viewModel.uiState,
                            DOCUMENT_SAVE_AWAIT_TIMEOUT_MS,
                        )
                        writeSavedPdf(awaited.first, awaited.second, uri)
                        actionError = null
                    } catch (e: TimeoutCancellationException) {
                        actionError = DOCUMENT_SAVE_FAILURE
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        actionError = DOCUMENT_SAVE_FAILURE
                    } finally {
                        actionBusy = false
                    }
                }
            }
            else -> actionError = DOCUMENT_SAVE_FAILURE
        }
    }

    // Default actions (daybook effectiveOnX shape): each takes
    // the document/plan captured by the button handler; a
    // caller-supplied seam replaces the default wholesale.
    val defaultOnPrint: (PurchaseOrderDocument, PurchaseOrderPlan) -> Unit = { doc, pl ->
        actionError = null
        try {
            PurchaseOrderPrintAdapter.printPurchaseOrder(context, doc, pl)
        } catch (e: IllegalStateException) {
            // Missing PrintManager (adapter contract).
            actionError = DOCUMENT_PRINT_UNAVAILABLE
        } catch (e: Exception) {
            actionError = DOCUMENT_PRINT_FAILURE
        }
    }
    val defaultOnShare: (PurchaseOrderDocument, PurchaseOrderPlan) -> Unit = { doc, pl ->
        actionError = null
        scope.launch {
            actionBusy = true
            try {
                val fileName = purchaseOrderPdfFileName(doc.poNumber)
                val file = withContext(Dispatchers.IO) {
                    val cacheFile = purchaseOrderCacheFile(context, fileName)
                    cacheFile.outputStream().use { output ->
                        PurchaseOrderPdfRenderer.writePdfTo(
                            context = context,
                            document = doc,
                            plan = pl,
                            output = output,
                            pageIndices = pl.pages.indices.toList(),
                        )
                    }
                    cacheFile
                }
                val contentUri = FileProvider.getUriForFile(
                    context,
                    context.packageName + ".fileprovider",
                    file,
                )
                context.startActivity(
                    Intent.createChooser(purchaseOrderShareIntent(contentUri), "Share purchase order"),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: ActivityNotFoundException) {
                actionError = DOCUMENT_SHARE_NO_APP
            } catch (e: Exception) {
                actionError = DOCUMENT_SHARE_FAILURE
            } finally {
                actionBusy = false
            }
        }
    }
    val defaultOnSave: (PurchaseOrderDocument, PurchaseOrderPlan) -> Unit = { doc, _ ->
        actionError = null
        val fileName = purchaseOrderPdfFileName(doc.poNumber)
        pendingSaveFileName = fileName
        try {
            saveLauncher.launch(fileName)
        } catch (e: Exception) {
            pendingSaveFileName = null
            actionError = DOCUMENT_SAVE_FAILURE
        }
    }

    val actionsEnabled = document != null && plan != null && !actionBusy

    ShoppiAdaptiveSheet(onDismiss = onDismiss, modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Purchase Order",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    document?.let { doc ->
                        Text(
                            text = doc.poNumber,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                ShoppiTextButton(
                    text = "Close",
                    onClick = onDismiss,
                    modifier = Modifier.testTag("purchaseOrderPreviewCloseButton"),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.padding(top = ShoppiSpacing.small),
            ) {
                ShoppiButton(
                    text = "Print",
                    onClick = {
                        val doc = document
                        val pl = plan
                        if (doc != null && pl != null) {
                            val seam = onPrint
                            if (seam != null) seam() else defaultOnPrint(doc, pl)
                        }
                    },
                    enabled = actionsEnabled,
                    leadingIcon = ShoppiIcons.Print,
                    modifier = Modifier
                        .testTag("purchaseOrderPreviewPrintButton"),
                )
                ShoppiOutlinedButton(
                    text = "Share",
                    onClick = {
                        val doc = document
                        val pl = plan
                        if (doc != null && pl != null) {
                            val seam = onShare
                            if (seam != null) seam() else defaultOnShare(doc, pl)
                        }
                    },
                    enabled = actionsEnabled,
                    leadingIcon = ShoppiIcons.Share,
                    modifier = Modifier
                        .testTag("purchaseOrderPreviewShareButton"),
                )
                ShoppiOutlinedButton(
                    text = "Save",
                    onClick = {
                        val doc = document
                        val pl = plan
                        if (doc != null && pl != null) {
                            val seam = onSave
                            if (seam != null) seam() else defaultOnSave(doc, pl)
                        }
                    },
                    enabled = actionsEnabled,
                    leadingIcon = ShoppiIcons.Download,
                    modifier = Modifier
                        .testTag("purchaseOrderPreviewSaveButton"),
                )
            }

            if (actionError != null) {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium)
                        .shoppiPoliteLiveRegion()
                        .testTag("purchaseOrderPreviewActionError"),
                ) {
                    Text(
                        text = actionError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(ShoppiSpacing.medium),
                    )
                }
            }

            when {
                state.loadError != null -> {
                    ShoppiErrorState(
                        title = "Failed to load purchase order",
                        message = state.loadError.orEmpty(),
                        onRetry = { viewModel.retry() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.medium)
                            .testTag("purchaseOrderPreviewLoadError"),
                    )
                }
                document == null || plan == null -> {
                    ShoppiLoadingState(
                        message = "Loading purchase order...",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.medium)
                            .testTag("purchaseOrderPreviewLoading"),
                    )
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 600.dp),
                    ) {
                        ShoppiDocumentResetButton(
                            zoomState = zoomState,
                            modifier = Modifier.align(Alignment.End),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(top = ShoppiSpacing.medium),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(max = 720.dp)
                                    .fillMaxWidth(),
                            ) {
                                PurchaseOrderDocumentSheet(
                                    document = document,
                                    plan = plan,
                                    zoomState = zoomState,
                                    showResetChrome = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
