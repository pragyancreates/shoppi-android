package com.shoppi.feature.invoices.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.StoredInvoiceLine
import com.shoppi.model.Money
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * InvoiceDocumentViewModel tests (M12 Task 6, spec section 9):
 * load builds the shared document + page plan, a missing invoice
 * is the not-found state, a load failure surfaces the error state
 * and retry reloads. Fixture shape copied from
 * InvoiceDocumentBuilderTest / InvoiceDetailViewModelTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InvoiceDocumentViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun fixtureDetail() = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-1",
            invoiceNo = "INV-2026-001",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 118000L,
            amountPaidPaise = 59000L,
            balanceDuePaise = 59000L,
            paymentStatus = PaymentStatus.PARTIAL,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
            phone = "9800000001",
            address = "12 MG Road",
            gstin = "",
            stateName = "West Bengal",
            stateCode = "19",
            placeOfSupplyName = "West Bengal",
            placeOfSupplyCode = "19",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100000L,
        cgstTotalPaise = 9000L,
        sgstTotalPaise = 9000L,
        igstTotalPaise = 0L,
        roundOffPaise = 0L,
        partyId = "cust-1",
        sellerName = "Test Store",
        sellerGstin = "19ABCDE1234F1Z5",
        sellerAddressLines = listOf("1 Main St", "Kolkata"),
        sellerStateName = "West Bengal",
        lines = listOf(
            StoredInvoiceLine(
                id = "stored-1",
                position = 1,
                itemId = "item-1",
                description = "Samsung Fridge",
                modelNo = "RT28",
                hsnSac = "8418",
                quantityMilli = 2000L,
                unit = "Nos",
                rateInclusivePaise = 59000L,
                gstRatePercent = 18,
                discountBps = 0,
                taxableAmountPaise = 100000L,
                cgstAmountPaise = 9000L,
                sgstAmountPaise = 9000L,
                igstAmountPaise = 0L,
                lineTotalPaise = 118000L,
                serials = listOf("SER1", "SER2"),
                isStockTracked = true,
                serviceNote = null,
            ),
        ),
    )

    @Test fun retryCancelsPendingReadAndPublishesOnlyTheNewPlan() {
        var reads = 0
        var cancelled = false
        val vm = InvoiceDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            invoiceId = "inv-1",
            loadDetail = { _, _ ->
                if (++reads == 1) {
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
                fixtureDetail()
            },
        )
        dispatcher.scheduler.runCurrent()
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(cancelled).isTrue()
        assertThat(vm.uiState.value.plan?.pages).hasSize(1)
    }

    @Test fun loadSuccessBuildsDocumentAndPlan() {
        var loadCalls = 0
        val vm = InvoiceDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            invoiceId = "inv-1",
            loadDetail = { _, _ ->
                loadCalls++
                fixtureDetail()
            },
        )
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.notFound).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.invoiceNo).isEqualTo("INV-2026-001")
        assertThat(state.document?.grandTotal).isEqualTo(Money(118000L))
        assertThat(state.document?.amountInWords)
            .isEqualTo("INR One Thousand One Hundred Eighty Only")
        assertThat(state.plan?.pages).isNotNull()
        assertThat(state.plan!!.pages.size).isAtLeast(1)
        assertThat(state.plan.pages[0].pageNumber).isEqualTo(1)
        assertThat(loadCalls).isEqualTo(1)
    }

    @Test fun loadMissingInvoiceIsNotFound() {
        val vm = InvoiceDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            invoiceId = "missing",
            loadDetail = { _, _ -> null },
        )
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.notFound).isTrue()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(state.loadError).isNull()
    }

    @Test fun loadExceptionSurfacesLoadErrorAndRetryReloads() {
        var failLoad = true
        var loadCalls = 0
        val vm = InvoiceDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            invoiceId = "inv-1",
            loadDetail = { _, _ ->
                loadCalls++
                if (failLoad) throw IllegalStateException("db gone") else fixtureDetail()
            },
        )
        dispatcher.scheduler.advanceUntilIdle()
        var state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(state.notFound).isFalse()

        failLoad = false
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        state = vm.uiState.value
        assertThat(loadCalls).isEqualTo(2)
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.invoiceNo).isEqualTo("INV-2026-001")
        assertThat(state.plan?.pages?.size).isAtLeast(1)
    }

    @Test fun builderFailureSurfacesLoadError() {
        // taxable = Long.MAX_VALUE at quantity 1 milli: the builder's
        // per-unit rate (taxable x 1000 / quantityMilli, longValueExact)
        // overflows and throws ArithmeticException inside
        // buildInvoiceDocument, which must land in loadError too.
        val overflowDetail = fixtureDetail().copy(
            lines = listOf(
                fixtureDetail().lines[0].copy(
                    taxableAmountPaise = Long.MAX_VALUE,
                    quantityMilli = 1L,
                ),
            ),
        )
        val vm = InvoiceDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            invoiceId = "inv-1",
            loadDetail = { _, _ -> overflowDetail },
        )
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(state.notFound).isFalse()
    }

    @Test fun loadReloadsDocument() {
        var loadCalls = 0
        val vm = InvoiceDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            invoiceId = "inv-1",
            loadDetail = { _, _ ->
                loadCalls++
                fixtureDetail()
            },
        )
        dispatcher.scheduler.advanceUntilIdle()
        vm.load()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(loadCalls).isEqualTo(2)
        assertThat(vm.uiState.value.document?.invoiceNo).isEqualTo("INV-2026-001")
        assertThat(vm.uiState.value.plan?.pages?.size).isAtLeast(1)
    }
}
