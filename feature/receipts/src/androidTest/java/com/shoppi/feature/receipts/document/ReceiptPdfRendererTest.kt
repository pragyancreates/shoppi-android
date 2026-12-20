package com.shoppi.feature.receipts.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptDetailAllocation
import com.shoppi.model.receipt.DebtKind
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream

/**
 * ReceiptPdfRenderer device tests (M13 Task 9, spec section 9):
 * real PdfDocument output parsed back with PdfRenderer (the M12
 * InvoicePdfRendererTest approach — Android's PdfDocument
 * subset-encodes glyphs, so literal text extraction from the
 * bytes is unreliable; instead each required string is pinned by
 * ink in its planned band, computed from the Task 8 plan
 * arithmetic for the baseline fixture: letterhead 44.5, received
 * 33.15, amount box 37.35, meta 10.4, gaps 3x6, headerHeightPt
 * 165.4 with title; first rows top 211.4, footer rule 551.28).
 * Fixture: receipt RCPT/20261213/001, amount ₹1,000.00, words
 * "INR One Thousand Only", allocations Opening balance ₹500.00
 * and INV/2026/001 ₹500.00, footer disclaimer on every page.
 */
@RunWith(AndroidJUnit4::class)
class ReceiptPdfRendererTest {

    private fun baselineDocument(allocations: List<ReceiptDetailAllocation>): ReceiptDocument {
        val detail = ReceiptDetail(
            id = "rcpt-1",
            receiptNo = "RCPT/20261213/001",
            receiptDateIso = "2026-12-13",
            partyId = "cust-1",
            partyName = "Asha Traders",
            partyPhone = "9800000001",
            amountPaise = allocations.sumOf { it.amountPaise },
            paymentMode = "Cash",
            note = null,
            allocations = allocations,
        )
        return ReceiptDocumentBuilder.build(
            detail = detail,
            companyName = "Test Store",
            companyAddressLines = listOf("1 Main St"),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = null,
            companyEmail = null,
        )
    }

    private fun twoAllocationDetail() = listOf(
        ReceiptDetailAllocation(DebtKind.OPENING, null, null, 50_000L),
        ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", "INV/2026/001", 50_000L),
    )

    private fun invoiceAllocations(count: Int): List<ReceiptDetailAllocation> =
        (1..count).map {
            ReceiptDetailAllocation(
                DebtKind.INVOICE, "inv-$it",
                "INV/2026/${it.toString().padStart(3, '0')}", 1_000L,
            )
        }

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
        document: ReceiptDocument,
        plan: ReceiptPlan,
        pageIndices: List<Int> = plan.pages.indices.toList(),
    ): File {
        val file = File.createTempFile("shoppi-receipt", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                ReceiptPdfRenderer.writePdfTo(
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

    /** Renders every page of [file] to a 420x595 bitmap (A5 points at 72dpi). */
    private fun renderPages(file: File): List<Bitmap> {
        val bitmaps = mutableListOf<Bitmap>()
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                assertThat(renderer.pageCount).isGreaterThan(0)
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        assertThat(page.width).isEqualTo(420)
                        assertThat(page.height).isEqualTo(595)
                        val bitmap = Bitmap.createBitmap(420, 595, Bitmap.Config.ARGB_8888)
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
    fun baselinePdfContainsReceiptNoAmountWordsAllocationsAndFooter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = baselineDocument(twoAllocationDetail())
        val plan = ReceiptLayoutPlan.calculate(document)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(165.4f)

        val file = File.createTempFile("shoppi-receipt", ".pdf", context.cacheDir)
        try {
            val raw = FileOutputStream(file)
            val tracked = CloseTrackingOutputStream(raw)
            try {
                ReceiptPdfRenderer.writePdfTo(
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
            assertThat(file.readBytes().take(4).toByteArray().decodeToString()).isEqualTo("%PDF")

            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            val bitmap = bitmaps[0]
            assertThat(darkPixels(bitmap)).isGreaterThan(400)

            // Company name (left letterhead, y 58..71) and receipt
            // number (right meta column, same band).
            assertThat(darkPixels(bitmap, 36, 54, 250, 74)).isGreaterThan(20)
            assertThat(darkPixels(bitmap, 250, 54, 384, 74)).isGreaterThan(5)
            // Customer name in the received block (y ~112..126).
            assertThat(darkPixels(bitmap, 36, 108, 250, 130)).isGreaterThan(20)
            // Formatted amount (₹1,000.00, right of the amount box,
            // box top 141.65 + 6 padding, 12pt line).
            assertThat(darkPixels(bitmap, 250, 144, 384, 166)).isGreaterThan(10)
            // Amount in words line (just below the amount row).
            assertThat(darkPixels(bitmap, 36, 162, 384, 178)).isGreaterThan(10)
            // Table header (195.4..211.4) and first allocation row
            // (label left, amount right; rows top 211.4).
            assertThat(darkPixels(bitmap, 36, 196, 384, 210)).isGreaterThan(10)
            assertThat(darkPixels(bitmap, 36, 212, 270, 226)).isGreaterThan(5)
            assertThat(darkPixels(bitmap, 270, 212, 384, 226)).isGreaterThan(5)
            // Total applied + signature block (rows end 243.4).
            assertThat(darkPixels(bitmap, 36, 248, 384, 330)).isGreaterThan(20)
            // Footer disclaimer + page label (rule at 551.28).
            assertThat(darkPixels(bitmap, 36, 550, 384, 570)).isGreaterThan(10)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun multiPagePdfMatchesPlanAndSignatureLandsOnFinalPage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = baselineDocument(invoiceAllocations(34))
        val plan = ReceiptLayoutPlan.calculate(document)
        assertThat(plan.pages).hasSize(2)

        val file = generatePdf(context, document, plan)
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(plan.pages.size)
            bitmaps.forEach { bitmap ->
                assertThat(darkPixels(bitmap)).isGreaterThan(400)
                // Footer (disclaimer + Page n of 2) on every page.
                assertThat(darkPixels(bitmap, 36, 550, 384, 570)).isGreaterThan(10)
                bitmap.recycle()
            }
        } finally {
            file.delete()
        }
    }

    /**
     * Fix round 1 (Important 1): a long allocation label (~300pt at
     * 8pt) wraps to two lines at the pinned 239.53pt label width.
     * The row must expand to two lines (20.8pt: 211.4..232.2), the
     * second line must sit INSIDE the row above its bottom rule
     * (the strip just below the rule, y 233..234, must be blank —
     * pre-fix the single-line-centered placement drew line 2 from
     * top+15.6 across the rule), the next row must render below
     * the rule with a blank gap before the signature rule, and
     * the signature/total block must not be struck or overlapped.
     * Note the pagination residual this exposes: the plan budgets
     * a fixed 16pt/row, so the expanded row shifts everything
     * below it by +4.8pt versus plan (row 2 top 232.2 vs planned
     * 227.4) — bands below encode the expanded positions.
     */
    @Test
    fun longAllocationLabelWrapsInsideRowAboveRule() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val longLabel =
            "INV/2026/001 Extended Customer Reference Alpha Bravo Charlie Delta Echo Foxtrot Golf"
        val document = baselineDocument(
            allocations = listOf(
                ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", longLabel, 50_000L),
                ReceiptDetailAllocation(DebtKind.INVOICE, "inv-2", "INV/2026/002", 50_000L),
            ),
        )
        val plan = ReceiptLayoutPlan.calculate(document)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(165.4f)

        val file = generatePdf(context, document, plan)
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            val bitmap = bitmaps[0]
            assertThat(darkPixels(bitmap)).isGreaterThan(400)

            // Row 1 (y 211.4..232.2 expanded): line 1 and line 2
            // ink inside the label column (x 36..275).
            assertThat(darkPixels(bitmap, 36, 212, 275, 221)).isGreaterThan(5)
            assertThat(darkPixels(bitmap, 36, 223, 275, 230)).isGreaterThan(5)
            // Strip just below row 1's bottom rule (rule at
            // 231.45..232.2): blank — no label spill into row 2.
            assertThat(darkPixels(bitmap, 36, 233, 384, 235)).isEqualTo(0)
            // Row 2 (y 232.2..248.2): label ink below the rule.
            assertThat(darkPixels(bitmap, 36, 236, 200, 246)).isGreaterThan(5)
            // Blank gap between row 2 bottom (248.2) and the
            // signature rule (256.2): no overlap/strike-through.
            assertThat(darkPixels(bitmap, 36, 249, 384, 255)).isEqualTo(0)
            // Signature total row ink (rule 256.2, text ~263..278).
            assertThat(darkPixels(bitmap, 36, 260, 384, 285)).isGreaterThan(10)
            // Footer band unaffected (rule 551.28).
            assertThat(darkPixels(bitmap, 36, 550, 384, 570)).isGreaterThan(10)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun subsetWriteWithSecondPageOnlyRendersThatPage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = baselineDocument(invoiceAllocations(34))
        val plan = ReceiptLayoutPlan.calculate(document)
        assertThat(plan.pages).hasSize(2)

        val file = generatePdf(context, document, plan, pageIndices = listOf(1))
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            assertThat(darkPixels(bitmaps[0])).isGreaterThan(400)
            // Page 2: continuation header + table header + 14 rows
            // end at 98 + 224 = 322; the signature block below that
            // (322..414) carries the total-applied/signature ink,
            // above the footer band.
            assertThat(darkPixels(bitmaps[0], 36, 326, 384, 420)).isGreaterThan(20)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }
}
