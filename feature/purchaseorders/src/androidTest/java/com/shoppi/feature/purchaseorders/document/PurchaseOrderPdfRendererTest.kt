package com.shoppi.feature.purchaseorders.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * PurchaseOrderPdfRenderer device tests (M16 Task 12; M15
 * DaybookPdfRendererTest approach): real PdfDocument output
 * parsed back with PdfRenderer (Android's PdfDocument
 * subset-encodes glyphs, so literal text extraction is
 * unreliable; required strings are pinned by ink in their
 * planned bands). Geometry from the Task 11 plan arithmetic
 * (PO Layout): A4 595x842pt rounded, margin 36, title 24, meta
 * floor 68 (short letterhead: firstHeader 112, rows top 148),
 * table header 20, short-row height 16.15 (1 lines x 10.4 +
 * 5 x 1.15), totals 26 single-line full width, notes
 * 4 + (1 label + body) x 10.4 + 4; continuation rows top 80;
 * rows bottom 781.89; footer rule at pageHeight-margin-10 =
 * 795.89 (daybook fixed anchor).
 *
 * Fixtures: minimal (1 line + short notes, 1 page), rich (40
 * short lines + blank-line notes -> 2 pages per the Task 11
 * pagination goldens: page 1 takes 39 rows, the 40th carries
 * totals + whole notes onto page 2). The rich notes contain
 * blank-line paragraph breaks: the plan's wrappedLineCount
 * collapses them (1 body line, 28.8pt budgeted), so the
 * renderer must draw normalized notes
 * ([normalizedPurchaseOrderNotes]) — a verbatim draw would
 * ink two blank lines + paragraphs below the budgeted band
 * (Task 11 re-review carry-over pin).
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrderPdfRendererTest {

    private fun company(): CompanyEntity = CompanyEntity(
        id = "company-1",
        name = "Test Store",
        gstin = "18ABCDE1234F1Z5",
        phone = "9800000001",
        email = null,
        addressLine1 = "1 Main St",
        addressLine2 = null,
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        pincode = "700001",
        invoicePrefix = "INV",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = null,
        onboardingCompletedAt = 1L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun line(
        id: String,
        itemName: String = "Widget",
        sku: String? = "SKU-1",
        quantityOrderedMilli: Long = 2_000L,
        unitCostPaise: Long = 5_900L,
        lineTotalPaise: Long = 11_800L,
    ): PurchaseOrderLine = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po-1",
        itemId = "item-1",
        itemName = itemName,
        sku = sku,
        modelNo = null,
        quantityOrderedMilli = quantityOrderedMilli,
        quantityReceivedMilli = 0L,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
    )

    private fun document(
        lines: List<PurchaseOrderLine>,
        notes: String? = "Handle with care",
        totalCostPaise: Long = 11_800L,
    ): PurchaseOrderDocument {
        val order = PurchaseOrder(
            id = "po-1",
            poNumber = "PO/7",
            supplierId = "supplier-1",
            supplierName = "Asha Suppliers",
            status = PurchaseOrderStatus.SUBMITTED,
            expectedDeliveryDateIso = "2026-12-20",
            notes = notes,
            totalCostPaise = totalCostPaise,
            createdAtMillis = LocalDateTime.of(2026, 12, 14, 12, 0)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            updatedAtMillis = 1L,
            receivedAtMillis = null,
            cancelledAtMillis = null,
            items = lines,
            receipts = emptyList(),
        )
        return purchaseOrderDocument(
            detail = order,
            company = company(),
            generatedDisplay = "Dec 14, 2026 1:30 PM",
        )
    }

    private fun shortLines(count: Int): List<PurchaseOrderLine> =
        List(count) { line(id = "line-${it + 1}") }

    /** Records whether close() was called; the renderer must never close its output. */
    private class CloseTrackingOutputStream(delegate: OutputStream) :
        FilterOutputStream(delegate) {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    private fun generatePdf(
        context: Context,
        document: PurchaseOrderDocument,
        plan: PurchaseOrderPlan,
        pageIndices: List<Int> = plan.pages.indices.toList(),
    ): File {
        val file = File.createTempFile("shoppi-po", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                PurchaseOrderPdfRenderer.writePdfTo(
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

    /** Renders every page of [file] to a 595x842 bitmap (A4 points at 72dpi). */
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
    fun oneLinePdfHasOneA4PageWithHeaderRowsTotalsNotesAndFooter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = document(lines = listOf(line(id = "line-1")))
        val plan = PurchaseOrderLayoutPlan.compute(document)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].lineRowHeightsPt[0]).isWithin(0.01f).of(16.15f)
        assertThat(plan.totalsHeightPt).isWithin(0.01f).of(26f)
        // "Handle with care": 1 body line at notes cap 109.
        assertThat(plan.notesHeightPt).isWithin(0.01f).of(28.8f)
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01).of(112.0)

        val file = File.createTempFile("shoppi-po", ".pdf", context.cacheDir)
        try {
            val raw = FileOutputStream(file)
            val tracked = CloseTrackingOutputStream(raw)
            try {
                PurchaseOrderPdfRenderer.writePdfTo(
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
            assertThat(file.readBytes().take(4).toByteArray().decodeToString())
                .isEqualTo("%PDF")

            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            val bitmap = bitmaps[0]
            assertThat(darkPixels(bitmap)).isGreaterThan(400)

            // Title band (36..60): border rect + Purchase Order /
            // PO/7 on one line.
            assertThat(darkPixels(bitmap, 36, 36, 559, 62)).isGreaterThan(20)
            // Meta block (60..128): company name left, Status /
            // Supplier / Created / Expected right (x from ~306).
            assertThat(darkPixels(bitmap, 44, 62, 300, 128)).isGreaterThan(20)
            assertThat(darkPixels(bitmap, 306, 62, 551, 128)).isGreaterThan(10)
            // Table header band (128..148): shaded rect + labels.
            assertThat(darkPixels(bitmap, 36, 128, 559, 150)).isGreaterThan(20)
            // First (only) line row (148..164.15): item/sku left,
            // qty/unit/line-total right.
            assertThat(darkPixels(bitmap, 36, 150, 351, 164)).isGreaterThan(10)
            assertThat(darkPixels(bitmap, 400, 150, 559, 164)).isGreaterThan(5)
            // Totals block (164.15..190.15), single-line full
            // width: "Total" left, stored amount right.
            assertThat(darkPixels(bitmap, 36, 166, 200, 190)).isGreaterThan(5)
            assertThat(darkPixels(bitmap, 400, 166, 559, 190)).isGreaterThan(5)
            // Notes block (190.15..218.95): label + body.
            assertThat(darkPixels(bitmap, 36, 192, 300, 219)).isGreaterThan(10)
            // Nothing between the notes and the footer rule: the
            // whole final-page stack (row + totals + notes) stays
            // inside its budgeted bands.
            assertThat(darkPixels(bitmap, 36, 224, 559, 790)).isEqualTo(0)
            // Footer (rule 795.89, Printed-from line centered).
            assertThat(darkPixels(bitmap, 36, 794, 559, 824)).isGreaterThan(10)
            assertThat(darkPixels(bitmap, 180, 796, 415, 822)).isGreaterThan(5)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun fortyLinesPdfMatchesTwoPagePlanWithTotalsAndNormalizedNotesOnFinalPage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Blank-line paragraph breaks: plan counts 1 body line
        // (words Alpha/note/Beta/note/Gamma/note at cap 109);
        // verbatim drawing would ink Beta/Gamma ~41.6pt lower,
        // past the budgeted notes band — the zero-ink band below
        // pins the normalization.
        val document = document(
            lines = shortLines(40),
            notes = "Alpha note\n\nBeta note\n\nGamma note",
            totalCostPaise = 11_800L * 40,
        )
        val plan = PurchaseOrderLayoutPlan.compute(document)
        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages[0].lineIndexes).hasSize(39)
        assertThat(plan.pages[1].lineIndexes).containsExactly(39)
        assertThat(plan.pages[0].showsTotal).isFalse()
        assertThat(plan.pages[1].showsTotal).isTrue()
        assertThat(plan.notesHeightPt).isWithin(0.01f).of(28.8f)

        val file = generatePdf(context, document, plan)
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(2)

            // Page 1: dense rows (title/meta/header/39 rows), footer.
            assertThat(darkPixels(bitmaps[0])).isGreaterThan(800)
            assertThat(darkPixels(bitmaps[0], 36, 794, 559, 824)).isGreaterThan(10)
            // Page 2: continuation title, repeated table header
            // (60..80), one row (80..96.15), totals whole
            // (96.15..122.15), normalized notes whole
            // (122.15..150.95), footer.
            assertThat(darkPixels(bitmaps[1])).isGreaterThan(400)
            assertThat(darkPixels(bitmaps[1], 36, 62, 559, 100)).isGreaterThan(20)
            assertThat(darkPixels(bitmaps[1], 36, 98, 559, 122)).isGreaterThan(15)
            assertThat(darkPixels(bitmaps[1], 36, 124, 300, 150)).isGreaterThan(10)
            // Normalized notes end at 150.95: nothing below the
            // budgeted band (verbatim blank lines would ink here).
            assertThat(darkPixels(bitmaps[1], 36, 160, 559, 790)).isEqualTo(0)
            assertThat(darkPixels(bitmaps[1], 36, 794, 559, 824)).isGreaterThan(10)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun subsetWriteEmitsOnlyRequestedPagesAndInvalidIndicesNeverThrow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = document(
            lines = shortLines(40),
            notes = "Alpha note\n\nBeta note\n\nGamma note",
            totalCostPaise = 11_800L * 40,
        )
        val plan = PurchaseOrderLayoutPlan.compute(document)
        assertThat(plan.pages).hasSize(2)

        // Mixed valid + invalid: only page 2 (index 1) is written.
        val file = generatePdf(context, document, plan, pageIndices = listOf(1, 99, -1))
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            assertThat(darkPixels(bitmaps[0])).isGreaterThan(400)
            // Written page is plan page 2: totals band present.
            assertThat(darkPixels(bitmaps[0], 36, 98, 559, 122)).isGreaterThan(15)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }

        // All-invalid index set: never throws (nothing written is
        // asserted only as non-crashing; the caller owns the stream).
        val invalidFile = File.createTempFile("shoppi-po", ".pdf", context.cacheDir)
        try {
            FileOutputStream(invalidFile).use { output ->
                PurchaseOrderPdfRenderer.writePdfTo(
                    context = context,
                    document = document,
                    plan = plan,
                    output = output,
                    pageIndices = listOf(99, -1),
                )
            }
        } finally {
            invalidFile.delete()
        }
    }
}
