package com.shoppi.feature.invoices.document

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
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

/**
 * InvoicePrintAdapter device tests (M12 Task 8): the adapter's
 * testable core ([InvoicePrintAdapter.buildDocumentInfo] /
 * [InvoicePrintAdapter.writePdfTo]) that onLayout/onWrite delegate
 * to, mirroring LabelPrintTest (the framework Layout/Write result
 * callbacks have package-private constructors, so tests cannot
 * drive onLayout/onWrite directly). Fixtures reuse the
 * InvoicePdfRendererTest minimal shape: 30 simple lines plan to
 * 2 pages, so a single-index subset write must produce 1 page.
 */
@RunWith(AndroidJUnit4::class)
class InvoicePrintAdapterTest {

    private fun simpleLine(n: Int) = StoredInvoiceLine(
        id = "line-$n",
        position = n,
        itemId = "item-$n",
        description = "Synthetic line item " + n.toString().padStart(2, '0'),
        modelNo = null,
        hsnSac = null,
        quantityMilli = 1000L,
        unit = "Nos",
        rateInclusivePaise = 11800L,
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

    private fun minimalDetail(lines: List<StoredInvoiceLine>) = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-1",
            invoiceNo = "INV-2026-001",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 118000L * lines.size,
            amountPaidPaise = 0L,
            balanceDuePaise = 118000L * lines.size,
            paymentStatus = PaymentStatus.UNPAID,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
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

    private fun twoPageDocumentAndPlan(): Pair<InvoiceDocument, InvoiceLayoutPlan> {
        val document = buildInvoiceDocument(minimalDetail((1..30).map { simpleLine(it) }))
        val plan = planInvoicePages(document)
        assertThat(plan.pages).hasSize(2)
        return document to plan
    }

    @Test
    fun buildDocumentInfoReportsTaxInvoiceNameContentTypeAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val info = InvoicePrintAdapter(context, document, plan).buildDocumentInfo()
        assertThat(info.name).isEqualTo("Tax Invoice - INV-2026-001")
        assertThat(info.contentType).isEqualTo(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
        assertThat(info.pageCount).isEqualTo(plan.pages.size)
    }

    @Test
    fun printAttributesUseIsoA4WithNoMargins() {
        val attributes = InvoicePrintAdapter.invoicePrintAttributes()
        assertThat(attributes.mediaSize).isEqualTo(PrintAttributes.MediaSize.ISO_A4)
        assertThat(attributes.minMargins).isEqualTo(PrintAttributes.Margins.NO_MARGINS)
    }

    @Test
    fun writePdfToAllPagesProducesPdfHeaderAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val adapter = InvoicePrintAdapter(context, document, plan)
        val file = File.createTempFile("shoppi-invoice-print", ".pdf", context.cacheDir)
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
        val adapter = InvoicePrintAdapter(context, document, plan)
        val file = File.createTempFile("shoppi-invoice-print-subset", ".pdf", context.cacheDir)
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
}
