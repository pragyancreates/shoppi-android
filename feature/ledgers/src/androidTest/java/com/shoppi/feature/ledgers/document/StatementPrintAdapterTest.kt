package com.shoppi.feature.ledgers.document

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * StatementPrintAdapter device tests (M14 Task 8, spec section 8/Dv10):
 * job name `Statement - {customer.name}`, ISO A4 with no framework
 * margins, the testable core ([StatementPrintAdapter.buildDocumentInfo]
 * / [StatementPrintAdapter.writePdfTo]) and the page-range `distinct`
 * resolution (M12/M13 adapter precedent). The rich fixture mirrors
 * StatementLayoutPlanTest: 25 invoices with 64-char numbers, planned
 * to 3 pages since the Task 7 plan fix (1ec3d8c: 1.15pt/element
 * rounding allowance + footer reserve legitimately re-paginated
 * the fixture 2 -> 3; production pagination is correct, only this
 * fixture's pinned count changed).
 */
@RunWith(AndroidJUnit4::class)
class StatementPrintAdapterTest {

    private fun threePageDocumentAndPlan(): Pair<StatementDocument, List<StatementPagePlan>> {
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
        val document = StatementDocument(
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
            opening = StatementOpeningRow(
                dateIso = "2026-04-01",
                note = "Opening from notebook",
                amountPaise = 60_000L,
            ),
            invoices = invoices,
            payments = payments,
            adjustmentPaise = 0L,
            totalDuePaise = 2_310_000L,
            amountInWords = "INR Twenty-Three Thousand One Hundred Only",
            hasOutstanding = true,
        )
        val plan = planStatementPages(document)
        // 3 pages post plan-fix allowance pagination (see class doc):
        // 15 invoices on page 1, remaining invoices + payments on
        // page 2, totals block alone on page 3.
        assertThat(plan).hasSize(3)
        return document to plan
    }

    @Test
    fun buildDocumentInfoReportsStatementNameContentTypeAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = threePageDocumentAndPlan()
        val info = StatementPrintAdapter(context, document, plan).buildDocumentInfo()
        assertThat(info.name).isEqualTo("Statement - Asha Traders")
        assertThat(info.contentType).isEqualTo(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
        assertThat(info.pageCount).isEqualTo(plan.size)
    }

    @Test
    fun printAttributesUseIsoA4WithNoMargins() {
        val attributes = StatementPrintAdapter.statementPrintAttributes()
        assertThat(attributes.mediaSize).isEqualTo(PrintAttributes.MediaSize.ISO_A4)
        assertThat(attributes.minMargins).isEqualTo(PrintAttributes.Margins.NO_MARGINS)
    }

    @Test
    fun writePdfToAllPagesProducesPdfHeaderAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = threePageDocumentAndPlan()
        val adapter = StatementPrintAdapter(context, document, plan)
        val file = File.createTempFile("shoppi-statement-print", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                adapter.writePdfTo(output, plan.indices.toList())
            }
            assertThat(file.readBytes().take(4).toByteArray().decodeToString())
                .isEqualTo("%PDF")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(plan.size)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun resolvePageIndicesDistinctsOverlappingRangesAndClamps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = threePageDocumentAndPlan()
        val adapter = StatementPrintAdapter(context, document, plan)

        // Overlapping ranges over the 3-page plan ([0, 3)): pages
        // requested by two ranges must appear exactly once.
        assertThat(
            adapter.resolvePageIndices(
                arrayOf(PageRange(0, 2), PageRange(1, 2), PageRange(0, 0)),
            ),
        ).containsExactly(0, 1, 2).inOrder()
        // ALL_PAGES and empty both mean the whole plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange.ALL_PAGES)))
            .containsExactly(0, 1, 2).inOrder()
        assertThat(adapter.resolvePageIndices(emptyArray()))
            .containsExactly(0, 1, 2).inOrder()
        // Out-of-range ends clamp to the plan's last index (2).
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange(1, 9))))
            .containsExactly(1, 2).inOrder()
        // A range clamping to nothing falls back to the whole plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange(5, 9))))
            .containsExactly(0, 1, 2).inOrder()
    }
}
