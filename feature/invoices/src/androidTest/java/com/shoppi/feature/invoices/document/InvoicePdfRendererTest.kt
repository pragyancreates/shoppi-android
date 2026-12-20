package com.shoppi.feature.invoices.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.StoredInvoiceLine
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * InvoicePdfRenderer device tests (M12 Task 7): real PdfDocument
 * output parsed back with PdfRenderer, mirroring the LabelPrintTest
 * harness (cache temp file, PdfRenderer, bitmap dark-pixel density).
 * Fixtures reuse the InvoiceLayoutPlanTest minimal shape (1/10/30
 * simple lines) so renderer page counts pin the plan's page counts.
 */
@RunWith(AndroidJUnit4::class)
class InvoicePdfRendererTest {

    private fun simpleLine(n: Int, rateInclusivePaise: Long = 11800L) = StoredInvoiceLine(
        id = "line-$n",
        position = n,
        itemId = "item-$n",
        description = "Synthetic line item " + n.toString().padStart(2, '0'),
        modelNo = null,
        hsnSac = null,
        quantityMilli = 1000L,
        unit = "Nos",
        rateInclusivePaise = rateInclusivePaise,
        gstRatePercent = 18,
        discountBps = 0,
        taxableAmountPaise = 100000L,
        cgstAmountPaise = 9000L,
        sgstAmountPaise = 9000L,
        igstAmountPaise = 0L,
        lineTotalPaise = 118000L,
        serials = emptyList(),
        isStockTracked = false,
        serviceNote = null,
    )

    private fun minimalDetail(
        lines: List<StoredInvoiceLine>,
        buyerName: String = "Asha Traders",
        grandTotalPaiseOverride: Long? = null,
    ) = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-1",
            invoiceNo = "INV-2026-001",
            invoiceDateIso = "2026-12-10",
            buyerName = buyerName,
            grandTotalPaise = grandTotalPaiseOverride ?: (118000L * lines.size),
            amountPaidPaise = 0L,
            balanceDuePaise = grandTotalPaiseOverride ?: (118000L * lines.size),
            paymentStatus = PaymentStatus.UNPAID,
        ),
        buyer = InvoiceBuyerInput(
            name = buyerName,
            phone = "",
            address = "",
            gstin = "",
            stateName = "",
            stateCode = "",
            placeOfSupplyName = "",
            placeOfSupplyCode = "",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100000L * lines.size,
        cgstTotalPaise = 9000L * lines.size,
        sgstTotalPaise = 9000L * lines.size,
        igstTotalPaise = 0L,
        roundOffPaise = 0L,
        partyId = "cust-1",
        sellerName = "Test Store",
        sellerGstin = "19ABCDE1234F1Z5",
        sellerAddressLines = listOf("1 Main St"),
        sellerStateName = "West Bengal",
        sellerCity = "",
        sellerStateCode = "19",
        sellerPincode = "",
        sellerPhone = "",
        sellerEmail = "",
        sellerBankName = "",
        sellerBankAccountHolder = "",
        sellerBankAccountNumber = "",
        sellerBankBranch = "",
        sellerBankIfsc = "",
        lines = lines,
    )

    /** Records whether close() was called; the renderer must never close its output. */
    private class CloseTrackingOutputStream(delegate: OutputStream) : FilterOutputStream(delegate) {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    private fun generatePdf(
        context: Context,
        document: InvoiceDocument,
        plan: InvoiceLayoutPlan,
        pageIndices: List<Int> = plan.pages.indices.toList(),
    ): File {
        val file = File.createTempFile("shoppi-invoice", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                InvoicePdfRenderer.writePdfTo(
                    context = context,
                    document = document,
                    plan = plan,
                    output = output,
                    pageIndices = pageIndices,
                )
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        return file
    }

    /** Renders every page of [file] to a 595x842 bitmap (points = px at 72dpi). */
    private fun renderPages(file: File): List<Bitmap> {
        val bitmaps = mutableListOf<Bitmap>()
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                assertThat(renderer.pageCount).isGreaterThan(0)
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        assertThat(page.width).isEqualTo(595)
                        assertThat(page.height).isEqualTo(842)
                        val bitmap = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmaps += bitmap
                    }
                }
            }
        }
        return bitmaps
    }

    private fun darkPixels(bitmap: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        var dark = 0
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val pixel = bitmap.getPixel(x, y)
                val green = (pixel shr 8) and 0xFF
                if (green < 128) dark++
            }
        }
        return dark
    }

    private fun darkPixels(bitmap: Bitmap): Int =
        darkPixels(bitmap, 0, 0, bitmap.width, bitmap.height)

    @Test
    fun oneLinePdfMatchesPlanAndDoesNotCloseOutput() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = buildInvoiceDocument(minimalDetail(listOf(simpleLine(1))))
        val plan = planInvoicePages(document)
        val file = File.createTempFile("shoppi-invoice", ".pdf", context.cacheDir)
        try {
            val raw = FileOutputStream(file)
            val tracked = CloseTrackingOutputStream(raw)
            try {
                InvoicePdfRenderer.writePdfTo(
                    context = context,
                    document = document,
                    plan = plan,
                    output = tracked,
                    pageIndices = plan.pages.indices.toList(),
                )
                assertThat(tracked.closed).isFalse()
            } finally {
                tracked.close()
            }
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(plan.pages.size)
            assertThat(plan.pages).hasSize(1)
            assertThat(darkPixels(bitmaps[0])).isGreaterThan(400)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun tenLinePdfMatchesPlanAndEveryPageNonBlank() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = buildInvoiceDocument(minimalDetail((1..10).map { simpleLine(it) }))
        val plan = planInvoicePages(document)
        val file = generatePdf(context, document, plan)
        try {
            assertThat(plan.pages).hasSize(1)
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(plan.pages.size)
            bitmaps.forEach { bitmap ->
                assertThat(darkPixels(bitmap)).isGreaterThan(400)
                bitmap.recycle()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun thirtyLinePdfHasSummaryOnFinalPage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = buildInvoiceDocument(minimalDetail((1..30).map { simpleLine(it) }))
        val plan = planInvoicePages(document)
        val file = generatePdf(context, document, plan)
        try {
            assertThat(plan.pages).hasSize(2)
            assertThat(plan.pages.last().showsSummary).isTrue()
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(plan.pages.size)
            bitmaps.forEach { bitmap ->
                assertThat(darkPixels(bitmap)).isGreaterThan(400)
            }
            // Page 2 rows end above the page midpoint (continuation band
            // + items header + 9 rows), so ink in the lower half can
            // only come from the summary block drawn on the final page.
            val summaryRegionDark = darkPixels(bitmaps[1], 0, 421, 595, 842)
            assertThat(summaryRegionDark).isGreaterThan(200)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun indicBuyerNameBandHasInkNotSpaces() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Devanagari buyer name. Geist has no Indic glyphs, so
        // StaticLayout falls back to platform fonts; this asserts
        // only the brief-minimal claim (name-band ink, not spaces) —
        // it does not by itself prove correct shaping. Buyer block
        // for the minimal fixture: top
        // 36 + headerHeightPt(99.4) = 135.4, height 39.3; the NAME line
        // follows the 6pt padding and the 11.7pt LABEL line, so its
        // glyphs sit around y 154..170 (inside the block borders).
        val indicName = "\u0906\u0936\u093E \u0935\u094D\u092F\u093E\u092A\u093E\u0930\u0940"
        val document = buildInvoiceDocument(minimalDetail(listOf(simpleLine(1)), buyerName = indicName))
        val plan = planInvoicePages(document)
        val file = generatePdf(context, document, plan)
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(plan.pages.size)
            assertThat(darkPixels(bitmaps[0])).isGreaterThan(400)
            val buyerNameDark = darkPixels(bitmaps[0], 40, 154, 400, 170)
            assertThat(buyerNameDark).isGreaterThan(20)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    /** Y of the items table top on page 1, from plan block heights. */
    private fun itemsTopPt(plan: InvoiceLayoutPlan): Float =
        InvoiceLayout.MARGIN_PT + plan.headerHeightPt + plan.buyerHeightPt +
            InvoiceLayout.ITEMS_HEADER_HEIGHT_PT

    private fun amountColumnLeftPt(): Float =
        InvoiceLayout.MARGIN_PT + InvoiceLayout.COLUMN_SL_WIDTH_PT +
            InvoiceLayout.COLUMN_DESCRIPTION_WIDTH_PT + InvoiceLayout.COLUMN_QUANTITY_WIDTH_PT +
            InvoiceLayout.COLUMN_RATE_INCL_WIDTH_PT + InvoiceLayout.COLUMN_RATE_TAXABLE_WIDTH_PT +
            InvoiceLayout.COLUMN_PER_WIDTH_PT + InvoiceLayout.COLUMN_DISCOUNT_WIDTH_PT

    @Test
    fun subsetWriteWithSecondPageOnlyRendersThatPage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = buildInvoiceDocument(minimalDetail((1..30).map { simpleLine(it) }))
        val plan = planInvoicePages(document)
        assertThat(plan.pages).hasSize(2)
        val file = generatePdf(context, document, plan, pageIndices = listOf(1))
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            assertThat(darkPixels(bitmaps[0])).isGreaterThan(400)
            // Page 2 of the 30-line fixture carries rows + summary;
            // summary ink sits in the lower half of the page.
            assertThat(darkPixels(bitmaps[0], 0, 421, 595, 842)).isGreaterThan(200)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun croreGrandTotalFitsOneLineAboveGapBand() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Rs 1,00,00,000.00 = 1,000,000,000 paise (whole rupees):
        // Dv12 label drops ".00" -> rupee sign + "1,00,00,000" at
        // 10pt mono, fitting the 78.28pt Amount column on one line.
        val document = buildInvoiceDocument(
            minimalDetail(
                listOf(simpleLine(1)),
                grandTotalPaiseOverride = 1_000_000_000L,
            ),
        )
        assertThat(formatGrandTotalLabel(document.grandTotal))
            .isEqualTo("\u20B9 1,00,00,000")
        val plan = planInvoicePages(document)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsSummary).isTrue()
        val file = generatePdf(context, document, plan)
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            val bitmap = bitmaps[0]
            assertThat(darkPixels(bitmap)).isGreaterThan(400)
            // Band coordinates from InvoiceLayout constants + plan
            // heights: grand row top = items top + the one fragment
            // (28pt) + totals rows before grand (Total + tax rows +
            // optional Round Off, one TABLE line each). Grand row
            // allotment = GRAND line (15.6pt); the 10pt amount's
            // laid-out line (13pt) fits inside it, so the row bottom
            // stays at grandTop + 15.6 and the 6pt summary gap band
            // below must be completely blank (words start below it).
            val tableLinePt =
                InvoiceLayout.TABLE_FONT_SIZE_PT * InvoiceLayout.LINE_HEIGHT_FACTOR
            val totalsBeforeGrand = (
                1 + document.taxRows.size + if (document.roundOff != null) 1 else 0
                ) * tableLinePt
            val fragmentsHeightPt =
                plan.pages[0].fragments.sumOf { it.heightPt.toDouble() }.toFloat()
            val grandTopPt = itemsTopPt(plan) + fragmentsHeightPt + totalsBeforeGrand
            val grandBottomPt = grandTopPt +
                InvoiceLayout.GRAND_FONT_SIZE_PT * InvoiceLayout.LINE_HEIGHT_FACTOR
            val gapBottomPt = grandBottomPt + InvoiceLayout.SUMMARY_SECTION_GAP_PT
            val gapDark = darkPixels(
                bitmap, 0, ceil(grandBottomPt).toInt(), 595, floor(gapBottomPt).toInt(),
            )
            assertThat(gapDark).isEqualTo(0)
            // The grand amount itself has ink inside the Amount
            // column band of the grand row.
            val amountLeftPt = amountColumnLeftPt()
            val grandDark = darkPixels(
                bitmap,
                amountLeftPt.roundToInt(),
                ceil(grandTopPt).toInt(),
                (amountLeftPt + InvoiceLayout.COLUMN_AMOUNT_WIDTH_PT).roundToInt(),
                floor(grandBottomPt).toInt(),
            )
            assertThat(grandDark).isGreaterThan(0)
            // Words row starts right below the gap band (legit ink).
            val wordsTopPt = gapBottomPt
            val wordsDark = darkPixels(
                bitmap,
                InvoiceLayout.MARGIN_PT.roundToInt(),
                ceil(wordsTopPt).toInt(),
                (InvoiceLayout.MARGIN_PT + InvoiceLayout.CONTENT_WIDTH_PT / 2f).roundToInt(),
                floor(
                    wordsTopPt + InvoiceLayout.BODY_FONT_SIZE_PT *
                        InvoiceLayout.LINE_HEIGHT_FACTOR,
                ).toInt(),
            )
            assertThat(wordsDark).isGreaterThan(0)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun lakhRateWrapStaysInsideFragmentRow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Rate-incl label "1,00,000.00" (11 mono chars at 10pt,
        // ~66pt) exceeds the 60pt Rate (Incl. of Tax) column and
        // wraps to two lines (laid out 26pt <= the 28pt fragment
        // floor), so the second line lands inside the fragment row
        // and nothing spills below the row bottom.
        val document = buildInvoiceDocument(
            minimalDetail(listOf(simpleLine(1, rateInclusivePaise = 10_000_000L))),
        )
        assertThat(document.lines[0].rateInclusiveLabel).isEqualTo("1,00,000.00")
        val plan = planInvoicePages(document)
        assertThat(plan.pages).hasSize(1)
        val fragment = plan.pages[0].fragments.single()
        assertThat(fragment.heightPt).isWithin(0.05f).of(InvoiceLayout.ROW_MIN_HEIGHT_PT)
        val file = generatePdf(context, document, plan)
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            val bitmap = bitmaps[0]
            assertThat(darkPixels(bitmap)).isGreaterThan(400)
            // Rate (Incl. of Tax) column interior (3pt inset from
            // the boundary rules at its edges). Bands from layout
            // constants: row top = items top; wrapped line 2 sits
            // one TABLE line (13pt) below the row top; the strip
            // 2..11pt below the row bottom lies in the totals
            // "Total" row, whose Rate-column cells are empty.
            val tableLinePt =
                InvoiceLayout.TABLE_FONT_SIZE_PT * InvoiceLayout.LINE_HEIGHT_FACTOR
            val rowTopPt = itemsTopPt(plan)
            val rowBottomPt = rowTopPt + fragment.heightPt
            val rateLeftPt = InvoiceLayout.MARGIN_PT + InvoiceLayout.COLUMN_SL_WIDTH_PT +
                InvoiceLayout.COLUMN_DESCRIPTION_WIDTH_PT + InvoiceLayout.COLUMN_QUANTITY_WIDTH_PT
            val innerLeft = (rateLeftPt + 3f).roundToInt()
            val innerRight = (rateLeftPt + InvoiceLayout.COLUMN_RATE_INCL_WIDTH_PT - 3f)
                .roundToInt()
            val secondLineDark = darkPixels(
                bitmap,
                innerLeft,
                ceil(rowTopPt + tableLinePt).toInt(),
                innerRight,
                floor(rowTopPt + 2 * tableLinePt).toInt(),
            )
            assertThat(secondLineDark).isGreaterThan(0)
            val belowRowDark = darkPixels(
                bitmap,
                innerLeft,
                ceil(rowBottomPt + 2f).toInt(),
                innerRight,
                floor(rowBottomPt + 11f).toInt(),
            )
            assertThat(belowRowDark).isEqualTo(0)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }
}
