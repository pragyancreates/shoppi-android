package com.shoppi.feature.invoices.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.invoice.DeleteInvoiceResult
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.invoice.RenumberInvoiceResult
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.gst.TaxSummaryRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val LOAD_ERROR_MESSAGE = "Could not load this invoice. Please try again."
private const val DELETE_ERROR_MESSAGE = "Could not delete this invoice. Please try again."

/**
 * Invoice detail state (spec section 12.3): the snapshot read
 * plus delete lifecycle. [rateSummary] is derived at load time
 * from the stored line heads via lineTaxFromSnapshot (stored
 * heads win; a positive slab falls back to the stored taxable
 * amount) grouped through buildRateSummary against the stored
 * header totals, so the printed rate table reconciles with the
 * stored heads exactly like the editor preview does.
 */
data class InvoiceDetailUiState(
    val loading: Boolean = true,
    val detail: InvoiceDetail? = null,
    val notFound: Boolean = false,
    val loadError: String? = null,
    val canDelete: Boolean = false,
    val showDeleteConfirm: Boolean = false,
    val deleting: Boolean = false,
    val deleteError: String? = null,
    val deleted: Boolean = false,
    val rateSummary: List<TaxSummaryRow> = emptyList(),
    /** Wave #4 (spec §6.5/C9): true only for a never-uploaded locally-only invoice. */
    val canEditNumber: Boolean = false,
    val editNumberOpen: Boolean = false,
    val editNumberText: String = "",
    val editNumberError: String? = null,
    val editNumberSaving: Boolean = false,
    /** Non-null after a successful renumber; tells the user to Retry / Sync now. */
    val editNumberNotice: String? = null,
)

/**
 * Invoice detail ViewModel (M11 Task 8).
 *
 * The public constructor takes the repository plus the session
 * company/role and the invoice id; the internal primary
 * constructor takes load/delete seams, mirroring
 * InvoiceEditorViewModel: tests drive fakes, production
 * delegates to [InvoiceRepository.invoiceById] /
 * [InvoiceRepository.deleteInvoice].
 *
 * Delete visibility is role-derived here ([RolePermissions]
 * DELETE_INVOICE, admin-only today) and the repository
 * re-checks permission inside deleteInvoice anyway: a forced
 * confirm still calls the seam and surfaces its
 * PERMISSION_DENIED result in-sheet ([InvoiceDetailUiState.deleteError])
 * instead of deleting.
 */
class InvoiceDetailViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val invoiceId: String,
    private val loadDetail: suspend (companyId: String, invoiceId: String) -> InvoiceDetail?,
    private val deleteInvoice: suspend (companyId: String, role: Role, invoiceId: String) -> DeleteInvoiceResult,
    private val isLocallyOnlyInvoice: suspend (companyId: String, invoiceId: String) -> Boolean =
        { _, _ -> false },
    private val renumberInvoice: suspend (String, Role, String, String) -> RenumberInvoiceResult =
        { _, _, _, _ -> RenumberInvoiceResult.Error(
            com.shoppi.data.invoice.InvoiceErrorCode.NOT_FOUND, "Invoice not found for this company.",
        ) },
) : ViewModel() {

    constructor(
        invoiceRepository: InvoiceRepository,
        companyId: String,
        role: Role,
        invoiceId: String,
    ) : this(
        companyId = companyId,
        role = role,
        invoiceId = invoiceId,
        loadDetail = invoiceRepository::invoiceById,
        deleteInvoice = invoiceRepository::deleteInvoice,
        isLocallyOnlyInvoice = invoiceRepository::isLocallyOnlyInvoice,
        renumberInvoice = invoiceRepository::renumberInvoice,
    )

    private val _uiState = MutableStateFlow(
        InvoiceDetailUiState(canDelete = RolePermissions.allows(role, Permission.DELETE_INVOICE)),
    )
    val uiState: StateFlow<InvoiceDetailUiState> = _uiState.asStateFlow()

    private var deleting = false

    init {
        load()
    }

    /** (Re)load the snapshot read; a null result is the not-found state. */
    fun load() {
        _uiState.update { it.copy(loading = true, loadError = null) }
        viewModelScope.launch {
            val detail = try {
                loadDetail(companyId, invoiceId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(loading = false, loadError = LOAD_ERROR_MESSAGE, notFound = false)
                }
                return@launch
            }
            val locallyOnly = if (detail == null) {
                false
            } else {
                try {
                    isLocallyOnlyInvoice(companyId, invoiceId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            _uiState.update {
                it.copy(
                    loading = false,
                    detail = detail,
                    notFound = detail == null,
                    loadError = null,
                    canEditNumber = locallyOnly,
                    rateSummary = detail?.let {
                        storedRateSummary(
                            it,
                            it.igstTotalPaise > 0L || it.lines.any { line -> line.igstAmountPaise > 0L },
                        )
                    }.orEmpty(),
                )
            }
        }
    }

    /** Retry after a load failure (error-state affordance). */
    fun retry() = load()

    /** Show the delete confirmation (no-op without the delete right). */
    fun requestDelete() {
        if (!_uiState.value.canDelete || deleting) return
        _uiState.update { it.copy(showDeleteConfirm = true, deleteError = null) }
    }

    fun dismissDeleteConfirm() {
        _uiState.update { it.copy(showDeleteConfirm = false) }
    }

    /**
     * Confirm deletion. The repository is the permission
     * authority and re-checks DELETE_INVOICE itself, so this
     * deliberately does not short-circuit on [canDelete]: a
     * forced call surfaces the repository refusal in-sheet.
     * Success marks [InvoiceDetailUiState.deleted] (the screen
     * pops via onDeleted); failures stay in-sheet.
     */
    /** Wave #4: open the renumber dialog (only when the invoice is locally-only). */
    fun requestEditNumber() {
        val state = _uiState.value
        if (!state.canEditNumber || state.editNumberSaving) return
        _uiState.update {
            it.copy(
                editNumberOpen = true,
                editNumberText = state.detail?.invoice?.invoiceNo.orEmpty(),
                editNumberError = null,
                editNumberNotice = null,
            )
        }
    }

    fun onEditNumberChange(text: String) {
        _uiState.update { it.copy(editNumberText = text, editNumberError = null) }
    }

    fun dismissEditNumber() {
        if (_uiState.value.editNumberSaving) return
        _uiState.update { it.copy(editNumberOpen = false, editNumberError = null) }
    }

    /**
     * Wave #4: repository single-tx renumber updates invoice_no and clears the
     * collision CONFLICT create op(s) back to PENDING. On success the detail
     * snapshot is updated locally so the displayed number and the conflict row's
     * Retry/Sync now target the new number; on error the dialog stays open.
     */
    fun confirmEditNumber() {
        val state = _uiState.value
        if (state.editNumberSaving || !state.editNumberOpen) return
        _uiState.update { it.copy(editNumberSaving = true, editNumberError = null) }
        viewModelScope.launch {
            val result = try {
                renumberInvoice(companyId, role, invoiceId, _uiState.value.editNumberText)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                RenumberInvoiceResult.Error(
                    com.shoppi.data.invoice.InvoiceErrorCode.VALIDATION,
                    "Could not update the invoice number. Please try again.",
                )
            }
            _uiState.update { current ->
                when (result) {
                    is RenumberInvoiceResult.Success -> current.copy(
                        editNumberSaving = false,
                        editNumberOpen = false,
                        editNumberText = result.invoiceNo,
                        editNumberError = null,
                        editNumberNotice =
                            "Invoice number updated to " + result.invoiceNo +
                                ". Use Retry or Sync now to upload it.",
                        detail = current.detail?.let { detail ->
                            detail.copy(invoice = detail.invoice.copy(invoiceNo = result.invoiceNo))
                        },
                    )
                    is RenumberInvoiceResult.Error -> current.copy(
                        editNumberSaving = false,
                        editNumberError = result.message,
                    )
                }
            }
        }
    }

    fun confirmDelete() {
        if (deleting) return
        deleting = true
        _uiState.update {
            it.copy(showDeleteConfirm = false, deleting = true, deleteError = null)
        }
        viewModelScope.launch {
            val result = try {
                deleteInvoice(companyId, role, invoiceId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deleting = false
                _uiState.update {
                    it.copy(deleting = false, deleteError = DELETE_ERROR_MESSAGE)
                }
                return@launch
            }
            deleting = false
            when (result) {
                is DeleteInvoiceResult.Success -> {
                    _uiState.update { it.copy(deleting = false, deleted = true) }
                }
                is DeleteInvoiceResult.Error -> {
                    _uiState.update {
                        it.copy(deleting = false, deleteError = result.message)
                    }
                }
            }
        }
    }
}
