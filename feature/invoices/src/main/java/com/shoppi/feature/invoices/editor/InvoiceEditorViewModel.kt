package com.shoppi.feature.invoices.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceErrorCode
import com.shoppi.data.invoice.InvoiceLineInput
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.invoice.InvoiceResult
import com.shoppi.data.invoice.InvoiceSaveInput
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.CustomerDirectoryRow
import com.shoppi.data.party.PartyRepository
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.Money
import com.shoppi.model.parseMoneyTextPaise
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.formatDuplicateSerialsMessage
import com.shoppi.model.formatNegativeStockWarning
import com.shoppi.model.formatSavedInvoiceMessage
import com.shoppi.model.gst.GstRate
import com.shoppi.model.gst.IndianStates
import com.shoppi.model.gst.InvoiceDate
import com.shoppi.model.gst.InvoiceDateError
import com.shoppi.model.gst.InvoiceDateResult
import com.shoppi.model.gst.InvoiceTaxPolicy
import com.shoppi.model.gst.InvoiceTaxPolicyInput
import com.shoppi.model.gst.TaxContextInput
import com.shoppi.model.gst.TaxLineInput
import com.shoppi.model.gst.buildRateSummary
import com.shoppi.model.gst.buyerGstinBlocksSave
import com.shoppi.model.gst.computeLineTax
import com.shoppi.model.gst.invoiceTaxPolicyFromStates
import com.shoppi.model.gst.nextPlaceOfSupply
import com.shoppi.model.gst.numberToWordsInr
import com.shoppi.model.gst.resolveInvoiceStates
import com.shoppi.model.gst.resolveTaxContext
import com.shoppi.model.gst.sumProcessedTax
import com.shoppi.model.numbering.isValidInvoiceNo
import com.shoppi.model.search.ItemCodeMatch
import com.shoppi.model.search.MAX_SERIAL_LENGTH
import com.shoppi.model.search.ItemLookupIndex
import com.shoppi.model.search.matchItemByCode
import com.shoppi.model.search.nextHsnAfterService
import com.shoppi.model.search.nextHsnForService
import com.shoppi.model.search.normalizeSerial
import com.shoppi.model.search.normalizeSerials
import com.shoppi.model.search.parseServiceValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

private const val AUTOSAVE_DEBOUNCE_MS = 500L
private const val MAX_SERVICE_NOTE_LENGTH = 500
private const val DROPDOWN_SUGGESTION_LIMIT = 15
private const val SAVE_ERROR_MESSAGE = "Could not save invoice. Please try again."
private const val INVALID_ITEM_MESSAGE = "Please ensure all items have a description and valid price."
private const val GSTIN_FORMAT_WARNING_MESSAGE =
    "The buyer’s GSTIN does not look like a valid 15-character GSTIN, so it will be ignored for tax. Correct the GSTIN if it is wrong."
private const val GSTIN_ERROR_MESSAGE =
    "The buyer’s GSTIN does not resolve to a GST state. Correct the GSTIN, enter the buyer state, or clear the GSTIN before saving."
private const val GSTIN_UNRESOLVED_WARNING_MESSAGE =
    "The buyer’s GSTIN does not resolve to a GST state, so it will be ignored for tax. Correct the GSTIN if it is wrong."

private val GSTIN_FORMAT_PATTERN = Regex("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$")

/** Catalog row -> editor fill projection. GST bp convert to the raw percent (1800bp -> 18, 1500bp -> 15). */
fun StockItemEntity.toCatalogItemSummary(): CatalogItemSummary = CatalogItemSummary(
    id = id,
    name = name,
    modelNo = modelNo,
    sku = sku,
    barcode = barcode,
    sellingPricePaise = sellingPricePaise,
    costPricePaise = costPricePaise,
    hsnSac = hsnSac,
    gstRatePercent = (gstRateBp / 100).toInt(),
    unit = unit,
    isStockTracked = isStockTracked,
    isArchived = status == "archived",
)

private enum class FillMode { OVERWRITE_RATE, PRESERVE_RATE }

/**
 * Outcome of applying model text to a line (spec section 5.2, B2):
 * the serial-scan session reports it inline while staying open;
 * the typed model path discards it. The underlying fill / unlink /
 * ambiguity behavior is unchanged — this only names what the
 * existing logic already did. Blank, unknown, service-line, and
 * missing-line applies all report [NoMatch].
 */
sealed interface ModelApplyOutcome {
    data class Filled(val itemName: String) : ModelApplyOutcome
    data object NoMatch : ModelApplyOutcome
    data object Multiple : ModelApplyOutcome
}

/**
 * Invoice editor ViewModel (M11 Task 7, spec section 12.2).
 *
 * The public constructor takes the app-graph repositories plus the
 * session company/role and the seller tax context (state code /
 * name / GSTIN from the company row — the NavHost resolves it from
 * CompanySettingsRepository.observeCompany; blank seller state
 * correctly blocks save with the web seller-state message). The
 * internal primary constructor takes seams, mirroring
 * CustomersViewModel: tests drive fakes, production delegates.
 * [resumeDraftJson] restores an autosaved payload (including its
 * idempotency key) on construction; [restoreDraft] does the same
 * for a ViewModel created first and handed the draft afterwards.
 *
 * Fill matrix (web InvoiceLineItems.tsx / model-match.ts, spec
 * Dv7): dropdown pick and code entry overwrite the rate with the
 * stored price (selling > 0, else cost > 0, else 0); autolink
 * (exact unique name/model) and ambiguity-picker picks preserve a
 * typed rate > 0 and otherwise fall back to the stored chain.
 * Coding a line key fills that line; a null key appends a new
 * line. Service detection is commit-on-blur only.
 *
 * Validation: hard errors mirror web validateInvoiceDraft
 * messages (date/buyer/tax-state/discount/GST slab/qty/serials)
 * plus the web save guard for description/rate and the
 * repository's unit/note rules. The buyer GSTIN is warning-only
 * (format/checksum state) when the buyer/place state resolves on
 * its own; when an unresolved GSTIN is the sole state source it
 * hard-blocks via buyerGstinBlocksSave with the web message
 * (fix round 1, web parity ruling).
 * Field-error keys: "date", "buyer", "taxState", "invoiceNo",
 * "paymentTerms", "amountPaid", "creditSale", "lines", and
 * per-line "lines.<lineKey>.description" / ".quantity" / ".rate"
 * / ".gstRate" / ".discount" / ".serials" / ".unit" / ".serviceNote".
 *
 * Autosave: every mutation debounces 500ms into upsertDraft with
 * the stable per-session idempotency key; save() flushes a
 * pending autosave first so the save transaction can delete the
 * draft row it just wrote. Repository storage exceptions never
 * crash the editor (parties precedent).
 */
class InvoiceEditorViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val saveInvoice: suspend (companyId: String, role: Role, input: InvoiceSaveInput) -> InvoiceResult,
    private val upsertDraft: suspend (companyId: String, idempotencyKey: String, payloadJson: String) -> String,
    private val rotateDraft: suspend (companyId: String, newIdempotencyKey: String, payloadJson: String) -> String,
    private val deleteDraft: suspend (companyId: String) -> Unit,
    private val catalogItems: suspend (companyId: String, rawSearch: String) -> List<CatalogItemSummary>,
    private val searchCustomers: suspend (companyId: String, query: String) -> List<CustomerDirectoryRow>,
    private var sellerStateCode: String = "",
    private var sellerState: String = "",
    private var sellerGstin: String = "",
    private val todayProvider: () -> LocalDate = { LocalDate.now() },
    private val idempotencyKeyProvider: () -> String = { UUID.randomUUID().toString() },
    resumeDraftJson: String? = null,
    private val indexDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(
        invoiceRepository: InvoiceRepository,
        catalogRepository: CatalogRepository,
        partyRepository: PartyRepository,
        companyId: String,
        role: Role,
        sellerStateCode: String = "",
        sellerState: String = "",
        sellerGstin: String = "",
        resumeDraftJson: String? = null,
    ) : this(
        companyId = companyId,
        role = role,
        saveInvoice = invoiceRepository::saveInvoice,
        upsertDraft = invoiceRepository::upsertDraft,
        rotateDraft = invoiceRepository::rotateDraftKey,
        deleteDraft = invoiceRepository::deleteDraft,
        catalogItems = { cid, query ->
            catalogRepository.visibleItems(cid, query, CatalogFilters(), CatalogSort())
                .map { it.toCatalogItemSummary() }
        },
        searchCustomers = partyRepository::searchCustomersForInvoice,
        sellerStateCode = sellerStateCode,
        sellerState = sellerState,
        sellerGstin = sellerGstin,
        resumeDraftJson = resumeDraftJson,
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

    private data class PriceInputs(val quantity: String, val rate: String, val discount: String, val gst: Int)
    private data class TotalInputs(
        val context: TaxContextInput,
        val prices: List<PriceInputs>,
        val paidNow: String?,
    )
    private var lastTotals: Pair<TotalInputs, InvoiceTotalsPreview>? = null

    private val _uiState = MutableStateFlow(
        recompute(
            sanitizeRestoredDraft(
                InvoiceDraftSerializer.deserialize(resumeDraftJson ?: "") ?: freshState(),
            ),
        ),
    )
    val uiState: StateFlow<InvoiceEditorUiState> = _uiState.asStateFlow()

    private var lineCounter: Int = _uiState.value.lines.mapNotNull { lineKeyNumber(it.key) }.maxOrNull() ?: 1

    private var catalogCache: List<CatalogItemSummary> = emptyList()
    private var lookup = ItemLookupIndex(catalogCache)
    private var catalogGeneration = 0L
    private var catalogLoaded: Boolean = false

    private var saving: Boolean = false
    private var autosaveJob: Job? = null
    private var autosavePending: Boolean = false
    private var customerSearchJob: Job? = null

    // C6: one gate serialises every draft write (autosave, flush, rotate,
    // delete, save) so a stale debounce cannot resurrect a draft after a
    // save/discard. A generation counter lets a flush skip a snapshot that
    // was superseded by a newer local edit while it waited on the gate.
    private val draftMutex = Mutex()
    private var draftGeneration: Int = 0
    /** True once the user has edited this VM; blocks a late draft restore from clobbering. */
    private var hasLocalEdits: Boolean = false

    init {
        _uiState.value.idempotencyKey.takeIf { it.isNotBlank() }?.let { usedIdempotencyKeys += it }
        viewModelScope.launch {
            loadCatalog()
        }
        val resumed = _uiState.value
        if (resumed.buyerName.isNotBlank() && resumed.selectedPartyId == null) {
            launchCustomerSearch(resumed.buyerName)
        }
    }

    // ---------- header ----------

    fun onHeaderChange(
        invoiceNoText: String? = null,
        invoiceDateText: String? = null,
        paymentTerms: String? = null,
    ) {
        mutate { state ->
            state.copy(
                invoiceNoText = invoiceNoText ?: state.invoiceNoText,
                invoiceDateText = invoiceDateText ?: state.invoiceDateText,
                paymentTerms = paymentTerms ?: state.paymentTerms,
            )
        }
    }

    fun onInvoiceNoChange(text: String) = onHeaderChange(invoiceNoText = text)

    fun onInvoiceDateChange(text: String) = onHeaderChange(invoiceDateText = text)

    fun onPaymentTermsChange(terms: String) = onHeaderChange(paymentTerms = terms)

    // ---------- buyer / combobox ----------

    fun onBuyerNameChange(text: String) {
        val keepsSelection = _uiState.value.selectedCustomerName != null &&
            text == _uiState.value.selectedCustomerName
        mutate { state ->
            state.copy(
                buyerName = text,
                selectedPartyId = if (keepsSelection) state.selectedPartyId else null,
                selectedCustomerName = if (keepsSelection) state.selectedCustomerName else null,
                customerSuggestions = if (keepsSelection) emptyList() else state.customerSuggestions,
                similarCustomer = if (keepsSelection) null else state.similarCustomer,
            )
        }
        if (keepsSelection || text.isBlank()) {
            if (text.isBlank()) {
                mutate(schedule = false) { it.copy(customerSuggestions = emptyList(), similarCustomer = null) }
            }
            customerSearchJob?.cancel()
            customerSearchJob = null
        } else {
            launchCustomerSearch(text)
        }
    }

    fun onBuyerFieldChange(
        phone: String? = null,
        address: String? = null,
        gstin: String? = null,
        stateName: String? = null,
        stateCode: String? = null,
    ) {
        mutate { state ->
            var buyerName2 = state.buyerStateName
            var buyerCode2 = state.buyerStateCode
            if (stateCode != null) {
                buyerCode2 = stateCode.trim()
                IndianStates.stateForCode(buyerCode2)?.let { buyerName2 = it.name }
            }
            if (stateName != null) {
                buyerName2 = stateName
                if (stateCode == null) {
                    // Free text is the name's source of truth: a partial or
                    // blank edit must never keep a stale, now-wrong code.
                    buyerCode2 = IndianStates.codeForState(stateName).orEmpty()
                }
            }
            var posName = state.placeOfSupplyName
            var posCode = state.placeOfSupplyCode
            if (!state.placeOfSupplyTouched && (stateCode != null || stateName != null)) {
                // nextPlaceOfSupply keeps the current POS code when the next
                // buyer code is unresolved (GstContext): preview-only, while
                // validate() blocks save on an unresolved buyer/POS state.
                val nextCode = nextPlaceOfSupply(
                    currentPlaceOfSupplyCode = state.placeOfSupplyCode,
                    previousBuyerStateCode = state.buyerStateCode,
                    nextBuyerStateCode = buyerCode2,
                    placeOfSupplyTouched = false,
                )
                IndianStates.stateForCode(nextCode)?.let {
                    posCode = it.code
                    posName = it.name
                }
            }
            state.copy(
                buyerPhone = phone ?: state.buyerPhone,
                buyerAddress = address ?: state.buyerAddress,
                buyerGstin = gstin ?: state.buyerGstin,
                buyerStateName = buyerName2,
                buyerStateCode = buyerCode2,
                placeOfSupplyName = posName,
                placeOfSupplyCode = posCode,
            )
        }
    }

    fun onCustomerSelected(summary: CustomerDebtSummary) {
        mutate { state ->
            val resolved = IndianStates.stateForCode(summary.stateCode.orEmpty())
                ?: IndianStates.codeForState(summary.state.orEmpty())?.let { IndianStates.stateForCode(it) }
            val seller = IndianStates.stateForCode(sellerStateCode)
                ?: IndianStates.codeForState(sellerState)?.let { IndianStates.stateForCode(it) }
            val effective = resolved ?: seller
            val hasStoredState = !summary.stateCode.isNullOrBlank() || !summary.state.isNullOrBlank()
            val warning = if (hasStoredState && resolved == null) {
                "This customer's saved state is not a GST state. Using " +
                    (effective?.name ?: sellerState.ifBlank { "your store's state" }) +
                    " for this invoice; update the customer to fix it."
            } else {
                null
            }
            val phone = summary.phone?.trim().orEmpty()
            state.copy(
                buyerName = summary.name,
                selectedPartyId = summary.partyId,
                selectedCustomerName = summary.name,
                buyerPhone = if (phone == "+91-" || phone == "+91") "" else phone,
                buyerAddress = summary.address.orEmpty(),
                buyerGstin = summary.gstin.orEmpty(),
                buyerStateName = effective?.name ?: "",
                buyerStateCode = effective?.code ?: "",
                placeOfSupplyName = if (state.placeOfSupplyTouched) state.placeOfSupplyName else (effective?.name ?: state.placeOfSupplyName),
                placeOfSupplyCode = if (state.placeOfSupplyTouched) state.placeOfSupplyCode else (effective?.code ?: state.placeOfSupplyCode),
                customerStateWarning = warning,
                customerSuggestions = emptyList(),
                similarCustomer = null,
            )
        }
    }

    fun onPlaceOfSupplyTouched() {
        mutate { it.copy(placeOfSupplyTouched = true) }
    }

    fun onPlaceOfSupplyChange(placeOfSupplyName: String? = null, placeOfSupplyCode: String? = null) {
        mutate { state ->
            var name = state.placeOfSupplyName
            var code = state.placeOfSupplyCode
            if (placeOfSupplyCode != null) {
                code = placeOfSupplyCode.trim()
                IndianStates.stateForCode(code)?.let { name = it.name }
            }
            if (placeOfSupplyName != null) {
                name = placeOfSupplyName
                if (placeOfSupplyCode == null) {
                    // Same rule as the buyer state: unresolved text clears the
                    // code so the persisted name/code pair stays consistent.
                    code = IndianStates.codeForState(placeOfSupplyName).orEmpty()
                }
            }
            state.copy(placeOfSupplyName = name, placeOfSupplyCode = code, placeOfSupplyTouched = true)
        }
    }

    // ---------- lines: add/remove/autolink ----------

    fun onAddLine() {
        val key = nextLineKey()
        mutate { it.copy(lines = it.lines + InvoiceDraftLine.blank(key)) }
    }

    fun onRemoveLine(lineKey: String) {
        mutate { state ->
            state.copy(
                lines = state.lines.filter { it.key != lineKey },
                ambiguityCandidates = state.ambiguityCandidates - lineKey,
                dropdownSuggestions = state.dropdownSuggestions - lineKey,
            )
        }
    }

    fun onLineDescriptionChange(lineKey: String, text: String) {
        val line = _uiState.value.lines.firstOrNull { it.key == lineKey } ?: return
        if (line.isService) {
            mutate { updateLine(it, lineKey) { l -> l.copy(description = text) } }
            return
        }
        val matches = lookup.byName(text)
        mutate { state ->
            val current = state.lines.firstOrNull { it.key == lineKey } ?: return@mutate state
            val updated: InvoiceDraftLine
            val ambiguity = state.ambiguityCandidates.toMutableMap()
            if (matches.size == 1) {
                updated = applyFill(current, matches[0], FillMode.PRESERVE_RATE)
                ambiguity.remove(lineKey)
            } else {
                updated = current.copy(
                    description = text,
                    itemId = if (wasLinked(current)) null else current.itemId,
                    isStockTracked = if (wasLinked(current)) false else current.isStockTracked,
                    hsnSac = if (wasLinked(current)) "" else current.hsnSac,
                )
                if (matches.size > 1) ambiguity[lineKey] = matches else ambiguity.remove(lineKey)
            }
            state.copy(
                lines = state.lines.map { if (it.key == lineKey) updated else it },
                ambiguityCandidates = ambiguity,
                dropdownSuggestions = state.dropdownSuggestions +
                    (lineKey to dropdownSuggestionsFor(text)),
            )
        }
    }

    fun onLineModelChange(lineKey: String, text: String): ModelApplyOutcome {
        val line = _uiState.value.lines.firstOrNull { it.key == lineKey }
            ?: return ModelApplyOutcome.NoMatch
        if (line.isService) {
            mutate { updateLine(it, lineKey) { l -> l.copy(modelNo = text) } }
            return ModelApplyOutcome.NoMatch
        }
        if (text.isBlank()) {
            mutate { updateLine(it, lineKey) { l -> l.copy(modelNo = text) } }
            return ModelApplyOutcome.NoMatch
        }
        val matches = lookup.byModel(text)
        mutate { state ->
            val current = state.lines.firstOrNull { it.key == lineKey } ?: return@mutate state
            val updated: InvoiceDraftLine
            val ambiguity = state.ambiguityCandidates.toMutableMap()
            if (matches.size == 1) {
                updated = applyFill(current, matches[0], FillMode.PRESERVE_RATE)
                ambiguity.remove(lineKey)
            } else {
                updated = current.copy(
                    modelNo = text,
                    itemId = if (wasLinked(current)) null else current.itemId,
                    isStockTracked = if (wasLinked(current)) false else current.isStockTracked,
                    hsnSac = if (wasLinked(current)) "" else current.hsnSac,
                )
                if (matches.size > 1) ambiguity[lineKey] = matches else ambiguity.remove(lineKey)
            }
            state.copy(
                lines = state.lines.map { if (it.key == lineKey) updated else it },
                ambiguityCandidates = ambiguity,
                dropdownSuggestions = if (matches.size == 1) state.dropdownSuggestions - lineKey
                    else state.dropdownSuggestions,
            )
        }
        return when {
            matches.size == 1 -> ModelApplyOutcome.Filled(matches[0].name)
            matches.size > 1 -> ModelApplyOutcome.Multiple
            else -> ModelApplyOutcome.NoMatch
        }
    }

    fun onLineFieldChange(
        lineKey: String,
        description: String? = null,
        modelNo: String? = null,
        hsnSac: String? = null,
        quantityText: String? = null,
        unit: String? = null,
        rateText: String? = null,
        gstRatePercent: Int? = null,
        discountPercentText: String? = null,
        serviceNote: String? = null,
        isStockTracked: Boolean? = null,
        isService: Boolean? = null,
    ) {
        if (description != null) onLineDescriptionChange(lineKey, description)
        if (modelNo != null) onLineModelChange(lineKey, modelNo)
        if (hsnSac == null && quantityText == null && unit == null && rateText == null &&
            gstRatePercent == null && discountPercentText == null && serviceNote == null &&
            isStockTracked == null && isService == null
        ) {
            return
        }
        mutate { state ->
            updateLine(state, lineKey) { line ->
                var qty = line.quantityText
                if (quantityText != null) {
                    val parsed = quantityText.toIntOrNull()
                    qty = if (parsed != null && parsed < line.serials.size) {
                        line.serials.size.toString()
                    } else {
                        quantityText
                    }
                }
                line.copy(
                    hsnSac = hsnSac ?: line.hsnSac,
                    quantityText = qty,
                    unit = unit ?: line.unit,
                    rateText = rateText ?: line.rateText,
                    gstRatePercent = gstRatePercent ?: line.gstRatePercent,
                    discountPercentText = discountPercentText ?: line.discountPercentText,
                    serviceNote = serviceNote ?: line.serviceNote,
                    isStockTracked = isStockTracked ?: line.isStockTracked,
                    isService = isService ?: line.isService,
                )
            }
        }
    }

    fun onLineBlur(lineKey: String) {
        val line = _uiState.value.lines.firstOrNull { it.key == lineKey } ?: return
        val parsed = parseServiceValue(line.description, line.modelNo)
        if (parsed.isService) {
            mutate { state ->
                val updated = updateLine(state, lineKey) { l ->
                    l.copy(
                        description = "Service",
                        modelNo = "",
                        serials = emptyList(),
                        itemId = null,
                        isStockTracked = false,
                        hsnSac = nextHsnForService(l.hsnSac),
                        serviceNote = l.serviceNote.trim().ifEmpty { parsed.detail },
                        isService = true,
                    )
                }
                updated.copy(
                    ambiguityCandidates = updated.ambiguityCandidates - lineKey,
                    dropdownSuggestions = updated.dropdownSuggestions - lineKey,
                )
            }
        } else if (line.isService) {
            mutate { state ->
                updateLine(state, lineKey) { l ->
                    l.copy(isService = false, hsnSac = nextHsnAfterService(l.hsnSac))
                }
            }
            val after = _uiState.value.lines.firstOrNull { it.key == lineKey } ?: return
            if (after.description.isNotBlank()) {
                onLineDescriptionChange(lineKey, after.description)
            } else if (after.modelNo.isNotBlank()) {
                onLineModelChange(lineKey, after.modelNo)
            }
        }
    }

    fun onDropdownPick(lineKey: String, item: CatalogItemSummary) {
        if (_uiState.value.lines.none { it.key == lineKey }) return
        mutate { state ->
            val updated = updateLine(state, lineKey) { applyFill(it, item, FillMode.OVERWRITE_RATE) }
            updated.copy(
                ambiguityCandidates = updated.ambiguityCandidates - lineKey,
                dropdownSuggestions = updated.dropdownSuggestions - lineKey,
            )
        }
    }

    fun onAmbiguityPick(lineKey: String, item: CatalogItemSummary) {
        if (_uiState.value.lines.none { it.key == lineKey }) return
        mutate { state ->
            val updated = updateLine(state, lineKey) { applyFill(it, item, FillMode.PRESERVE_RATE) }
            updated.copy(
                ambiguityCandidates = updated.ambiguityCandidates - lineKey,
                dropdownSuggestions = updated.dropdownSuggestions - lineKey,
            )
        }
    }

    /**
     * Hot seller-context seam (Task 8 fix round 1): the NavHost
     * forwards every seller-flow emission here. Only the tax
     * context inputs change — lines, idempotency key and autosave
     * state are untouched (preview/validation recompute over the
     * same state), so a blank->loaded seller transition can never
     * recreate the editor, orphan the autosaved draft, or split
     * the idempotency key across two VM instances.
     */
    fun updateSellerContext(stateCode: String, stateName: String, gstin: String) {
        if (sellerStateCode == stateCode && sellerState == stateName && sellerGstin == gstin) {
            return
        }
        sellerStateCode = stateCode
        sellerState = stateName
        sellerGstin = gstin
        _uiState.update { recompute(it) }
    }

    /**
     * Catalog-panel search (Task 8 fix round 1, spec 12.2):
     * suggestions run over the same loaded catalog cache as the
     * line dropdown (contains match, max 15). Transient UI state
     * only — typing a search never autosaves.
     */
    fun onCatalogSearchChange(query: String) {
        mutate(schedule = false) { state ->
            state.copy(
                catalogSearchQuery = query,
                catalogSearchSuggestions = if (query.isBlank()) {
                    emptyList()
                } else {
                    dropdownSuggestionsFor(query)
                },
            )
        }
    }

    /** Panel pick appends a NEW line filled with dropdown semantics. */
    fun onCatalogSearchPick(item: CatalogItemSummary) {
        val key = nextLineKey()
        mutate { state ->
            state.copy(
                lines = state.lines + applyFill(
                    InvoiceDraftLine.blank(key), item, FillMode.OVERWRITE_RATE,
                ),
                catalogSearchQuery = "",
                catalogSearchSuggestions = emptyList(),
            )
        }
    }

    fun onCodeSubmitted(lineKeyOrNull: String?, code: String) {
        if (!catalogLoaded) {
            viewModelScope.launch { loadCatalog() }
        }
        val match = matchItemByCode(catalogCache, code)
        when (match) {
            is ItemCodeMatch.Match -> {
                val item = match.items[0]
                val targetKey = lineKeyOrNull
                mutate { state ->
                    if (targetKey != null && state.lines.any { it.key == targetKey }) {
                        val updated = updateLine(state, targetKey) {
                            applyFill(it, item, FillMode.OVERWRITE_RATE)
                        }
                        updated.copy(
                            codeMessage = null,
                            dropdownSuggestions = updated.dropdownSuggestions - targetKey,
                            ambiguityCandidates = updated.ambiguityCandidates - targetKey,
                        )
                    } else {
                        val newKey = nextLineKey()
                        state.copy(
                            lines = state.lines + applyFill(
                                InvoiceDraftLine.blank(newKey), item, FillMode.OVERWRITE_RATE,
                            ),
                            codeMessage = null,
                        )
                    }
                }
            }
            is ItemCodeMatch.Multiple -> {
                mutate { state ->
                    val targetKey = lineKeyOrNull?.takeIf { k -> state.lines.any { it.key == k } }
                    if (targetKey != null) {
                        state.copy(
                            ambiguityCandidates = state.ambiguityCandidates + (targetKey to match.items),
                            codeMessage = null,
                        )
                    } else {
                        val newKey = nextLineKey()
                        state.copy(
                            lines = state.lines + InvoiceDraftLine.blank(newKey),
                            ambiguityCandidates = state.ambiguityCandidates + (newKey to match.items),
                            codeMessage = null,
                        )
                    }
                }
            }
            is ItemCodeMatch.None -> {
                mutate(schedule = false) {
                    it.copy(codeMessage = "No item found for code \"" + code.trim() + "\".")
                }
            }
        }
    }

    fun onSerialsChange(lineKey: String, serials: List<String>) {
        mutate { state ->
            updateLine(state, lineKey) { line ->
                val normalized = normalizeSerials(serials)
                val qty = line.quantityText.toIntOrNull()
                val capped = if (qty != null && qty >= 1) normalized.take(qty) else normalized
                line.copy(serials = capped)
            }
        }
    }

    // ---------- payment ----------

    fun onPayLaterChange(checked: Boolean) {
        mutate { it.copy(payLater = checked) }
    }

    fun onAmountPaidNowChange(text: String) {
        mutate { it.copy(amountPaidNowText = text) }
    }

    // ---------- save ----------

    fun save() {
        if (saving) return
        // Commit any pending service-line blur synchronously so validation and
        // the save payload use the committed line state, not the raw keystroke.
        commitServiceLineBlurs()
        val errors = validate(_uiState.value)
        if (errors.isNotEmpty()) {
            val first = errors.values.first()
            _uiState.update {
                it.copy(
                    validationTouched = true,
                    fieldErrors = errors,
                    outcome = InvoiceSaveOutcome.Failed(first, errors),
                )
            }
            return
        }
        val input = buildSaveInput(_uiState.value) ?: run {
            _uiState.update {
                it.copy(
                    validationTouched = true,
                    outcome = InvoiceSaveOutcome.Failed(SAVE_ERROR_MESSAGE, emptyMap()),
                )
            }
            return
        }
        saving = true
        // Generation gate: stop a debounced autosave from writing a draft
        // after this save commits (which deletes the draft row). Do NOT clear
        // autosavePending here: that would make the pre-save flush inside
        // draftMutex a no-op and lose any edit still inside the debounce
        // window when the save fails or is cancelled (branch-review I1).
        // The locked flush consumes the flag itself before writing the
        // draft, so exactly one pre-save upsert happens under the gate.
        autosaveJob?.cancel()
        autosaveJob = null
        draftGeneration += 1
        _uiState.update { it.copy(validationTouched = true, fieldErrors = emptyMap(), outcome = InvoiceSaveOutcome.Saving) }
        viewModelScope.launch {
            val result: InvoiceResult = try {
                draftMutex.withLock {
                    flushAutosaveLocked()
                    val withDraft = input.copy(draftId = _uiState.value.draftId)
                    saveInvoice(companyId, role, withDraft)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saving = false
                _uiState.update {
                    it.copy(outcome = InvoiceSaveOutcome.Failed(SAVE_ERROR_MESSAGE, emptyMap()))
                }
                return@launch
            }
            saving = false
            when (result) {
                is InvoiceResult.Success -> {
                    val negativeDetail = result.negativeDetail
                    val base = if (negativeDetail != null) {
                        formatNegativeStockWarning(
                            result.invoiceNo, result.trackedLineCount, negativeDetail,
                        )
                    } else {
                        formatSavedInvoiceMessage(result.invoiceNo, result.trackedLineCount)
                    }
                    val message = if (result.duplicateSerials.isNotEmpty()) {
                        base + " " + formatDuplicateSerialsMessage(result.duplicateSerials)
                    } else {
                        base
                    }
                    // Invalidate any flush that captured this session's key
                    // while it waited on draftMutex: a settled save owns the
                    // draft row and must not see it resurrected afterwards.
                    draftGeneration += 1
                    autosaveJob?.cancel()
                    autosaveJob = null
                    autosavePending = false
                    _uiState.update {
                        it.copy(
                            outcome = InvoiceSaveOutcome.Saved(result.invoiceId, message),
                            draftId = null,
                            fieldErrors = emptyMap(),
                        )
                    }
                }
                is InvoiceResult.Error -> {
                    _uiState.update {
                        when (result.code) {
                            InvoiceErrorCode.CONFLICT -> it.copy(
                                outcome = InvoiceSaveOutcome.Conflict(result.message),
                            )
                            InvoiceErrorCode.DUPLICATE_INVOICE_NO -> {
                                val anchored = mapOf("invoiceNo" to result.message)
                                it.copy(
                                    outcome = InvoiceSaveOutcome.Failed(result.message, anchored),
                                    fieldErrors = anchored,
                                )
                            }
                            else -> it.copy(
                                outcome = InvoiceSaveOutcome.Failed(result.message, emptyMap()),
                            )
                        }
                    }
                }
            }
        }
    }

    fun saveAsNew() {
        val conflict = _uiState.value.outcome as? InvoiceSaveOutcome.Conflict ?: return
        if (saving) return
        val rotated = freshKey()
        _uiState.update { it.copy(idempotencyKey = rotated, outcome = InvoiceSaveOutcome.Idle) }
        // Backstop: invalidate flushes captured before the key rotation (the
        // validation-fail path can skip save()'s entry bump).
        draftGeneration += 1
        autosaveJob?.cancel()
        autosaveJob = null
        viewModelScope.launch {
            try {
                draftMutex.withLock {
                    val draftId = rotateDraft(
                        companyId, rotated, InvoiceDraftSerializer.serialize(_uiState.value),
                    )
                    autosavePending = false
                    _uiState.update { it.copy(draftId = draftId) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(outcome = InvoiceSaveOutcome.Conflict(conflict.message))
                }
                return@launch
            }
            save()
        }
    }

    fun discardDraftAndReset() {
        if (saving) return
        autosaveJob?.cancel()
        autosaveJob = null
        autosavePending = false
        customerSearchJob?.cancel()
        customerSearchJob = null
        draftGeneration += 1
        viewModelScope.launch {
            try {
                draftMutex.withLock { deleteDraft(companyId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Draft may survive a failed delete; the editor still resets.
            }
        }
        lineCounter = 1
        hasLocalEdits = false
        _uiState.value = recompute(freshState())
    }

    // Called by the VM factory only. Rotation keeps the pending read; autosaves
    // never feed back into the editor destination.
    internal fun resumeOnce(read: suspend () -> String?) {
        val generation = draftGeneration
        viewModelScope.launch {
            val payload = read() ?: return@launch
            if (generation == draftGeneration) restoreDraft(payload)
        }
    }

    fun restoreDraft(payloadJson: String?) {
        if (saving) return
        // The draft flow can emit after the VM was created. Never clobber
        // edits the user already typed while that async payload was in flight.
        if (hasLocalEdits) return
        val restored = sanitizeRestoredDraft(
            InvoiceDraftSerializer.deserialize(payloadJson ?: "") ?: return,
        )
        autosaveJob?.cancel()
        autosaveJob = null
        autosavePending = false
        usedIdempotencyKeys += restored.idempotencyKey
        lineCounter = restored.lines.mapNotNull { lineKeyNumber(it.key) }.maxOrNull() ?: 1
        // catalogLoaded is transient (never serialized): preserve the VM's
        // actual catalog flow state instead of resetting it to the default false.
        val catalogReady = _uiState.value.catalogLoaded
        _uiState.value = recompute(restored.copy(catalogLoaded = catalogReady))
        hasLocalEdits = false
        if (restored.buyerName.isNotBlank() && restored.selectedPartyId == null) {
            launchCustomerSearch(restored.buyerName)
        }
    }

    private fun InvoiceSaveOutcome.blocksDraftFlush(): Boolean =
        this is InvoiceSaveOutcome.Saved || this is InvoiceSaveOutcome.Saving

    /**
     * Commit every pending editor edit: service-line blur is applied to the
     * state first, then any debounced draft is flushed. The write runs under
     * [draftMutex] in a NonCancellable child so a NavHost Back/dismiss that
     * clears this ViewModel cannot drop the last edit inside the debounce
     * window (web CreateInvoiceDialog 'snapshot before await' parity).
     *
     * A settled or in-flight save owns the draft row, so this is a strict no-op
     * while the outcome is [InvoiceSaveOutcome.Saved] or [InvoiceSaveOutcome.Saving]
     * — no blur commit, no post-Saved key rotation, no autosave, no upsert.
     * The gate is re-checked *after* acquiring [draftMutex] together with
     * [draftGeneration], which is bumped at save entry, on the Saved transition
     * and on saveAsNew: a flush that waited behind the save transaction is
     * discarded instead of resurrecting the spent key. That generation gate is
     * the single mechanism, so the success handler needs no separate flush-job
     * cancellation. A failed write is best-effort, exactly as in
     * [flushAutosaveLocked]. When the gate discards a flush that already
     * consumed autosavePending, the token is returned unless the save has
     * SETTLED, so an in-flight save's own locked flush still sees the latest
     * snapshot (branch-review R2).
     */
    fun flushPendingEdits() {
        if (_uiState.value.outcome.blocksDraftFlush()) return
        // Uses schedule=false: a blur commit is not a user edit, so it cannot
        // rotate a post-Saved key or queue a new autosave behind this flush.
        commitServiceLineBlurs()
        if (!autosavePending) return
        val generation = draftGeneration
        val key = _uiState.value.idempotencyKey
        val json = InvoiceDraftSerializer.serialize(_uiState.value)
        autosaveJob?.cancel()
        autosaveJob = null
        autosavePending = false
        // Enter the NonCancellable block before returning to onDispose, then
        // let the write finish even if this ViewModel is cleared immediately.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                draftMutex.withLock {
                    val current = _uiState.value.outcome
                    if (current.blocksDraftFlush() || generation != draftGeneration) {
                        // This flush consumed autosavePending before queueing.
                        // A save entry or a newer edit superseded it while we
                        // waited on the gate: hand the token back so save()'s
                        // own locked flush (or the next edit) still writes the
                        // latest snapshot. A SETTLED save is the exception —
                        // it owns the draft row, and a post-Saved draft would
                        // resurrect the spent key. (branch-review R2)
                        if (current !is InvoiceSaveOutcome.Saved) autosavePending = true
                        return@withLock
                    }
                    try {
                        val draftId = upsertDraft(companyId, key, json)
                        _uiState.update { it.copy(draftId = draftId) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Best-effort on the dispose path: never crash
                        // viewModelScope for a Room/storage failure. The next
                        // real edit retries via scheduleAutosave().
                        autosavePending = true
                    }
                }
            }
        }
    }

    /** NavHost Back/dismiss hook: commit edits before this VM is cleared. */
    fun commitAndLeave() {
        flushPendingEdits()
    }

    // ---------- internals ----------

    /**
     * Apply the UI blur transform to lines whose pending raw text changes their
     * service state, without mutating through the editing path: no local-edit
     * flag, no generation bump, no autosave and no post-Saved key rotation.
     */
    private fun commitServiceLineBlurs() {
        val pending = _uiState.value.lines.filter { line ->
            val parsed = parseServiceValue(line.description, line.modelNo)
            (parsed.isService && !line.isService) || (!parsed.isService && line.isService)
        }
        if (pending.isEmpty()) return
        mutate(schedule = false) { state ->
            var next = state
            pending.forEach { line ->
                val parsed = parseServiceValue(line.description, line.modelNo)
                if (parsed.isService) {
                    val updated = updateLine(next, line.key) { l ->
                        l.copy(
                            description = "Service",
                            modelNo = "",
                            serials = emptyList(),
                            itemId = null,
                            isStockTracked = false,
                            hsnSac = nextHsnForService(l.hsnSac),
                            serviceNote = l.serviceNote.trim().ifEmpty { parsed.detail },
                            isService = true,
                        )
                    }
                    next = updated.copy(
                        ambiguityCandidates = updated.ambiguityCandidates - line.key,
                        dropdownSuggestions = updated.dropdownSuggestions - line.key,
                    )
                } else {
                    next = updateLine(next, line.key) { l ->
                        l.copy(isService = false, hsnSac = nextHsnAfterService(l.hsnSac))
                    }
                }
            }
            next
        }
    }

    /**
     * Pre-C6 drafts can carry a state code whose name half was edited later
     * (e.g. POS name "Maharashtra" with a stale code "19"). GstContext is
     * code-first (GstContext.kt:52-56), so that stale code silently wins and
     * taxes the invoice at the wrong state. C6 treats the free-text name as
     * the source of truth on every edit: a full match recomputes the code,
     * an unresolved/partial OR BLANK name clears it. Apply the same rule to
     * both restore paths so a legacy payload cannot smuggle a mismatched
     * pair back into the editor (branch-review M1 + round-2 residual).
     */
    private fun sanitizeRestoredDraft(state: InvoiceEditorUiState): InvoiceEditorUiState {
        fun codeForName(name: String): String = IndianStates.codeForState(name).orEmpty()
        return state.copy(
            buyerStateCode = codeForName(state.buyerStateName),
            placeOfSupplyCode = codeForName(state.placeOfSupplyName),
        )
    }

    private fun freshState(): InvoiceEditorUiState {
        lineCounter = 1
        return InvoiceEditorUiState(
            invoiceDateText = formatDisplayDate(todayProvider()),
            lines = listOf(InvoiceDraftLine.blank("line-1")),
            idempotencyKey = freshKey(),
        )
    }

    private fun nextLineKey(): String {
        lineCounter += 1
        return "line-" + lineCounter
    }

    private fun lineKeyNumber(key: String): Int? =
        key.removePrefix("line-").toIntOrNull()

    private fun formatDisplayDate(date: LocalDate): String {
        val months = listOf(
            "Jan", "Feb", "Mar", "Apr", "May", "Jun",
            "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
        )
        val yy = (date.year % 100).toString().padStart(2, '0')
        return date.dayOfMonth.toString() + "-" + months[date.monthValue - 1] + "-" + yy
    }

    private suspend fun loadCatalog() {
        val generation = ++catalogGeneration
        val items = try {
            catalogItems(companyId, "")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (catalogLoaded) return
            emptyList()
        }
        val index = withContext(indexDispatcher) { ItemLookupIndex(items) }
        if (generation != catalogGeneration) return
        catalogCache = items
        lookup = index
        catalogLoaded = true
        _uiState.update { state ->
            state.copy(
                catalogLoaded = true,
                catalogSearchSuggestions = dropdownSuggestionsFor(state.catalogSearchQuery),
                dropdownSuggestions = state.lines.filter { it.key in state.dropdownSuggestions }
                    .associate { it.key to dropdownSuggestionsFor(it.description) },
            )
        }
    }

    private fun launchCustomerSearch(query: String) {
        customerSearchJob?.cancel()
        customerSearchJob = viewModelScope.launch {
            val rows = try {
                searchCustomers(companyId, query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            if (_uiState.value.buyerName.trim() != query.trim()) return@launch
            if (_uiState.value.selectedPartyId != null) return@launch
            val similar = rows.firstOrNull()?.takeIf { it.similar }?.summary
            _uiState.update { state ->
                if (state.buyerName.trim() != query.trim() || state.selectedPartyId != null) {
                    state
                } else {
                    recompute(state.copy(customerSuggestions = rows, similarCustomer = similar))
                }
            }
        }
    }

    private fun dropdownSuggestionsFor(query: String) =
        lookup.suggestions(query, DROPDOWN_SUGGESTION_LIMIT)

    private fun wasLinked(line: InvoiceDraftLine): Boolean = line.itemId != null

    private fun updateLine(
        state: InvoiceEditorUiState,
        lineKey: String,
        transform: (InvoiceDraftLine) -> InvoiceDraftLine,
    ): InvoiceEditorUiState =
        state.copy(lines = state.lines.map { if (it.key == lineKey) transform(it) else it })

    private fun applyFill(
        line: InvoiceDraftLine,
        item: CatalogItemSummary,
        mode: FillMode,
    ): InvoiceDraftLine {
        val storedPaise = when {
            item.sellingPricePaise > 0 -> item.sellingPricePaise
            item.costPricePaise > 0 -> item.costPricePaise
            else -> 0L
        }
        val typedPaise = parseMoneyTextPaise(line.rateText)
        val rateText = if (mode == FillMode.PRESERVE_RATE && typedPaise != null && typedPaise > 0) {
            line.rateText
        } else {
            paiseToRateText(storedPaise)
        }
        return line.copy(
            itemId = item.id,
            description = item.name,
            modelNo = item.modelNo.orEmpty(),
            hsnSac = item.hsnSac?.trim()?.takeIf { it.isNotEmpty() } ?: "8528",
            gstRatePercent = item.gstRatePercent,
            unit = item.unit.trim().takeIf { it.isNotEmpty() } ?: "Nos",
            isStockTracked = item.isStockTracked,
            isService = false,
            rateText = rateText,
        )
    }

    private fun mutate(schedule: Boolean = true, transform: (InvoiceEditorUiState) -> InvoiceEditorUiState) {
        if (schedule) {
            hasLocalEdits = true
            draftGeneration += 1
            if (_uiState.value.outcome is InvoiceSaveOutcome.Saved) {
                // Settled save ends that idempotency session; the next edit
                // starts a fresh draft/key (web resetSaveSession parity).
                val rotated = freshKey()
                _uiState.update {
                    it.copy(
                        idempotencyKey = rotated,
                        outcome = InvoiceSaveOutcome.Idle,
                        draftId = null,
                    )
                }
            }
        }
        _uiState.update { state ->
            val refreshed = recompute(transform(state))
            val outcome = refreshed.outcome
            if (outcome is InvoiceSaveOutcome.Failed) {
                if (refreshed.fieldErrors.isEmpty()) {
                    refreshed.copy(outcome = InvoiceSaveOutcome.Idle)
                } else {
                    refreshed.copy(
                        outcome = InvoiceSaveOutcome.Failed(
                            refreshed.fieldErrors.values.first(), refreshed.fieldErrors,
                        ),
                    )
                }
            } else {
                refreshed
            }
        }
        if (schedule) scheduleAutosave()
    }

    private fun recompute(state: InvoiceEditorUiState): InvoiceEditorUiState {
        val totals = computeTotals(state)
        return state.copy(
            totals = totals,
            gstinWarning = computeGstinWarning(state),
            fieldErrors = validate(state, totals),
        )
    }

    private fun scheduleAutosave() {
        autosaveJob?.cancel()
        // Keep the last recoverable draft when a pasted amount exceeds the storage range.
        val state = _uiState.value
        autosavePending = !state.totals.exceedsLimit && "amountPaid" !in state.fieldErrors &&
            state.lines.none { line ->
                val prefix = "lines.${line.key}."
                (line.quantityText.isNotBlank() && prefix + "quantity" in state.fieldErrors) ||
                    (line.rateText.isNotBlank() && prefix + "rate" in state.fieldErrors) ||
                    prefix + "discount" in state.fieldErrors
            }
        if (!autosavePending) return
        autosaveJob = viewModelScope.launch {
            delay(AUTOSAVE_DEBOUNCE_MS)
            flushAutosave()
        }
    }

    private suspend fun flushAutosave() {
        draftMutex.withLock { flushAutosaveLocked() }
    }

    private suspend fun flushAutosaveLocked() {
        if (!autosavePending) return
        // Cancel a pending debounce job, but never the CURRENT job:
        // flush runs inside the debounce job itself, and cancelling
        // it would abort the Room write at its first suspension
        // point (real suspending seams only — device-proven).
        if (autosaveJob !== currentCoroutineContext()[Job]) autosaveJob?.cancel()
        autosaveJob = null
        autosavePending = false
        val state = _uiState.value
        try {
            // Back now sees no pending token. Finish this already-started
            // write under draftMutex even if navigation clears the VM.
            val draftId = withContext(NonCancellable) {
                upsertDraft(companyId, state.idempotencyKey, InvoiceDraftSerializer.serialize(state))
            }
            _uiState.update { it.copy(draftId = draftId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Autosave is best-effort; a failed write retries on the next edit.
            autosavePending = true
        }
    }

    private fun taxContextInput(state: InvoiceEditorUiState) = TaxContextInput(
        sellerStateCode = sellerStateCode,
        sellerState = sellerState,
        sellerGstin = sellerGstin,
        buyerStateCode = state.buyerStateCode,
        buyerState = state.buyerStateName,
        buyerGstin = state.buyerGstin,
        placeOfSupplyCode = state.placeOfSupplyCode,
        placeOfSupply = state.placeOfSupplyName,
    )

    private fun computeTotals(state: InvoiceEditorUiState): InvoiceTotalsPreview {
        val inputs = TotalInputs(
            taxContextInput(state),
            state.lines.map { PriceInputs(it.quantityText, it.rateText, it.discountPercentText, it.gstRatePercent) },
            state.amountPaidNowText.takeIf { state.payLater },
        )
        lastTotals?.let { (previous, totals) -> if (previous == inputs) return totals }
        return calculateTotals(state).also { lastTotals = inputs to it }
    }

    private fun calculateTotals(state: InvoiceEditorUiState): InvoiceTotalsPreview {
        val states = resolveInvoiceStates(
            InvoiceTaxPolicyInput(
                context = taxContextInput(state),
                buyerHasState = state.buyerStateCode.isNotBlank() || state.buyerStateName.isNotBlank(),
            ),
        )
        val policy = invoiceTaxPolicyFromStates(states)
        val interState = when (policy) {
            InvoiceTaxPolicy.INTER -> true
            InvoiceTaxPolicy.INTRA -> false
            InvoiceTaxPolicy.BLOCKED -> resolveTaxContext(taxContextInput(state)).interState
        }
        val parsed = state.lines.map { line ->
            Triple(
                line.quantityText.toIntOrNull(),
                parseMoneyTextPaise(line.rateText),
                parseDiscountBps(line.discountPercentText),
            )
        }
        val computable = state.lines.isNotEmpty() && state.lines.indices.all { i ->
            val (qty, rate, discount) = parsed[i]
            qty != null && qty >= 1 && rate != null && rate >= 0 &&
                discount != null && state.lines[i].gstRateIsSlab
        }
        if (!computable) {
            return InvoiceTotalsPreview(computable = false, interState = interState)
        }
        val results = state.lines.indices.map { i ->
            val (qty, rate, discount) = parsed[i]
            try {
                computeLineTax(
                    TaxLineInput(
                        quantity = qty!!,
                        rateInclusive = Money(rate!!),
                        discountBps = discount!!,
                        gstRate = GstRate(state.lines[i].gstRatePercent),
                    ),
                    interState,
                )
            } catch (_: IllegalArgumentException) {
                return InvoiceTotalsPreview(exceedsLimit = true, interState = interState)
            }
        }
        val totals = try {
            sumProcessedTax(results)
        } catch (_: IllegalArgumentException) {
            return InvoiceTotalsPreview(exceedsLimit = true, interState = interState)
        }
        val grand = totals.grandTotal.paise
        val paidInput = if (!state.payLater) {
            grand
        } else if (state.amountPaidNowText.isBlank()) {
            0L
        } else {
            parseMoneyTextPaise(state.amountPaidNowText)?.takeIf { it in 0..Money.MAX_DOCUMENT_PAISE }
                ?.coerceAtMost(grand) ?: return InvoiceTotalsPreview(interState = interState)
        }
        val balance = grand - paidInput
        val status = when {
            balance <= 0L -> PaymentStatus.PAID
            paidInput > 0L -> PaymentStatus.PARTIAL
            else -> PaymentStatus.UNPAID
        }
        return InvoiceTotalsPreview(
            computable = true,
            taxablePaise = totals.taxable.paise,
            cgstPaise = totals.cgst.paise,
            sgstPaise = totals.sgst.paise,
            igstPaise = totals.igst.paise,
            grandTotalPaise = grand,
            roundOffPaise = totals.roundOff.paise,
            interState = interState,
            rateSummary = buildRateSummary(results, totals),
            lineResults = results,
            amountInWords = numberToWordsInr(totals.grandTotal),
            amountPaidPaise = paidInput,
            balanceDuePaise = balance,
            paymentStatus = status,
        )
    }

    private fun computeGstinWarning(state: InvoiceEditorUiState): String? {
        val gstin = state.buyerGstin.trim().uppercase(Locale.ROOT)
        if (gstin.isEmpty() || gstin == "B2C") return null
        val states = resolveInvoiceStates(
            InvoiceTaxPolicyInput(
                context = taxContextInput(state),
                buyerHasState = state.buyerStateCode.isNotBlank() || state.buyerStateName.isNotBlank(),
            ),
        )
        if (buyerGstinBlocksSave(states)) return null
        if (!GSTIN_FORMAT_PATTERN.matches(gstin)) return GSTIN_FORMAT_WARNING_MESSAGE
        if (!IndianStates.hasValidGstinChecksum(gstin)) return GSTIN_UNRESOLVED_WARNING_MESSAGE
        val code = IndianStates.gstinStateCode(gstin)
        if (code == null || IndianStates.stateForCode(code) == null) {
            return GSTIN_UNRESOLVED_WARNING_MESSAGE
        }
        return null
    }

    private fun validate(
        state: InvoiceEditorUiState,
        totals: InvoiceTotalsPreview = state.totals,
    ): Map<String, String> {
        val errors = linkedMapOf<String, String>()
        when (val parsed = InvoiceDate.parse(state.invoiceDateText)) {
            is InvoiceDateResult.Ok -> Unit
            is InvoiceDateResult.Fail -> {
                errors["date"] = when (parsed.reason) {
                    InvoiceDateError.EMPTY -> "Enter the invoice date."
                    InvoiceDateError.IMPOSSIBLE ->
                        "That date does not exist — check the day and month."
                    InvoiceDateError.UNPARSEABLE ->
                        "Enter the date as 9-Dec-26, 09/12/2026, or 2026-12-09."
                }
            }
        }
        if (state.buyerName.isBlank()) {
            errors["buyer"] = "Enter the buyer / customer name."
        }
        val states = resolveInvoiceStates(
            InvoiceTaxPolicyInput(
                context = taxContextInput(state),
                buyerHasState = state.buyerStateCode.isNotBlank() || state.buyerStateName.isNotBlank(),
            ),
        )
        if (states.sellerState == null) {
            errors["taxState"] =
                "Add your store’s GST state in Settings so the tax type can be determined."
        } else if (states.buyerPresent && states.buyerState == null) {
            errors["taxState"] = "Select a valid buyer GST state before saving."
        } else if (states.placePresent && states.placeOfSupplyState == null) {
            errors["taxState"] = "Select a valid place-of-supply GST state before saving."
        } else if (buyerGstinBlocksSave(states)) {
            errors["taxState"] = GSTIN_ERROR_MESSAGE
        }
        val manualNo = state.invoiceNoText.trim()
        if (manualNo.isNotEmpty() && !isValidInvoiceNo(manualNo)) {
            errors["invoiceNo"] = "Invoice number is invalid."
        }
        if (state.paymentTerms.isNotBlank() && state.paymentTerms !in INVOICE_PAYMENT_TERMS) {
            errors["paymentTerms"] = "Invalid payment terms."
        }
        if (state.lines.isEmpty()) {
            errors["lines"] = "Add at least one item to the invoice."
        }
        state.lines.forEachIndexed { index, line ->
            val n = index + 1
            val prefix = "lines." + line.key + "."
            if (line.description.isBlank()) {
                errors[prefix + "description"] = INVALID_ITEM_MESSAGE
            }
            val rate = parseMoneyTextPaise(line.rateText)
            if (rate == null || rate !in 1..Money.MAX_DOCUMENT_PAISE) {
                errors[prefix + "rate"] = INVALID_ITEM_MESSAGE
            }
            val qty = line.quantityText.toIntOrNull()
            if (qty == null || qty < 1) {
                errors[prefix + "quantity"] =
                    "Line " + n + " quantity must be a whole number of at least 1."
            } else if (normalizeSerials(line.serials).size > qty) {
                errors[prefix + "serials"] =
                    "Line " + n + " has more serial numbers than its quantity. " +
                        "Increase the quantity or remove a serial before saving."
            }
            if (line.serials.any { normalizeSerial(it).length > MAX_SERIAL_LENGTH }) {
                errors[prefix + "serials"] = "Serial number is too long."
            }
            if (!line.gstRateIsSlab) {
                errors[prefix + "gstRate"] =
                    "Line " + n + " GST rate must be an allowed slab: 0%, 5%, 12%, 18%, or 28%."
            }
            if (parseDiscountBps(line.discountPercentText) == null) {
                errors[prefix + "discount"] =
                    "Line " + n + " discount must be between 0 and 100%."
            }
            if (line.unit.isBlank()) {
                errors[prefix + "unit"] = "Every invoice line must have a unit."
            }
            if (line.serviceNote.trim().length > MAX_SERVICE_NOTE_LENGTH) {
                errors[prefix + "serviceNote"] = "Note is too long."
            }
        }
        if (totals.exceedsLimit) errors["lines"] = "Reduce the invoice quantity or rate."
        if (state.payLater && state.amountPaidNowText.isNotBlank() &&
            parseMoneyTextPaise(state.amountPaidNowText)?.let { it in 0..Money.MAX_DOCUMENT_PAISE } != true
        ) {
            errors["amountPaid"] = "Enter a valid amount."
        }
        val isCashWalkIn = state.buyerName.isBlank() ||
            state.buyerName.trim().equals("Cash Customer", ignoreCase = true)
        if (totals.computable && totals.balanceDuePaise > 0 &&
            state.selectedPartyId == null && isCashWalkIn
        ) {
            errors["creditSale"] = "Select or create a customer for a credit sale."
        }
        return errors
    }

    private fun buildSaveInput(state: InvoiceEditorUiState): InvoiceSaveInput? {
        val parsedDate = InvoiceDate.parse(state.invoiceDateText) as? InvoiceDateResult.Ok
            ?: return null
        val totals = computeTotals(state)
        if (!totals.computable) return null
        return InvoiceSaveInput(
            draftId = state.draftId,
            idempotencyKey = state.idempotencyKey,
            invoiceDateIso = parsedDate.isoDate,
            manualInvoiceNo = state.invoiceNoText.trim().takeIf { it.isNotEmpty() },
            paymentTerms = state.paymentTerms,
            amountPaidPaise = totals.amountPaidPaise,
            buyer = InvoiceBuyerInput(
                name = state.buyerName,
                phone = state.buyerPhone,
                address = state.buyerAddress,
                gstin = state.buyerGstin,
                stateName = state.buyerStateName,
                stateCode = state.buyerStateCode,
                placeOfSupplyName = state.placeOfSupplyName,
                placeOfSupplyCode = state.placeOfSupplyCode,
            ),
            selectedPartyId = state.selectedPartyId,
            lines = state.lines.map { line ->
                InvoiceLineInput(
                    itemId = line.itemId,
                    description = line.description,
                    modelNo = line.modelNo.trim().takeIf { it.isNotEmpty() },
                    hsnSac = line.hsnSac.trim().takeIf { it.isNotEmpty() },
                    quantity = line.quantityText.toIntOrNull() ?: return null,
                    unit = line.unit,
                    rateInclusivePaise = parseMoneyTextPaise(line.rateText) ?: return null,
                    gstRatePercent = line.gstRatePercent,
                    discountBps = parseDiscountBps(line.discountPercentText) ?: return null,
                    serials = normalizeSerials(line.serials),
                    isStockTracked = line.isStockTracked,
                    isService = line.isService,
                    serviceNote = if (line.isService) {
                        line.serviceNote.trim().takeIf { it.isNotEmpty() }
                    } else {
                        null
                    },
                )
            },
        )
    }

    private fun parseDiscountBps(text: String): Int? {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return 0
        return try {
            val value = BigDecimal(cleaned)
            if (value.stripTrailingZeros().scale() > 2) return null
            if (value < BigDecimal.ZERO || value > BigDecimal(100)) return null
            value.movePointRight(2).longValueExact().toInt()
        } catch (e: Exception) {
            null
        }
    }

    private fun paiseToRateText(paise: Long): String {
        if (paise % 100L == 0L) return (paise / 100L).toString()
        return BigDecimal.valueOf(paise).movePointLeft(2).stripTrailingZeros().toPlainString()
    }

}
