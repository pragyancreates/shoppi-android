package com.shoppi.feature.parties.customers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.CustomerDirectoryRow
import com.shoppi.data.party.CustomerInput
import com.shoppi.data.party.CustomerSort
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.party.PartyResult
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.Money
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** Web PER_PAGE (app.customers.tsx) as the paging page size. */
internal const val CUSTOMER_PAGE_SIZE = 25

private const val CUSTOMER_DETAIL_ERROR_MESSAGE = "Could not load customer details. Please try again."
private const val CUSTOMER_NOT_FOUND_MESSAGE = "Customer not found."
private const val CUSTOMER_SAVE_ERROR_MESSAGE = "Could not save customer. Please try again."
private const val OPENING_SAVE_ERROR_MESSAGE = "Could not save opening debt. Please try again."
private const val INVALID_GROSS_AMOUNT_MESSAGE = "Enter a valid amount."
private const val PURCHASE_HISTORY_ERROR_MESSAGE = "Could not load purchase history. Please try again."

/**
 * Hoisted customers directory/detail state (M10 Task 5) plus the
 * Task 6 form and opening-debt sheet states. The role flags gate
 * the affordances AND the handlers (defense in depth: the
 * repository re-checks permissions on every write).
 */
data class CustomersUiState(
    val query: String = "",
    // Directory default sort (R6, M11 Task 9): SPEND descending,
    // web parity now that spend/orders are real derivations.
    val sort: CustomerSort = CustomerSort.SPEND,
    val ascending: Boolean = false,
    val selectedId: String? = null,
    val detailSummary: CustomerDebtSummary? = null,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    // Purchase history for the selected customer (M11 spec
    // section 11): repository-ordered (newest first) invoice
    // rows under the shared spend predicate. Loaded with the
    // detail; failures land in purchaseHistoryError and leave
    // the summary usable.
    val purchaseHistory: List<InvoiceListRow> = emptyList(),
    val purchaseHistoryLoading: Boolean = false,
    val purchaseHistoryError: String? = null,
    val canManageCustomers: Boolean = false,
    val canEditOpeningDebt: Boolean = false,
    // M13 Task 7: BILLING gate for the detail "Receive payment"
    // CTA (canEditOpeningDebt precedent); both roles hold BILLING
    // today, so the flag is role-derived rather than hardcoded.
    val canReceivePayment: Boolean = false,
    val customerForm: CustomerFormUi? = null,
    val openingDebt: OpeningDebtUi? = null,
)

/**
 * One-shot shell-to-customers open request (M11 Task 10, spec
 * section 12.3 cross-navigation): the invoice detail "view
 * customer" affordance asks the shell to navigate to Customers
 * and open [customerId] here. Mirrors SuppliersOpenRequest
 * (M10 Task 10): the type lives beside its consumer so
 * :feature:parties needs no :app dependency, the shell aliases it
 * beside CatalogOpenRequest (ShellDestinations.kt), and
 * consumption is idempotent per (customerId, nonce) in
 * [CustomersViewModel.onOpenRequest]. The shell bumps [nonce] per
 * tap so re-opening the same customer after closing its detail
 * applies again, while warm redelivery of one request object
 * never re-applies.
 */
data class CustomersOpenRequest(
    val customerId: String,
    val nonce: Long = 0L,
    // M14 Task 9 (spec B3): the ledger detail "Edit opening debt"
    // cross-navigation asks for the detail AND its opening-debt
    // editor; consumption applies the editor only after the detail
    // load succeeds (the editor requires the loaded summary), and
    // the editor's own admin guard stands, so an inventor request
    // opens the detail only. Default false: existing callers
    // (invoice detail "view customer") are untouched.
    val openOpeningDebt: Boolean = false,
)

/**
 * Opening-debt editor state (spec section 6, web
 * OpeningDebtDialog.tsx): the gross amount is edited as typed
 * rupee text ([grossRaw]), the as-of date as ISO yyyy-MM-dd text
 * ([dateIso], written by the Material 3 date picker or typed),
 * and failures render inside the sheet ([fieldErrors] /
 * [generalError]) - the sheet stays open until a save succeeds.
 * Prefill is gross = opening_due + opening_paid (web
 * defaultOpeningBalance), initialized once per open.
 */
data class OpeningDebtUi(
    val partyId: String,
    val grossRaw: String,
    val dateIso: String,
    val note: String,
    val busy: Boolean = false,
    val fieldErrors: Map<String, String> = emptyMap(),
    val generalError: String? = null,
)

/** Customers screen intents (catalog onEvent precedent). */
sealed interface CustomersEvent {
    data class SearchChanged(val text: String) : CustomersEvent
    data class SortClicked(val sort: CustomerSort) : CustomersEvent
    data class CustomerClicked(val partyId: String) : CustomersEvent
    data object DetailClosed : CustomersEvent
    data object RefreshRequested : CustomersEvent

    // Task 6 form + opening-debt intents. The sheets render from
    // CustomersUiState; handlers live in the ViewModel so failures
    // stay inside the sheet and successes close-then-effect.
    data object NewCustomerClicked : CustomersEvent
    data class EditCustomerClicked(val partyId: String) : CustomersEvent
    data class CustomerDraftChanged(val draft: CustomerFormDraft) : CustomersEvent
    data object CustomerSaveClicked : CustomersEvent
    data object CustomerFormClosed : CustomersEvent
    data class EditOpeningDebtClicked(val partyId: String) : CustomersEvent
    data class OpeningDebtGrossChanged(val value: String) : CustomersEvent
    data class OpeningDebtDateChanged(val value: String) : CustomersEvent
    data class OpeningDebtNoteChanged(val value: String) : CustomersEvent
    data object OpeningDebtSaveClicked : CustomersEvent
    data object OpeningDebtClosed : CustomersEvent
}

/**
 * Customer directory ViewModel (M10 Task 5 reads, Task 6 writes).
 *
 * The public constructor takes the session company/role resolved by
 * the app graph ([PartyRepository] paging, detail, and write calls
 * delegate to it). The internal primary constructor takes
 * paging/detail/write seams plus a today seam, mirroring
 * CatalogViewModel: tests drive fakes, production delegates to the
 * repository.
 *
 * Query lifecycle: settled search and immediate sort changes publish a fresh
 * QueryKey; [items] flatMapLatest-creates a new Pager per key and
 * caches pages in the ViewModel scope (cachedIn, catalog precedent).
 * [refresh] bumps the generation so mutations (Task 6 forms) can
 * republish an unchanged query (M9 lesson).
 *
 * Failure handling (Task 3 ruling): PartyResult has no STORAGE
 * kind and repository storage exceptions propagate, so every
 * repository call made here is caught - paging loads surface as
 * LoadResult.Error in the UI, detail loads land in
 * [CustomersUiState.detailError] (plus a snackbar effect), and
 * form/opening saves render their failures inside the sheet
 * (field/general errors, sheet stays open). Nothing launched
 * here may crash the screen. A successful save closes its sheet
 * BEFORE the snackbar effect emits, and a completion whose
 * captured party is no longer the selected detail only clears
 * its busy flag (M9 stale-completion precedent).
 */
class CustomersViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val pagingFlow: (
        companyId: String,
        query: String,
        sort: CustomerSort,
        ascending: Boolean,
    ) -> Flow<PagingData<CustomerDirectoryRow>>,
    private val customerById: suspend (companyId: String, partyId: String) -> CustomerDebtSummary?,
    private val createCustomer: suspend (
        companyId: String,
        role: Role,
        input: CustomerInput,
    ) -> PartyResult,
    private val updateCustomer: suspend (
        companyId: String,
        role: Role,
        partyId: String,
        input: CustomerInput,
    ) -> PartyResult,
    private val setOpeningDebt: suspend (
        companyId: String,
        role: Role,
        partyId: String,
        grossPaise: Long,
        dateIso: String,
        note: String?,
    ) -> PartyResult,
    private val customerInvoices: suspend (companyId: String, partyId: String) -> List<InvoiceListRow> = { _, _ ->
        emptyList()
    },
    private val todayProvider: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {

    constructor(
        partyRepository: PartyRepository,
        invoiceRepository: InvoiceRepository,
        companyId: String,
        role: Role,
    ) : this(
        companyId = companyId,
        role = role,
        pagingFlow = { cid, query, sort, ascending ->
            Pager(
                PagingConfig(
                    pageSize = CUSTOMER_PAGE_SIZE,
                    initialLoadSize = CUSTOMER_PAGE_SIZE,
                ),
            ) {
                partyRepository.customerPagingSource(cid, query, sort, ascending)
            }.flow
        },
        customerById = partyRepository::customerById,
        createCustomer = partyRepository::createCustomer,
        updateCustomer = partyRepository::updateCustomer,
        setOpeningDebt = partyRepository::setOpeningDebt,
        customerInvoices = { company, party -> invoiceRepository.customerInvoices(company, party, limit = 10) },
    )

    private val _uiState = MutableStateFlow(
        CustomersUiState(
            canManageCustomers = RolePermissions.allows(role, Permission.CUSTOMERS),
            canEditOpeningDebt = RolePermissions.allows(role, Permission.EDIT_OPENING_DEBT),
            canReceivePayment = RolePermissions.allows(role, Permission.BILLING),
        ),
    )
    val uiState: StateFlow<CustomersUiState> = _uiState.asStateFlow()

    private data class QueryKey(
        val companyId: String,
        val query: String,
        val sort: CustomerSort,
        val ascending: Boolean,
        val generation: Int = 0,
    )

    private val queryKey = MutableStateFlow<QueryKey?>(null)

    /** Bumped by [refresh] so an unchanged query still republishes. */
    private var queryGeneration = 0
    private var pendingSearch: Job? = null
    private var appliedQuery = ""

    private var detailJob: Job? = null

    /**
     * Open-request keys already applied (Task 10 idempotency,
     * suppliers precedent): the same request re-delivered by host
     * recomposition applies once per (customerId, nonce).
     */
    private val consumedOpenRequestKeys = mutableSetOf<String>()

    /**
     * Deferred opening-debt editor application (M14 Task 9, spec
     * B3): set by an [CustomersOpenRequest.openOpeningDebt]
     * consumption, applied (and cleared) by [loadDetail] only on
     * its success branch - the editor needs the loaded summary.
     * Cleared when the detail closes, its load fails, or another
     * customer is selected (supersede - fix round 1), so a later
     * unrelated reload never opens the editor unasked. A load
     * cancelled by a same-party refresh reload deliberately keeps
     * the flag: the reload's success branch is the intended
     * application point, and every cross-party supersede passes
     * through [selectCustomer], which clears it.
     */
    private var pendingOpenOpeningDebtPartyId: String? = null

    /**
     * Opening-debt prefill-once guard (web OpeningDebtDialog
     * initializedFor pin): "open:<partyId>" while that editor is
     * open, so detail reloads and repeated open requests never
     * wipe in-progress edits. Cleared on close/successful save.
     */
    private var openingInitializedFor: String? = null

    private val _effects = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** One-shot snackbar texts for the route scaffold host. */
    val effects: SharedFlow<String> = _effects.asSharedFlow()

    /**
     * Paging rows, shared as a StateFlow so the screen collects one
     * upstream Pager per query (catalog precedent). Eagerly started:
     * this ViewModel is destination-scoped to the Customers screen.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val items: StateFlow<PagingData<CustomerDirectoryRow>> = queryKey
        .filterNotNull()
        .flatMapLatest { query ->
            pagingFlow(query.companyId, query.query, query.sort, query.ascending)
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PagingData.empty())

    init {
        publishQuery()
    }

    fun onEvent(event: CustomersEvent) {
        when (event) {
            is CustomersEvent.SearchChanged -> {
                _uiState.update { it.copy(query = event.text) }
                pendingSearch?.cancel()
                pendingSearch = viewModelScope.launch {
                    delay(275)
                    appliedQuery = event.text
                    publishQuery()
                }
            }
            is CustomersEvent.SortClicked -> {
                val current = _uiState.value
                // Web toggleSort (app.customers.tsx): same key flips
                // direction; a new key starts descending. The
                // directory default is SPEND descending (R6).
                val ascending = if (current.sort == event.sort) {
                    !current.ascending
                } else {
                    false
                }
                _uiState.update { it.copy(sort = event.sort, ascending = ascending) }
                publishQuery()
            }
            is CustomersEvent.CustomerClicked -> selectCustomer(event.partyId)
            CustomersEvent.DetailClosed -> closeDetail()
            CustomersEvent.RefreshRequested -> refresh()
            CustomersEvent.NewCustomerClicked -> openNewCustomerForm()
            is CustomersEvent.EditCustomerClicked -> openEditCustomerForm(event.partyId)
            is CustomersEvent.CustomerDraftChanged -> updateCustomerDraft(event.draft)
            CustomersEvent.CustomerSaveClicked -> saveCustomerForm()
            CustomersEvent.CustomerFormClosed -> closeCustomerForm()
            is CustomersEvent.EditOpeningDebtClicked -> openOpeningDebtEditor(event.partyId)
            is CustomersEvent.OpeningDebtGrossChanged ->
                updateOpeningDebt { current ->
                    current.copy(
                        grossRaw = event.value,
                        fieldErrors = current.fieldErrors - "gross",
                        generalError = null,
                    )
                }
            is CustomersEvent.OpeningDebtDateChanged ->
                updateOpeningDebt { current ->
                    current.copy(
                        dateIso = event.value,
                        fieldErrors = current.fieldErrors - "date",
                        generalError = null,
                    )
                }
            is CustomersEvent.OpeningDebtNoteChanged ->
                updateOpeningDebt { it.copy(note = event.value, generalError = null) }
            CustomersEvent.OpeningDebtSaveClicked -> saveOpeningDebt()
            CustomersEvent.OpeningDebtClosed -> closeOpeningDebtEditor()
        }
    }

    /**
     * Republish the current query as a new paging generation (Task 6
     * mutation refresh), and re-resolve an open detail so debt edits
     * show without leaving the detail.
     */
    fun refresh() {
        queryGeneration++
        publishQuery()
        _uiState.value.selectedId?.let { loadDetail(it) }
    }

    /**
     * Resume hook: invalidate the cached Pager generation and re-resolve
     * an open detail so a receipt/invoice written while another destination
     * covered this screen shows its updated debt. Called from a
     * LifecycleResumeEffect, not from recomposition.
     */
    fun onResume() {
        refresh()
    }

    /**
     * Consumes a one-shot shell open request (M11 Task 10,
     * suppliers onOpenRequest precedent): opens the customer
     * detail only when the id resolves to a customer of THIS
     * company; unknown or other-company ids - and storage
     * failures on the check - are a silent no-op. Idempotent per
     * (customerId, nonce): a repeat delivery of the same request
     * never re-applies, while a fresh cross-navigation tap (new
     * nonce) reopens the same customer after its detail closed.
     * An [CustomersOpenRequest.openOpeningDebt] request defers the
     * editor to the detail load's success branch (M14 spec B3);
     * idempotence per (customerId, nonce) is unchanged, so a warm
     * redelivery never re-opens (or re-wipes) the editor.
     */
    fun onOpenRequest(request: CustomersOpenRequest?) {
        val customerId = request?.customerId?.takeIf { it.isNotBlank() } ?: return
        val consumeKey = customerId + "#" + request.nonce
        if (!consumedOpenRequestKeys.add(consumeKey)) return
        viewModelScope.launch {
            val summary = try {
                customerById(companyId, customerId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (summary != null) {
                if (request.openOpeningDebt) {
                    pendingOpenOpeningDebtPartyId = customerId
                }
                selectCustomer(customerId)
            }
        }
    }

    private fun publishQuery() {
        val state = _uiState.value
        queryKey.value = QueryKey(
            companyId = companyId,
            query = appliedQuery,
            sort = state.sort,
            ascending = state.ascending,
            generation = queryGeneration,
        )
    }

    private fun selectCustomer(partyId: String) {
        // Supersede guard (fix round 1): a pending deferred editor
        // request for a DIFFERENT party is stale the moment another
        // detail is selected - without this, a later manual select
        // of that party would resurrect the editor unasked. The
        // intended path sets pending for this same id immediately
        // before selectCustomer (onOpenRequest), so it is kept.
        if (pendingOpenOpeningDebtPartyId != null &&
            pendingOpenOpeningDebtPartyId != partyId
        ) {
            pendingOpenOpeningDebtPartyId = null
        }
        _uiState.update {
            it.copy(
                selectedId = partyId,
                detailSummary = null,
                detailLoading = true,
                detailError = null,
                purchaseHistory = emptyList(),
                purchaseHistoryLoading = true,
                purchaseHistoryError = null,
            )
        }
        loadDetail(partyId)
    }

    private fun closeDetail() {
        detailJob?.cancel()
        detailJob = null
        pendingOpenOpeningDebtPartyId = null
        _uiState.update {
            it.copy(
                selectedId = null,
                detailSummary = null,
                detailLoading = false,
                detailError = null,
                purchaseHistory = emptyList(),
                purchaseHistoryLoading = false,
                purchaseHistoryError = null,
            )
        }
    }

    private fun loadDetail(partyId: String) {
        detailJob?.cancel()
        detailJob = viewModelScope.launch {
            try {
                val summary = customerById(companyId, partyId)
                if (_uiState.value.selectedId != partyId) return@launch
                if (summary == null) {
                    // No loaded summary: a deferred editor request
                    // for this party must not linger into a later load.
                    if (pendingOpenOpeningDebtPartyId == partyId) {
                        pendingOpenOpeningDebtPartyId = null
                    }
                    _uiState.update {
                        it.copy(
                            detailSummary = null,
                            detailLoading = false,
                            detailError = CUSTOMER_NOT_FOUND_MESSAGE,
                            purchaseHistory = emptyList(),
                            purchaseHistoryLoading = false,
                            purchaseHistoryError = null,
                        )
                    }
                    _effects.emit(CUSTOMER_NOT_FOUND_MESSAGE)
                } else {
                    _uiState.update {
                        it.copy(
                            detailSummary = summary,
                            detailLoading = false,
                            detailError = null,
                        )
                    }
                    // Deferred opening-debt application (spec B3):
                    // the summary is loaded, so the editor can open
                    // now; its admin guard and prefill-once pin
                    // inside openOpeningDebtEditor stay authoritative.
                    if (pendingOpenOpeningDebtPartyId == partyId) {
                        pendingOpenOpeningDebtPartyId = null
                        openOpeningDebtEditor(partyId)
                    }
                    loadPurchaseHistory(partyId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No STORAGE failure kind (Task 3 ruling): storage
                // exceptions from the repository surface as UI state.
                if (_uiState.value.selectedId != partyId) return@launch
                if (pendingOpenOpeningDebtPartyId == partyId) {
                    pendingOpenOpeningDebtPartyId = null
                }
                _uiState.update {
                    it.copy(
                        detailSummary = null,
                        detailLoading = false,
                        detailError = CUSTOMER_DETAIL_ERROR_MESSAGE,
                        purchaseHistory = emptyList(),
                        purchaseHistoryLoading = false,
                        purchaseHistoryError = null,
                    )
                }
                _effects.emit(CUSTOMER_DETAIL_ERROR_MESSAGE)
            }
        }
    }

    /**
     * Purchase history for the just-resolved detail (M11 spec
     * section 11): the repository owns the shared spend
     * predicate and newest-first ordering; this mapper only
     * lands the rows (or the failure) in state. Runs inside the
     * detail job so close/re-select cancellation and the stale
     * selectedId guard cover it exactly like the summary load.
     * A history failure keeps the summary on screen.
     */
    private suspend fun loadPurchaseHistory(partyId: String) {
        try {
            val history = customerInvoices(companyId, partyId)
            if (_uiState.value.selectedId != partyId) return
            _uiState.update {
                it.copy(
                    purchaseHistory = history,
                    purchaseHistoryLoading = false,
                    purchaseHistoryError = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (_uiState.value.selectedId != partyId) return
            _uiState.update {
                it.copy(
                    purchaseHistory = emptyList(),
                    purchaseHistoryLoading = false,
                    purchaseHistoryError = PURCHASE_HISTORY_ERROR_MESSAGE,
                )
            }
        }
    }

    // ---------- customer form (Task 6, spec section 5.1) ----------

    private fun openNewCustomerForm() {
        if (!_uiState.value.canManageCustomers) return
        _uiState.update { it.copy(customerForm = CustomerFormUi(partyId = null)) }
    }

    private fun openEditCustomerForm(partyId: String) {
        if (!_uiState.value.canManageCustomers) return
        val summary = _uiState.value.detailSummary
            ?.takeIf { it.partyId == partyId } ?: return
        _uiState.update {
            it.copy(
                customerForm = CustomerFormUi(
                    partyId = partyId,
                    draft = customerDraftFromSummary(summary),
                ),
            )
        }
    }

    private fun updateCustomerDraft(draft: CustomerFormDraft) {
        _uiState.update { state ->
            val form = state.customerForm ?: return@update state
            // Live re-validation only after a submit attempt, so
            // errors appear on save and clear as fields are fixed.
            val errors = if (form.submitAttempted) {
                validateCustomerDraft(draft)
            } else {
                form.fieldErrors
            }
            state.copy(
                customerForm = form.copy(
                    draft = draft,
                    fieldErrors = errors,
                    generalError = null,
                ),
            )
        }
    }

    private fun closeCustomerForm() {
        val form = _uiState.value.customerForm ?: return
        if (form.busy) return
        _uiState.update { it.copy(customerForm = null) }
    }

    private fun saveCustomerForm() {
        val form = _uiState.value.customerForm ?: return
        if (form.busy || !_uiState.value.canManageCustomers) return
        val errors = validateCustomerDraft(form.draft)
        if (errors.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    customerForm = form.copy(
                        fieldErrors = errors,
                        submitAttempted = true,
                        generalError = null,
                    ),
                )
            }
            return
        }
        val capturedId = form.partyId
        val input = form.draft.toCustomerInput()
        _uiState.update {
            it.copy(
                customerForm = form.copy(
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
            val result = try {
                if (capturedId == null) {
                    createCustomer(companyId, role, input)
                } else {
                    updateCustomer(companyId, role, capturedId, input)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isCustomerFormCompletionCurrent(capturedId)) return@launch
                _uiState.update { state ->
                    val current = state.customerForm ?: return@update state
                    state.copy(
                        customerForm = current.copy(
                            busy = false,
                            generalError = CUSTOMER_SAVE_ERROR_MESSAGE,
                        ),
                    )
                }
                return@launch
            }
            if (!isCustomerFormCompletionCurrent(capturedId)) return@launch
            when (result) {
                is PartyResult.Success -> {
                    // Close the sheet BEFORE the snackbar effect.
                    _uiState.update { it.copy(customerForm = null) }
                    refresh()
                    _effects.emit(
                        if (capturedId == null) "Customer created." else "Customer updated.",
                    )
                }
                is PartyResult.Failure -> {
                    _uiState.update { state ->
                        val current = state.customerForm ?: return@update state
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
                            customerForm = current.copy(
                                busy = false,
                                fieldErrors = fieldErrors,
                                generalError = generalError,
                            ),
                        )
                    }
                }
            }
        }
    }

    /**
     * Stale-completion guard for the customer form: a completion
     * applies only while its form is still open for the captured
     * party and (for edits) that party is still the selected
     * detail. A selection mismatch clears busy only.
     */
    private fun isCustomerFormCompletionCurrent(capturedId: String?): Boolean {
        val state = _uiState.value
        val form = state.customerForm ?: return false
        if (form.partyId != capturedId) return false
        if (capturedId != null && state.selectedId != capturedId) {
            _uiState.update { current ->
                current.copy(
                    customerForm = current.customerForm?.copy(busy = false),
                )
            }
            return false
        }
        return true
    }

    // ---------- opening debt (Task 6, spec section 6) ----------

    private fun openOpeningDebtEditor(partyId: String) {
        val state = _uiState.value
        // Admin-only affordance; the handler no-ops for inventor
        // too (the repository denies again - defense in depth).
        if (!state.canEditOpeningDebt) return
        val summary = state.detailSummary
            ?.takeIf { it.partyId == partyId } ?: return
        val key = "open:$partyId"
        // Initialized once per open (web initializedFor pin): a
        // repeat open request while this editor is open must not
        // wipe in-progress edits.
        if (openingInitializedFor == key && state.openingDebt?.partyId == partyId) {
            return
        }
        openingInitializedFor = key
        _uiState.update {
            it.copy(
                openingDebt = OpeningDebtUi(
                    partyId = partyId,
                    grossRaw = openingDebtGrossRaw(
                        summary.openingDuePaise,
                        summary.openingPaidPaise,
                    ),
                    dateIso = summary.openingBalanceDate ?: todayProvider().toString(),
                    note = summary.openingBalanceNote.orEmpty(),
                ),
            )
        }
    }

    private fun updateOpeningDebt(transform: (OpeningDebtUi) -> OpeningDebtUi) {
        _uiState.update { state ->
            val opening = state.openingDebt ?: return@update state
            state.copy(openingDebt = transform(opening))
        }
    }

    private fun closeOpeningDebtEditor() {
        val opening = _uiState.value.openingDebt ?: return
        if (opening.busy) return
        openingInitializedFor = null
        _uiState.update { it.copy(openingDebt = null) }
    }

    private fun saveOpeningDebt() {
        val opening = _uiState.value.openingDebt ?: return
        if (opening.busy || !_uiState.value.canEditOpeningDebt) return
        val capturedId = opening.partyId
        val summary = _uiState.value.detailSummary
            ?.takeIf { it.partyId == capturedId }
        val paidPaise = summary?.openingPaidPaise ?: 0L
        val customerName = summary?.name.orEmpty()

        // Client-side checks mirror web OpeningDebtDialog
        // amountInvalid (blank/unparseable, below zero, below the
        // already-paid amount) with the Task 4 message contract;
        // the repository re-checks all of them in-transaction.
        val grossPaise = parseGrossPaise(opening.grossRaw)
        if (grossPaise == null) {
            updateOpeningFieldError("gross", INVALID_GROSS_AMOUNT_MESSAGE)
            return
        }
        if (grossPaise < 0L || grossPaise < paidPaise) {
            updateOpeningFieldError("gross", belowPaidMessage(paidPaise))
            return
        }
        if (!isValidIsoDate(opening.dateIso)) {
            updateOpeningFieldError("date", "Enter a valid as-of date.")
            return
        }
        val dateIso = opening.dateIso
        val note = opening.note
        _uiState.update { state ->
            val current = state.openingDebt ?: return@update state
            state.copy(
                openingDebt = current.copy(
                    busy = true,
                    fieldErrors = emptyMap(),
                    generalError = null,
                ),
            )
        }
        viewModelScope.launch {
            // Repository storage exceptions propagate (no STORAGE
            // kind, Task 3 ruling): render them inside the sheet.
            val result = try {
                setOpeningDebt(companyId, role, capturedId, grossPaise, dateIso, note)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isOpeningCompletionCurrent(capturedId)) return@launch
                _uiState.update { state ->
                    val current = state.openingDebt ?: return@update state
                    state.copy(
                        openingDebt = current.copy(
                            busy = false,
                            generalError = OPENING_SAVE_ERROR_MESSAGE,
                        ),
                    )
                }
                return@launch
            }
            if (!isOpeningCompletionCurrent(capturedId)) return@launch
            when (result) {
                is PartyResult.Success -> {
                    // Close the sheet BEFORE refresh + snackbar.
                    openingInitializedFor = null
                    _uiState.update { it.copy(openingDebt = null) }
                    refresh()
                    _effects.emit("Opening debt for $customerName saved.")
                }
                is PartyResult.Failure -> {
                    _uiState.update { state ->
                        val current = state.openingDebt ?: return@update state
                        val fieldErrors: Map<String, String>
                        val generalError: String?
                        when {
                            result.fieldErrors.isNotEmpty() -> {
                                fieldErrors = result.fieldErrors
                                generalError = null
                            }
                            // The date was validated above, so a
                            // repository VALIDATION here is the
                            // amount rule (Task 4 message contract).
                            result.reason == PartyFailure.VALIDATION -> {
                                fieldErrors = mapOf("gross" to result.message)
                                generalError = null
                            }
                            else -> {
                                fieldErrors = current.fieldErrors
                                generalError = result.message
                            }
                        }
                        state.copy(
                            openingDebt = current.copy(
                                busy = false,
                                fieldErrors = fieldErrors,
                                generalError = generalError,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun updateOpeningFieldError(field: String, message: String) {
        _uiState.update { state ->
            val current = state.openingDebt ?: return@update state
            state.copy(
                openingDebt = current.copy(
                    fieldErrors = current.fieldErrors + (field to message),
                    generalError = null,
                ),
            )
        }
    }

    /**
     * Stale-completion guard (M9 precedent): a completion applies
     * only while its captured party is still the selected detail
     * and its editor is still open. A mismatch clears busy only -
     * no close, no refresh, no effect, no error overwrite.
     */
    private fun isOpeningCompletionCurrent(capturedId: String): Boolean {
        val state = _uiState.value
        if (state.selectedId == capturedId &&
            state.openingDebt?.partyId == capturedId
        ) {
            return true
        }
        _uiState.update { current ->
            val opening = current.openingDebt
            if (opening?.partyId == capturedId) {
                current.copy(openingDebt = opening.copy(busy = false))
            } else {
                current
            }
        }
        return false
    }

    private fun parseGrossPaise(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            Money.fromRupees(trimmed).paise
        } catch (e: Exception) {
            null
        }
    }

    private fun isValidIsoDate(dateIso: String): Boolean = try {
        LocalDate.parse(
            dateIso,
            DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT),
        )
        true
    } catch (e: Exception) {
        false
    }

    private fun belowPaidMessage(paidPaise: Long): String =
        "Opening balance cannot be less than the ${Money(paidPaise).formatInr()} already paid."
}
