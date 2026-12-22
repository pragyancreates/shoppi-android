package com.shoppi.feature.receipts.receive

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.receipt.PartyOutstanding
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.receipt.ReceiptResult
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import com.shoppi.model.parseMoneyTextPaise
import com.shoppi.model.receipt.DebtKind
import com.shoppi.model.receipt.ReceiptAllocationPreview
import com.shoppi.model.receipt.ReceiptAllocationResult
import com.shoppi.model.receipt.ReceiptDebtItem
import com.shoppi.model.receipt.allocateReceipt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

/** Picker cap (web ReceiptForm.tsx matches slice(0, 20)). */
internal const val RECEIVE_CUSTOMER_LIMIT = 20

private const val CUSTOMER_NOT_FOUND_MESSAGE = "Customer not found."
private const val CUSTOMER_LOAD_ERROR_MESSAGE = "Could not load customer. Please try again."
private const val RECEIPT_SAVE_ERROR_MESSAGE = "Could not save receipt. Please try again."
private const val DATE_INVALID_MESSAGE = "Receipt date is invalid."

/**
 * Saved-state slot for the in-flight receipt's idempotency key. Kept
 * outside the ViewModel so rotation / process death cannot mint a
 * second key for the same logical save (C6 flush-resurrection lesson).
 */
internal const val RECEIPT_IDEMPOTENCY_KEY = "receipt_idempotency_key"

private val ISO_DATE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT)

/**
 * Receive-payment form state (M13 spec section 7, web
 * ReceiptForm.tsx parity): the customer search text and the
 * filtered picker rows (full [CustomerDebtSummary] rows - the
 * parties directory row type reused, ledger ruling R3), the
 * selected customer snapshot, the live outstanding read, the
 * advisory allocation preview, and the save/saved-panel state.
 * Money is paise in [outstanding] and the preview; the amount
 * field itself is rupee text ([amountText]).
 */
data class ReceivePaymentUiState(
    val searchText: String = "",
    val customerResults: List<CustomerDebtSummary> = emptyList(),
    val selectedPartyId: String? = null,
    val selectedPartyName: String? = null,
    val selectedPartyPhone: String? = null,
    /** True when entered with an initial party (customer/invoice shortcut): the picker is locked. */
    val customerLocked: Boolean = false,
    val dateIso: String = "",
    val paymentMode: String = "Cash",
    val amountText: String = "",
    val note: String = "",
    val outstanding: PartyOutstanding? = null,
    val outstandingLoaded: Boolean = false,
    val allocationPreview: List<ReceiptAllocationPreview> = emptyList(),
    /** Verbatim web form overpay string, or null when the typed amount fits. */
    val amountError: String? = null,
    /** Verbatim repository date string when the typed date is non-blank but invalid. */
    val dateError: String? = null,
    val canSave: Boolean = false,
    val submitting: Boolean = false,
    /** Set on create success (incl. idempotent duplicate): the saved panel renders from it. */
    val savedResult: ReceiptResult? = null,
    /** In-form submit/selection failure; form data stays intact. */
    val errorMessage: String? = null,
) {
    /** Loaded outstanding of zero for the selected customer (web no-debt copy gate). */
    val hasNoDebt: Boolean
        get() = selectedPartyId != null && outstandingLoaded &&
            (outstanding?.totalDebtPaise ?: 0L) == 0L
}

/**
 * Receive-payment form ViewModel (M13 spec section 7; web
 * src/components/invoices/ReceiptForm.tsx). The public
 * constructor takes the session company/role resolved by the
 * app graph; the internal primary constructor takes repository
 * seams plus today/key providers, mirroring
 * InvoiceEditorViewModel/CustomersViewModel: tests drive fakes,
 * production delegates to the repositories.
 *
 * Prefill (web amountInitializedFor ref semantics): the first
 * loaded outstanding emission for the selected customer fills
 * the amount with the full total (blank when the total is
 * zero); loading emissions never consume the prefill, later
 * emissions refresh the debt summary and preview but never
 * overwrite typing, and switching customer resets the guard.
 *
 * Liveness is checked here, not trusted from the outstanding
 * read: [PartyOutstanding] reads zero for a non-live party, so
 * selection (picker or [initialPartyId]) resolves through
 * customerById first and a missing party surfaces the verbatim
 * "Customer not found." instead of a silent zero-debt form.
 *
 * Every repository call is caught (storage exceptions render
 * in-form; nothing launched here may crash the screen). The
 * idempotency key is pinned in [SavedStateHandle] for the whole
 * logical save (C6 flush-resurrection lesson): failure, retry and
 * process death all replay the same key, and a duplicate result
 * renders the stored receipt (mode/note from the result, Dv10). Only
 * [onSavedDone] clears it after a committed save was acknowledged.
 */
class ReceivePaymentViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val createReceipt: suspend (
        companyId: String,
        role: Role,
        input: ReceiptCreateInput,
    ) -> ReceiptCreateResult,
    private val observeCustomers: (companyId: String) -> Flow<List<CustomerDebtSummary>>,
    private val customerById: suspend (companyId: String, partyId: String) -> CustomerDebtSummary?,
    private val observeOutstanding: (companyId: String, partyId: String) -> Flow<PartyOutstanding>,
    private val todayProvider: () -> LocalDate = { LocalDate.now() },
    private val idempotencyKeyProvider: () -> String = { UUID.randomUUID().toString() },
    initialPartyId: String? = null,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {

    constructor(
        receiptRepository: ReceiptRepository,
        partyRepository: PartyRepository,
        companyId: String,
        role: Role,
        initialPartyId: String? = null,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ) : this(
        companyId = companyId,
        role = role,
        createReceipt = receiptRepository::createReceipt,
        observeCustomers = partyRepository::observeCustomers,
        customerById = partyRepository::customerById,
        observeOutstanding = receiptRepository::observeOutstandingForParty,
        initialPartyId = initialPartyId,
        savedStateHandle = savedStateHandle,
    )

    private val usedIdempotencyKeys = mutableSetOf<String>()

    private fun freshKey(): String {
        var candidate = idempotencyKeyProvider()
        if (candidate in usedIdempotencyKeys) {
            candidate = UUID.randomUUID().toString()
        }
        usedIdempotencyKeys += candidate
        return candidate
    }

    /**
     * The one key for this logical save. Reused after failure, retry and
     * ViewModel loss; replaced only by the saved-panel Done ([onSavedDone]).
     */
    private var currentIdempotencyKey: String =
        savedStateHandle.get<String>(RECEIPT_IDEMPOTENCY_KEY)
            ?.takeIf { it.isNotBlank() }
            ?: freshKey()

    private val _uiState = MutableStateFlow(
        ReceivePaymentUiState(
            dateIso = todayProvider().toString(),
            customerLocked = initialPartyId != null,
        ),
    )
    val uiState: StateFlow<ReceivePaymentUiState> = _uiState.asStateFlow()

    private var allCustomers: List<CustomerDebtSummary> = emptyList()
    private var pendingSearch: Job? = null
    private var appliedSearch = ""
    private var outstandingJob: Job? = null

    /** Web amountInitializedFor: the party whose first loaded emission already prefilled. */
    private var amountInitializedFor: String? = null

    /** Bumped per selection so stale async resolutions/emissions are discarded. */
    private var selectionGeneration: Int = 0

    init {
        // A restored key must never be regenerated by freshKey().
        usedIdempotencyKeys += currentIdempotencyKey
        savedStateHandle[RECEIPT_IDEMPOTENCY_KEY] = currentIdempotencyKey
        viewModelScope.launch {
            try {
                observeCustomers(companyId).collect { customers ->
                    allCustomers = customers
                    _uiState.update { state ->
                        state.copy(customerResults = filterCustomers(appliedSearch))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow/storage failures render in-form, never crash.
                _uiState.update { it.copy(errorMessage = CUSTOMER_LOAD_ERROR_MESSAGE) }
            }
        }
        if (initialPartyId != null) {
            selectCustomer(initialPartyId)
        }
    }

    // ---------- customer picker ----------

    fun onSearchChange(text: String) {
        _uiState.update { state ->
            recompute(
                state.copy(
                    searchText = text,
                    errorMessage = null,
                ),
            )
        }
        pendingSearch?.cancel()
        pendingSearch = viewModelScope.launch {
            delay(275)
            appliedSearch = text
            _uiState.update { it.copy(customerResults = filterCustomers(text)) }
        }
    }

    fun onCustomerSelected(partyId: String) = selectCustomer(partyId)

    /** Clears the selection (picker "change customer"); locked forms ignore it. */
    fun onCustomerCleared() {
        if (_uiState.value.customerLocked || _uiState.value.submitting) return
        pendingSearch?.cancel()
        appliedSearch = ""
        selectionGeneration++
        outstandingJob?.cancel()
        outstandingJob = null
        amountInitializedFor = null
        _uiState.update { state ->
            recompute(
                state.copy(
                    selectedPartyId = null,
                    selectedPartyName = null,
                    selectedPartyPhone = null,
                    searchText = "",
                    customerResults = filterCustomers(""),
                    amountText = "",
                    outstanding = null,
                    outstandingLoaded = false,
                    allocationPreview = emptyList(),
                    savedResult = null,
                    errorMessage = null,
                ),
            )
        }
    }

    private fun selectCustomer(partyId: String) {
        // Mid-submit switches are ignored (screen disables the
        // controls too): the in-flight create must land on the
        // saved panel, never a discarded/stranded receipt.
        if (_uiState.value.submitting) return
        val generation = ++selectionGeneration
        outstandingJob?.cancel()
        outstandingJob = null
        amountInitializedFor = null
        _uiState.update { state ->
            recompute(
                state.copy(
                    selectedPartyId = null,
                    selectedPartyName = null,
                    selectedPartyPhone = null,
                    amountText = "",
                    outstanding = null,
                    outstandingLoaded = false,
                    allocationPreview = emptyList(),
                    savedResult = null,
                    errorMessage = null,
                ),
            )
        }
        viewModelScope.launch {
            val summary = try {
                customerById(companyId, partyId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == selectionGeneration) {
                    _uiState.update { it.copy(errorMessage = CUSTOMER_LOAD_ERROR_MESSAGE) }
                }
                return@launch
            }
            if (generation != selectionGeneration) return@launch
            if (summary == null) {
                // Liveness gate: observeOutstandingForParty reads
                // zero for a non-live party, so a dead selection
                // must fail here instead of showing a zero-debt form.
                _uiState.update { it.copy(errorMessage = CUSTOMER_NOT_FOUND_MESSAGE) }
                return@launch
            }
            pendingSearch?.cancel()
            appliedSearch = summary.name
            _uiState.update { state ->
                recompute(
                    state.copy(
                        selectedPartyId = summary.partyId,
                        selectedPartyName = summary.name,
                        selectedPartyPhone = summary.phone,
                        searchText = summary.name,
                        errorMessage = null,
                    ),
                )
            }
            startOutstanding(summary.partyId, generation)
        }
    }

    private fun startOutstanding(partyId: String, generation: Int) {
        outstandingJob = viewModelScope.launch {
            try {
                observeOutstanding(companyId, partyId).collect { latest ->
                if (generation != selectionGeneration) return@collect
                val current = _uiState.value
                if (current.selectedPartyId != partyId) return@collect
                var next = current.copy(
                    outstanding = latest,
                    outstandingLoaded = true,
                )
                if (amountInitializedFor != partyId) {
                    // First loaded emission for this customer prefills
                    // once (web amountInitializedFor); later emissions
                    // never overwrite typing below.
                    amountInitializedFor = partyId
                    next = next.copy(
                        amountText = if (latest.totalDebtPaise > 0L) {
                            plainRupees(latest.totalDebtPaise)
                        } else {
                            ""
                        },
                    )
                }
                _uiState.update { recompute(next) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow/storage failures render in-form, never crash
                // the ViewModel scope.
                if (generation == selectionGeneration) {
                    _uiState.update {
                        it.copy(errorMessage = CUSTOMER_LOAD_ERROR_MESSAGE)
                    }
                }
            }
        }
    }

    // ---------- fields ----------

    fun onDateChange(iso: String) {
        if (_uiState.value.submitting) return
        _uiState.update { state ->
            recompute(state.copy(dateIso = iso, errorMessage = null))
        }
    }

    fun onModeChange(mode: String) {
        if (_uiState.value.submitting) return
        _uiState.update { state ->
            recompute(state.copy(paymentMode = mode, errorMessage = null))
        }
    }

    fun onAmountChange(text: String) {
        if (_uiState.value.submitting) return
        _uiState.update { state ->
            recompute(state.copy(amountText = text, errorMessage = null))
        }
    }

    fun onNoteChange(text: String) {
        if (_uiState.value.submitting) return
        _uiState.update { state ->
            recompute(state.copy(note = text, errorMessage = null))
        }
    }

    // ---------- submit / saved panel ----------

    fun submit() {
        val state = _uiState.value
        if (state.submitting || !state.canSave) return
        val partyId = state.selectedPartyId ?: return
        val amountPaise = parseMoneyTextPaise(state.amountText) ?: return
        // Pin the key before launching: any in-flight save (including one
        // surviving process death) must be replayable with this exact key.
        savedStateHandle[RECEIPT_IDEMPOTENCY_KEY] = currentIdempotencyKey
        val input = ReceiptCreateInput(
            partyId = partyId,
            receiptDateIso = state.dateIso,
            amountPaise = amountPaise,
            paymentMode = state.paymentMode,
            note = state.note.trim().ifEmpty { null },
            idempotencyKey = currentIdempotencyKey,
        )
        val generation = selectionGeneration
        _uiState.update { current ->
            recompute(current.copy(submitting = true, errorMessage = null))
        }
        viewModelScope.launch {
            val result = try {
                createReceipt(companyId, role, input)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Storage exceptions propagate in the repository
                // (no STORAGE kind); render them inside the form.
                if (generation != selectionGeneration) {
                    // The failed create did not commit, so this key still
                    // belongs to the same logical save: keep it pinned and
                    // never mint a second one on a discard path.
                    _uiState.update { current ->
                        recompute(current.copy(submitting = false))
                    }
                    return@launch
                }
                _uiState.update { current ->
                    recompute(
                        current.copy(
                            submitting = false,
                            errorMessage = RECEIPT_SAVE_ERROR_MESSAGE,
                        ),
                    )
                }
                return@launch
            }
            // A committed receipt is never discarded on a stale selection:
            // hiding it would strand a real save and invite a second one.
            // The key stays pinned until the saved-panel Done clears it.
            when (result) {
                is ReceiptCreateResult.Success -> _uiState.update { current ->
                    recompute(
                        current.copy(
                            submitting = false,
                            savedResult = result.result,
                        ),
                    )
                }
                is ReceiptCreateResult.Error -> _uiState.update { current ->
                    recompute(
                        current.copy(
                            submitting = false,
                            errorMessage = result.message,
                        ),
                    )
                }
            }
        }
    }

    /**
     * Saved-panel Done: clears the form for the next receipt,
     * rotates the idempotency key, and resets the prefill guard
     * (the still-selected customer's loaded total prefills the
     * amount again immediately).
     */
    fun onSavedDone() {
        if (_uiState.value.submitting) return
        if (_uiState.value.savedResult != null) {
            // The sole clear point: the save is committed AND acknowledged.
            savedStateHandle.remove<String>(RECEIPT_IDEMPOTENCY_KEY)
            currentIdempotencyKey = freshKey()
        }
        val state = _uiState.value
        val selectedId = state.selectedPartyId
        val outstanding = state.outstanding
        val prefill = if (
            selectedId != null && state.outstandingLoaded &&
            outstanding != null && outstanding.totalDebtPaise > 0L
        ) {
            plainRupees(outstanding.totalDebtPaise)
        } else {
            ""
        }
        if (selectedId != null && state.outstandingLoaded) {
            amountInitializedFor = selectedId
        } else {
            amountInitializedFor = null
        }
        _uiState.update { current ->
            recompute(
                current.copy(
                    savedResult = null,
                    errorMessage = null,
                    amountText = prefill,
                    note = "",
                    paymentMode = "Cash",
                    dateIso = todayProvider().toString(),
                ),
            )
        }
    }

    // ---------- derivation ----------

    /**
     * Recomputes amountError, dateError, the advisory preview, and canSave
     * from the current fields (web ReceiptForm canSave/preview
     * derivation, integer-paise exact - no web float tolerance).
     * The transaction recomputes authoritatively (spec Dv12).
     */
    private fun recompute(state: ReceivePaymentUiState): ReceivePaymentUiState {
        val total = if (state.outstandingLoaded) {
            state.outstanding?.totalDebtPaise ?: 0L
        } else {
            0L
        }
        val amountPaise = parseMoneyTextPaise(state.amountText)
        val amountError = if (
            state.outstandingLoaded && amountPaise != null && amountPaise > total
        ) {
            "Amount cannot exceed the outstanding debt of ${Money(total).formatInr()}."
        } else {
            null
        }
        val preview = if (
            state.outstandingLoaded && amountPaise != null &&
            amountPaise > 0L && amountPaise <= total
        ) {
            (allocateReceipt(debtItems(state.outstanding), amountPaise)
                as? ReceiptAllocationResult.Allocated)?.allocations.orEmpty()
        } else {
            emptyList()
        }
        val dateValid = isValidIsoDate(state.dateIso)
        val dateError = if (state.dateIso.isNotBlank() && !dateValid) {
            DATE_INVALID_MESSAGE
        } else {
            null
        }
        val canSave = !state.submitting &&
            state.savedResult == null &&
            state.selectedPartyId != null &&
            state.outstandingLoaded &&
            total > 0L &&
            amountPaise != null && amountPaise > 0L && amountPaise <= total &&
            dateValid
        return state.copy(
            amountError = amountError,
            dateError = dateError,
            allocationPreview = preview,
            canSave = canSave,
        )
    }

    /** Web matches: name/phone substring (case-insensitive), first 20 in repository order. */
    private fun filterCustomers(query: String): List<CustomerDebtSummary> {
        val term = query.trim().lowercase(Locale.ROOT)
        if (term.isEmpty()) return allCustomers.take(RECEIVE_CUSTOMER_LIMIT)
        return allCustomers.asSequence().filter { customer ->
            customer.name.lowercase(Locale.ROOT).contains(term) ||
                customer.phone?.lowercase(Locale.ROOT)?.contains(term) == true
        }.take(RECEIVE_CUSTOMER_LIMIT).toList()
    }

    private fun debtItems(outstanding: PartyOutstanding?): List<ReceiptDebtItem> {
        if (outstanding == null) return emptyList()
        val items = mutableListOf<ReceiptDebtItem>()
        if (outstanding.openingDuePaise > 0L) {
            items += ReceiptDebtItem(
                kind = DebtKind.OPENING,
                invoiceId = null,
                invoiceNo = null,
                dateIso = "",
                balancePaise = outstanding.openingDuePaise,
            )
        }
        outstanding.invoiceDues
            .filter { it.balancePaise > 0L }
            .forEach { due ->
                items += ReceiptDebtItem(
                    kind = DebtKind.INVOICE,
                    invoiceId = due.invoiceId,
                    invoiceNo = due.invoiceNo,
                    dateIso = due.dateIso,
                    balancePaise = due.balancePaise,
                )
            }
        return items
    }

    private fun isValidIsoDate(text: String): Boolean = try {
        LocalDate.parse(text, ISO_DATE_FORMATTER).toString() == text
    } catch (e: Exception) {
        false
    }

    /** Plain decimal rupees for the amount field (web total.toFixed(2) parity). */
    private fun plainRupees(paise: Long): String =
        Money(paise).formatInrPlain().replace(",", "")
}
