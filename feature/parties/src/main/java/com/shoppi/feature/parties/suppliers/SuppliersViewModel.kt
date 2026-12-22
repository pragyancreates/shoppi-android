package com.shoppi.feature.parties.suppliers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.party.PartyResult
import com.shoppi.data.party.SupplierInput
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.purchase.PurchaseOrderListItem
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.SupplierPerformanceMetrics
import com.shoppi.model.purchase.computeSupplierPerformance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/** Web PER_PAGE (SuppliersTable.tsx) as the directory page size. */
internal const val SUPPLIER_PAGE_SIZE = 20

/** Web MAX_ORDERS (SupplierOrderHistory.tsx) for the rider history. */
internal const val SUPPLIER_ORDER_HISTORY_SHOWN = 10

private const val SUPPLIER_LIST_ERROR_MESSAGE = "Could not load suppliers. Please try again."
private const val SUPPLIER_DETAIL_ERROR_MESSAGE = "Could not load supplier details. Please try again."
private const val SUPPLIER_NOT_FOUND_MESSAGE = "Supplier not found."
private const val SUPPLIER_SAVE_ERROR_MESSAGE = "Could not save supplier. Please try again."
private const val SUPPLIER_UPDATE_ERROR_MESSAGE = "Could not update supplier. Please try again."
private const val SUPPLIER_DELETE_ERROR_MESSAGE = "Could not delete supplier. Please try again."

/** Route-level status filter (web app.suppliers.tsx All/Active/Inactive). */
enum class SupplierStatusFilter { ALL, ACTIVE, INACTIVE }

/** Directory empty states, split following web app.suppliers.tsx + SuppliersTable.tsx. */
enum class SupplierEmptyKind { NONE, NO_SUPPLIERS, SEARCH, FILTER }

/**
 * Pure directory derivation (web app.suppliers.tsx status filter
 * composed with SuppliersTable.tsx): filter by status, then
 * case-insensitive name-substring search, sort name-asc, slice
 * 20/page. The page reset on search change lives in the
 * ViewModel event handler (web onChange setPage(0)); the stored
 * page otherwise clamps here via [safePage] (web safePage pin).
 */
data class SupplierDirectoryResult(
    val pageItems: List<SupplierListItem>,
    val totalCount: Int,
    val filteredCount: Int,
    val safePage: Int,
    val totalPages: Int,
    val showingText: String?,
    val emptyKind: SupplierEmptyKind,
)

object SupplierDirectory {
    const val PAGE_SIZE = SUPPLIER_PAGE_SIZE

    fun derive(
        all: List<SupplierListItem>,
        searchQuery: String,
        statusFilter: SupplierStatusFilter,
        page: Int,
    ): SupplierDirectoryResult {
        val byStatus = when (statusFilter) {
            SupplierStatusFilter.ALL -> all
            SupplierStatusFilter.ACTIVE -> all.filter { it.isActive }
            SupplierStatusFilter.INACTIVE -> all.filter { !it.isActive }
        }
        val query = searchQuery.trim().lowercase(Locale.ROOT)
        val filtered = (if (query.isEmpty()) {
            byStatus
        } else {
            byStatus.filter { it.name.lowercase(Locale.ROOT).contains(query) }
        }).sortedWith(
            compareBy<SupplierListItem> { it.name.lowercase(Locale.ROOT) }
                .thenBy { it.partyId },
        )

        val totalPages = maxOf(1, (filtered.size + PAGE_SIZE - 1) / PAGE_SIZE)
        val safePage = page.coerceIn(0, totalPages - 1)
        val from = safePage * PAGE_SIZE
        val to = minOf(from + PAGE_SIZE, filtered.size)
        val showingText = if (filtered.isEmpty()) {
            null
        } else {
            "Showing ${from + 1}\u2013$to of ${filtered.size} suppliers"
        }
        val emptyKind = when {
            filtered.isNotEmpty() -> SupplierEmptyKind.NONE
            all.isEmpty() -> SupplierEmptyKind.NO_SUPPLIERS
            query.isNotEmpty() -> SupplierEmptyKind.SEARCH
            else -> SupplierEmptyKind.FILTER
        }
        return SupplierDirectoryResult(
            pageItems = filtered.subList(from, to),
            totalCount = all.size,
            filteredCount = filtered.size,
            safePage = safePage,
            totalPages = totalPages,
            showingText = showingText,
            emptyKind = emptyKind,
        )
    }
}

/** Confirm-dialog actions on the supplier detail (spec section 5.2). */
enum class SupplierConfirmAction { DEACTIVATE, ACTIVATE, DELETE }

/**
 * Open confirm dialog state. For DELETE, [linkedItemCount] is a
 * fresh linkedItems recount taken when the dialog opens - never
 * the directory row's (possibly stale) itemCount. [historyBlocked]
 * marks the repository HAS_HISTORY branch (web delete dialog
 * history error), which offers Deactivate instead.
 */
data class SupplierConfirmUi(
    val partyId: String,
    val action: SupplierConfirmAction,
    val linkedItemCount: Int = 0,
    val busy: Boolean = false,
    val errorMessage: String? = null,
    val historyBlocked: Boolean = false,
)

/** Web SupplierDeleteDialog.tsx copy, pinned by test. */
fun supplierDeleteConfirmMessage(linkedItemCount: Int): String = when {
    linkedItemCount == 1 ->
        "This action cannot be undone. 1 item linked to this supplier " +
            "will no longer reference it."
    linkedItemCount > 1 ->
        "This action cannot be undone. $linkedItemCount items linked to this supplier " +
            "will no longer reference it."
    else -> "This action cannot be undone. The supplier will be permanently removed."
}

fun supplierConfirmMessage(action: SupplierConfirmAction, linkedItemCount: Int): String =
    when (action) {
        SupplierConfirmAction.DELETE -> supplierDeleteConfirmMessage(linkedItemCount)
        SupplierConfirmAction.DEACTIVATE ->
            "Inactive suppliers stay on purchase history but are hidden from new orders."
        SupplierConfirmAction.ACTIVATE ->
            "This supplier will be available for new orders again."
    }

fun supplierConfirmTitle(action: SupplierConfirmAction, supplierName: String): String =
    when (action) {
        SupplierConfirmAction.DELETE -> "Delete $supplierName?"
        SupplierConfirmAction.DEACTIVATE -> "Deactivate $supplierName?"
        SupplierConfirmAction.ACTIVATE -> "Activate $supplierName?"
    }

fun supplierConfirmButtonText(action: SupplierConfirmAction): String = when (action) {
    SupplierConfirmAction.DELETE -> "Delete"
    SupplierConfirmAction.DEACTIVATE -> "Deactivate"
    SupplierConfirmAction.ACTIVATE -> "Activate"
}

/**
 * Hoisted suppliers directory/detail state (M10 Task 7). The role
 * flags gate the affordances AND the handlers (defense in depth:
 * the repository re-checks permissions on every write; delete
 * additionally requires the admin-only DELETE_SUPPLIER permission,
 * spec D5).
 */
data class SuppliersUiState(
    val searchText: String = "",
    val searchQuery: String = "",
    val statusFilter: SupplierStatusFilter = SupplierStatusFilter.ALL,
    val page: Int = 0,
    val allSuppliers: List<SupplierListItem> = emptyList(),
    val suppliersLoading: Boolean = true,
    val suppliersError: String? = null,
    val detailSupplierId: String? = null,
    val detailSupplier: SupplierListItem? = null,
    val detailLinkedItems: List<StockItemEntity> = emptyList(),
    // Supplier rider (M16 Task 10, web SupplierOrderHistory +
    // SupplierPerformance): latest 10 list items + full count +
    // performance metrics. Null performance hides the section (zero
    // POs); metrics with null fields render the not-enough-data copy.
    val detailOrderHistory: List<PurchaseOrderListItem> = emptyList(),
    val detailOrderHistoryTotalCount: Int = 0,
    val detailPerformance: SupplierPerformanceMetrics? = null,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    val canManageSuppliers: Boolean = false,
    val canDeleteSupplier: Boolean = false,
    val form: SupplierFormUi? = null,
    val confirm: SupplierConfirmUi? = null,
)

/**
 * One-shot shell-to-suppliers open request (M10 Task 10, spec
 * B6): the shoppi://suppliers?supplier=<id> deep link. The type
 * lives here beside its consumer so :feature:parties needs no
 * :app dependency; the shell aliases it beside
 * CatalogOpenRequest (ShellDestinations.kt).
 */
data class SuppliersOpenRequest(val supplierId: String)

/** Suppliers screen intents (customers onEvent precedent). */
sealed interface SuppliersEvent {
    data class SearchChanged(val text: String) : SuppliersEvent
    data class StatusFilterChanged(val filter: SupplierStatusFilter) : SuppliersEvent
    data class PageChanged(val page: Int) : SuppliersEvent
    data object NextPageClicked : SuppliersEvent
    data object PreviousPageClicked : SuppliersEvent
    data class SupplierClicked(val partyId: String) : SuppliersEvent
    data object DetailClosed : SuppliersEvent
    data object RefreshRequested : SuppliersEvent
    data object NewSupplierClicked : SuppliersEvent
    data class EditSupplierClicked(val partyId: String) : SuppliersEvent
    data class SupplierDraftChanged(val draft: SupplierFormDraft) : SuppliersEvent
    data object SupplierSaveClicked : SuppliersEvent
    data object SupplierFormClosed : SuppliersEvent
    data class DeactivateClicked(val partyId: String) : SuppliersEvent
    data class ActivateClicked(val partyId: String) : SuppliersEvent
    data class DeleteClicked(val partyId: String) : SuppliersEvent
    data object ConfirmClicked : SuppliersEvent
    data object ConfirmDismissed : SuppliersEvent
    data object DeactivateInsteadClicked : SuppliersEvent
}

/**
 * Suppliers ViewModel (M10 Task 7). The public constructor takes
 * the session company/role resolved by the app graph; the
 * internal primary constructor takes repository seams, mirroring
 * CustomersViewModel: tests drive fakes, production delegates to
 * [PartyRepository] (linked items via its Task 7 linkedItems
 * read, any-status universe).
 *
 * Failure handling (Task 3 ruling): PartyResult has no STORAGE
 * kind and repository storage exceptions propagate, so every
 * repository call made here is caught - list loads land in
 * [SuppliersUiState.suppliersError], detail loads in
 * [SuppliersUiState.detailError], form saves render inside the
 * sheet, and confirm actions render their failure inside the
 * dialog. CancellationException is rethrown only. A successful
 * save closes its sheet BEFORE the snackbar effect emits; a
 * successful delete closes the detail (the supplier is gone).
 */
class SuppliersViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val observeSuppliers: (String) -> Flow<List<SupplierListItem>>,
    private val supplierById: suspend (String, String) -> SupplierListItem?,
    private val linkedItems: suspend (String, String) -> List<StockItemEntity>,
    private val supplierPurchaseOrders: suspend (String, String) -> List<PurchaseOrder>,
    private val createSupplier: suspend (
        companyId: String,
        role: Role,
        input: SupplierInput,
    ) -> PartyResult,
    private val updateSupplier: suspend (
        companyId: String,
        role: Role,
        partyId: String,
        input: SupplierInput,
    ) -> PartyResult,
    private val setSupplierActive: suspend (
        companyId: String,
        role: Role,
        partyId: String,
        active: Boolean,
    ) -> PartyResult,
    // C8: create + active switch in one repository transaction. No silent
    // legacy fallback: every caller must wire this seam (production uses
    // PartyRepository.createSupplierWithActive via AppGraph).
    private val createSupplierWithActive: suspend (
        companyId: String,
        role: Role,
        input: SupplierInput,
        active: Boolean,
    ) -> PartyResult = { _, _, _, _ ->
        error("createSupplierWithActive seam must be wired (non-atomic legacy fallback removed)")
    },
    private val deleteSupplier: suspend (
        companyId: String,
        role: Role,
        partyId: String,
    ) -> PartyResult,
) : ViewModel() {

    constructor(
        partyRepository: PartyRepository,
        purchaseOrderRepository: PurchaseOrderRepository,
        companyId: String,
        role: Role,
    ) : this(
        companyId = companyId,
        role = role,
        observeSuppliers = partyRepository::observeSuppliers,
        supplierById = partyRepository::supplierById,
        linkedItems = partyRepository::linkedItems,
        supplierPurchaseOrders = purchaseOrderRepository::supplierPurchaseOrders,
        createSupplier = partyRepository::createSupplier,
        updateSupplier = partyRepository::updateSupplier,
        setSupplierActive = partyRepository::setSupplierActive,
        createSupplierWithActive = partyRepository::createSupplierWithActive,
        deleteSupplier = partyRepository::deleteSupplier,
    )

    private val _uiState = MutableStateFlow(
        SuppliersUiState(
            canManageSuppliers = RolePermissions.allows(role, Permission.SUPPLIERS),
            canDeleteSupplier = RolePermissions.allows(role, Permission.DELETE_SUPPLIER),
        ),
    )
    val uiState: StateFlow<SuppliersUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** One-shot snackbar texts for the route scaffold host. */
    val effects: SharedFlow<String> = _effects.asSharedFlow()

    private var suppliersJob: Job? = null
    private var pendingSearch: Job? = null
    private var detailJob: Job? = null

    // Deep-link request ids already applied (spec B6
    // idempotency): the same request re-delivered by host
    // recomposition or rotation applies once per id.
    private val consumedOpenRequestIds = mutableSetOf<String>()

    init {
        loadSuppliers()
    }

    fun onEvent(event: SuppliersEvent) {
        when (event) {
            is SuppliersEvent.SearchChanged -> {
                _uiState.update { it.copy(searchText = event.text) }
                pendingSearch?.cancel()
                pendingSearch = viewModelScope.launch {
                    delay(275)
                    // Reset the page with the filter so the directory derives once.
                    _uiState.update { it.copy(searchQuery = event.text, page = 0) }
                }
            }
            is SuppliersEvent.StatusFilterChanged -> {
                // Web pin: the route-level filter never touched the
                // table page (safePage clamped the display instead).
                _uiState.update { it.copy(statusFilter = event.filter) }
            }
            is SuppliersEvent.PageChanged -> {
                _uiState.update { it.copy(page = event.page.coerceAtLeast(0)) }
            }
            SuppliersEvent.NextPageClicked -> changePage(delta = 1)
            SuppliersEvent.PreviousPageClicked -> changePage(delta = -1)
            is SuppliersEvent.SupplierClicked -> selectSupplier(event.partyId)
            SuppliersEvent.DetailClosed -> closeDetail()
            SuppliersEvent.RefreshRequested -> refresh()
            SuppliersEvent.NewSupplierClicked -> openNewSupplierForm()
            is SuppliersEvent.EditSupplierClicked -> openEditSupplierForm(event.partyId)
            is SuppliersEvent.SupplierDraftChanged -> updateSupplierDraft(event.draft)
            SuppliersEvent.SupplierSaveClicked -> saveSupplierForm()
            SuppliersEvent.SupplierFormClosed -> closeSupplierForm()
            is SuppliersEvent.DeactivateClicked -> openConfirm(
                event.partyId, SupplierConfirmAction.DEACTIVATE,
            )
            is SuppliersEvent.ActivateClicked -> openConfirm(
                event.partyId, SupplierConfirmAction.ACTIVATE,
            )
            is SuppliersEvent.DeleteClicked -> openDeleteConfirm(event.partyId)
            SuppliersEvent.ConfirmClicked -> confirmAction()
            SuppliersEvent.ConfirmDismissed -> dismissConfirm()
            SuppliersEvent.DeactivateInsteadClicked -> deactivateInstead()
        }
    }

    /**
     * Restart the suppliers observation (mutations republish via
     * the repository flow; this covers retry after a load error)
     * and re-resolve an open detail.
     */
    fun refresh() {
        loadSuppliers()
        _uiState.value.detailSupplierId?.let { loadDetail(it) }
    }

    /**
     * Resume hook: restart directory observation and re-resolve an open
     * detail after a covered destination returns (receipts/POs change the
     * derived counts). Called from a LifecycleResumeEffect, never from
     * recomposition.
     */
    fun onResume() {
        refresh()
    }

    /**
     * Consumes a one-shot deep-link open request (spec B6; web
     * app.suppliers.tsx validateSearch + effect pin): opens the
     * detail only when the id resolves to a supplier of THIS
     * company; unknown or other-company ids - and storage
     * failures on the check - are a silent no-op (web opens
     * nothing, no error). Idempotent per id: a repeat delivery
     * of the same id never re-applies.
     */
    fun onOpenRequest(request: SuppliersOpenRequest?) {
        val supplierId = request?.supplierId?.takeIf { it.isNotBlank() } ?: return
        if (!consumedOpenRequestIds.add(supplierId)) return
        viewModelScope.launch {
            val supplier = try {
                supplierById(companyId, supplierId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (supplier != null) {
                selectSupplier(supplierId)
            }
        }
    }

    private fun changePage(delta: Int) {
        val state = _uiState.value
        val safePage = SupplierDirectory.derive(
            state.allSuppliers, state.searchQuery, state.statusFilter, state.page,
        ).safePage
        _uiState.update {
            it.copy(page = (safePage + delta).coerceAtLeast(0))
        }
    }

    private fun loadSuppliers() {
        suppliersJob?.cancel()
        _uiState.update { it.copy(suppliersLoading = true, suppliersError = null) }
        suppliersJob = viewModelScope.launch {
            try {
                observeSuppliers(companyId).collect { suppliers ->
                    _uiState.update {
                        it.copy(
                            allSuppliers = suppliers,
                            suppliersLoading = false,
                            suppliersError = null,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Storage exceptions propagate out of the repository
                // flow (no STORAGE kind): surface as UI state.
                _uiState.update {
                    it.copy(
                        allSuppliers = emptyList(),
                        suppliersLoading = false,
                        suppliersError = SUPPLIER_LIST_ERROR_MESSAGE,
                    )
                }
            }
        }
    }

    // ---------- detail ----------

    private fun selectSupplier(partyId: String) {
        _uiState.update {
            it.copy(
                detailSupplierId = partyId,
                detailSupplier = null,
                detailLinkedItems = emptyList(),
                detailOrderHistory = emptyList(),
                detailOrderHistoryTotalCount = 0,
                detailPerformance = null,
                detailLoading = true,
                detailError = null,
                confirm = null,
            )
        }
        loadDetail(partyId)
    }

    private fun closeDetail() {
        detailJob?.cancel()
        detailJob = null
        _uiState.update {
            it.copy(
                detailSupplierId = null,
                detailSupplier = null,
                detailLinkedItems = emptyList(),
                detailOrderHistory = emptyList(),
                detailOrderHistoryTotalCount = 0,
                detailPerformance = null,
                detailLoading = false,
                detailError = null,
                confirm = null,
            )
        }
    }

    private fun loadDetail(partyId: String) {
        detailJob?.cancel()
        detailJob = viewModelScope.launch {
            try {
                val supplier = supplierById(companyId, partyId)
                if (_uiState.value.detailSupplierId != partyId) return@launch
                if (supplier == null) {
                    _uiState.update {
                        it.copy(
                            detailSupplier = null,
                            detailLinkedItems = emptyList(),
                            detailOrderHistory = emptyList(),
                            detailOrderHistoryTotalCount = 0,
                            detailPerformance = null,
                            detailLoading = false,
                            detailError = SUPPLIER_NOT_FOUND_MESSAGE,
                        )
                    }
                    _effects.emit(SUPPLIER_NOT_FOUND_MESSAGE)
                    return@launch
                }
                val items = linkedItems(companyId, partyId)
                if (_uiState.value.detailSupplierId != partyId) return@launch
                // Supplier rider (M16 Task 10): same captured-id
                // discipline - recheck after the suspend read before
                // publishing history/performance for this supplier.
                val orders = supplierPurchaseOrders(companyId, partyId)
                if (_uiState.value.detailSupplierId != partyId) return@launch
                val history = orders
                    .sortedWith(
                        compareByDescending<PurchaseOrder> { it.createdAtMillis }
                            .thenByDescending { it.id },
                    )
                    .take(SUPPLIER_ORDER_HISTORY_SHOWN)
                    .map { order ->
                        PurchaseOrderListItem(
                            id = order.id,
                            poNumber = order.poNumber,
                            supplierId = order.supplierId,
                            supplierName = order.supplierName,
                            status = order.status,
                            expectedDeliveryDateIso = order.expectedDeliveryDateIso,
                            totalCostPaise = order.totalCostPaise,
                            itemCount = order.items.size,
                            createdAtMillis = order.createdAtMillis,
                        )
                    }
                _uiState.update {
                    it.copy(
                        detailSupplier = supplier,
                        detailLinkedItems = items,
                        detailOrderHistory = history,
                        detailOrderHistoryTotalCount = orders.size,
                        detailPerformance = if (orders.isEmpty()) {
                            null
                        } else {
                            computeSupplierPerformance(orders)
                        },
                        detailLoading = false,
                        detailError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_uiState.value.detailSupplierId != partyId) return@launch
                _uiState.update {
                    it.copy(
                        detailSupplier = null,
                        detailLinkedItems = emptyList(),
                        detailOrderHistory = emptyList(),
                        detailOrderHistoryTotalCount = 0,
                        detailPerformance = null,
                        detailLoading = false,
                        detailError = SUPPLIER_DETAIL_ERROR_MESSAGE,
                    )
                }
                _effects.emit(SUPPLIER_DETAIL_ERROR_MESSAGE)
            }
        }
    }

    // ---------- form ----------

    private fun openNewSupplierForm() {
        if (!_uiState.value.canManageSuppliers) return
        _uiState.update {
            it.copy(
                form = SupplierFormUi(partyId = null, draft = SupplierFormDraft(), wasActive = true),
            )
        }
    }

    private fun openEditSupplierForm(partyId: String) {
        if (!_uiState.value.canManageSuppliers) return
        val supplier = _uiState.value.detailSupplier
            ?.takeIf { it.partyId == partyId } ?: return
        _uiState.update {
            it.copy(
                form = SupplierFormUi(
                    partyId = partyId,
                    draft = supplierDraftFromItem(supplier),
                    wasActive = supplier.isActive,
                ),
            )
        }
    }

    private fun updateSupplierDraft(draft: SupplierFormDraft) {
        _uiState.update { state ->
            val form = state.form ?: return@update state
            // Live re-validation only after a submit attempt, so
            // errors appear on save and clear as fields are fixed.
            val errors = if (form.submitAttempted) {
                validateSupplierDraft(draft)
            } else {
                form.fieldErrors
            }
            state.copy(
                form = form.copy(
                    draft = draft,
                    fieldErrors = errors,
                    generalError = null,
                ),
            )
        }
    }

    private fun closeSupplierForm() {
        val form = _uiState.value.form ?: return
        if (form.busy) return
        _uiState.update { it.copy(form = null) }
    }

    private fun saveSupplierForm() {
        val form = _uiState.value.form ?: return
        if (form.busy || !_uiState.value.canManageSuppliers) return
        val errors = validateSupplierDraft(form.draft)
        if (errors.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    form = form.copy(
                        fieldErrors = errors,
                        submitAttempted = true,
                        generalError = null,
                    ),
                )
            }
            return
        }
        val capturedId = form.partyId
        val wasActive = form.wasActive
        val input = form.draft.toSupplierInput()
        val targetActive = form.draft.isActive
        _uiState.update {
            it.copy(
                form = form.copy(
                    busy = true,
                    fieldErrors = emptyMap(),
                    generalError = null,
                    submitAttempted = true,
                ),
            )
        }
        viewModelScope.launch {
            // Repository storage exceptions propagate (no STORAGE
            // kind, Task 3 ruling): render them inside the sheet.
            // Creates carry the switch in one transaction; for edits
            // the repository splits activation flips from field writes,
            // so a changed switch applies after the field save.
            try {
                val result = if (capturedId == null) {
                    // One transaction carries the form's active switch:
                    // a failure leaves NO partial supplier behind.
                    createSupplierWithActive(companyId, role, input, targetActive)
                } else {
                    updateSupplier(companyId, role, capturedId, input)
                }
                if (!isFormCompletionCurrent(capturedId)) return@launch
                when (result) {
                    is PartyResult.Success -> {
                        val savedId = result.partyId
                        // Creates already carry the switch atomically; only
                        // edits need the follow-up activation flip.
                        if (capturedId != null && targetActive != wasActive) {
                            val flip = setSupplierActive(companyId, role, savedId, targetActive)
                            if (!isFormCompletionCurrent(capturedId)) return@launch
                            if (flip is PartyResult.Failure) {
                                failFormAfterSave(capturedId, savedId, flip.message)
                                return@launch
                            }
                        }
                        if (!isFormCompletionCurrent(capturedId)) return@launch
                        // Close the sheet BEFORE the snackbar effect.
                        _uiState.update { it.copy(form = null) }
                        if (capturedId != null &&
                            _uiState.value.detailSupplierId == capturedId
                        ) {
                            loadDetail(capturedId)
                        }
                        _effects.emit(
                            if (capturedId == null) "Supplier created" else "Supplier updated",
                        )
                    }
                    is PartyResult.Failure -> failFormResult(capturedId, result)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFormCompletionCurrent(capturedId)) return@launch
                _uiState.update { state ->
                    val current = state.form ?: return@update state
                    state.copy(
                        form = current.copy(
                            busy = false,
                            generalError = SUPPLIER_SAVE_ERROR_MESSAGE,
                        ),
                    )
                }
            }
        }
    }

    private fun failFormResult(capturedId: String?, result: PartyResult.Failure) {
        _uiState.update { state ->
            val current = state.form ?: return@update state
            val fieldErrors: Map<String, String>
            val generalError: String?
            when {
                result.fieldErrors.isNotEmpty() -> {
                    fieldErrors = result.fieldErrors
                    generalError = null
                }
                result.reason == PartyFailure.DUPLICATE_NAME -> {
                    fieldErrors = mapOf("name" to result.message)
                    generalError = null
                }
                else -> {
                    fieldErrors = current.fieldErrors
                    generalError = result.message
                }
            }
            state.copy(
                form = current.copy(
                    busy = false,
                    fieldErrors = fieldErrors,
                    generalError = generalError,
                ),
            )
        }
    }

    /**
     * The field save landed but the active flip failed: keep the
     * sheet open as an edit of the saved row (create now has an
     * id) so a retry only re-applies the flip, and show the flip
     * failure inside the sheet.
     */
    private fun failFormAfterSave(capturedId: String?, savedId: String, message: String) {
        _uiState.update { state ->
            val current = state.form ?: return@update state
            state.copy(
                form = current.copy(
                    partyId = savedId,
                    wasActive = !current.draft.isActive,
                    busy = false,
                    generalError = message,
                ),
            )
        }
        if (capturedId != null && _uiState.value.detailSupplierId == capturedId) {
            loadDetail(capturedId)
        }
    }

    /**
     * Stale-completion guard for the form: a completion applies
     * only while its form is still open for the captured party
     * and (for edits) that party is still the selected detail.
     * A selection mismatch clears busy only.
     */
    private fun isFormCompletionCurrent(capturedId: String?): Boolean {
        val state = _uiState.value
        val form = state.form
        if (form == null || form.partyId != capturedId) {
            // After a successful create the caller promotes the
            // form to the saved id before re-checking; treat a
            // promoted form as current for the flip completion.
            if (form != null && capturedId == null && form.partyId != null) return true
            return false
        }
        if (capturedId != null && state.detailSupplierId != capturedId) {
            _uiState.update { current ->
                current.copy(form = current.form?.copy(busy = false))
            }
            return false
        }
        return true
    }

    // ---------- confirm actions ----------

    private fun openConfirm(partyId: String, action: SupplierConfirmAction) {
        val state = _uiState.value
        if (!state.canManageSuppliers) return
        if (state.detailSupplierId != partyId) return
        _uiState.update {
            it.copy(confirm = SupplierConfirmUi(partyId = partyId, action = action))
        }
    }

    private fun openDeleteConfirm(partyId: String) {
        val state = _uiState.value
        // Admin-only affordance (spec D5); the handler no-ops for
        // inventor too (the repository denies again - defense in
        // depth).
        if (!state.canDeleteSupplier) return
        if (state.detailSupplierId != partyId) return
        viewModelScope.launch {
            // Fresh recount for the confirm copy - never the
            // directory row's itemCount, which can be stale.
            val count = try {
                linkedItems(companyId, partyId).size
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_uiState.value.detailSupplierId == partyId) {
                    _effects.emit(SUPPLIER_DETAIL_ERROR_MESSAGE)
                }
                return@launch
            }
            if (_uiState.value.detailSupplierId != partyId) return@launch
            _uiState.update {
                it.copy(
                    confirm = SupplierConfirmUi(
                        partyId = partyId,
                        action = SupplierConfirmAction.DELETE,
                        linkedItemCount = count,
                    ),
                )
            }
        }
    }

    private fun dismissConfirm() {
        val confirm = _uiState.value.confirm ?: return
        if (confirm.busy) return
        _uiState.update { it.copy(confirm = null) }
    }

    /**
     * Web SupplierDeleteDialog.handleDeactivate: the history-blocked
     * "Deactivate instead" button performs the deactivate right there
     * (repository call), then dismisses on success and reports failure
     * inside the same dialog on error. It never merely swaps the action
     * and waits for a second confirm tap.
     */
    private fun deactivateInstead() {
        val confirm = _uiState.value.confirm ?: return
        if (!confirm.historyBlocked || confirm.busy) return
        val capturedId = confirm.partyId
        _uiState.update {
            it.copy(confirm = confirm.copy(busy = true, errorMessage = null))
        }
        viewModelScope.launch {
            try {
                val result = setSupplierActive(companyId, role, capturedId, false)
                if (!isConfirmCompletionCurrent(capturedId)) return@launch
                when (result) {
                    is PartyResult.Success -> {
                        _uiState.update { it.copy(confirm = null) }
                        loadDetail(capturedId)
                        _effects.emit("Supplier deactivated")
                    }
                    is PartyResult.Failure ->
                        failConfirm(capturedId, result.message, historyBlocked = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isConfirmCompletionCurrent(capturedId)) return@launch
                failConfirm(capturedId, SUPPLIER_UPDATE_ERROR_MESSAGE, historyBlocked = true)
            }
        }
    }

    private fun confirmAction() {
        val confirm = _uiState.value.confirm ?: return
        if (confirm.busy) return
        val capturedId = confirm.partyId
        val action = confirm.action
        _uiState.update {
            it.copy(confirm = confirm.copy(busy = true, errorMessage = null))
        }
        viewModelScope.launch {
            // Storage exceptions propagate (no STORAGE kind):
            // render them inside the dialog.
            try {
                when (action) {
                    SupplierConfirmAction.DEACTIVATE, SupplierConfirmAction.ACTIVATE -> {
                        val active = action == SupplierConfirmAction.ACTIVATE
                        val result = setSupplierActive(companyId, role, capturedId, active)
                        if (!isConfirmCompletionCurrent(capturedId)) return@launch
                        when (result) {
                            is PartyResult.Success -> {
                                _uiState.update { it.copy(confirm = null) }
                                loadDetail(capturedId)
                                _effects.emit(
                                    if (active) "Supplier activated" else "Supplier deactivated",
                                )
                            }
                            is PartyResult.Failure ->
                                failConfirm(capturedId, result.message, historyBlocked = false)
                        }
                    }
                    SupplierConfirmAction.DELETE -> {
                        val result = deleteSupplier(companyId, role, capturedId)
                        if (!isConfirmCompletionCurrent(capturedId)) return@launch
                        when (result) {
                            is PartyResult.Success -> {
                                // The supplier is gone: close the
                                // confirm and the detail together.
                                detailJob?.cancel()
                                detailJob = null
                                _uiState.update {
                                    it.copy(
                                        confirm = null,
                                        detailSupplierId = null,
                                        detailSupplier = null,
                                        detailLinkedItems = emptyList(),
                                        detailOrderHistory = emptyList(),
                                        detailOrderHistoryTotalCount = 0,
                                        detailPerformance = null,
                                        detailLoading = false,
                                        detailError = null,
                                    )
                                }
                                _effects.emit("Supplier deleted")
                            }
                            is PartyResult.Failure -> failConfirm(
                                capturedId,
                                result.message,
                                historyBlocked = result.reason == PartyFailure.HAS_HISTORY,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isConfirmCompletionCurrent(capturedId)) return@launch
                failConfirm(
                    capturedId,
                    if (action == SupplierConfirmAction.DELETE) {
                        SUPPLIER_DELETE_ERROR_MESSAGE
                    } else {
                        SUPPLIER_UPDATE_ERROR_MESSAGE
                    },
                    historyBlocked = false,
                )
            }
        }
    }

    private fun failConfirm(capturedId: String, message: String, historyBlocked: Boolean) {
        _uiState.update { state ->
            val current = state.confirm ?: return@update state
            if (current.partyId != capturedId) return@update state
            state.copy(
                confirm = current.copy(
                    busy = false,
                    errorMessage = message,
                    historyBlocked = historyBlocked,
                ),
            )
        }
    }

    /**
     * Stale-completion guard for confirm actions (customers
     * precedent): a completion applies only while its dialog is
     * still open for the captured party.
     */
    private fun isConfirmCompletionCurrent(capturedId: String): Boolean {
        val state = _uiState.value
        if (state.confirm?.partyId == capturedId &&
            state.detailSupplierId == capturedId
        ) {
            return true
        }
        _uiState.update { current ->
            val confirm = current.confirm
            if (confirm?.partyId == capturedId) {
                current.copy(confirm = confirm.copy(busy = false))
            } else {
                current
            }
        }
        return false
    }
}
