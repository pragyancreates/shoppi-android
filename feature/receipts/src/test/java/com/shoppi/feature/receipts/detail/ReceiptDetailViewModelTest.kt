package com.shoppi.feature.receipts.detail

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptDetailAllocation
import com.shoppi.data.receipt.ReceiptErrorCode
import com.shoppi.data.receipt.RestoredInvoice
import com.shoppi.data.receipt.ReverseReceiptResult
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import com.shoppi.model.receipt.DebtKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * ReceiptDetailViewModel seam tests (M13 Task 7, spec section 8).
 * canReverse is role-derived (REVERSE_RECEIPT: admin only today);
 * the repository re-checks permission inside reverseReceipt, so a
 * forced confirm surfaces the repository refusal in-sheet instead
 * of deleting. Success exposes the restored rows for the host
 * snackbar + pop-to-list outcome.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptDetailViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private inner class FakeReceipt {
        var detail: ReceiptDetail? = fixtureDetail()
        var loadException: Throwable? = null
        var reverseResult: ReverseReceiptResult = ReverseReceiptResult.Success(
            listOf(RestoredInvoice("inv-1", "INV-2026-001", 51000L)),
        )
        var reverseException: Throwable? = null
        val reverseCalls = mutableListOf<String>()

        fun newViewModel(role: Role = Role.ADMIN): ReceiptDetailViewModel =
            ReceiptDetailViewModel(
                companyId = "company-1",
                role = role,
                receiptId = "rcpt-1",
                loadDetail = { _, _ ->
                    loadException?.let { throw it }
                    detail
                },
                reverseReceipt = { _, _, receiptId ->
                    reverseCalls += receiptId
                    reverseException?.let { throw it }
                    reverseResult
                },
            )
    }

    private fun fixtureDetail(): ReceiptDetail = ReceiptDetail(
        id = "rcpt-1",
        receiptNo = "RCPT-2026-001",
        receiptDateIso = "2026-12-13",
        partyId = "cust-1",
        partyName = "Asha Traders",
        partyPhone = "9800000001",
        amountPaise = 91000L,
        paymentMode = "Cash",
        note = "Paid at counter",
        allocations = listOf(
            ReceiptDetailAllocation(DebtKind.OPENING, null, null, 40000L),
            ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", "INV-2026-001", 51000L),
        ),
    )

    @Test
    fun adminLoadsDetailAndCanReverse() = runTest(dispatcher) {
        val fake = FakeReceipt()
        val viewModel = fake.newViewModel(Role.ADMIN)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.detail?.receiptNo).isEqualTo("RCPT-2026-001")
        assertThat(state.notFound).isFalse()
        assertThat(state.canReverse).isTrue()
    }

    @Test
    fun inventorLoadsDetailButCannotReverse() = runTest(dispatcher) {
        val fake = FakeReceipt()
        val viewModel = fake.newViewModel(Role.INVENTOR)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.detail?.id).isEqualTo("rcpt-1")
        assertThat(viewModel.uiState.value.canReverse).isFalse()

        viewModel.requestReverse()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.showReverseConfirm).isFalse()
    }

    @Test
    fun missingReceiptIsNotFoundState() = runTest(dispatcher) {
        val fake = FakeReceipt()
        fake.detail = null
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.loading).isFalse()
        assertThat(viewModel.uiState.value.notFound).isTrue()
        assertThat(viewModel.uiState.value.detail).isNull()
    }

    @Test
    fun loadFailureShowsRetryableErrorState() = runTest(dispatcher) {
        val fake = FakeReceipt()
        fake.loadException = RuntimeException("storage gone")
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.loading).isFalse()
        assertThat(viewModel.uiState.value.loadError)
            .isEqualTo("Could not load this receipt. Please try again.")
        assertThat(viewModel.uiState.value.notFound).isFalse()
    }

    @Test
    fun reverseSuccessExposesRestoredOutcome() = runTest(dispatcher) {
        val fake = FakeReceipt()
        val viewModel = fake.newViewModel(Role.ADMIN)
        advanceUntilIdle()

        viewModel.requestReverse()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.showReverseConfirm).isTrue()

        viewModel.confirmReverse()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(fake.reverseCalls).containsExactly("rcpt-1")
        assertThat(state.showReverseConfirm).isFalse()
        assertThat(state.reversing).isFalse()
        assertThat(state.reverseError).isNull()
        assertThat(state.reversedRestored)
            .containsExactly(RestoredInvoice("inv-1", "INV-2026-001", 51000L))
    }

    @Test
    fun reverseFailureKeepsDetailAndShowsRepositoryMessage() = runTest(dispatcher) {
        val fake = FakeReceipt()
        fake.reverseResult = ReverseReceiptResult.Error(
            ReceiptErrorCode.NOT_FOUND,
            "Receipt not found for this company.",
        )
        val viewModel = fake.newViewModel(Role.ADMIN)
        advanceUntilIdle()

        viewModel.requestReverse()
        advanceUntilIdle()
        viewModel.confirmReverse()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.reverseError).isEqualTo("Receipt not found for this company.")
        assertThat(state.reversedRestored).isNull()
        assertThat(state.detail?.id).isEqualTo("rcpt-1")
        assertThat(state.reversing).isFalse()
    }

    @Test
    fun reverseExceptionShowsGenericMessageAndStays() = runTest(dispatcher) {
        val fake = FakeReceipt()
        fake.reverseException = RuntimeException("storage gone")
        val viewModel = fake.newViewModel(Role.ADMIN)
        advanceUntilIdle()

        viewModel.confirmReverse()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.reverseError)
            .isEqualTo("Could not reverse this receipt. Please try again.")
        assertThat(viewModel.uiState.value.reversedRestored).isNull()
    }

    @Test
    fun dismissReverseConfirmClosesWithoutCallingRepository() = runTest(dispatcher) {
        val fake = FakeReceipt()
        val viewModel = fake.newViewModel(Role.ADMIN)
        advanceUntilIdle()

        viewModel.requestReverse()
        advanceUntilIdle()
        viewModel.dismissReverseConfirm()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showReverseConfirm).isFalse()
        assertThat(fake.reverseCalls).isEmpty()
    }

    @Test
    fun successMessageNamesRestoredInvoicesAndOpeningOnlyCase() {
        assertThat(reverseSuccessMessage(emptyList()))
            .isEqualTo("Receipt reversed. Opening balance restored.")
        assertThat(
            reverseSuccessMessage(
                listOf(
                    RestoredInvoice("inv-1", "INV-2026-001", 51000L),
                    RestoredInvoice("inv-2", "INV-2026-002", 40000L),
                ),
            ),
        ).isEqualTo(
            "Receipt reversed. Restored " + Money(51000L).formatInr() +
                " to INV-2026-001, " + Money(40000L).formatInr() + " to INV-2026-002.",
        )
    }
}
