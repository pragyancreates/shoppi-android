package com.shoppi.feature.daybook.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.model.daybook.DaybookEntry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.time.LocalDate

/**
 * DaybookPdfRenderer device tests (M15 Task 10; M13
 * ReceiptPdfRendererTest / M14 StatementPdfRendererTest approach):
 * real PdfDocument output parsed back with PdfRenderer (Android's
 * PdfDocument subset-encodes glyphs, so literal text extraction is
 * unreliable; required strings are pinned by ink in their planned
 * bands). Geometry from the Task 9 plan arithmetic (web A4,
 * daybook-pdf.ts): A4 595x842pt rounded, margin 36, title 24,
 * meta 68, table header 20, row 18.45 (short rows), totals 78;
 * first rows top 148, continuation rows top 100, rows bottom
 * 781.89; footer rule at pageHeight-margin-10 = 795.89.
 *
 * Fixtures: 1-row document and 35-short-row documents (2 pages per
 * the Task 9 pagination goldens: page 1 takes 34 rows, the 35th
 * carries the totals onto page 2). Subset writes emit only the
 * requested pages; invalid indices never throw (controller ruling,
 * deviation from the M13 require() precedent).
 */
@RunWith(AndroidJUnit4::class)
class DaybookPdfRendererTest {

    private fun entry(
        id: String,
        dateIso: String = "2026-12-14",
        voucherType: String = "Sales",
        voucherNumber: String = "INV/2026/001",
        totalAmountPaise: Long = 118_000L,
    ): DaybookEntry = DaybookEntry(
        id = id,
        companyId = "company-1",
        dateIso = dateIso,
        voucherType = voucherType,
        voucherNumber = voucherNumber,
        partyName = "Asha Traders",
        particulars = "Tax Invoice",
        totalAmountPaise = totalAmountPaise,
        storedPaymentMode = null,
        source = "app",
        tallyGuid = null,
        invoiceId = null,
        receiptId = null,
    )

    private fun document(entries: List<DaybookEntry>): DaybookDocument =
        DaybookDocumentBuilder.build(
            companyName = "Test Store",
            companyAddressLines = listOf("1 Main St", "Kolkata"),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = "9800000001",
            entries = entries,
            fromIso = "2026-12-01",
            toIso = "2026-12-14",
            today = LocalDate.of(2026, 12, 14),
        )

    private fun shortEntries(count: Int): List<DaybookEntry> =
        List(count) { entry(id = "v-${it + 1}", voucherNumber = "INV/2026/${it + 1}") }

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
        document: DaybookDocument,
        plan: DaybookPlan,
        pageIndices: List<Int> = plan.pages.indices.toList(),
    ): File {
        val file = File.createTempFile("shoppi-daybook", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                DaybookPdfRenderer.writePdfTo(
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
    fun oneRowPdfHasOneA4PageWithHeaderRowsTotalsAndFooter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = document(listOf(entry(id = "v-1")))
        val plan = DaybookLayoutPlan.plan(document)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].entryRowHeightsPt[0]).isWithin(0.01f).of(18.45f)

        val file = File.createTempFile("shoppi-daybook", ".pdf", context.cacheDir)
        try {
            val raw = FileOutputStream(file)
            val tracked = CloseTrackingOutputStream(raw)
            try {
                DaybookPdfRenderer.writePdfTo(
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

            // Title band (36..60): border rect + DAYBOOK STATEMENT.
            assertThat(darkPixels(bitmap, 36, 36, 559, 62)).isGreaterThan(20)
            // Meta block (60..128): company name left, Period/Generated
            // right column (x from ~306), stacked lines ink.
            assertThat(darkPixels(bitmap, 44, 62, 300, 128)).isGreaterThan(20)
            assertThat(darkPixels(bitmap, 306, 62, 551, 128)).isGreaterThan(10)
            // Table header band (128..148): shaded rect + labels.
            assertThat(darkPixels(bitmap, 36, 128, 559, 150)).isGreaterThan(20)
            // First (only) entry row (148..166.45): date/type/voucher/
            // party/particulars left-to-right, debit amount right.
            assertThat(darkPixels(bitmap, 36, 150, 422, 166)).isGreaterThan(10)
            assertThat(darkPixels(bitmap, 422, 150, 492, 166)).isGreaterThan(5)
            // Totals block (166.45..244.45): heading + Debit/Credit/
            // Count label-amount rows.
            assertThat(darkPixels(bitmap, 36, 170, 559, 244)).isGreaterThan(20)
            assertThat(darkPixels(bitmap, 36, 170, 300, 244)).isGreaterThan(10)
            assertThat(darkPixels(bitmap, 400, 170, 559, 244)).isGreaterThan(10)
            // Footer (rule 795.89, Page 1 of 1 centered ~x 250..345).
            assertThat(darkPixels(bitmap, 36, 794, 559, 824)).isGreaterThan(10)
            assertThat(darkPixels(bitmap, 240, 796, 355, 822)).isGreaterThan(5)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun thirtyFiveRowsPdfMatchesTwoPagePlanWithTotalsOnFinalPage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = document(shortEntries(35))
        val plan = DaybookLayoutPlan.plan(document)
        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages[0].entryIndexes).hasSize(34)
        assertThat(plan.pages[1].entryIndexes).containsExactly(34)
        assertThat(plan.pages[0].showsTotals).isFalse()
        assertThat(plan.pages[1].showsTotals).isTrue()

        val file = generatePdf(context, document, plan)
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(2)

            // Page 1: dense rows (title/meta/header/34 rows), footer.
            assertThat(darkPixels(bitmaps[0])).isGreaterThan(800)
            assertThat(darkPixels(bitmaps[0], 36, 794, 559, 824)).isGreaterThan(10)
            // Page 2: continuation title, period band (60..80) +
            // table header (80..100), one row (100..118.45), totals
            // follows (118.45..196.45), footer.
            assertThat(darkPixels(bitmaps[1])).isGreaterThan(400)
            assertThat(darkPixels(bitmaps[1], 36, 62, 559, 100)).isGreaterThan(20)
            assertThat(darkPixels(bitmaps[1], 36, 120, 559, 196)).isGreaterThan(15)
            assertThat(darkPixels(bitmaps[1], 36, 794, 559, 824)).isGreaterThan(10)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }
    }

    @Test
    fun subsetWriteEmitsOnlyRequestedPagesAndInvalidIndicesNeverThrow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = document(shortEntries(35))
        val plan = DaybookLayoutPlan.plan(document)
        assertThat(plan.pages).hasSize(2)

        // Mixed valid + invalid: only page 2 (index 1) is written.
        val file = generatePdf(context, document, plan, pageIndices = listOf(1, 99, -1))
        try {
            val bitmaps = renderPages(file)
            assertThat(bitmaps).hasSize(1)
            assertThat(darkPixels(bitmaps[0])).isGreaterThan(400)
            // Written page is plan page 2: totals band present.
            assertThat(darkPixels(bitmaps[0], 36, 120, 559, 196)).isGreaterThan(15)
            bitmaps.forEach { it.recycle() }
        } finally {
            file.delete()
        }

        // All-invalid index set: never throws (nothing written is
        // asserted only as non-crashing; the caller owns the stream).
        val invalidFile = File.createTempFile("shoppi-daybook", ".pdf", context.cacheDir)
        try {
            FileOutputStream(invalidFile).use { output ->
                DaybookPdfRenderer.writePdfTo(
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
