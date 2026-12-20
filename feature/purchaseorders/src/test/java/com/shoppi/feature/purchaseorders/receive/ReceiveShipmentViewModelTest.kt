package com.shoppi.feature.purchaseorders.receive

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.purchase.PurchaseFailure
import com.shoppi.data.purchase.PurchaseOrderReceiveInput
import com.shoppi.data.purchase.PurchaseOrderResult
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.ReceiveRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * ReceiveShipmentViewModel seam tests (M16 Task 9, spec Dv6/Dv10
 * receive portion; web parity `ReceiveShipmentSheet.tsx` +
 * route `handleReceiveConfirm` app.purchase-orders.tsx:109-134).
 *
 * Faking decision: PurchaseOrderRepository is a concrete final
 * class, so — PurchaseOrderFormViewModel / DetailViewModel
 * precedent — the VM carries an internal `receiveOrder` seam and
 * tests drive a failing/queued fake through it; the real receive
 * transaction stays pinned in `:core:data`.
 *
 * Pins: fresh idempotency key every open, rotated after success
 * (incl. duplicate replay), RETAINED on failure so an in-sheet
 * retry reuses it (web receiveKeyRef lifecycle); quantity texts
 * default to each line's remaining; unparseable text maps to the
 * -1 draft ("Quantities must be positive numbers."); success
 * toasts verbatim by resulting status with the voucher-number
 * fallback "—" (never the voucher id — Task 4 ledger pin);
 * failure keeps the sheet state with the repository message.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiveShipmentViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private inner class FakeReceive {
        val inputs = mutableListOf<PurchaseOrderReceiveInput>()
        var result: PurchaseOrderResult = received(
            receiptNumber = 2,
            voucherNo = "PO/1/R2",
            status = PurchaseOrderStatus.SUBMITTED,
        )
        var exception: Throwable? = null
        var gate: CompletableDeferred<Unit>? = null
        var keySeq = 0

        fun newViewModel(): ReceiveShipmentViewModel = ReceiveShipmentViewModel(
            companyId = "company-1",
            role = Role.ADMIN,
            receiveOrder = { _, _, input ->
                inputs += input
                gate?.await()
                exception?.let { throw it }
                result
            },
            idempotencyKeyProvider = { "key-${++keySeq}" },
        )
    }

    private fun received(
        receiptNumber: Int = 2,
        voucherId: String = "voucher-2",
        voucherNo: String? = "PO/1/R2",
        status: PurchaseOrderStatus = PurchaseOrderStatus.SUBMITTED,
        duplicate: Boolean = false,
    ) = PurchaseOrderResult.Received(
        receiptId = "por-$receiptNumber",
        receiptNumber = receiptNumber,
        voucherId = voucherId,
        voucherNo = voucherNo,
        totalAmountPaise = 14_000L,
        status = status,
        duplicate = duplicate,
    )

    private fun line(
        id: String,
        orderedMilli: Long = 10_000L,
        receivedMilli: Long = 0L,
        unitCostPaise: Long = 1_000L,
    ) = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po-1",
        itemId = null,
        itemName = "Widget $id",
        sku = null,
        modelNo = null,
        quantityOrderedMilli = orderedMilli,
        quantityReceivedMilli = receivedMilli,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = orderedMilli,
    )

    private fun order(
        items: List<PurchaseOrderLine> = listOf(
            line(id = "l1", receivedMilli = 6_000L), // remaining 4
            line(id = "l2"), // remaining 10
        ),
    ) = PurchaseOrder(
        id = "po-1",
        poNumber = "PO/1",
        supplierId = "supplier-1",
        supplierName = "Alpha Suppliers",
        status = PurchaseOrderStatus.SUBMITTED,
        expectedDeliveryDateIso = null,
        notes = null,
        totalCostPaise = 20_000L,
        createdAtMillis = 1_000L,
        updatedAtMillis = 1_000L,
        receivedAtMillis = null,
        cancelledAtMillis = null,
        items = items,
        receipts = emptyList(),
    )

    private fun state(viewModel: ReceiveShipmentViewModel): ReceiveShipmentUiState =
        viewModel.uiState.value!!

    /** Subscribe a collector and runCurrent so it is registered before any emission. */
    private fun TestScope.collectEvents(
        viewModel: ReceiveShipmentViewModel,
    ): MutableList<ReceiveShipmentEvent> {
        // SuppliersViewModelTest / PurchaseOrderFormViewModelTest
        // precedent: a standalone scope on the shared test
        // dispatcher (the test-scope backgroundScope collector
        // is not advanced by advanceUntilIdle in this harness).
        val events = mutableListOf<ReceiveShipmentEvent>()
        val collectScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + dispatcher,
        )
        collectScope.launch { viewModel.events.collect { events += it } }
        dispatcher.scheduler.runCurrent()
        return events
    }

    @Test
    fun openDefaultsQuantitiesToRemainingAndMintsFreshKeyEveryOpen() = runTest(dispatcher) {
        val fake = FakeReceive()
        val viewModel = fake.newViewModel()
        assertThat(viewModel.idempotencyKey).isNull()

        viewModel.open(order())
        var state = state(viewModel)
        assertThat(state.quantityTexts).containsExactly("l1", "4", "l2", "10")
        assertThat(state.request).isEqualTo(
            ReceiveRequest.Ok(
                items = listOf(
                    com.shoppi.model.purchase.ReceiveLineRequest("l1", 4_000L),
                    com.shoppi.model.purchase.ReceiveLineRequest("l2", 10_000L),
                ),
                totalPaise = 14_000L,
                notes = null,
            ),
        )
        assertThat(viewModel.idempotencyKey).isEqualTo("key-1")

        // Reopening (even for the same PO) reseeds texts/notes
        // and mints a fresh key — web handleReceive rotation.
        viewModel.onQuantityTextChange("l1", "1")
        viewModel.onNotesChange("scratch")
        viewModel.open(order())
        state = state(viewModel)
        assertThat(state.quantityTexts).containsExactly("l1", "4", "l2", "10")
        assertThat(state.notes).isEmpty()
        assertThat(state.failureMessage).isNull()
        assertThat(viewModel.idempotencyKey).isEqualTo("key-2")
    }

    @Test
    fun zeroQuantityLinesAreSkippedAndAllZeroBlocksConfirm() = runTest(dispatcher) {
        val fake = FakeReceive()
        val viewModel = fake.newViewModel()
        viewModel.open(order())
        val events = collectEvents(viewModel)

        viewModel.onQuantityTextChange("l1", "0")
        assertThat(state(viewModel).request).isEqualTo(
            ReceiveRequest.Ok(
                items = listOf(com.shoppi.model.purchase.ReceiveLineRequest("l2", 10_000L)),
                totalPaise = 10_000L,
                notes = null,
            ),
        )

        viewModel.onQuantityTextChange("l2", "0")
        assertThat(state(viewModel).request).isEqualTo(
            ReceiveRequest.Error("Enter a quantity to receive."),
        )
        viewModel.confirm()
        advanceUntilIdle()
        assertThat(fake.inputs).isEmpty()
        assertThat(state(viewModel).submitting).isFalse()
        assertThat(events).isEmpty()
    }

    @Test
    fun overRemainingAndUnparseableQuantitiesAreLiveErrors() = runTest(dispatcher) {
        val fake = FakeReceive()
        val viewModel = fake.newViewModel()
        viewModel.open(order())

        viewModel.onQuantityTextChange("l1", "5") // remaining is 4
        assertThat(state(viewModel).request).isEqualTo(
            ReceiveRequest.Error("Quantity cannot exceed the remaining amount."),
        )
        viewModel.confirm()
        advanceUntilIdle()
        assertThat(fake.inputs).isEmpty()

        // Unparseable and negative text both route through the
        // builder's -1 draft path (Quantity.parse rejects both).
        viewModel.onQuantityTextChange("l1", "abc")
        assertThat(state(viewModel).request).isEqualTo(
            ReceiveRequest.Error("Quantities must be positive numbers."),
        )
        viewModel.onQuantityTextChange("l1", "-1")
        assertThat(state(viewModel).request).isEqualTo(
            ReceiveRequest.Error("Quantities must be positive numbers."),
        )
    }

    @Test
    fun partialSuccessTrimsNotesUsesCurrentKeyAndRotatesAfterSuccess() = runTest(dispatcher) {
        val fake = FakeReceive()
        val viewModel = fake.newViewModel()
        viewModel.open(order())
        val events = collectEvents(viewModel)

        viewModel.onQuantityTextChange("l2", "0")
        viewModel.onNotesChange("  pallet 7  ")
        viewModel.confirm()
        advanceUntilIdle()

        assertThat(fake.inputs).hasSize(1)
        val input = fake.inputs.single()
        assertThat(input.poId).isEqualTo("po-1")
        assertThat(input.idempotencyKey).isEqualTo("key-1")
        assertThat(input.notes).isEqualTo("pallet 7")
        assertThat(input.lines.map { it.purchaseOrderItemId to it.quantityMilli })
            .containsExactly("l1" to 4_000L)
        assertThat(events).containsExactly(
            ReceiveShipmentEvent.Close(
                toastMessage = "PO/1 partially received — receipt 2, voucher PO/1/R2",
                poId = "po-1",
            ),
        )
        assertThat(state(viewModel).submitting).isFalse()
        // Rotated after success (web route :123).
        assertThat(viewModel.idempotencyKey).isEqualTo("key-2")
    }

    @Test
    fun completeSuccessToastUsesReceivedWordingAndVoucherDashFallback() = runTest(dispatcher) {
        val fake = FakeReceive()
        // voucherNo null (replay with the voucher row gone): the
        // toast must fall back to "—" and NEVER surface the id
        // (Task 4 ledger pin).
        fake.result = received(
            receiptNumber = 3,
            voucherId = "voucher-gone",
            voucherNo = null,
            status = PurchaseOrderStatus.RECEIVED,
        )
        val viewModel = fake.newViewModel()
        viewModel.open(order())
        val events = collectEvents(viewModel)

        viewModel.confirm()
        advanceUntilIdle()

        assertThat(events).containsExactly(
            ReceiveShipmentEvent.Close(
                toastMessage = "PO/1 received — receipt 3, voucher —",
                poId = "po-1",
            ),
        )
    }

    @Test
    fun duplicateReplayIsTreatedAsSuccessAndRotatesKey() = runTest(dispatcher) {
        val fake = FakeReceive()
        fake.result = received(duplicate = true, status = PurchaseOrderStatus.RECEIVED)
        val viewModel = fake.newViewModel()
        viewModel.open(order())
        val events = collectEvents(viewModel)

        viewModel.confirm()
        advanceUntilIdle()

        assertThat(events).containsExactly(
            ReceiveShipmentEvent.Close(
                toastMessage = "PO/1 received — receipt 2, voucher PO/1/R2",
                poId = "po-1",
            ),
        )
        assertThat(viewModel.idempotencyKey).isEqualTo("key-2")
    }

    @Test
    fun failureRetainsKeyShowsRepositoryMessageAndRetryReusesKey() = runTest(dispatcher) {
        val fake = FakeReceive()
        fake.result = PurchaseOrderResult.Failure(
            kind = PurchaseFailure.INVALID_STATE,
            message = "Only a submitted purchase order can be received.",
        )
        val viewModel = fake.newViewModel()
        viewModel.open(order())
        val events = collectEvents(viewModel)

        viewModel.confirm()
        advanceUntilIdle()

        var state = state(viewModel)
        assertThat(state.submitting).isFalse()
        assertThat(state.failureMessage)
            .isEqualTo("Only a submitted purchase order can be received.")
        assertThat(viewModel.idempotencyKey).isEqualTo("key-1")
        assertThat(events).containsExactly(
            ReceiveShipmentEvent.Toast("Only a submitted purchase order can be received."),
        )

        // Retry from the still-open sheet reuses the same key —
        // an ambiguous first attempt replays instead of
        // double-receiving (web route catch/rethrow :130-132).
        fake.result = received()
        viewModel.confirm()
        advanceUntilIdle()

        assertThat(fake.inputs.map { it.idempotencyKey })
            .containsExactly("key-1", "key-1").inOrder()
        state = state(viewModel)
        assertThat(state.failureMessage).isNull()
        assertThat(events).containsExactly(
            ReceiveShipmentEvent.Toast("Only a submitted purchase order can be received."),
            ReceiveShipmentEvent.Close(
                toastMessage = "PO/1 partially received — receipt 2, voucher PO/1/R2",
                poId = "po-1",
            ),
        ).inOrder()
        assertThat(viewModel.idempotencyKey).isEqualTo("key-2")
    }

    @Test
    fun thrownExceptionSurfacesMessageOrWebFallbackAndRetainsKey() = runTest(dispatcher) {
        val fake = FakeReceive()
        fake.exception = RuntimeException("disk full")
        val viewModel = fake.newViewModel()
        viewModel.open(order())
        val events = collectEvents(viewModel)

        viewModel.confirm()
        advanceUntilIdle()
        assertThat(state(viewModel).failureMessage).isEqualTo("disk full")
        assertThat(viewModel.idempotencyKey).isEqualTo("key-1")

        fake.exception = RuntimeException()
        viewModel.confirm()
        advanceUntilIdle()
        assertThat(state(viewModel).failureMessage)
            .isEqualTo("Failed to receive purchase order.")
        assertThat(events).containsExactly(
            ReceiveShipmentEvent.Toast("disk full"),
            ReceiveShipmentEvent.Toast("Failed to receive purchase order."),
        ).inOrder()
        assertThat(viewModel.idempotencyKey).isEqualTo("key-1")
    }

    @Test
    fun secondConfirmWhileSubmittingDoesNotCallRepositoryAgain() = runTest(dispatcher) {
        val fake = FakeReceive()
        val gate = CompletableDeferred<Unit>()
        fake.gate = gate
        val viewModel = fake.newViewModel()
        viewModel.open(order())

        viewModel.confirm()
        runCurrent()
        assertThat(state(viewModel).submitting).isTrue()

        viewModel.confirm()
        runCurrent()
        assertThat(fake.inputs).hasSize(1)

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(fake.inputs).hasSize(1)
        assertThat(state(viewModel).submitting).isFalse()
    }
}
