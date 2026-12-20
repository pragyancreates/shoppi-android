package com.shoppi.feature.purchaseorders.document

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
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
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * PurchaseOrderPrintAdapter device tests (M16 Task 12; mirror of
 * M15 DaybookPrintAdapterTest): job name
 * `Purchase order {poNumber}`, ISO A4 with no framework margins
 * (never null — the renderer owns the 36pt insets), the testable
 * core ([PurchaseOrderPrintAdapter.buildDocumentInfo] /
 * [PurchaseOrderPrintAdapter.writePdfTo]) and the page-range
 * `distinct` resolution. Fixture: 40 short builder lines,
 * planned to 2 pages per the Task 11 pagination goldens (39
 * lines page 1, final line + totals + notes page 2).
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrderPrintAdapterTest {

    private fun twoPageDocumentAndPlan(): Pair<PurchaseOrderDocument, PurchaseOrderPlan> {
        val lines = List(40) { index ->
            PurchaseOrderLine(
                id = "line-${index + 1}",
                purchaseOrderId = "po-1",
                itemId = "item-1",
                itemName = "Widget",
                sku = "SKU-1",
                modelNo = null,
                quantityOrderedMilli = 2_000L,
                quantityReceivedMilli = 0L,
                unitCostPaise = 5_900L,
                lineTotalPaise = 11_800L,
            )
        }
        val order = PurchaseOrder(
            id = "po-1",
            poNumber = "PO/7",
            supplierId = "supplier-1",
            supplierName = "Asha Suppliers",
            status = PurchaseOrderStatus.SUBMITTED,
            expectedDeliveryDateIso = "2026-12-20",
            notes = "Handle with care",
            totalCostPaise = 11_800L * 40,
            createdAtMillis = LocalDateTime.of(2026, 12, 14, 12, 0)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            updatedAtMillis = 1L,
            receivedAtMillis = null,
            cancelledAtMillis = null,
            items = lines,
            receipts = emptyList(),
        )
        val company = CompanyEntity(
            id = "company-1",
            name = "Test Store",
            gstin = "18ABCDE1234F1Z5",
            phone = null,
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
        val document = purchaseOrderDocument(
            detail = order,
            company = company,
            generatedDisplay = "Dec 14, 2026 1:30 PM",
        )
        val plan = PurchaseOrderLayoutPlan.compute(document)
        assertThat(plan.pages).hasSize(2)
        return document to plan
    }

    @Test
    fun buildDocumentInfoReportsPurchaseOrderNameContentTypeAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val info = PurchaseOrderPrintAdapter(context, document, plan).buildDocumentInfo()
        assertThat(info.name).isEqualTo("Purchase order PO/7")
        assertThat(info.contentType).isEqualTo(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
        assertThat(info.pageCount).isEqualTo(plan.pages.size)
    }

    @Test
    fun printAttributesUseIsoA4WithNoMargins() {
        val attributes = PurchaseOrderPrintAdapter.purchaseOrderPrintAttributes()
        assertThat(attributes.mediaSize).isEqualTo(PrintAttributes.MediaSize.ISO_A4)
        assertThat(attributes.minMargins).isEqualTo(PrintAttributes.Margins.NO_MARGINS)
    }

    @Test
    fun writePdfToAllPagesProducesPdfHeaderAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val adapter = PurchaseOrderPrintAdapter(context, document, plan)
        val file = File.createTempFile("shoppi-po-print", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                adapter.writePdfTo(output, plan.pages.indices.toList())
            }
            assertThat(file.readBytes().take(4).toByteArray().decodeToString())
                .isEqualTo("%PDF")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(plan.pages.size)
                    renderer.openPage(0).use { page ->
                        assertThat(page.width).isEqualTo(595)
                        assertThat(page.height).isEqualTo(842)
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun resolvePageIndicesDistinctsOverlappingRangesAndClamps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val adapter = PurchaseOrderPrintAdapter(context, document, plan)

        // Overlapping ranges over the 2-page plan: pages requested
        // by two ranges must appear exactly once.
        assertThat(
            adapter.resolvePageIndices(arrayOf(PageRange(0, 1), PageRange(1, 1))),
        ).containsExactly(0, 1).inOrder()
        // ALL_PAGES and empty both mean the whole plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange.ALL_PAGES)))
            .containsExactly(0, 1).inOrder()
        assertThat(adapter.resolvePageIndices(emptyArray()))
            .containsExactly(0, 1).inOrder()
        // Out-of-range ends clamp to the plan's last index (1).
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange(1, 9))))
            .containsExactly(1).inOrder()
        // A range clamping to nothing falls back to the whole plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange(5, 9))))
            .containsExactly(0, 1).inOrder()
    }
}
