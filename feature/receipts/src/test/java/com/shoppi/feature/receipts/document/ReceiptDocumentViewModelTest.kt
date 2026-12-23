package com.shoppi.feature.receipts.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptDetailAllocation
import com.shoppi.model.receipt.DebtKind
import kotlinx.coroutines.CancellationException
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
 * ReceiptDocumentViewModel tests (M13 Task 9, spec section 9):
 * load builds the shared document + page plan inside the try
 * (builder/company failure -> error state, CancellationException
 * propagates — M12 InvoiceDocumentViewModel pattern adapted),
 * a missing receipt is the not-found state, retry reloads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptDocumentViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun fixtureDetail() = ReceiptDetail(
        id = "rcpt-1",
        receiptNo = "RCPT/20261213/001",
        receiptDateIso = "2026-12-13",
        partyId = "cust-1",
        partyName = "Asha Traders",
        partyPhone = "9800000001",
        amountPaise = 100_000L,
        paymentMode = "Cash",
        note = null,
        allocations = listOf(
            ReceiptDetailAllocation(DebtKind.OPENING, null, null, 50_000L),
            ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", "INV/2026/001", 50_000L),
        ),
    )

    private fun fixtureCompany() = ReceiptCompanyInfo(
        name = "Test Store",
        addressLines = listOf("1 Main St"),
        gstin = "18ABCDE1234F1Z5",
        phone = null,
        email = null,
    )

    @Test fun loadSuccessBuildsDocumentAndPlan() {
        var loadCalls = 0
        var companyCalls = 0
        val vm = ReceiptDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            receiptId = "rcpt-1",
            loadDetail = { _, _ ->
                loadCalls++
                fixtureDetail()
            },
            loadCompany = { _ ->
                companyCalls++
                fixtureCompany()
            },
        )
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.notFound).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.receiptNo).isEqualTo("RCPT/20261213/001")
        assertThat(state.document?.companyName).isEqualTo("Test Store")
        assertThat(state.document?.amountInWords).isEqualTo("INR One Thousand Only")
        assertThat(state.document?.allocations).hasSize(2)
        assertThat(state.plan?.pages).isNotNull()
        assertThat(state.plan!!.pages).hasSize(1)
        assertThat(state.plan.pages[0].pageNumber).isEqualTo(1)
        // Plan is the shared Task 8 plan of the built document, verbatim.
        val expectedPlan = ReceiptLayoutPlan.calculate(requireNotNull(state.document))
        assertThat(state.plan.headerHeightPt)
            .isWithin(0.01f)
            .of(expectedPlan.headerHeightPt)
        assertThat(state.plan.amountWordsLines)
            .containsExactlyElementsIn(expectedPlan.amountWordsLines)
            .inOrder()
        assertThat(loadCalls).isEqualTo(1)
        assertThat(companyCalls).isEqualTo(1)
    }

    @Test fun loadMissingReceiptIsNotFound() {
        val vm = ReceiptDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            receiptId = "missing",
            loadDetail = { _, _ -> null },
            loadCompany = { _ -> fixtureCompany() },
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
        val vm = ReceiptDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            receiptId = "rcpt-1",
            loadDetail = { _, _ ->
                loadCalls++
                if (failLoad) throw IllegalStateException("db gone") else fixtureDetail()
            },
            loadCompany = { _ -> fixtureCompany() },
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
        assertThat(state.document?.receiptNo).isEqualTo("RCPT/20261213/001")
        assertThat(state.plan?.pages?.size).isAtLeast(1)
    }

    @Test fun companyLoadFailureSurfacesLoadError() {
        // The company read + builder + plan all stay inside the try
        // (M12 builder-in-try pattern): a company-read failure must
        // land in loadError, never escape the coroutine.
        val vm = ReceiptDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            receiptId = "rcpt-1",
            loadDetail = { _, _ -> fixtureDetail() },
            loadCompany = { _ -> throw IllegalStateException("company gone") },
        )
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(state.notFound).isFalse()
    }

    @Test fun missingCompanySurfacesLoadError() {
        val vm = ReceiptDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            receiptId = "rcpt-1",
            loadDetail = { _, _ -> fixtureDetail() },
            loadCompany = { _ -> null },
        )
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun cancellationPropagatesAndLeavesLoadingState() {
        val vm = ReceiptDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            receiptId = "rcpt-1",
            loadDetail = { _, _ -> throw CancellationException("cancelled") },
            loadCompany = { _ -> fixtureCompany() },
        )
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        // CancellationException rethrown (M12 pattern): the load
        // coroutine dies without writing error/not-found state.
        assertThat(state.loading).isTrue()
        assertThat(state.loadError).isNull()
        assertThat(state.notFound).isFalse()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun loadReloadsDocument() {
        var loadCalls = 0
        val vm = ReceiptDocumentViewModel(
            planningDispatcher = dispatcher,
            companyId = "company-1",
            receiptId = "rcpt-1",
            loadDetail = { _, _ ->
                loadCalls++
                fixtureDetail()
            },
            loadCompany = { _ -> fixtureCompany() },
        )
        dispatcher.scheduler.advanceUntilIdle()
        vm.load()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(loadCalls).isEqualTo(2)
        assertThat(vm.uiState.value.document?.receiptNo).isEqualTo("RCPT/20261213/001")
        assertThat(vm.uiState.value.plan?.pages?.size).isAtLeast(1)
    }
}
