package com.shoppi.feature.ledgers.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * StatementPdfRenderer device tests (M14 Task 8, spec section 8/Dv10):
 * real [android.graphics.pdf.PdfDocument] output parsed back with
 * [PdfRenderer] — Android's PdfDocument subset-encodes glyphs, so
 * literal text extraction from the bytes is unreliable (M12/M13
 * renderer-test approach); these pins assert byte/page presence and
 * rendered ink at A4 size instead. The rich fixture mirrors
 * StatementLayoutPlanTest: 25 invoices with 64-char numbers plus 8
 * payments, wrap-counted to 3 pages since the Task 7 plan fix
 * (1ec3d8c: 1.15pt/element rounding allowance + footer reserve
 * legitimately re-paginated the fixture 2 -> 3; production
 * pagination is correct, only this fixture's pinned count changed).
 */
@RunWith(AndroidJUnit4::class)
class StatementPdfRendererTest {

    private fun baselineDocument(
        opening: StatementOpeningRow? = StatementOpeningRow(
            dateIso = "2026-04-01",
            note = "Opening from notebook",
            amountPaise = 60_000L,
        ),
        invoices: List<StatementInvoiceRow> = emptyList(),
        payments: List<StatementPaymentRow> = emptyList(),
        totalDuePaise: Long = 60_000L,
        amountInWords: String = "INR Six Hundred Only",
    ) = StatementDocument(
        asOfIso = "2026-12-13",
        company = StatementCompanyHeader(
            name = "Test Store",
            addressLines = listOf("1 Main St"),
            gstin = "18ABCDE1234F1Z5",
            phone = "0801234567",
            email = "store@example.com",
        ),
        customer = StatementCustomerBlock(
            name = "Asha Traders",
            addressLines = listOf("12 MG Road", "Bengaluru"),
            phone = "9800000001",
            gstin = null,
            stateLine = "Karnataka (KA)",
        ),
        opening = opening,
        invoices = invoices,
        payments = payments,
        adjustmentPaise = 0L,
        totalDuePaise = totalDuePaise,
        amountInWords = amountInWords,
        hasOutstanding = totalDuePaise > 0L,
    )

    private fun richDocument(): StatementDocument {
        val invoices = (1..25).map { i ->
            StatementInvoiceRow(
                id = "inv-$i",
                invoiceNo = "I".repeat(60) + i.toString().padStart(4, '0'),
                dateIso = "2026-12-01",
                totalPaise = 100_000L,
                paidPaise = 10_000L,
                duePaise = 90_000L,
            )
        }
        invoices.forEach { assertThat(it.invoiceNo).hasLength(64) }
        val payments = (1..8).map { i ->
            StatementPaymentRow(
                id = "rcpt-$i",
                receiptNo = "RCPT-2026-${i.toString().padStart(3, '0')}",
                dateIso = "2026-12-05",
                mode = "Cash",
                appliedTo = listOf("Opening balance", invoices[0].invoiceNo),
                amountPaise = 5_000L,
            )
        }
        return baselineDocument(
            invoices = invoices,
            payments = payments,
            totalDuePaise = 2_310_000L,
            amountInWords = "INR Twenty-Three Thousand One Hundred Only",
        )
    }

    private fun generatePdf(
        context: Context,
        document: StatementDocument,
        plan: List<StatementPagePlan>,
    ): File {
        val file = File.createTempFile("shoppi-statement", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                StatementPdfRenderer.writePdfTo(
                    context = context,
                    document = document,
                    plan = plan,
                    output = output,
                    pageIndices = plan.indices.toList(),
                )
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        return file
    }

    private fun darkPixels(bitmap: Bitmap): Int {
        var dark = 0
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val green = (pixel shr 8) and 0xFF
                if (green < 128) dark++
            }
        }
        return dark
    }

    @Test
    fun minimalPdfIsOnePageWithInk() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = baselineDocument()
        val plan = planStatementPages(document)
        assertThat(plan).hasSize(1)

        val file = generatePdf(context, document, plan)
        try {
            assertThat(file.length()).isGreaterThan(0L)
            assertThat(file.readBytes().take(4).toByteArray().decodeToString())
                .isEqualTo("%PDF")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(plan.size)
                    renderer.openPage(0).use { page ->
                        assertThat(page.width).isEqualTo(595)
                        assertThat(page.height).isEqualTo(842)
                        val bitmap = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(
                                bitmap, null, null,
                                PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                            )
                            assertThat(darkPixels(bitmap)).isGreaterThan(200)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun richThreePagePdfMatchesPlanPages() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = richDocument()
        val plan = planStatementPages(document)
        // 3 pages post plan-fix allowance pagination (see class doc):
        // totals block alone on page 3.
        assertThat(plan).hasSize(3)

        val file = generatePdf(context, document, plan)
        try {
            assertThat(file.length()).isGreaterThan(0L)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(plan.size)
                    for (index in 0 until renderer.pageCount) {
                        renderer.openPage(index).use { page ->
                            val bitmap = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888)
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(
                                    bitmap, null, null,
                                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                                )
                                assertThat(darkPixels(bitmap)).isGreaterThan(200)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                }
            }
        } finally {
            file.delete()
        }
    }
}
