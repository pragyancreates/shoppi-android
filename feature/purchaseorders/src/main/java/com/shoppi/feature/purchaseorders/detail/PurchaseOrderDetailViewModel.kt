package com.shoppi.feature.purchaseorders.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.purchase.PurchaseOrderResult
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.canCancelPurchaseOrder
import com.shoppi.model.purchase.canEditPurchaseOrder
import com.shoppi.model.purchase.canReceivePurchaseOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val LOAD_ERROR_MESSAGE =
    "Couldn't load this purchase order. Please try again."

private const val CANCEL_FAILURE_FALLBACK = "Failed to cancel purchase order."

/**
 * One-shot detail message (snackbar/toast content): [id] makes
 * repeated identical texts distinguishable so the sheet re-shows
 * and auto-clears each occurrence, and [isCancelSuccess] lets the
 * nav host refresh the list only on a successful cancel.
 */
data class PurchaseOrderDetailMessage(
    val id: Long,
    val text: String,
    val isCancelSuccess: Boolean,
)

/**
 * Detail sheet state (M16 Task 7, spec Dv5/Dv9/Dv10): the loaded
 * aggregate plus the derivations the sheet renders from.
 * [canCancelRemaining] is `canManage && canCancelPurchaseOrder`
 * (web `POStatusActions` gate plus the shell manage flag);
 * [canEditRemaining] is `canManage && canEditPurchaseOrder`
 * (Task 8 form gate, web route `canEdit` parity);
 * [canReceiveRemaining] is `canManage && canReceivePurchaseOrder`
 * (Task 9 receive gate, web `PurchaseOrderDetailSheet` parity);
 * [hasReceipts] selects the Dv5 confirm-copy variant exactly as
 * web computes it (`receipts.isNotEmpty() || any received > 0`).
 */
sealed interface PurchaseOrderDetailUiState {

    /** Nothing loaded yet, or a load is in flight. */
    data object Loading : PurchaseOrderDetailUiState

    /** The PO is missing/tombstoned/other-company (deleted-between). */
    data object NotFound : PurchaseOrderDetailUiState

    /** A storage failure; retryable via [PurchaseOrderDetailViewModel.retry]. */
    data class Error(val message: String) : PurchaseOrderDetailUiState

    /** The loaded snapshot for one purchase order. */
    data class Loaded(
        val purchaseOrder: PurchaseOrder,
        val canCancelRemaining: Boolean,
        val canEditRemaining: Boolean = false,
        val canReceiveRemaining: Boolean = false,
        val hasReceipts: Boolean,
        val showCancelConfirm: Boolean = false,
        val cancelling: Boolean = false,
        val message: PurchaseOrderDetailMessage? = null,
    ) : PurchaseOrderDetailUiState
}

/** Dv5 has-receipts derivation (web `POStatusActions.tsx:34-36`). */
internal fun purchaseOrderHasReceipts(order: PurchaseOrder): Boolean =
    order.receipts.isNotEmpty() ||
        order.items.any { it.quantityReceivedMilli > 0 }

/**
 * Purchase-order detail ViewModel (M16 Task 7, spec Dv9/Dv10).
 *
 * Ownership mirrors `LedgersNavHost` with one adaptation (fix
 * round 1): Ledgers scopes its detail VM to a nav destination
 * cleared on pop, but this detail is a sheet hosted outside the
 * NavHost graph, so per-open tick-keyed VMs would leak into the
 * activity store. The nav host therefore keeps ONE reusable VM
 * (keyed by company + role + manage flag) and re-triggers [load]
 * per open — load resets to Loading and generation-guards stale
 * completions/cancels, so reuse is freshness-safe. The public
 * constructor takes the session company/role/manage flag resolved
 * by the shell host and delegates to [PurchaseOrderRepository].
 * The internal primary constructor takes loader/cancel seams
 * (LedgerDetailViewModel precedent): the repository is a concrete
 * final class, so JVM tests cannot subclass it.
 *
 * [load] is one-shot with [retry]/[reload]: a second load cancels
 * the first, stale completions never land, and a null repository
 * result is the not-found state. Cancel mirrors web
 * `POStatusActions` await semantics: the confirm closes only on
 * success (then the detail reloads and the success message posts
 * for the nav host's snackbar + list refresh); a failure keeps
 * the confirm open with the repository message. Task 8 reuses
 * [reload] after edit saves; Task 9 uses [reloadWithMessage]
 * after a successful receive so the toast lands on the
 * reloaded detail.
 */
class PurchaseOrderDetailViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val canManagePurchaseOrders: Boolean,
    private val loadDetail: suspend (companyId: String, poId: String) -> PurchaseOrder?,
    private val cancelOrder: suspend (
        companyId: String,
        role: Role,
        poId: String,
    ) -> PurchaseOrderResult,
) : ViewModel() {

    constructor(
        repository: PurchaseOrderRepository,
        companyId: String,
        role: Role,
        canManagePurchaseOrders: Boolean,
    ) : this(
        companyId = companyId,
        role = role,
        canManagePurchaseOrders = canManagePurchaseOrders,
        loadDetail = repository::orderDetail,
        cancelOrder = repository::cancelPurchaseOrder,
    )

    private val _uiState = MutableStateFlow<PurchaseOrderDetailUiState>(
        PurchaseOrderDetailUiState.Loading,
    )

    /** One-shot detail state; see [PurchaseOrderDetailUiState]. */
    val uiState: StateFlow<PurchaseOrderDetailUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var cancelJob: Job? = null
    private var currentPoId: String? = null

    /** Bumped per load so stale completions are dropped. */
    private var loadGeneration = 0

    /** Monotonic id source for one-shot messages. */
    private var messageId = 0L

    /**
     * Load the detail snapshot for [poId]; a null repository
     * result is the not-found state and a storage failure is the
     * retryable error state (nothing launched here may crash
     * the sheet — LedgerDetailViewModel precedent).
     */
    fun load(poId: String) {
        launchLoad(poId, messageText = null)
    }

    /**
     * Reload the last requested PO and post [messageText] on the
     * reloaded state (Task 9: the receive success toast surfaces
     * from inside the detail sheet — a host-level snackbar would
     * render behind the sheet window). No-op before any load.
     */
    fun reloadWithMessage(messageText: String) {
        val poId = currentPoId ?: return
        launchLoad(poId, messageText = messageText)
    }

    private fun launchLoad(poId: String, messageText: String?) {
        currentPoId = poId
        val generation = ++loadGeneration
        _uiState.value = PurchaseOrderDetailUiState.Loading
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val order = try {
                loadDetail(companyId, poId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != loadGeneration) return@launch
                _uiState.value = PurchaseOrderDetailUiState.Error(LOAD_ERROR_MESSAGE)
                return@launch
            }
            if (generation != loadGeneration) return@launch
            _uiState.value = if (order == null) {
                PurchaseOrderDetailUiState.NotFound
            } else if (messageText == null) {
                loadedState(order)
            } else {
                loadedState(order).copy(
                    message = PurchaseOrderDetailMessage(
                        id = ++messageId,
                        text = messageText,
                        isCancelSuccess = false,
                    ),
                )
            }
        }
    }

    /** Retry the last requested PO (error affordance); no-op before any load. */
    fun retry() {
        val poId = currentPoId ?: return
        load(poId)
    }

    /** Reload the current PO (Task 8 calls this after edit). */
    fun reload() = retry()

    /** Show the cancel confirm (only when cancel is currently offered). */
    fun openCancelConfirm() {
        _uiState.update { state ->
            if (state is PurchaseOrderDetailUiState.Loaded &&
                state.canCancelRemaining && !state.cancelling
            ) {
                // A fresh confirm never opens showing a stale
                // failure message from a previous attempt.
                state.copy(showCancelConfirm = true, message = null)
            } else {
                state
            }
        }
    }

    /** Dismiss the cancel confirm; ignored while a cancel is in flight. */
    fun dismissCancelConfirm() {
        _uiState.update { state ->
            if (state is PurchaseOrderDetailUiState.Loaded && !state.cancelling) {
                state.copy(showCancelConfirm = false)
            } else {
                state
            }
        }
    }

    /** Clear the one-shot message the sheet has finished showing. */
    fun consumeMessage(id: Long) {
        _uiState.update { state ->
            if (state is PurchaseOrderDetailUiState.Loaded &&
                state.message?.id == id
            ) {
                state.copy(message = null)
            } else {
                state
            }
        }
    }

    /**
     * Confirm the cancel. Success reloads the detail (status
     * Cancelled, confirm closed) and posts `"{poNumber} cancelled"`;
     * failure keeps the confirm open with the repository message
     * (web `POStatusActions.tsx:38-48` await semantics).
     */
    fun confirmCancel() {
        val loaded = _uiState.value as? PurchaseOrderDetailUiState.Loaded ?: return
        if (!loaded.showCancelConfirm || loaded.cancelling) return
        val order = loaded.purchaseOrder
        val generation = loadGeneration
        _uiState.update { state ->
            if (state is PurchaseOrderDetailUiState.Loaded) {
                state.copy(cancelling = true)
            } else {
                state
            }
        }
        cancelJob?.cancel()
        cancelJob = viewModelScope.launch {
            val result = try {
                cancelOrder(companyId, role, order.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publishCancelFailure(
                    generation = generation,
                    message = e.message ?: CANCEL_FAILURE_FALLBACK,
                )
                return@launch
            }
            when (result) {
                is PurchaseOrderResult.Cancelled -> {
                    // Fallback timestamp captured at cancel time so
                    // the rare reload-miss path still renders the
                    // Cancelled row (fix round 1 minor). Date-only
                    // display makes the exact millisecond immaterial.
                    val cancelledAtMillis = System.currentTimeMillis()
                    val refreshed = try {
                        loadDetail(companyId, order.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (generation != loadGeneration) return@launch
                    val shown = refreshed ?: order.copy(
                        status = PurchaseOrderStatus.CANCELLED,
                        cancelledAtMillis = cancelledAtMillis,
                    )
                    _uiState.value = loadedState(shown).copy(
                        message = PurchaseOrderDetailMessage(
                            id = ++messageId,
                            text = result.poNumber + " cancelled",
                            isCancelSuccess = true,
                        ),
                    )
                }
                is PurchaseOrderResult.Failure -> publishCancelFailure(
                    generation = generation,
                    message = result.message,
                )
                else -> publishCancelFailure(
                    generation = generation,
                    message = CANCEL_FAILURE_FALLBACK,
                )
            }
        }
    }

    private fun publishCancelFailure(generation: Int, message: String) {
        if (generation != loadGeneration) return
        _uiState.update { state ->
            if (state is PurchaseOrderDetailUiState.Loaded) {
                state.copy(
                    cancelling = false,
                    message = PurchaseOrderDetailMessage(
                        id = ++messageId,
                        text = message,
                        isCancelSuccess = false,
                    ),
                )
            } else {
                state
            }
        }
    }

    private fun loadedState(order: PurchaseOrder): PurchaseOrderDetailUiState.Loaded {
        val hasReceipts = purchaseOrderHasReceipts(order)
        return PurchaseOrderDetailUiState.Loaded(
            purchaseOrder = order,
            canCancelRemaining = canManagePurchaseOrders &&
                canCancelPurchaseOrder(order.status),
            canEditRemaining = canManagePurchaseOrders &&
                canEditPurchaseOrder(order.status, hasReceipts),
            canReceiveRemaining = canManagePurchaseOrders &&
                canReceivePurchaseOrder(order.status),
            hasReceipts = hasReceipts,
        )
    }
}
