package com.shoppi.feature.purchaseorders.receive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.purchase.PurchaseOrderReceiveInput
import com.shoppi.data.purchase.PurchaseOrderReceiveLineInput
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.purchase.PurchaseOrderResult
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.ReceiveDraftLine
import com.shoppi.model.purchase.ReceiveRequest
import com.shoppi.model.purchase.buildReceiveRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

private const val RECEIVE_FAILURE_FALLBACK = "Failed to receive purchase order."

/**
 * One-shot receive events (form VM precedent, typed): [Toast] is
 * a failure the still-open sheet surfaces locally; [Close]
 * means the receive succeeded (incl. duplicate replay) and
 * carries the verbatim success toast for the nav host to show
 * from the reloaded detail.
 */
sealed interface ReceiveShipmentEvent {
    data class Toast(val message: String) : ReceiveShipmentEvent
    data class Close(
        val toastMessage: String,
        val poId: String,
    ) : ReceiveShipmentEvent
}

/**
 * Receive-sheet state: the PO snapshot the sheet was opened
 * with, per-line quantity TEXT (web `Record<itemId, string>`),
 * shipment notes, the live [buildReceiveRequest] verdict, and
 * the last repository [failureMessage] (shown under the form
 * alongside its toast; cleared on the next edit).
 */
data class ReceiveShipmentUiState(
    val purchaseOrder: PurchaseOrder,
    val quantityTexts: Map<String, String>,
    val notes: String = "",
    val submitting: Boolean = false,
    val failureMessage: String? = null,
    val request: ReceiveRequest,
)

/**
 * Partial-receive sheet ViewModel (M16 Task 9, spec Dv6/Dv10
 * receive portion; web parity `ReceiveShipmentSheet.tsx` +
 * route `handleReceiveConfirm`, `app.purchase-orders.tsx:109-134`).
 *
 * Ownership: ONE reusable instance per company+role owned by
 * the nav host (web keeps the route mounted and only toggles
 * `open`; the form VM is the in-feature precedent). The
 * idempotency key lifecycle mirrors web `receiveKeyRef`
 * exactly: a FRESH key is minted on every [open], rotated
 * again after a successful receive, and RETAINED on failure so
 * an in-sheet retry reuses it (an ambiguous first attempt
 * replays in the repository instead of double-receiving).
 *
 * The public constructor takes the concrete repository; the
 * internal primary constructor takes a `receiveOrder` seam
 * (PurchaseOrderFormViewModel / DetailViewModel precedent —
 * the repository is a concrete final class, so JVM tests drive
 * fakes through the seam and the real transaction stays pinned
 * in `:core:data`).
 *
 * Quantity texts parse through [Quantity.parse]: unparseable
 * (or negative/>3dp) text becomes the -1 draft sentinel, so the
 * builder reports "Quantities must be positive numbers."
 * (Task 9 brief mapping; web `Number(text)` gives NaN -> the
 * same builder error).
 */
class ReceiveShipmentViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val receiveOrder: suspend (
        companyId: String,
        role: Role,
        input: PurchaseOrderReceiveInput,
    ) -> PurchaseOrderResult,
    private val idempotencyKeyProvider: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {

    constructor(
        repository: PurchaseOrderRepository,
        companyId: String,
        role: Role,
    ) : this(
        companyId = companyId,
        role = role,
        receiveOrder = repository::receivePurchaseOrder,
    )

    private var currentKey: String? = null

    /**
     * The key the next confirm would send; null before the
     * first [open]. Fresh per open, rotated after success,
     * retained on failure.
     */
    val idempotencyKey: String?
        get() = currentKey

    private val _uiState = MutableStateFlow<ReceiveShipmentUiState?>(null)

    /** Sheet state; null until the first [open]. */
    val uiState: StateFlow<ReceiveShipmentUiState?> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<ReceiveShipmentEvent>(extraBufferCapacity = 16)

    /** One-shot toasts and the success-close signal for the hosting sheet/nav host. */
    val events: SharedFlow<ReceiveShipmentEvent> = _events.asSharedFlow()

    private var confirmJob: Job? = null

    /**
     * Open a receive session for [order] (web `handleReceive`:
     * fresh key every open): quantities default to each line's
     * remaining, notes reset, any prior failure cleared.
     */
    fun open(order: PurchaseOrder) {
        currentKey = idempotencyKeyProvider()
        val texts = order.items.associate { line ->
            line.id to Quantity(line.remainingMilli).formatTrimmed()
        }
        _uiState.value = ReceiveShipmentUiState(
            purchaseOrder = order,
            quantityTexts = texts,
            request = buildRequest(order, texts, notes = ""),
        )
    }

    /** Quantity text for one line; clears any shown failure. */
    fun onQuantityTextChange(lineId: String, text: String) {
        updateState { state ->
            val texts = state.quantityTexts + (lineId to text)
            state.copy(
                quantityTexts = texts,
                failureMessage = null,
                request = buildRequest(state.purchaseOrder, texts, state.notes),
            )
        }
    }

    /** Shipment-notes text; clears any shown failure. */
    fun onNotesChange(text: String) {
        updateState { state ->
            state.copy(
                notes = text,
                failureMessage = null,
                request = buildRequest(state.purchaseOrder, state.quantityTexts, text),
            )
        }
    }

    /**
     * Confirm the receipt. No-op while the live request is an
     * error or a confirm is already in flight (double-submit
     * guard). Success (incl. `duplicate = true`): rotate the
     * key and emit [ReceiveShipmentEvent.Close] with the
     * verbatim toast — by resulting status, voucher NUMBER
     * falling back to "—" (never the voucher id: on replay the
     * voucher row may be gone and `voucherNo` is null, Task 4
     * ledger pin). Failure: key retained, the repository
     * message becomes the in-sheet failure + a Toast event, and
     * the sheet stays open for retry (web catch/rethrow).
     */
    fun confirm() {
        val state = _uiState.value ?: return
        if (state.submitting) return
        val request = state.request as? ReceiveRequest.Ok ?: return
        val key = currentKey ?: return
        val order = state.purchaseOrder
        _uiState.update { it?.copy(submitting = true, failureMessage = null) }
        confirmJob?.cancel()
        confirmJob = viewModelScope.launch {
            val result: PurchaseOrderResult = try {
                receiveOrder(
                    companyId,
                    role,
                    PurchaseOrderReceiveInput(
                        poId = order.id,
                        lines = request.items.map { line ->
                            PurchaseOrderReceiveLineInput(
                                purchaseOrderItemId = line.purchaseOrderItemId,
                                quantityMilli = line.quantityMilli,
                            )
                        },
                        idempotencyKey = key,
                        notes = request.notes,
                    ),
                )
            } catch (e: CancellationException) {
                _uiState.update { it?.copy(submitting = false) }
                throw e
            } catch (e: Exception) {
                publishFailure(e.message ?: RECEIVE_FAILURE_FALLBACK)
                return@launch
            }
            when (result) {
                is PurchaseOrderResult.Received -> {
                    val voucher = result.voucherNo ?: "\u2014"
                    val toast = if (result.status == PurchaseOrderStatus.RECEIVED) {
                        "${order.poNumber} received \u2014 receipt " +
                            "${result.receiptNumber}, voucher $voucher"
                    } else {
                        "${order.poNumber} partially received \u2014 receipt " +
                            "${result.receiptNumber}, voucher $voucher"
                    }
                    currentKey = idempotencyKeyProvider()
                    _uiState.update { it?.copy(submitting = false) }
                    _events.tryEmit(
                        ReceiveShipmentEvent.Close(
                            toastMessage = toast,
                            poId = order.id,
                        ),
                    )
                }
                is PurchaseOrderResult.Failure -> publishFailure(result.message)
                else -> publishFailure(RECEIVE_FAILURE_FALLBACK)
            }
        }
    }

    private fun publishFailure(message: String) {
        _uiState.update { state ->
            state?.copy(submitting = false, failureMessage = message)
        }
        _events.tryEmit(ReceiveShipmentEvent.Toast(message))
    }

    private fun updateState(transform: (ReceiveShipmentUiState) -> ReceiveShipmentUiState) {
        _uiState.update { state -> state?.let(transform) }
    }

    companion object {
        /**
         * Live builder verdict over parsed drafts: quantity text
         * via [Quantity.parse], unparseable -> -1 sentinel.
         */
        internal fun buildRequest(
            order: PurchaseOrder,
            quantityTexts: Map<String, String>,
            notes: String,
        ): ReceiveRequest = buildReceiveRequest(
            lines = order.items.map { line ->
                val text = quantityTexts[line.id]
                    ?: Quantity(line.remainingMilli).formatTrimmed()
                ReceiveDraftLine(
                    purchaseOrderItemId = line.id,
                    remainingMilli = line.remainingMilli,
                    unitCostPaise = line.unitCostPaise,
                    quantityMilli = Quantity.parse(text.trim())?.milli ?: -1L,
                )
            },
            notes = notes,
        )
    }
}
