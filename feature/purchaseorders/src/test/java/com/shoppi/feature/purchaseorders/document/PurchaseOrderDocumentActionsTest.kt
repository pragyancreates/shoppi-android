package com.shoppi.feature.purchaseorders.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * PO document actions JVM pins (M16 Task 12; M15
 * DaybookDocumentActionsTest / M13 ReceiptDocumentActionsTest
 * precedent adapted): the PDF file name
 * (`purchase-order-{poNumber sanitized}.pdf` via the shared
 * `:core:model` `safeFilePart`, receipt/invoice fallback
 * precedent), the await pattern — first state with document +
 * plan non-null (timeout THROWS [TimeoutCancellationException]
 * per the daybook controller ruling; caller cancellation
 * propagates as a plain [CancellationException]) — and the notes
 * draw normalization (see [normalizedPurchaseOrderNotes]).
 * Cache-path / share-intent / FileProvider pins need Android
 * classes and live in the device PurchaseOrderShareActionsTest
 * (DaybookShareActionsTest precedent).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurchaseOrderDocumentActionsTest {

    private fun bareLine() = POPrintLine(
        itemName = "Widget",
        skuOrModel = "SKU-1",
        quantityOrderedDisplay = "2",
        unitCostDisplay = "₹59.00",
        lineTotalDisplay = "₹118.00",
    )

    private fun bareDocument(
        poNumber: String = "PO/7",
        lineCount: Int = 1,
        notes: String? = null,
    ): PurchaseOrderDocument = PurchaseOrderDocument(
        companyName = "Test Store",
        companyAddressRows = listOf("1 Main St"),
        companyGstin = null,
        companyPhone = null,
        companyState = null,
        poNumber = poNumber,
        statusLabel = "Submitted",
        supplierName = "Asha Suppliers",
        createdDisplay = "Dec 14, 2026",
        expectedDisplay = null,
        lines = List(lineCount) { bareLine() },
        totalCostPaise = 118_000L * lineCount,
        totalDisplay = "₹1,180.00",
        notes = notes,
        generatedDisplay = "Dec 14, 2026 1:30 PM",
    )

    private fun loadedState(document: PurchaseOrderDocument = bareDocument()) =
        PurchaseOrderDocumentUiState(
            loading = false,
            document = document,
            plan = PurchaseOrderLayoutPlan.compute(document),
        )

    @Test fun pdfFileName_sanitizationMatrix() {
        // safeFilePart (core:model DocumentFormat): NFKC, runs of
        // non letter/number/mark -> "_", leading/trailing "_" trimmed,
        // 60-code-point cap, fallback "PurchaseOrder" (receipt
        // `Receipt_{safeFilePart(no, "Receipt")}` precedent shape).
        assertThat(purchaseOrderPdfFileName("PO/7"))
            .isEqualTo("purchase-order-PO_7.pdf")
        assertThat(purchaseOrderPdfFileName("PO/2026/001"))
            .isEqualTo("purchase-order-PO_2026_001.pdf")
        assertThat(purchaseOrderPdfFileName("PO//2026\\001"))
            .isEqualTo("purchase-order-PO_2026_001.pdf")
        assertThat(purchaseOrderPdfFileName("PO - 7"))
            .isEqualTo("purchase-order-PO_7.pdf")
        assertThat(purchaseOrderPdfFileName("/PO/7/"))
            .isEqualTo("purchase-order-PO_7.pdf")
        assertThat(purchaseOrderPdfFileName(""))
            .isEqualTo("purchase-order-PurchaseOrder.pdf")
        assertThat(purchaseOrderPdfFileName("///"))
            .isEqualTo("purchase-order-PurchaseOrder.pdf")
        assertThat(purchaseOrderPdfFileName("   "))
            .isEqualTo("purchase-order-PurchaseOrder.pdf")
        assertThat(purchaseOrderPdfFileName("A".repeat(70)))
            .isEqualTo("purchase-order-" + "A".repeat(60) + ".pdf")
    }

    @Test fun normalizedNotes_collapsesBlankLinesAndWhitespaceRuns() {
        // Task 11 re-review carry-over: the plan's wrappedLineCount
        // splits on Regex("\\s+") and so collapses blank lines /
        // paragraph breaks. Both renderers draw
        // normalizedPurchaseOrderNotes(document.notes), so the drawn
        // text wraps at exactly the counted lines.
        assertThat(normalizedPurchaseOrderNotes(null)).isNull()
        assertThat(normalizedPurchaseOrderNotes("   ")).isNull()
        assertThat(normalizedPurchaseOrderNotes(" \n\n ")).isNull()
        assertThat(normalizedPurchaseOrderNotes("Handle with care"))
            .isEqualTo("Handle with care")
        assertThat(
            normalizedPurchaseOrderNotes(
                "First line\n\nSecond paragraph\nwith\ttabs\r\nand   spaces",
            ),
        ).isEqualTo("First line Second paragraph with tabs and spaces")
        // Budget consistency: blank-line notes bill as one body
        // line (4 + (1 label + 1 body) x 10.4 + 4 = 28.8), exactly
        // what the normalized single-line draw occupies.
        val plan = PurchaseOrderLayoutPlan.compute(
            bareDocument(notes = "Alpha note\n\nBeta note"),
        )
        assertThat(plan.notesHeightPt).isWithin(0.01f).of(28.8f)
    }

    @Test fun builderPrecondition_oneLineOrderYieldsOneLineDocument() {
        // Zero-line documents cannot exist: create requires >= 1
        // line (spec Dv3), so no zero-row gate is needed anywhere
        // in the document stack. Pin the builder precondition the
        // filename/plan rely on (brief Task 12).
        val document = purchaseOrderDocument(
            detail = orderFixture(),
            company = companyFixture(),
            generatedDisplay = "Dec 14, 2026 1:30 PM",
        )
        assertThat(document.lines).hasSize(1)
        assertThat(document.poNumber).isEqualTo("PO/7")
        assertThat(purchaseOrderPdfFileName(document.poNumber))
            .isEqualTo("purchase-order-PO_7.pdf")
        val plan = PurchaseOrderLayoutPlan.compute(document)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].lineIndexes).containsExactly(0).inOrder()
    }

    @Test
    fun alreadyLoadedResolvesImmediately() = runTest {
        val loaded = loadedState()
        val flow = MutableStateFlow(loaded)

        val result = awaitPurchaseOrderDocument(flow, timeoutMillis = 10_000L)

        assertThat(result.first).isEqualTo(loaded.document)
        assertThat(result.second).isEqualTo(loaded.plan)
    }

    @Test
    fun delayedEmissionResolves() = runTest {
        val flow = MutableStateFlow(PurchaseOrderDocumentUiState())
        val deferred = async {
            awaitPurchaseOrderDocument(flow, timeoutMillis = 10_000L)
        }
        advanceTimeBy(50L)
        val loaded = loadedState()
        flow.value = loaded
        advanceUntilIdle()

        val result = deferred.await()
        assertThat(result.first).isEqualTo(loaded.document)
        assertThat(result.second).isEqualTo(loaded.plan)
    }

    @Test
    fun documentWithoutPlanDoesNotResolve() = runTest {
        val flow = MutableStateFlow(PurchaseOrderDocumentUiState())
        val deferred = async {
            awaitPurchaseOrderDocument(flow, timeoutMillis = 10_000L)
        }
        val document = bareDocument()
        flow.value = PurchaseOrderDocumentUiState(
            loading = false, document = document, plan = null,
        )
        advanceTimeBy(100L)
        runCurrent()
        assertThat(deferred.isCompleted).isFalse()

        val loaded = loadedState(document)
        flow.value = loaded
        advanceUntilIdle()

        val result = deferred.await()
        assertThat(result.first).isEqualTo(loaded.document)
        assertThat(result.second).isEqualTo(loaded.plan)
    }

    @Test
    fun timeoutThrowsTimeoutCancellationException() = runTest {
        // Daybook controller ruling: await timeout throws
        // (withTimeout), it does not return null.
        val flow = MutableStateFlow(PurchaseOrderDocumentUiState())
        val deferred = async {
            awaitPurchaseOrderDocument(flow, timeoutMillis = 200L)
        }
        advanceTimeBy(201L)
        advanceUntilIdle()

        var timedOut = false
        try {
            deferred.await()
        } catch (e: TimeoutCancellationException) {
            timedOut = true
        }
        assertThat(timedOut).isTrue()
    }

    @Test
    fun cancellationPropagatesAsPlainCancellation() = runTest {
        val flow = MutableStateFlow(PurchaseOrderDocumentUiState())
        val deferred = async {
            awaitPurchaseOrderDocument(flow, timeoutMillis = 10_000L)
        }
        advanceTimeBy(10L)
        deferred.cancel()

        var plainCancellation = false
        try {
            deferred.await()
        } catch (e: TimeoutCancellationException) {
            // Timeout subclass: caller cancellation must NOT surface as this.
            plainCancellation = false
        } catch (e: CancellationException) {
            plainCancellation = true
        }
        assertThat(plainCancellation).isTrue()
        assertThat(deferred.isCancelled).isTrue()
    }

    // Builder-precondition fixtures (compact copies of the Task 11
    // PurchaseOrderDocumentBuilderTest shapes).

    private fun companyFixture(): CompanyEntity = CompanyEntity(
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

    private fun orderFixture(): PurchaseOrder = PurchaseOrder(
        id = "po-1",
        poNumber = "PO/7",
        supplierId = "supplier-1",
        supplierName = "Asha Suppliers",
        status = PurchaseOrderStatus.SUBMITTED,
        expectedDeliveryDateIso = "2026-12-20",
        notes = "Handle with care",
        totalCostPaise = 2_503L,
        createdAtMillis = LocalDateTime.of(2026, 12, 14, 12, 0)
            .atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli(),
        updatedAtMillis = 1L,
        receivedAtMillis = null,
        cancelledAtMillis = null,
        items = listOf(
            PurchaseOrderLine(
                id = "line-1",
                purchaseOrderId = "po-1",
                itemId = "item-1",
                itemName = "Widget",
                sku = "SKU-1",
                modelNo = null,
                quantityOrderedMilli = 2_500L,
                quantityReceivedMilli = 0L,
                unitCostPaise = 1_001L,
                lineTotalPaise = 2_503L,
            ),
        ),
        receipts = emptyList(),
    )
}
