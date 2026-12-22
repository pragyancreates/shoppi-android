package com.shoppi.feature.receipts.receive

import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.receipt.InvoiceDue
import com.shoppi.data.receipt.PartyOutstanding
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptErrorCode
import com.shoppi.data.receipt.ReceiptResult
import com.shoppi.model.auth.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

/**
 * ReceivePaymentViewModel seam tests (M13 Task 6, spec section 7).
 * Fakes drive the internal-constructor seams: customers flow,
 * per-party outstanding flows (no emission = still loading),
 * liveness lookup, and the create call recording every input
 * (idempotency keys included). Prefill semantics mirror web
 * ReceiptForm.tsx amountInitializedFor: first loaded emission
 * per customer prefills the full total, later emissions never
 * overwrite typing, switching customer resets.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceivePaymentViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeEnvironment {
        val customers = MutableStateFlow<List<CustomerDebtSummary>>(emptyList())
        val outstandingFlows = mutableMapOf<String, MutableSharedFlow<PartyOutstanding>>()
        val createdInputs = mutableListOf<ReceiptCreateInput>()
        /** Repository-style one-commit-per-key ledger: a retry returns the stored receipt. */
        val committedByKey = mutableMapOf<String, ReceiptResult>()
        var createResult: ReceiptCreateResult = ReceiptCreateResult.Success(defaultResult())
        var createException: Throwable? = null
        var customersException: Throwable? = null
        var outstandingException: Throwable? = null
        var createBlocker: CompletableDeferred<Unit>? = null
        var keySeq = 0

        fun outstandingFlow(partyId: String): MutableSharedFlow<PartyOutstanding> =
            outstandingFlows.getOrPut(partyId) { MutableSharedFlow(extraBufferCapacity = 8) }

        fun newViewModel(
            initialPartyId: String? = null,
            savedStateHandle: SavedStateHandle = SavedStateHandle(),
        ): ReceivePaymentViewModel = ReceivePaymentViewModel(
                companyId = "company-1",
                role = Role.ADMIN,
                createReceipt = { _, _, input ->
                    createdInputs += input
                    createBlocker?.await()
                    createException?.let { throw it }
                    val outcome = createResult
                    if (outcome is ReceiptCreateResult.Success) {
                        val prior = committedByKey.putIfAbsent(input.idempotencyKey, outcome.result)
                        if (prior != null) ReceiptCreateResult.Success(prior.copy(duplicate = true)) else outcome
                    } else {
                        outcome
                    }
                },
                observeCustomers = { _ ->
                    val failure = customersException
                    if (failure != null) {
                        flow<List<CustomerDebtSummary>> { throw failure }
                    } else {
                        customers
                    }
                },
                customerById = { _, partyId ->
                    customers.value.firstOrNull { it.partyId == partyId }
                },
                observeOutstanding = { _, partyId ->
                    val failure = outstandingException
                    if (failure != null) {
                        flow<PartyOutstanding> { throw failure }
                    } else {
                        outstandingFlow(partyId)
                    }
                },
                todayProvider = { LocalDate.of(2026, 12, 13) },
                idempotencyKeyProvider = { "key-${++keySeq}" },
                initialPartyId = initialPartyId,
                savedStateHandle = savedStateHandle,
            )
    }

    private fun summary(
        partyId: String,
        name: String,
        phone: String? = null,
        totalDebtPaise: Long = 0L,
    ): CustomerDebtSummary = CustomerDebtSummary(
        partyId = partyId,
        name = name,
        phone = phone,
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        openingBalancePaise = 0L,
        openingPaidPaise = 0L,
        openingDuePaise = 0L,
        invoiceDebtPaise = totalDebtPaise,
        totalDebtPaise = totalDebtPaise,
        openingBalanceDate = null,
        openingBalanceNote = null,
        isActive = true,
    )

    private fun outstanding(
        openingDuePaise: Long = 0L,
        dues: List<InvoiceDue> = emptyList(),
    ): PartyOutstanding {
        val total = openingDuePaise + dues.sumOf { it.balancePaise }
        return PartyOutstanding(
            openingDuePaise = openingDuePaise,
            invoiceDues = dues,
            totalDebtPaise = total,
        )
    }

    private fun due(invoiceId: String, invoiceNo: String, balancePaise: Long): InvoiceDue =
        InvoiceDue(
            invoiceId = invoiceId,
            invoiceNo = invoiceNo,
            dateIso = "2026-12-01",
            balancePaise = balancePaise,
        )

    @Test
    fun `prefill runs once on first loaded outstanding and later emissions keep typed amount`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        assertThat(vm.uiState.value.outstandingLoaded).isFalse()

        env.outstandingFlow("c1").emit(
            outstanding(openingDuePaise = 40_000L, dues = listOf(due("i1", "INV-1", 60_000L))),
        )
        advanceUntilIdle()
        assertThat(vm.uiState.value.amountText).isEqualTo("1000.00")
        assertThat(vm.uiState.value.canSave).isTrue()

        vm.onAmountChange("500")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(
            outstanding(openingDuePaise = 10_000L, dues = listOf(due("i1", "INV-1", 70_000L))),
        )
        advanceUntilIdle()
        assertThat(vm.uiState.value.amountText).isEqualTo("500")
        assertThat(vm.uiState.value.outstanding?.totalDebtPaise).isEqualTo(80_000L)
    }

    @Test
    fun `loading state does not consume the prefill`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 25_000L))
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        // No emission yet: still loading, nothing typed, prefill intact.
        assertThat(vm.uiState.value.outstandingLoaded).isFalse()
        assertThat(vm.uiState.value.amountText).isEmpty()
        assertThat(vm.uiState.value.canSave).isFalse()

        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 25_000L))
        advanceUntilIdle()
        assertThat(vm.uiState.value.outstandingLoaded).isTrue()
        assertThat(vm.uiState.value.amountText).isEqualTo("250.00")
    }

    @Test
    fun `customer switch resets amount and prefills the new total`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(
            summary("c1", "Asha", totalDebtPaise = 100_000L),
            summary("c2", "Biren", totalDebtPaise = 250_000L),
        )
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        vm.onAmountChange("10")
        advanceUntilIdle()

        vm.onCustomerSelected("c2")
        advanceUntilIdle()
        assertThat(vm.uiState.value.selectedPartyId).isEqualTo("c2")
        assertThat(vm.uiState.value.amountText).isEmpty()
        assertThat(vm.uiState.value.outstandingLoaded).isFalse()

        env.outstandingFlow("c2").emit(outstanding(openingDuePaise = 250_000L))
        advanceUntilIdle()
        assertThat(vm.uiState.value.amountText).isEqualTo("2500.00")
    }

    @Test
    fun `overpay shows the verbatim error and disables save`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()

        vm.onAmountChange("1001.00")
        advanceUntilIdle()
        assertThat(vm.uiState.value.amountError)
            .isEqualTo("Amount cannot exceed the outstanding debt of \u20B91,000.00.")
        assertThat(vm.uiState.value.canSave).isFalse()
        assertThat(vm.uiState.value.allocationPreview).isEmpty()
    }

    @Test
    fun `invalid typed date exposes dateError and disables save until fixed`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        assertThat(vm.uiState.value.dateError).isNull()
        assertThat(vm.uiState.value.canSave).isTrue()

        vm.onDateChange("2026-13-40")
        advanceUntilIdle()
        assertThat(vm.uiState.value.dateError).isEqualTo("Receipt date is invalid.")
        assertThat(vm.uiState.value.canSave).isFalse()

        vm.onDateChange("")
        advanceUntilIdle()
        assertThat(vm.uiState.value.dateError).isNull()
        assertThat(vm.uiState.value.canSave).isFalse()

        vm.onDateChange("13/12/2026")
        advanceUntilIdle()
        assertThat(vm.uiState.value.dateError).isEqualTo("Receipt date is invalid.")
        assertThat(vm.uiState.value.canSave).isFalse()

        vm.onDateChange("2026-12-13")
        advanceUntilIdle()
        assertThat(vm.uiState.value.dateError).isNull()
        assertThat(vm.uiState.value.canSave).isTrue()
    }

    @Test
    fun `no outstanding debt disables save and exposes the no-debt state`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha"))
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding())
        advanceUntilIdle()

        assertThat(vm.uiState.value.outstandingLoaded).isTrue()
        assertThat(vm.uiState.value.hasNoDebt).isTrue()
        assertThat(vm.uiState.value.canSave).isFalse()
        assertThat(vm.uiState.value.amountText).isEmpty()
    }

    @Test
    fun `zero amount cannot save`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        vm.onAmountChange("0")
        advanceUntilIdle()

        assertThat(vm.uiState.value.canSave).isFalse()
        assertThat(vm.uiState.value.amountError).isNull()
    }

    @Test
    fun `submit success sets savedResult for the saved panel`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        vm.onNoteChange("  paid partly  ")
        advanceUntilIdle()

        vm.submit()
        advanceUntilIdle()

        val saved = vm.uiState.value.savedResult
        assertThat(saved).isNotNull()
        assertThat(saved!!.receiptNo).isEqualTo("RCPT/2026-12/0001")
        assertThat(vm.uiState.value.submitting).isFalse()
        assertThat(env.createdInputs).hasSize(1)
        assertThat(env.createdInputs[0].note).isEqualTo("paid partly")
        assertThat(env.createdInputs[0].paymentMode).isEqualTo("Cash")
    }

    @Test
    fun `onSavedDone rotates the idempotency key across submits`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()

        vm.submit()
        advanceUntilIdle()
        assertThat(vm.uiState.value.savedResult).isNotNull()

        vm.onSavedDone()
        advanceUntilIdle()
        assertThat(vm.uiState.value.savedResult).isNull()
        // Prefill guard reset: the still-loaded total prefills again.
        assertThat(vm.uiState.value.amountText).isEqualTo("1000.00")

        vm.submit()
        advanceUntilIdle()
        assertThat(env.createdInputs).hasSize(2)
        assertThat(env.createdInputs[1].idempotencyKey)
            .isNotEqualTo(env.createdInputs[0].idempotencyKey)
    }

    @Test
    fun `submit failure renders in-form and preserves form data`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        env.createResult = ReceiptCreateResult.Error(
            ReceiptErrorCode.VALIDATION,
            "Receipt exceeds outstanding debt. The maximum is \u20B9100.00.",
        )
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        vm.onAmountChange("900")
        vm.onNoteChange("keep me")
        advanceUntilIdle()

        vm.submit()
        advanceUntilIdle()

        assertThat(vm.uiState.value.errorMessage)
            .isEqualTo("Receipt exceeds outstanding debt. The maximum is \u20B9100.00.")
        assertThat(vm.uiState.value.savedResult).isNull()
        assertThat(vm.uiState.value.amountText).isEqualTo("900")
        assertThat(vm.uiState.value.note).isEqualTo("keep me")
    }

    @Test
    fun `duplicate result carries the stored mode and note`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        env.createResult = ReceiptCreateResult.Success(
            defaultResult().copy(
                paymentMode = "UPI",
                note = "stored note",
                duplicate = true,
            ),
        )
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        vm.onNoteChange("typed note")
        advanceUntilIdle()

        vm.submit()
        advanceUntilIdle()

        val saved = vm.uiState.value.savedResult
        assertThat(saved).isNotNull()
        assertThat(saved!!.duplicate).isTrue()
        assertThat(saved.paymentMode).isEqualTo("UPI")
        assertThat(saved.note).isEqualTo("stored note")
    }

    @Test
    fun `picker filters by name or phone substring and caps at twenty`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        val many = (1..1999).map { i ->
            summary("c$i", "Customer $i", phone = "90000000${100 + i}", totalDebtPaise = 1_000L)
        }
        env.customers.value = many + listOf(
            summary("cx", "Zebra Traders", phone = "12345", totalDebtPaise = 1_000L),
        )
        val vm = env.newViewModel()
        advanceUntilIdle()

        assertThat(vm.uiState.value.customerResults).hasSize(20)

        vm.onSearchChange("none")
        dispatcher.scheduler.advanceTimeBy(100)
        vm.onSearchChange("zebra")
        assertThat(vm.uiState.value.searchText).isEqualTo("zebra")
        env.customers.value = env.customers.value.reversed()
        dispatcher.scheduler.advanceTimeBy(250)
        assertThat(vm.uiState.value.customerResults).hasSize(20)
        dispatcher.scheduler.advanceTimeBy(51)
        assertThat(vm.uiState.value.customerResults.map { it.partyId }).containsExactly("cx")

        vm.onSearchChange("12345")
        advanceUntilIdle()
        assertThat(vm.uiState.value.customerResults.map { it.partyId }).containsExactly("cx")
    }

    @Test
    fun `non-live initial party reads as customer not found`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val vm = env.newViewModel(initialPartyId = "ghost")
        advanceUntilIdle()

        assertThat(vm.uiState.value.selectedPartyId).isNull()
        assertThat(vm.uiState.value.errorMessage).isEqualTo("Customer not found.")
        assertThat(vm.uiState.value.canSave).isFalse()
    }

    @Test
    fun `live initial party is preselected and locked`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(
            summary("c1", "Asha", phone = "999", totalDebtPaise = 100_000L),
        )
        val vm = env.newViewModel(initialPartyId = "c1")
        advanceUntilIdle()

        assertThat(vm.uiState.value.selectedPartyId).isEqualTo("c1")
        assertThat(vm.uiState.value.selectedPartyName).isEqualTo("Asha")
        assertThat(vm.uiState.value.customerLocked).isTrue()

        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        assertThat(vm.uiState.value.amountText).isEqualTo("1000.00")
    }

    @Test
    fun `customers flow failure lands in errorMessage instead of crashing`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customersException = RuntimeException("db down")
        val vm = env.newViewModel()
        advanceUntilIdle()

        assertThat(vm.uiState.value.errorMessage)
            .isEqualTo("Could not load customer. Please try again.")
    }

    @Test
    fun `outstanding flow failure lands in errorMessage instead of crashing`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        env.outstandingException = RuntimeException("db down")
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()

        assertThat(vm.uiState.value.selectedPartyId).isEqualTo("c1")
        assertThat(vm.uiState.value.errorMessage)
            .isEqualTo("Could not load customer. Please try again.")
        assertThat(vm.uiState.value.canSave).isFalse()
    }

    @Test
    fun `customer switch clear and amount edits are ignored while submitting`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(
            summary("c1", "Asha", totalDebtPaise = 100_000L),
            summary("c2", "Biren", totalDebtPaise = 250_000L),
        )
        val blocker = CompletableDeferred<Unit>()
        env.createBlocker = blocker
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        assertThat(vm.uiState.value.amountText).isEqualTo("1000.00")

        vm.submit()
        advanceUntilIdle()
        assertThat(vm.uiState.value.submitting).isTrue()

        vm.onCustomerSelected("c2")
        vm.onCustomerCleared()
        vm.onAmountChange("1")
        advanceUntilIdle()

        assertThat(vm.uiState.value.selectedPartyId).isEqualTo("c1")
        assertThat(vm.uiState.value.amountText).isEqualTo("1000.00")
        assertThat(vm.uiState.value.submitting).isTrue()
        assertThat(env.createdInputs).hasSize(1)
        assertThat(env.createdInputs[0].partyId).isEqualTo("c1")

        blocker.complete(Unit)
        advanceUntilIdle()
        assertThat(vm.uiState.value.submitting).isFalse()
        assertThat(vm.uiState.value.savedResult).isNotNull()
    }

    @Test
    fun `date mode and note edits are ignored while submitting`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val blocker = CompletableDeferred<Unit>()
        env.createBlocker = blocker
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()
        vm.onNoteChange("original note")
        advanceUntilIdle()
        assertThat(vm.uiState.value.dateIso).isEqualTo("2026-12-13")
        assertThat(vm.uiState.value.paymentMode).isEqualTo("Cash")
        assertThat(vm.uiState.value.note).isEqualTo("original note")

        vm.submit()
        advanceUntilIdle()
        assertThat(vm.uiState.value.submitting).isTrue()

        vm.onDateChange("2026-01-01")
        vm.onModeChange("UPI")
        vm.onNoteChange("changed note")
        advanceUntilIdle()

        assertThat(vm.uiState.value.dateIso).isEqualTo("2026-12-13")
        assertThat(vm.uiState.value.paymentMode).isEqualTo("Cash")
        assertThat(vm.uiState.value.note).isEqualTo("original note")
        assertThat(vm.uiState.value.submitting).isTrue()
        assertThat(env.createdInputs).hasSize(1)
        assertThat(env.createdInputs[0].receiptDateIso).isEqualTo("2026-12-13")
        assertThat(env.createdInputs[0].paymentMode).isEqualTo("Cash")
        assertThat(env.createdInputs[0].note).isEqualTo("original note")

        blocker.complete(Unit)
        advanceUntilIdle()
        assertThat(vm.uiState.value.submitting).isFalse()
        assertThat(vm.uiState.value.savedResult).isNotNull()
    }

    @Test
    fun `clearing customer refilters picker results with blank search`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(
            summary("c1", "Asha", totalDebtPaise = 100_000L),
            summary("cx", "Zebra Traders", phone = "12345", totalDebtPaise = 1_000L),
        )
        val vm = env.newViewModel()
        advanceUntilIdle()

        vm.onSearchChange("zebra")
        advanceUntilIdle()
        assertThat(vm.uiState.value.customerResults.map { it.partyId }).containsExactly("cx")

        vm.onCustomerSelected("cx")
        advanceUntilIdle()
        vm.onCustomerCleared()
        advanceUntilIdle()

        assertThat(vm.uiState.value.searchText).isEmpty()
        assertThat(vm.uiState.value.customerResults.map { it.partyId })
            .containsExactly("c1", "cx").inOrder()
    }

    @Test
    fun `backDuringInFlightSaveKeepsKeyForRetryAndCommitsOnce`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val blocker = CompletableDeferred<Unit>()
        env.createBlocker = blocker
        val handle = SavedStateHandle()
        val vm = env.newViewModel(savedStateHandle = handle)
        advanceUntilIdle()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()

        vm.submit()
        advanceUntilIdle()
        val inFlightKey = handle.get<String>(RECEIPT_IDEMPOTENCY_KEY)
        assertThat(inFlightKey).isNotNull()
        assertThat(vm.uiState.value.submitting).isTrue()

        // System Back is blocked by the NavHost while submitting; the other
        // way the form can be re-entered is VM loss (process death). The key
        // lives in SavedStateHandle, so a replacement VM reuses it verbatim.
        val resumed = env.newViewModel(savedStateHandle = handle)
        advanceUntilIdle()
        resumed.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()

        blocker.complete(Unit)
        advanceUntilIdle()

        resumed.submit()
        advanceUntilIdle()

        assertThat(env.createdInputs.map { it.idempotencyKey })
            .containsExactly(inFlightKey, inFlightKey)
        assertThat(env.committedByKey).hasSize(1)
        assertThat(resumed.uiState.value.savedResult?.duplicate).isTrue()
    }

    @Test
    fun `savedKeySurvivesFailureAndSuccessAndClearsOnlyAfterDone`() = runTest(dispatcher) {
        val env = FakeEnvironment()
        env.customers.value = listOf(summary("c1", "Asha", totalDebtPaise = 100_000L))
        val handle = SavedStateHandle()
        val vm = env.newViewModel(savedStateHandle = handle)
        advanceUntilIdle()
        val initialKey = handle.get<String>(RECEIPT_IDEMPOTENCY_KEY)
        assertThat(initialKey).isNotNull()

        vm.onCustomerSelected("c1")
        advanceUntilIdle()
        env.outstandingFlow("c1").emit(outstanding(openingDuePaise = 100_000L))
        advanceUntilIdle()

        env.createResult = ReceiptCreateResult.Error(ReceiptErrorCode.VALIDATION, "retry me")
        vm.submit()
        advanceUntilIdle()
        assertThat(vm.uiState.value.savedResult).isNull()
        assertThat(handle.get<String>(RECEIPT_IDEMPOTENCY_KEY)).isEqualTo(initialKey)

        env.createResult = ReceiptCreateResult.Success(defaultResult())
        vm.submit()
        advanceUntilIdle()
        assertThat(vm.uiState.value.savedResult).isNotNull()
        // Still pinned after the commit: only the saved-panel Done clears it.
        assertThat(handle.get<String>(RECEIPT_IDEMPOTENCY_KEY)).isEqualTo(initialKey)

        vm.onSavedDone()
        advanceUntilIdle()
        assertThat(handle.get<String>(RECEIPT_IDEMPOTENCY_KEY)).isNull()
    }

    companion object {
        private fun defaultResult(): ReceiptResult = ReceiptResult(
            receiptId = "r1",
            receiptNo = "RCPT/2026-12/0001",
            receiptDateIso = "2026-12-13",
            amountPaise = 100_000L,
            paymentMode = "Cash",
            note = null,
            allocations = emptyList(),
            totalDebtAfterPaise = 0L,
            duplicate = false,
        )
    }
}
