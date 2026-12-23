package com.shoppi.feature.purchaseorders.form

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.party.PartyResult
import com.shoppi.data.party.SupplierInput
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.purchase.PurchaseOrderCreateInput
import com.shoppi.data.purchase.PurchaseOrderHeaderInput
import com.shoppi.data.purchase.PurchaseOrderLineInput
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.purchase.PurchaseOrderResult
import com.shoppi.data.purchase.PurchaseOrderUpdateInput
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.shoppi.model.parseMoneyTextPaise
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderFormLine
import com.shoppi.model.purchase.PurchaseOrderFormState
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.addOrIncrementPurchaseOrderLine
import com.shoppi.model.purchase.emptyPurchaseOrderFormState
import com.shoppi.model.purchase.purchaseOrderToFormState
import com.shoppi.model.purchase.suggestedLowStockQuantityMilli
import com.shoppi.model.purchase.toCreatePurchaseOrderPayload
import com.shoppi.model.purchase.toUpdatePurchaseOrderPayload
import com.shoppi.model.purchase.validatePurchaseOrderForm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
import java.util.UUID

/** Form session mode (web `PurchaseOrderFormSheet` create vs edit). */
sealed interface FormMode {
    data object Create : FormMode
    data class Edit(val poId: String) : FormMode
}

/** Display snapshot for one form line (name/SKU/model as picked or seeded). */
data class ItemDisplay(
    val name: String,
    val sku: String?,
    val modelNo: String?,
)

/** One low-stock suggestion row (spec Dv10; web `LowStockSuggestions`). */
data class LowStockSuggestion(
    val itemId: String,
    val name: String,
    val sku: String,
    val stockMilli: Long,
    val reorderMilli: Long,
    val suggestedQuantityMilli: Long,
    val inPurchaseOrder: Boolean,
)

/**
 * Outcome of resolving a typed/scanned code against the catalog
 * (web `matchItemByCode`, `src/lib/item-code-match.ts`).
 */
sealed interface ExactResolution {
    data class Picked(val item: StockItemEntity) : ExactResolution
    data class Candidates(val items: List<StockItemEntity>) : ExactResolution
    data object None : ExactResolution
}

/** One-shot form events (parties VM `effects` precedent, typed). */
sealed interface PurchaseOrderFormEvent {
    data class Toast(val message: String) : PurchaseOrderFormEvent
    data class SupplierCreated(val name: String) : PurchaseOrderFormEvent

    /**
     * The form saved and should close. [poNumber] rides along so
     * the host can show the success toast after the sheet (and
     * its local snackbar) is gone; [created] picks the verb.
     */
    data class Close(
        val savedPoId: String?,
        val poNumber: String? = null,
        val created: Boolean = false,
    ) : PurchaseOrderFormEvent
}

/** Whole form-sheet state: the model form plus sheet-local derivations. */
data class PurchaseOrderFormUiState(
    val formState: PurchaseOrderFormState,
    val mode: FormMode,
    val saving: Boolean = false,
    val validationError: String? = null,
    val creatingSupplier: Boolean = false,
    val selectedSupplierName: String = "",
    val itemDisplays: Map<String, ItemDisplay> = emptyMap(),
    val lowStockSuggestions: List<LowStockSuggestion> = emptyList(),
    val existingPoNumber: String? = null,
    val existingStatus: PurchaseOrderStatus? = null,
)

private fun normalizeLookupCode(value: String?): String =
    value.orEmpty().trim().lowercase(Locale.ROOT)

/**
 * Exact-code resolution over [candidates]: barcode, then model
 * number, then SKU (web `item-code-match.ts:8,24-31`); the first
 * field with any hit wins across the whole list. One hit picks,
 * two or more stay candidates (input order), none (or a blank
 * code) is [ExactResolution.None].
 */
private fun resolveExactCodeAmong(
    code: String,
    candidates: List<StockItemEntity>,
): ExactResolution {
    val normalized = normalizeLookupCode(code)
    if (normalized.isEmpty()) return ExactResolution.None
    val fields: List<(StockItemEntity) -> String?> =
        listOf({ it.barcode }, { it.modelNo }, { it.sku })
    for (field in fields) {
        val matches = candidates.filter { normalizeLookupCode(field(it)) == normalized }
        if (matches.size == 1) return ExactResolution.Picked(matches[0])
        if (matches.size > 1) return ExactResolution.Candidates(matches)
    }
    return ExactResolution.None
}

/** Active supplier whose trimmed name equals [query] case-insensitively. */
internal fun findActiveExactSupplier(
    query: String,
    all: List<SupplierListItem>,
): SupplierListItem? {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return null
    val needle = trimmed.lowercase(Locale.ROOT)
    return all.firstOrNull {
        it.isActive && it.name.trim().lowercase(Locale.ROOT) == needle
    }
}

/** Inactive supplier whose trimmed name equals [query] case-insensitively. */
internal fun findInactiveExactSupplier(
    query: String,
    all: List<SupplierListItem>,
): SupplierListItem? {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return null
    val needle = trimmed.lowercase(Locale.ROOT)
    return all.firstOrNull {
        !it.isActive && it.name.trim().lowercase(Locale.ROOT) == needle
    }
}

private const val SAVE_FAILURE_FALLBACK = "Failed to save purchase order."

/**
 * Purchase-order create/edit form ViewModel (M16 Task 8, spec
 * Dv3/Dv4/Dv7/Dv8/Dv10 form portion; web parity
 * `PurchaseOrderFormSheet.tsx` + `PurchaseOrderSupplierCombobox.tsx`
 * + `PurchaseOrderItemPicker.tsx` + `LowStockSuggestions.tsx`).
 *
 * Ownership: ONE reusable instance per company+role owned by the
 * nav host (web keeps the sheet mounted and only toggles `open`).
 * [openCreate]/[openEdit] reseed state per session, exactly like
 * the web open effect. The create idempotency key is generated
 * once, kept across sessions and failures, and rotated only
 * after a successful create (web `PurchaseOrderFormSheet.tsx:
 * 60-62,103`) — an ambiguous submit retried from a reopened form
 * therefore replays instead of duplicating, at the cost of one
 * retained VM for the host lifetime (no per-open leak, Task 7
 * fix-round precedent). Edit mode exposes no key and sends none.
 *
 * The public constructor takes the concrete repositories; the
 * internal primary constructor takes seams (InvoiceEditorViewModel
 * / PurchaseOrderDetailViewModel precedent — the repositories are
 * concrete final classes, so JVM tests drive fakes through the
 * seams and the real transactions stay pinned in `:core:data`).
 *
 * Quantities/costs are held as milli/paise Longs in the model
 * state; the sheet's text fields convert through
 * [onQuantityTextChange]/[onUnitCostTextChange]: unparseable qty
 * text becomes the 0 sentinel (validation then reports "Quantity
 * must be greater than zero.") and unparseable cost text the -1
 * sentinel ("Unit cost cannot be negative."). Cost parsing uses
 * the house [parseMoneyTextPaise] grammar (sign/comma tolerant,
 * InvoiceEditor precedent) rather than raw `Money.fromRupees`,
 * which rejects both.
 */
class PurchaseOrderFormViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val createOrder: suspend (
        companyId: String,
        role: Role,
        input: PurchaseOrderCreateInput,
    ) -> PurchaseOrderResult,
    private val updateOrder: suspend (
        companyId: String,
        role: Role,
        input: PurchaseOrderUpdateInput,
    ) -> PurchaseOrderResult,
    private val observeSuppliersFlow: (companyId: String) -> Flow<List<SupplierListItem>>,
    private val createSupplier: suspend (
        companyId: String,
        role: Role,
        input: SupplierInput,
    ) -> PartyResult,
    private val supplierById: suspend (companyId: String, partyId: String) -> SupplierListItem?,
    private val loadPicker: suspend (String) -> suspend (String) -> List<StockItemEntity>,
    private val idempotencyKeyProvider: () -> String = { UUID.randomUUID().toString() },
    private val newLineIdProvider: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {

    constructor(
        purchaseOrderRepository: PurchaseOrderRepository,
        partyRepository: PartyRepository,
        catalogRepository: CatalogRepository,
        companyId: String,
        role: Role,
    ) : this(
        companyId = companyId,
        role = role,
        createOrder = purchaseOrderRepository::createPurchaseOrder,
        updateOrder = purchaseOrderRepository::updatePurchaseOrder,
        observeSuppliersFlow = partyRepository::observeSuppliers,
        createSupplier = partyRepository::createSupplier,
        supplierById = partyRepository::supplierById,
        loadPicker = catalogRepository::pickerSnapshot,
    )

    private var createKey: String = idempotencyKeyProvider()

    /**
     * The current create-session idempotency key; null in edit
     * mode (no key is ever sent on update).
     */
    val idempotencyKey: String?
        get() = if (_uiState.value.mode is FormMode.Create) createKey else null

    private val _uiState = MutableStateFlow(
        PurchaseOrderFormUiState(
            formState = emptyPurchaseOrderFormState(),
            mode = FormMode.Create,
        ),
    )

    /** Whole form state; see [PurchaseOrderFormUiState]. */
    val uiState: StateFlow<PurchaseOrderFormUiState> = _uiState.asStateFlow()

    private val _suppliers = MutableStateFlow<List<SupplierListItem>>(emptyList())

    /** All live suppliers (active flags intact) for the combobox. */
    val suppliers: StateFlow<List<SupplierListItem>> = _suppliers.asStateFlow()

    private val _events = MutableSharedFlow<PurchaseOrderFormEvent>(extraBufferCapacity = 16)

    /** One-shot toasts and the close signal for the hosting sheet/nav host. */
    val events: SharedFlow<PurchaseOrderFormEvent> = _events.asSharedFlow()

    /** Item entities seen via picker/low-stock fetches, by item id. */
    private val catalogById = mutableMapOf<String, StockItemEntity>()

    /** Supplier names fetched on demand (combobox create/select races). */
    private val fetchedSupplierNames = mutableMapOf<String, String>()

    private var lowStockJob: Job? = null
    private var supplierNameJob: Job? = null

    init {
        viewModelScope.launch {
            observeSuppliersFlow(companyId).collect { all ->
                _suppliers.value = all
                refreshSelectedSupplierName()
            }
        }
    }

    // ---------- session seeding ----------

    /** Start a fresh create session (web open effect: empty form). */
    fun openCreate() {
        resetPicker()
        _uiState.value = PurchaseOrderFormUiState(
            formState = emptyPurchaseOrderFormState(),
            mode = FormMode.Create,
        )
        refreshSelectedSupplierName()
    }

    /** Start an edit session seeded from the loaded [order]. */
    fun openEdit(order: PurchaseOrder) {
        resetPicker()
        fetchedSupplierNames[order.supplierId] = order.supplierName
        _uiState.value = PurchaseOrderFormUiState(
            formState = purchaseOrderToFormState(order),
            mode = FormMode.Edit(order.id),
            selectedSupplierName = resolveSupplierName(order.supplierId),
            itemDisplays = order.items.associate { item ->
                item.id to ItemDisplay(
                    name = item.itemName,
                    sku = item.sku,
                    modelNo = item.modelNo,
                )
            },
            existingPoNumber = order.poNumber,
            existingStatus = order.status,
        )
    }

    // ---------- header fields ----------

    /** Select [supplierId] ("" clears); refreshes low-stock suggestions. */
    fun onSupplierSelected(supplierId: String) {
        mutateForm { it.copy(supplierId = supplierId) }
        refreshSelectedSupplierName()
        val known = _suppliers.value.any { it.partyId == supplierId }
        if (supplierId.isNotBlank() && !known && supplierId !in fetchedSupplierNames) {
            supplierNameJob?.cancel()
            supplierNameJob = viewModelScope.launch {
                val fetched = try {
                    supplierById(companyId, supplierId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (fetched != null) {
                    fetchedSupplierNames[fetched.partyId] = fetched.name
                }
                if (_uiState.value.formState.supplierId == supplierId) {
                    refreshSelectedSupplierName()
                }
            }
        }
        refreshLowStock()
    }

    fun onExpectedDateChange(isoDate: String) {
        mutateForm { it.copy(expectedDeliveryDateIso = isoDate) }
    }

    fun onNotesChange(text: String) {
        mutateForm { it.copy(notes = text) }
    }

    // ---------- supplier combobox ----------

    /** Active suppliers whose name contains [query] (case-insensitive). */
    suspend fun searchSuppliers(query: String): List<SupplierListItem> {
        val trimmed = query.trim()
        return _suppliers.value.filter { candidate ->
            candidate.isActive &&
                (trimmed.isEmpty() || candidate.name.contains(trimmed, ignoreCase = true))
        }
    }

    /**
     * The inactive supplier exactly named by [query] (trimmed,
     * case-insensitive): the combobox shows the inactive hint and
     * suppresses inline create for it (web
     * `PurchaseOrderSupplierCombobox.tsx:64-70,170-174`).
     */
    fun inactiveExactMatch(query: String, all: List<SupplierListItem>): SupplierListItem? =
        findInactiveExactSupplier(query, all)

    /**
     * Inline-create a supplier named [name] (name-only input; the
     * SUPPLIERS gate lives inside `PartyRepository.createSupplier`).
     * Success selects the new supplier and emits [PurchaseOrderFormEvent.SupplierCreated];
     * failure toasts the repository message and keeps the selection.
     */
    suspend fun createSupplierFromCombobox(name: String): PartyResult {
        val trimmed = name.trim()
        _uiState.update { it.copy(creatingSupplier = true) }
        val result = try {
            createSupplier(companyId, role, SupplierInput(name = trimmed))
        } catch (e: CancellationException) {
            _uiState.update { it.copy(creatingSupplier = false) }
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(creatingSupplier = false) }
            _events.tryEmit(
                PurchaseOrderFormEvent.Toast(e.message ?: "Failed to create supplier."),
            )
            return PartyResult.Failure(
                reason = PartyFailure.VALIDATION,
                message = e.message ?: "Failed to create supplier.",
            )
        }
        _uiState.update { it.copy(creatingSupplier = false) }
        when (result) {
            is PartyResult.Success -> {
                val fetched = try {
                    supplierById(companyId, result.partyId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val displayName = fetched?.name ?: trimmed
                if (fetched != null) {
                    fetchedSupplierNames[fetched.partyId] = fetched.name
                }
                onSupplierSelected(result.partyId)
                _events.tryEmit(PurchaseOrderFormEvent.SupplierCreated(displayName))
            }
            is PartyResult.Failure -> {
                _events.tryEmit(PurchaseOrderFormEvent.Toast(result.message))
            }
        }
        return result
    }

    // ---------- item picker ----------

    private class PickerSession {
        val lock = Mutex()
        var search: (suspend (String) -> List<StockItemEntity>)? = null
    }

    private var picker = PickerSession()

    private fun resetPicker() {
        lowStockJob?.cancel()
        catalogById.clear()
        picker = PickerSession()
    }

    private suspend fun lookup(query: String = ""): List<StockItemEntity> {
        val session = picker
        val search = session.lock.withLock {
            session.search ?: loadPicker(companyId).also { session.search = it }
        }
        val results = search(query)
        if (session !== picker) throw CancellationException("PO form closed")
        return results
    }

    /** Picker search: visible items for [query], capped at the web's top 8. */
    suspend fun searchItems(query: String): List<StockItemEntity> {
        val results = lookup(query).take(8)
        mergeCatalog(results)
        return results
    }

    /**
     * Pure exact-code resolution over [candidates] (barcode ->
     * model -> SKU; see [ExactResolution]).
     */
    fun resolveExactCode(code: String, candidates: List<StockItemEntity>): ExactResolution =
        resolveExactCodeAmong(code, candidates)

    /**
     * Resolve a typed code against the full visible catalog (the
     * web picker resolves over its whole `items` list, not the
     * top-8 search slice).
     */
    suspend fun resolveTypedCode(code: String): ExactResolution {
        val all = lookup()
        mergeCatalog(all)
        return resolveExactCodeAmong(code, all)
    }

    // ---------- lines ----------

    /**
     * Add-or-increment [item] (default one unit): an existing line
     * keeps its id/persisted flag/unit cost; a new line is priced
     * at the item's cost and carries a VM-generated id (model
     * `addOrIncrementPurchaseOrderLine`).
     */
    fun onAddItem(item: StockItemEntity, quantityMilli: Long = 1_000L) {
        mergeCatalog(listOf(item))
        val newLineId = newLineIdProvider()
        mutateForm { state ->
            state.copy(
                lines = addOrIncrementPurchaseOrderLine(
                    lines = state.lines,
                    itemId = item.id,
                    itemCostPricePaise = item.costPricePaise,
                    newLineId = newLineId,
                    quantityMilli = quantityMilli,
                ),
            )
        }
        val lineId = _uiState.value.formState.lines
            .firstOrNull { it.itemId == item.id }?.id ?: return
        _uiState.update { state ->
            state.copy(
                itemDisplays = state.itemDisplays + (
                    lineId to ItemDisplay(
                        name = item.name,
                        sku = item.sku,
                        modelNo = item.modelNo,
                    )
                    ),
            )
        }
        refreshLowStock()
    }

    /** Add-or-increment a low-stock suggestion at its suggested quantity. */
    fun onAddLowStockItem(itemId: String, quantityMilli: Long) {
        val cached = catalogById[itemId]
        if (cached != null) {
            onAddItem(cached, quantityMilli)
            return
        }
        viewModelScope.launch {
            val fresh = try {
                lookup()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            mergeCatalog(fresh)
            val entity = catalogById[itemId] ?: return@launch
            onAddItem(entity, quantityMilli)
        }
    }

    /** Qty text adapter: unparseable (or negative/>3dp) becomes the 0 sentinel. */
    fun onQuantityTextChange(lineId: String, text: String) {
        val milli = Quantity.parse(text.trim())?.milli ?: 0L
        mutateLines { lines ->
            lines.map { line ->
                if (line.id == lineId) line.copy(quantityOrderedMilli = milli) else line
            }
        }
    }

    /** Cost text adapter: unparseable becomes the -1 sentinel. */
    fun onUnitCostTextChange(lineId: String, text: String) {
        val paise = parseMoneyTextPaise(text) ?: -1L
        mutateLines { lines ->
            lines.map { line ->
                if (line.id == lineId) line.copy(unitCostPaise = paise) else line
            }
        }
    }

    fun onRemoveLine(lineId: String) {
        mutateLines { lines -> lines.filter { it.id != lineId } }
        _uiState.update { state ->
            state.copy(itemDisplays = state.itemDisplays - lineId)
        }
        refreshLowStock()
    }

    // ---------- low stock ----------

    /**
     * Visible-universe rows for [supplierId] at or below reorder,
     * in catalog order, with the model suggested quantity and the
     * in-PO flag against [lineItemIds] (web `LowStockSuggestions`).
     */
    suspend fun lowStockSuggestions(
        supplierId: String,
        lineItemIds: Set<String>,
    ): List<LowStockSuggestion> {
        if (supplierId.isBlank()) return emptyList()
        val all = lookup()
        mergeCatalog(all)
        return all
            .filter { it.supplierId == supplierId && it.currentStockMilli <= it.reorderPointMilli }
            .map { item ->
                LowStockSuggestion(
                    itemId = item.id,
                    name = item.name,
                    sku = item.sku,
                    stockMilli = item.currentStockMilli,
                    reorderMilli = item.reorderPointMilli,
                    suggestedQuantityMilli = suggestedLowStockQuantityMilli(
                        stockMilli = item.currentStockMilli,
                        reorderMilli = item.reorderPointMilli,
                    ),
                    inPurchaseOrder = item.id in lineItemIds,
                )
            }
    }

    private fun refreshLowStock() {
        lowStockJob?.cancel()
        val state = _uiState.value
        if (state.mode !is FormMode.Create) {
            // Edit mode never shows the block (web renders it for
            // create only); the suspend computation above stays
            // available to direct callers/tests.
            _uiState.update { it.copy(lowStockSuggestions = emptyList()) }
            return
        }
        val supplierId = state.formState.supplierId
        val lineItemIds = state.formState.lines.map { it.itemId }.toSet()
        lowStockJob = viewModelScope.launch {
            val suggestions = try {
                lowStockSuggestions(supplierId, lineItemIds)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val current = _uiState.value
            if (current.mode is FormMode.Create &&
                current.formState.supplierId == supplierId &&
                current.formState.lines.map { it.itemId }.toSet() == lineItemIds
            ) {
                _uiState.update { it.copy(lowStockSuggestions = suggestions) }
            }
        }
    }

    // ---------- submit ----------

    /**
     * Validate (model) -> inline error + toast with the verbatim
     * message, or run the repository write. Created: rotate the
     * key, toast `"{poNumber} created"`, close. Updated: toast
     * `"{poNumber} updated"`, close. Failure: error toast, form
     * stays, key retained (web `PurchaseOrderFormSheet.tsx:91-110`).
     */
    fun submit() {
        val state = _uiState.value
        if (state.saving) return
        val validationError = validatePurchaseOrderForm(state.formState)
        if (validationError != null) {
            _uiState.update { it.copy(validationError = validationError) }
            _events.tryEmit(PurchaseOrderFormEvent.Toast(validationError))
            return
        }
        _uiState.update { it.copy(saving = true, validationError = null) }
        viewModelScope.launch {
            val result: PurchaseOrderResult = try {
                when (val mode = _uiState.value.mode) {
                    is FormMode.Create -> {
                        val (header, lines) = toCreatePurchaseOrderPayload(
                            _uiState.value.formState,
                        )
                        createOrder(
                            companyId,
                            role,
                            PurchaseOrderCreateInput(
                                order = header.toInput(),
                                lines = lines.map { it.toInput() },
                                idempotencyKey = createKey,
                            ),
                        )
                    }
                    is FormMode.Edit -> {
                        val (header, lines) = toUpdatePurchaseOrderPayload(
                            _uiState.value.formState,
                        )
                        updateOrder(
                            companyId,
                            role,
                            PurchaseOrderUpdateInput(
                                poId = mode.poId,
                                order = header.toInput(),
                                lines = lines.map { it.toInput() },
                            ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(saving = false) }
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(saving = false) }
                _events.tryEmit(
                    PurchaseOrderFormEvent.Toast(e.message ?: SAVE_FAILURE_FALLBACK),
                )
                return@launch
            }
            when (result) {
                is PurchaseOrderResult.Created -> {
                    createKey = idempotencyKeyProvider()
                    _uiState.update { it.copy(saving = false) }
                    _events.tryEmit(
                        PurchaseOrderFormEvent.Toast(result.poNumber + " created"),
                    )
                    _events.tryEmit(
                        PurchaseOrderFormEvent.Close(
                            savedPoId = result.poId,
                            poNumber = result.poNumber,
                            created = true,
                        ),
                    )
                }
                is PurchaseOrderResult.Updated -> {
                    _uiState.update { it.copy(saving = false) }
                    _events.tryEmit(
                        PurchaseOrderFormEvent.Toast(result.poNumber + " updated"),
                    )
                    _events.tryEmit(
                        PurchaseOrderFormEvent.Close(
                            savedPoId = result.poId,
                            poNumber = result.poNumber,
                            created = false,
                        ),
                    )
                }
                is PurchaseOrderResult.Failure -> {
                    _uiState.update { it.copy(saving = false) }
                    _events.tryEmit(PurchaseOrderFormEvent.Toast(result.message))
                }
                else -> {
                    _uiState.update { it.copy(saving = false) }
                    _events.tryEmit(PurchaseOrderFormEvent.Toast(SAVE_FAILURE_FALLBACK))
                }
            }
        }
    }

    // ---------- internals ----------

    private fun mutateForm(transform: (PurchaseOrderFormState) -> PurchaseOrderFormState) {
        _uiState.update { state -> state.copy(formState = transform(state.formState)) }
    }

    private fun mutateLines(
        transform: (List<PurchaseOrderFormLine>) -> List<PurchaseOrderFormLine>,
    ) {
        mutateForm { state -> state.copy(lines = transform(state.lines)) }
    }

    private fun mergeCatalog(items: List<StockItemEntity>) {
        items.forEach { catalogById[it.id] = it }
    }

    private fun resolveSupplierName(supplierId: String): String {
        if (supplierId.isBlank()) return ""
        return _suppliers.value.firstOrNull { it.partyId == supplierId }?.name
            ?: fetchedSupplierNames[supplierId]
            ?: ""
    }

    private fun refreshSelectedSupplierName() {
        val supplierId = _uiState.value.formState.supplierId
        _uiState.update { state ->
            if (state.formState.supplierId == supplierId) {
                state.copy(selectedSupplierName = resolveSupplierName(supplierId))
            } else {
                state
            }
        }
    }
}

private fun com.shoppi.model.purchase.PurchaseOrderHeaderPayload.toInput() =
    PurchaseOrderHeaderInput(
        supplierId = supplierId,
        expectedDeliveryDateIso = expectedDeliveryDateIso,
        notes = notes,
    )

private fun com.shoppi.model.purchase.PurchaseOrderLinePayload.toInput() =
    PurchaseOrderLineInput(
        id = id,
        itemId = itemId,
        quantityOrderedMilli = quantityOrderedMilli,
        unitCostPaise = unitCostPaise,
    )
