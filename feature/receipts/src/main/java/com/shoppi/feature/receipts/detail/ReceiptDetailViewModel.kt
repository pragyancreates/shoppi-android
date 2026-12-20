package com.shoppi.feature.receipts.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.receipt.RestoredInvoice
import com.shoppi.data.receipt.ReverseReceiptResult
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.Money
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val LOAD_ERROR_MESSAGE = "Could not load this receipt. Please try again."
private const val REVERSE_ERROR_MESSAGE = "Could not reverse this receipt. Please try again."

/**
 * Restored-summary snackbar copy for a successful reverse (M13
 * spec section 8): names each invoice whose paid amount was
 * restored; an opening-only receipt restores no invoice rows,
 * so the opening balance is named instead.
 */
internal fun reverseSuccessMessage(restored: List<RestoredInvoice>): String {
    if (restored.isEmpty()) {
        return "Receipt reversed. Opening balance restored."
    }
    val parts = restored.joinToString(", ") { invoice ->
        Money(invoice.amountPaise).formatInr() + " to " + invoice.invoiceNo
    }
    return "Receipt reversed. Restored " + parts + "."
}

/**
 * Receipt detail state (spec section 8): the snapshot read plus
 * the reverse lifecycle. [reversedRestored] is set on success
 * (the screen reports it once via onReversed; the host pops to
 * the list and shows the restored summary snackbar).
 */
data class ReceiptDetailUiState(
    val loading: Boolean = true,
    val detail: ReceiptDetail? = null,
    val notFound: Boolean = false,
    val loadError: String? = null,
    val canReverse: Boolean = false,
    val showReverseConfirm: Boolean = false,
    val reversing: Boolean = false,
    val reverseError: String? = null,
    val reversedRestored: List<RestoredInvoice>? = null,
)

/**
 * Receipt detail ViewModel (M13 Task 7, spec section 8).
 *
 * The public constructor takes the repository plus the session
 * company/role and the receipt id; the internal primary
 * constructor takes load/reverse seams, mirroring
 * InvoiceDetailViewModel: tests drive fakes, production
 * delegates to [ReceiptRepository.receiptById] /
 * [ReceiptRepository.reverseReceipt].
 *
 * Reverse visibility is role-derived here
 * ([RolePermissions] REVERSE_RECEIPT, admin-only today) and the
 * repository re-checks permission inside reverseReceipt anyway:
 * a forced confirm still calls the seam and surfaces its
 * refusal in-sheet ([ReceiptDetailUiState.reverseError]).
 */
class ReceiptDetailViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val receiptId: String,
    private val loadDetail: suspend (companyId: String, receiptId: String) -> ReceiptDetail?,
    private val reverseReceipt: suspend (
        companyId: String,
        role: Role,
        receiptId: String,
    ) -> ReverseReceiptResult,
) : ViewModel() {

    constructor(
        repository: ReceiptRepository,
        companyId: String,
        role: Role,
        receiptId: String,
    ) : this(
        companyId = companyId,
        role = role,
        receiptId = receiptId,
        loadDetail = repository::receiptById,
        reverseReceipt = repository::reverseReceipt,
    )

    private val _uiState = MutableStateFlow(
        ReceiptDetailUiState(canReverse = RolePermissions.allows(role, Permission.REVERSE_RECEIPT)),
    )
    val uiState: StateFlow<ReceiptDetailUiState> = _uiState.asStateFlow()

    private var reversing = false

    init {
        load()
    }

    /** (Re)load the snapshot read; a null result is the not-found state. */
    fun load() {
        _uiState.update { it.copy(loading = true, loadError = null) }
        viewModelScope.launch {
            val detail = try {
                loadDetail(companyId, receiptId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(loading = false, loadError = LOAD_ERROR_MESSAGE, notFound = false)
                }
                return@launch
            }
            _uiState.update {
                it.copy(
                    loading = false,
                    detail = detail,
                    notFound = detail == null,
                    loadError = null,
                )
            }
        }
    }

    /** Retry after a load failure (error-state affordance). */
    fun retry() = load()

    /** Show the reverse confirmation (no-op without the reverse right). */
    fun requestReverse() {
        if (!_uiState.value.canReverse || reversing) return
        _uiState.update { it.copy(showReverseConfirm = true, reverseError = null) }
    }

    fun dismissReverseConfirm() {
        _uiState.update { it.copy(showReverseConfirm = false) }
    }

    /**
     * Confirm reversal. The repository is the permission
     * authority and re-checks REVERSE_RECEIPT itself, so this
     * deliberately does not short-circuit on [canReverse]: a
     * forced call surfaces the repository refusal in-sheet.
     * Success records [ReceiptDetailUiState.reversedRestored];
     * failures stay in-sheet.
     */
    fun confirmReverse() {
        if (reversing) return
        reversing = true
        _uiState.update {
            it.copy(showReverseConfirm = false, reversing = true, reverseError = null)
        }
        viewModelScope.launch {
            val result = try {
                reverseReceipt(companyId, role, receiptId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reversing = false
                _uiState.update {
                    it.copy(reversing = false, reverseError = REVERSE_ERROR_MESSAGE)
                }
                return@launch
            }
            reversing = false
            when (result) {
                is ReverseReceiptResult.Success -> {
                    _uiState.update {
                        it.copy(reversing = false, reversedRestored = result.restored)
                    }
                }
                is ReverseReceiptResult.Error -> {
                    _uiState.update {
                        it.copy(reversing = false, reverseError = result.message)
                    }
                }
            }
        }
    }
}
