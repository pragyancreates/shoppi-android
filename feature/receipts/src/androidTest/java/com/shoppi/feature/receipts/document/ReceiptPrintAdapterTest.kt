package com.shoppi.feature.receipts.document

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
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

/**
 * ReceiptPrintAdapter device tests (M13 Task 9, spec sections
 * 9/11): job name `Receipt - {receiptNo}`, ISO A5 with no
 * framework margins, the testable core
 * ([ReceiptPrintAdapter.buildDocumentInfo] /
 * [ReceiptPrintAdapter.writePdfTo]) and the page-range
 * `distinct` resolution (overlapping spooler ranges must not
 * emit duplicate PDF pages — M12 adapter precedent). The 34-
 * allocation fixture plans to 2 pages (Task 8 plan).
 */
@RunWith(AndroidJUnit4::class)
class ReceiptPrintAdapterTest {

    private fun twoPageDocumentAndPlan(): Pair<ReceiptDocument, ReceiptPlan> {
        val allocations = (1..34).map {
            ReceiptDetailAllocation(
                DebtKind.INVOICE, "inv-$it",
                "INV/2026/${it.toString().padStart(3, '0')}", 1_000L,
            )
        }
        val detail = ReceiptDetail(
            id = "rcpt-1",
            receiptNo = "RCPT/20261213/001",
            receiptDateIso = "2026-12-13",
            partyId = "cust-1",
            partyName = "Asha Traders",
            partyPhone = "9800000001",
            amountPaise = 34_000L,
            paymentMode = "Cash",
            note = null,
            allocations = allocations,
        )
        val document = ReceiptDocumentBuilder.build(
            detail = detail,
            companyName = "Test Store",
            companyAddressLines = listOf("1 Main St"),
            companyGstin = null,
            companyPhone = null,
            companyEmail = null,
        )
        val plan = ReceiptLayoutPlan.calculate(document)
        assertThat(plan.pages).hasSize(2)
        return document to plan
    }

    @Test
    fun buildDocumentInfoReportsReceiptNameContentTypeAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val info = ReceiptPrintAdapter(context, document, plan).buildDocumentInfo()
        assertThat(info.name).isEqualTo("Receipt - RCPT/20261213/001")
        assertThat(info.contentType).isEqualTo(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
        assertThat(info.pageCount).isEqualTo(plan.pages.size)
    }

    @Test
    fun printAttributesUseIsoA5WithNoMargins() {
        val attributes = ReceiptPrintAdapter.receiptPrintAttributes()
        assertThat(attributes.mediaSize).isEqualTo(PrintAttributes.MediaSize.ISO_A5)
        assertThat(attributes.minMargins).isEqualTo(PrintAttributes.Margins.NO_MARGINS)
    }

    @Test
    fun writePdfToAllPagesProducesPdfHeaderAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val adapter = ReceiptPrintAdapter(context, document, plan)
        val file = File.createTempFile("shoppi-receipt-print", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                adapter.writePdfTo(output, plan.pages.indices.toList())
            }
            assertThat(file.readBytes().take(4).toByteArray().decodeToString())
                .isEqualTo("%PDF")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(plan.pages.size)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun writePdfToSinglePageIndexWritesOnePage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val adapter = ReceiptPrintAdapter(context, document, plan)
        val file = File.createTempFile("shoppi-receipt-print-subset", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                adapter.writePdfTo(output, listOf(1))
            }
            assertThat(file.readBytes().take(4).toByteArray().decodeToString())
                .isEqualTo("%PDF")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(1)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun resolvePageIndicesDistinctsOverlappingRanges() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val adapter = ReceiptPrintAdapter(context, document, plan)

        // Overlapping ranges: page 1 requested twice must appear once.
        assertThat(
            adapter.resolvePageIndices(
                arrayOf(PageRange(0, 1), PageRange(1, 1), PageRange(0, 0)),
            ),
        ).containsExactly(0, 1).inOrder()
        // ALL_PAGES and empty both mean the whole plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange.ALL_PAGES)))
            .containsExactly(0, 1).inOrder()
        assertThat(adapter.resolvePageIndices(emptyArray()))
            .containsExactly(0, 1).inOrder()
        // Out-of-range ends clamp to the plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange(1, 9))))
            .containsExactly(1).inOrder()
        // A range clamping to nothing falls back to the whole plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange(5, 9))))
            .containsExactly(0, 1).inOrder()
    }
}
