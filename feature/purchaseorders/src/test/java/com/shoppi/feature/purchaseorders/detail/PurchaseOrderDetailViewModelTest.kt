package com.shoppi.feature.purchaseorders.detail

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.purchase.PurchaseFailure
import com.shoppi.data.purchase.PurchaseOrderResult
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderReceipt
import com.shoppi.model.purchase.PurchaseOrderReceiptLine
import com.shoppi.model.purchase.PurchaseOrderStatus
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
 * PurchaseOrderDetailViewModel seam tests (M16 Task 7, spec
 * Dv5/Dv9/Dv10 detail portion). PurchaseOrderRepository is a
 * concrete final class, so — LedgersDetailViewModel precedent —
 * the VM carries minimal internal provider seams (detail loader
 * + cancel action) and tests drive fakes through them; the real
 * SQL assembly and cancel transaction are pinned in `:core:data`.
 *
 * Pins the gate derivations the sheet renders from: cancel
 * visibility is `canManage && canCancelPurchaseOrder(status)`;
 * the Dv5 has-receipts variant is
 * `receipts.isNotEmpty() || any line received > 0`; a successful
 * cancel closes the confirm, reloads the detail and posts the
 * `"{poNumber} cancelled"` message, while a failed cancel keeps
 * the confirm open with the repository message.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurchaseOrderDetailViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private inner class FakeOrders {
        val details = mutableMapOf<String, PurchaseOrder?>()
        val loadCalls = mutableListOf<Pair<String, String>>()
        val cancelCalls = mutableListOf<Triple<String, Role, String>>()
        var loadException: Throwable? = null
        var cancelResult: PurchaseOrderResult = PurchaseOrderResult.Cancelled(
            poId = "po-1",
            poNumber = "PO/1",
        )

        fun newViewModel(canManage: Boolean = true): PurchaseOrderDetailViewModel =
            PurchaseOrderDetailViewModel(
                companyId = "company-1",
                role = Role.ADMIN,
                canManagePurchaseOrders = canManage,
                loadDetail = { cid, poId ->
                    loadCalls += cid to poId
                    loadException?.let { throw it }
                    details[poId]
                },
                cancelOrder = { cid, role, poId ->
                    cancelCalls += Triple(cid, role, poId)
                    cancelResult
                },
            )
    }

    private fun line(
        id: String = "poi-1",
        orderedMilli: Long = 10_000L,
        receivedMilli: Long = 0L,
    ) = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po-1",
        itemId = null,
        itemName = "Widget A",
        sku = null,
        modelNo = null,
        quantityOrderedMilli = orderedMilli,
        quantityReceivedMilli = receivedMilli,
        unitCostPaise = 5_900L,
        lineTotalPaise = 59_000L,
    )

    private fun receipt(number: Int = 1) = PurchaseOrderReceipt(
        id = "por-$number",
        receiptNumber = number,
        voucherId = "voucher-1",
        voucherNo = "PO/1",
        totalAmountPaise = 35_400L,
        notes = null,
        createdAtMillis = 1_000L,
        lines = listOf(
            PurchaseOrderReceiptLine(
                id = "pori-1",
                purchaseOrderItemId = "poi-1",
                quantityMilli = 6_000L,
                unitCostPaise = 5_900L,
                lineTotalPaise = 35_400L,
            ),
        ),
    )

    private fun order(
        id: String = "po-1",
        poNumber: String = "PO/1",
        status: PurchaseOrderStatus = PurchaseOrderStatus.SUBMITTED,
        items: List<PurchaseOrderLine> = listOf(line()),
        receipts: List<PurchaseOrderReceipt> = emptyList(),
    ) = PurchaseOrder(
        id = id,
        poNumber = poNumber,
        supplierId = "supplier-1",
        supplierName = "Alpha Suppliers",
        status = status,
        expectedDeliveryDateIso = "2026-12-20",
        notes = null,
        totalCostPaise = 59_000L,
        createdAtMillis = 1_000L,
        updatedAtMillis = 1_000L,
        receivedAtMillis = null,
        cancelledAtMillis = null,
        items = items,
        receipts = receipts,
    )

    private fun loaded(viewModel: PurchaseOrderDetailViewModel) =
        viewModel.uiState.value as PurchaseOrderDetailUiState.Loaded

    @Test
    fun loadSuccessExposesDetailAndCanCancelForSubmittedManageablePo() = runTest(dispatcher) {
        val fake = FakeOrders()
        fake.details["po-1"] = order()
        val viewModel = fake.newViewModel()

        viewModel.load("po-1")
        advanceUntilIdle()

        val state = loaded(viewModel)
        assertThat(state.purchaseOrder.id).isEqualTo("po-1")
        assertThat(state.canCancelRemaining).isTrue()
        assertThat(state.hasReceipts).isFalse()
        assertThat(fake.loadCalls).containsExactly("company-1" to "po-1")
    }

    @Test
    fun missingOrderIsNotFoundState() = runTest(dispatcher) {
        val fake = FakeOrders()
        fake.details["po-missing"] = null
        val viewModel = fake.newViewModel()

        viewModel.load("po-missing")
        advanceUntilIdle()

        assertThat(viewModel.uiState.value)
            .isEqualTo(PurchaseOrderDetailUiState.NotFound)
    }

    @Test
    fun loadFailureIsErrorStateAndRetryReloads() = runTest(dispatcher) {
        val fake = FakeOrders()
        fake.loadException = RuntimeException("storage gone")
        val viewModel = fake.newViewModel()

        viewModel.load("po-1")
        advanceUntilIdle()

        val failed = viewModel.uiState.value as PurchaseOrderDetailUiState.Error
        assertThat(failed.message)
            .isEqualTo("Couldn't load this purchase order. Please try again.")

        fake.loadException = null
        fake.details["po-1"] = order()
        viewModel.retry()
        advanceUntilIdle()

        assertThat(loaded(viewModel).purchaseOrder.id).isEqualTo("po-1")
        assertThat(fake.loadCalls).containsExactly(
            "company-1" to "po-1",
            "company-1" to "po-1",
        ).inOrder()
    }

    @Test
    fun receivedAndCancelledPosCannotCancel() = runTest(dispatcher) {
        val fake = FakeOrders()
        fake.details["po-2"] = order(
            id = "po-2",
            poNumber = "PO/2",
            status = PurchaseOrderStatus.RECEIVED,
        )
        fake.details["po-3"] = order(
            id = "po-3",
            poNumber = "PO/3",
            status = PurchaseOrderStatus.CANCELLED,
        )
        val viewModel = fake.newViewModel()

        viewModel.load("po-2")
        advanceUntilIdle()
        assertThat(loaded(viewModel).canCancelRemaining).isFalse()

        viewModel.load("po-3")
        advanceUntilIdle()
        assertThat(loaded(viewModel).canCancelRemaining).isFalse()
    }

    @Test
    fun readOnlyRoleCannotCancelSubmittedPo() = runTest(dispatcher) {
        val fake = FakeOrders()
        fake.details["po-1"] = order()
        val viewModel = fake.newViewModel(canManage = false)

        viewModel.load("po-1")
        advanceUntilIdle()

        assertThat(loaded(viewModel).canCancelRemaining).isFalse()
    }

    @Test
    fun hasReceiptsVariantCoversReceiptRowsAndReceivedQuantities() = runTest(dispatcher) {
        val fake = FakeOrders()
        // Receipt row present (quantities also received).
        fake.details["po-1"] = order(
            items = listOf(line(receivedMilli = 6_000L)),
            receipts = listOf(receipt()),
        )
        // No receipt rows, but a line already received some.
        fake.details["po-4"] = order(
            id = "po-4",
            poNumber = "PO/4",
            items = listOf(line(id = "poi-4", receivedMilli = 1L)),
        )
        val viewModel = fake.newViewModel()

        viewModel.load("po-1")
        advanceUntilIdle()
        assertThat(loaded(viewModel).hasReceipts).isTrue()

        viewModel.load("po-4")
        advanceUntilIdle()
        assertThat(loaded(viewModel).hasReceipts).isTrue()
    }

    @Test
    fun cancelSuccessClosesConfirmReloadsCancelledAndPostsMessage() = runTest(dispatcher) {
        val fake = FakeOrders()
        fake.details["po-1"] = order(receipts = listOf(receipt()))
        val viewModel = fake.newViewModel()

        viewModel.load("po-1")
        advanceUntilIdle()
        viewModel.openCancelConfirm()
        assertThat(loaded(viewModel).showCancelConfirm).isTrue()

        // The reload after a successful cancel reads the cancelled row.
        fake.details["po-1"] = order(
            status = PurchaseOrderStatus.CANCELLED,
            receipts = listOf(receipt()),
        )
        viewModel.confirmCancel()
        advanceUntilIdle()

        val state = loaded(viewModel)
        assertThat(state.showCancelConfirm).isFalse()
        assertThat(state.cancelling).isFalse()
        assertThat(state.purchaseOrder.status)
            .isEqualTo(PurchaseOrderStatus.CANCELLED)
        assertThat(state.canCancelRemaining).isFalse()
        assertThat(state.message?.text).isEqualTo("PO/1 cancelled")
        assertThat(state.message?.isCancelSuccess).isTrue()
        assertThat(fake.cancelCalls)
            .containsExactly(Triple("company-1", Role.ADMIN, "po-1"))
        // Initial load + post-cancel reload.
        assertThat(fake.loadCalls).containsExactly(
            "company-1" to "po-1",
            "company-1" to "po-1",
        ).inOrder()
    }

    @Test
    fun cancelFailureKeepsConfirmOpenWithRepositoryMessage() = runTest(dispatcher) {
        val fake = FakeOrders()
        fake.details["po-1"] = order()
        fake.cancelResult = PurchaseOrderResult.Failure(
            kind = PurchaseFailure.INVALID_STATE,
            message = "Only a submitted purchase order can be cancelled.",
        )
        val viewModel = fake.newViewModel()

        viewModel.load("po-1")
        advanceUntilIdle()
        viewModel.openCancelConfirm()
        viewModel.confirmCancel()
        advanceUntilIdle()

        val state = loaded(viewModel)
        assertThat(state.showCancelConfirm).isTrue()
        assertThat(state.cancelling).isFalse()
        assertThat(state.message?.text)
            .isEqualTo("Only a submitted purchase order can be cancelled.")
        assertThat(state.message?.isCancelSuccess).isFalse()
        // No reload on failure: the loaded snapshot is unchanged.
        assertThat(fake.loadCalls).containsExactly("company-1" to "po-1")
    }

    @Test
    fun canReceiveRemainingMatchesSubmittedAndManageableGate() = runTest(dispatcher) {
        // Task 9 receive gate: `canManage && canReceivePurchaseOrder`.
        val fake = FakeOrders()
        fake.details["po-1"] = order()
        fake.details["po-2"] = order(id = "po-2", poNumber = "PO/2", status = PurchaseOrderStatus.RECEIVED)
        fake.details["po-3"] = order(id = "po-3", poNumber = "PO/3", status = PurchaseOrderStatus.CANCELLED)
        val viewModel = fake.newViewModel()

        viewModel.load("po-1")
        advanceUntilIdle()
        assertThat(loaded(viewModel).canReceiveRemaining).isTrue()

        viewModel.load("po-2")
        advanceUntilIdle()
        assertThat(loaded(viewModel).canReceiveRemaining).isFalse()

        viewModel.load("po-3")
        advanceUntilIdle()
        assertThat(loaded(viewModel).canReceiveRemaining).isFalse()

        val readOnly = fake.newViewModel(canManage = false)
        readOnly.load("po-1")
        advanceUntilIdle()
        assertThat(loaded(readOnly).canReceiveRemaining).isFalse()
    }

    @Test
    fun reloadWithMessagePostsMessageOnReloadedDetail() = runTest(dispatcher) {
        // Task 9: after a successful receive the nav host reloads
        // the detail and surfaces the receive toast from inside
        // the detail sheet (the host-level snackbar would render
        // behind the sheet window).
        val fake = FakeOrders()
        fake.details["po-1"] = order()
        val viewModel = fake.newViewModel()
        viewModel.load("po-1")
        advanceUntilIdle()

        fake.details["po-1"] = order(items = listOf(line(receivedMilli = 4_000L)))
        viewModel.reloadWithMessage("PO/1 partially received — receipt 1, voucher PO/1")
        advanceUntilIdle()

        val state = loaded(viewModel)
        assertThat(state.purchaseOrder.items.single().quantityReceivedMilli)
            .isEqualTo(4_000L)
        assertThat(state.message?.text)
            .isEqualTo("PO/1 partially received — receipt 1, voucher PO/1")
        assertThat(state.message?.isCancelSuccess).isFalse()
    }

    @Test
    fun dismissCancelConfirmClosesWithoutCancelling() = runTest(dispatcher) {
        val fake = FakeOrders()
        fake.details["po-1"] = order()
        val viewModel = fake.newViewModel()

        viewModel.load("po-1")
        advanceUntilIdle()
        viewModel.openCancelConfirm()
        viewModel.dismissCancelConfirm()

        val state = loaded(viewModel)
        assertThat(state.showCancelConfirm).isFalse()
        assertThat(fake.cancelCalls).isEmpty()
    }
}
