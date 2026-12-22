package com.shoppi.feature.catalog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.auth.SessionState
import com.shoppi.data.catalog.CatalogCounts
import com.shoppi.data.catalog.CatalogGeneration
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.settings.CategoryRepository
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.dao.CompanyCustomPresetDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.data.catalog.ItemFailure
import com.shoppi.data.catalog.ItemPatch
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.catalog.ItemInput
import com.shoppi.data.catalog.SupplierInput
import com.shoppi.data.catalog.ItemRepository
import com.shoppi.feature.catalog.bulk.bulkResultMessage
import com.shoppi.feature.catalog.csv.CsvImportOutcome
import com.shoppi.feature.catalog.csv.ValidatedCsvRow
import com.shoppi.feature.catalog.csv.executeCatalogCsvImport
import com.shoppi.feature.catalog.form.toSupplierLookupEntries
import com.shoppi.model.party.SupplierLookupEntry
import com.shoppi.model.Quantity
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.needsDetails
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CatalogSortKey
import com.shoppi.model.catalog.ParsedCatalogQuery
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.search.ItemCodeMatch
import com.shoppi.model.search.SearchableItem
import com.shoppi.model.search.matchItemByCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal

/** Web PER_PAGE (CatalogTable.tsx:48) as the paging page size. */
internal const val CATALOG_PAGE_SIZE = 20

/** Brief debounce for search text into the applied query. */
private const val SEARCH_DEBOUNCE_MS = 300L

/** Item lifecycle literal owned by the repository enum (Task 9 restore). */
private const val STATUS_ACTIVE = "active"

/**
 * [SearchableItem] projection of a catalog row for exact-code
 * matching (invoice `CatalogItemSummary` precedent): the archived
 * signal is the entity status literal.
 */
private data class ScannableCatalogItem(val entity: StockItemEntity) : SearchableItem {
    override val id: String get() = entity.id
    override val name: String get() = entity.name
    override val modelNo: String? get() = entity.modelNo
    override val sku: String? get() = entity.sku
    override val barcode: String? get() = entity.barcode
    override val isArchived: Boolean get() = entity.status == "archived"
}

/**
 * Catalog list ViewModel (M8 Task 7).
 *
 * The public constructor takes the repositories per the
 * settings/onboarding pattern; [CatalogRepository] is final and
 * needs a real encrypted database, so tests cannot substitute a
 * fake repository. The internal primary constructor therefore
 * takes load/observe/query lambdas (mirroring SettingsViewModel)
 * and the public constructor delegates with repository references.
 *
 * Query lifecycle: every applied search/filter/sort change
 * publishes a fresh QueryKey; [items] flatMapLatest-creates a new
 * Pager over [CatalogRepository.catalogPagingSource] per key and
 * caches pages in the ViewModel scope (cachedIn). The repository
 * source recomputes the filtered list per load (Task 6 spike
 * decision), so a fresh source per key is the tested append path;
 * anchored refresh limitation is a known deferred Minor.
 *
 * Role guard: [loadRole] resolves the session actor; a null role
 * or missing company yields RESTRICTED and company seams are never
 * called (settings access semantics). Catalog access itself is
 * shell-gated in Task 12; here the role only decides the
 * CREATE_ITEM gate for the New Item affordance (web PermissionGate
 * create_item, app.catalog.tsx) via [allowsCreateItem], defaulting
 * to the RolePermissions matrix.
 */
class CatalogViewModel internal constructor(
    private val sessionManager: SessionManager,
    private val loadCompanyId: suspend () -> String?,
    private val loadRole: suspend (String) -> Role?,
    private val observeCategories: (String) -> Flow<List<CategoryEntity>>,
    private val observeBrands: (String) -> Flow<List<String>>,
    private val observeCustomPresets: (String) -> Flow<List<CompanyCustomPresetEntity>>,
    private val observeSuppliers: (String) -> Flow<List<SupplierLookupEntry>> =
        { flowOf(emptyList()) },
    private val parsedQuery: suspend (String, String) -> ParsedCatalogQuery,
    private val catalogCounts: (suspend (String, String, CatalogFilters, CatalogSort) -> CatalogCounts)? = null,
    private val pagingFlow: ((String, String, CatalogFilters, CatalogSort) -> Flow<PagingData<StockItemEntity>>)? = null,
    private val presetResolver: PresetResolver,
    private val updateItem: suspend (String, Role, String, ItemPatch, Boolean) -> ItemResult,
    private val archiveItem: suspend (String, Role, String) -> ItemResult,
    private val adjustStockItem: suspend (String, Role, String, Quantity, String?) -> ItemResult =
        { _, _, _, _, _ -> ItemResult.Failure(ItemFailure.STORAGE, "Store not ready.") },
    private val observeItemFlow: (String, String) -> Flow<StockItemEntity?>,
    private val observeMovementsFlow: (String, String) -> Flow<List<StockMovementEntity>>,
    private val allowsCreateItem: (Role) -> Boolean = { role ->
        RolePermissions.allows(role, Permission.CREATE_ITEM)
    },
    private val allowsEditItem: (Role) -> Boolean = { role ->
        RolePermissions.allows(role, Permission.EDIT_ITEM)
    },
    // CSV seams (Task 10): defaults keep the JVM fake-seam tests
    // compiling; production wiring passes the real repositories.
    private val visibleItemsSnapshot: suspend (String, String, CatalogFilters, CatalogSort) -> List<StockItemEntity> =
        { _, _, _, _ -> emptyList() },
    private val createItemForImport: suspend (String, Role, ItemInput) -> ItemResult =
        { _, _, _ -> ItemResult.Failure(ItemFailure.STORAGE, "Store not ready.") },
    private val repository: CatalogRepository? = null,
) : ViewModel() {

    constructor(
        sessionManager: SessionManager,
        loadCompanyId: suspend () -> String?,
        loadRole: suspend (String) -> Role?,
        catalogRepository: CatalogRepository,
        categoryRepository: CategoryRepository,
        customPresetDao: CompanyCustomPresetDao,
        presetResolver: PresetResolver,
        itemRepository: ItemRepository,
        partyRepository: PartyRepository,
    ) : this(
        sessionManager = sessionManager,
        loadCompanyId = loadCompanyId,
        loadRole = loadRole,
        observeCategories = categoryRepository::observeCategories,
        observeBrands = catalogRepository::observeBrands,
        observeCustomPresets = customPresetDao::observeLiveByCompany,
        observeSuppliers = { companyId ->
            partyRepository.observeSuppliers(companyId).map { it.toSupplierLookupEntries() }
        },
        parsedQuery = catalogRepository::parsedQuery,
        repository = catalogRepository,
        presetResolver = presetResolver,
        updateItem = itemRepository::updateItem,
        archiveItem = itemRepository::archiveItem,
        adjustStockItem = itemRepository::adjustStock,
        observeItemFlow = itemRepository::observeItem,
        observeMovementsFlow = itemRepository::observeMovements,
        visibleItemsSnapshot = catalogRepository::visibleItems,
        createItemForImport = itemRepository::createItem,
    )

    private val _uiState = MutableStateFlow(CatalogUiState())
    val uiState: StateFlow<CatalogUiState> = _uiState.asStateFlow()

    private data class QueryKey(
        val companyId: String,
        val search: String,
        val filters: CatalogFilters,
        val sort: CatalogSort,
        val generation: Int = 0,
        val snapshot: CatalogGeneration? = null,
    )

    private val queryKey = MutableStateFlow<QueryKey?>(null)

    /** Bumped by [refresh] so an unchanged query still republishes. */
    private var queryGeneration = 0

    /** Live customs (archived included) for row label/tag projection. */
    private val customsState = MutableStateFlow<List<CompanyCustomPresetEntity>>(emptyList())

    private var loadedCompanyId: String? = null
    private var loadedUserId: String? = null
    private var loadedRole: Role? = null

    /** Scan delivered before the company load settled; replayed by [loadForUser]. */
    private var pendingScannedCode: String? = null
    private var closed: Boolean = false
    private var bulkJob: Job? = null
    private val detailJobs = mutableListOf<Job>()

    private val _effects = MutableSharedFlow<CatalogEffect>(extraBufferCapacity = 8)
    /** One-shot effects for the scaffold-level snackbar host in [CatalogRoute]. */
    val effects: SharedFlow<CatalogEffect> = _effects.asSharedFlow()
    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var countsJob: Job? = null
    private val observerJobs = mutableListOf<Job>()

    /**
     * Paging rows projected to UI rows (web CatalogTable rowTags),
     * shared as a StateFlow so eager warm-up and screen collection
     * share ONE upstream Pager per query (fix round 1: the previous
     * eager collect + route collect built two Pagers per query).
     * Eagerly started because this ViewModel is destination-scoped:
     * it exists only while the catalog destination is alive.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val items: StateFlow<PagingData<CatalogRowUi>> = queryKey
        // No filterNotNull here: a null query key (access loss / role
        // revoked) must actively emit an empty page instead of leaving
        // the last company's rows in the eager StateFlow (C8).
        .flatMapLatest { query ->
            if (query == null) {
                flowOf(PagingData.empty())
            } else flow {
              coroutineScope {
                // Cancelling this query must also cancel Paging's replay cache.
                val pages = query.snapshot?.let { snapshot ->
                    Pager(PagingConfig(pageSize = CATALOG_PAGE_SIZE, initialLoadSize = CATALOG_PAGE_SIZE)) {
                        snapshot.pagingSource()
                    }.flow
                } ?: checkNotNull(pagingFlow)(query.companyId, query.search, query.filters, query.sort)
                val paged = pages.cachedIn(this)
                val categoriesFlow = _uiState.map { it.categories }.distinctUntilChanged()
                combine(paged, categoriesFlow, customsState) { data, categories, customs ->
                    val nameById = categories.associate { it.id to it.name }
                    data.map { entity ->
                        entity.toCatalogRowUi(nameById[entity.categoryId], customs, presetResolver)
                    }
                }.collect { emit(it) }
              }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, PagingData.empty())

    init {
        viewModelScope.launch {
            sessionManager.state.collect { session ->
                when (session) {
                    is SessionState.Locked -> onLocked()
                    is SessionState.Unlocked -> {
                        loadJob?.cancel()
                        loadJob = viewModelScope.launch { loadForUser(session.userId) }
                    }
                }
            }
        }
    }

    /**
     * Republish the current query (Task 8 controller pointer): a fresh
     * Pager generation plus a counts pass, so a form save behind this
     * list becomes visible without changing the query. Callers also
     * refresh the collected LazyPagingItems where they own it.
     */
    fun refresh() {
        if (loadedCompanyId == null) return
        queryGeneration++
        // Fix round 1 Minor 2: a refresh republish is NOT a query
        // change - an unrelated (tablet) selection survives it. Only
        // an applied search/filter/sort publish clears selection.
        publishQuery(clearSelection = false)
    }

    /** Cancel load/observers (tests close the DB; lifecycle uses onCleared). */
    fun close() {
        closed = true
        queryKey.value = null
        loadJob?.cancel()
        searchJob?.cancel()
        countsJob?.cancel()
        bulkJob?.cancel()
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        detailJobs.forEach { it.cancel() }
        detailJobs.clear()
    }

    fun onEvent(event: CatalogEvent) {
        when (event) {
            is CatalogEvent.SearchChanged -> searchChanged(event.text)
            is CatalogEvent.ChipRemoved -> chipRemoved(event.chip)
            is CatalogEvent.CategorySelected -> {
                _uiState.update {
                    it.copy(filters = it.filters.copy(categoryId = event.categoryId))
                }
                publishQuery()
            }

            is CatalogEvent.BrandSelected -> {
                _uiState.update {
                    it.copy(filters = it.filters.copy(brand = event.brand))
                }
                publishQuery()
            }

            is CatalogEvent.SupplierSelected -> {
                _uiState.update {
                    it.copy(filters = it.filters.copy(supplierId = event.supplierId))
                }
                publishQuery()
            }

            is CatalogEvent.StockStatusSelected -> {
                _uiState.update {
                    it.copy(filters = it.filters.copy(stockStatus = event.status))
                }
                publishQuery()
            }

            CatalogEvent.NeedsDetailsToggled -> {
                _uiState.update {
                    it.copy(
                        filters = it.filters.copy(
                            needsDetailsOnly = !it.filters.needsDetailsOnly,
                        ),
                    )
                }
                publishQuery()
            }

            CatalogEvent.ClearAll -> clearAll()
            is CatalogEvent.SortHeaderClicked -> sortHeaderClicked(event.key)
            is CatalogEvent.ItemClicked -> {
                _uiState.update {
                    it.copy(
                        detailItemId = event.itemId,
                        detailItem = null,
                        detailMovements = emptyList(),
                        detailError = null,
                        detailBusy = false,
                        detailNeedsDetails = false,
                        detailIsCustom = false,
                        detailIsCustomArchived = false,
                    )
                }
                val companyId = loadedCompanyId
                val userId = loadedUserId
                if (companyId != null && userId != null) {
                    startDetailObservers(companyId, event.itemId, userId)
                }
            }

            CatalogEvent.NewItemRequested -> {
                _uiState.update { it.copy(selectedPresetKeyForForm = null) }
            }

            is CatalogEvent.FormPresetSelected -> {
                _uiState.update { it.copy(selectedPresetKeyForForm = event.presetKey) }
            }
            is CatalogEvent.SelectionToggled -> selectionToggled(event.itemId)
            is CatalogEvent.SelectAllOnPage -> selectAllOnPage(event.itemIds)
            CatalogEvent.SelectionCleared -> {
                _uiState.update { it.copy(selectedItemIds = emptySet()) }
            }
            CatalogEvent.DetailClosed -> closeDetail()
            CatalogEvent.DetailArchiveConfirmed -> archiveDetail()
            is CatalogEvent.DetailBarcodeSave -> saveBarcode(event.value)
            CatalogEvent.DetailAdjustStockRequested -> adjustStockRequested()
            CatalogEvent.DetailAdjustStockDismissed -> adjustStockDismissed()
            is CatalogEvent.DetailAdjustStockSave -> adjustStockSave(event.newStockText, event.note)
            is CatalogEvent.BulkCategorySelected -> runBulk(ItemPatch(categoryId = event.categoryId))
            is CatalogEvent.BulkSupplierSelected -> runBulk(
                ItemPatch(supplier = SupplierInput.Explicit(event.supplierId)),
            )
            is CatalogEvent.BulkStatusSelected -> runBulk(ItemPatch(status = event.status))
            is CatalogEvent.ScannedCode -> scannedCode(event.code)
            is CatalogEvent.ScanCandidatePicked -> scanCandidatePicked(event.itemId)
            CatalogEvent.ScanCandidatesDismissed -> {
                _uiState.update { it.copy(scanCandidates = emptyList()) }
            }
        }
    }

    // ---------- scan exact resolution (M17 Task 4, spec 5.1) ----------

    /**
     * Resolve a scanned code exactly (barcode -> model -> SKU via
     * :core:model `matchItemByCode`) over the unfiltered visible
     * snapshot. Typed catalog search is untouched (Dv10): this is
     * the scan-only path, mirroring the invoice/PO picker exact
     * resolution. The production snapshot already excludes
     * archived rows (CatalogRepository candidate query), but the
     * universe is filtered again here on the entity status so a
     * snapshot seam that includes archived rows still never
     * resolves them (PO-picker visible-universe precedent).
     * Unique -> existing ItemClicked detail path; multiple ->
     * [CatalogUiState.scanCandidates]; none/failure -> ScanNoMatch
     * (never crashes). Blank codes are ignored entirely.
     */
    private fun scannedCode(code: String) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return
        val companyId = loadedCompanyId
        if (companyId == null) {
            // Cold VM: the shell host's LaunchedEffect can deliver a
            // scan before loadForUser settles (first shell-scan
            // navigation, deep-link scan, post-unlock reload) - the
            // same race ItemClicked's pending-detail replay solves.
            // Queue the code for replay once loadedCompanyId is set
            // instead of failing a valid code here; a load that
            // settles RESTRICTED fails the queued code (see
            // emitPendingScanNoMatch). Stale candidates clear now,
            // as the None branch below does.
            pendingScannedCode = trimmed
            _uiState.update { it.copy(scanCandidates = emptyList()) }
            return
        }
        viewModelScope.launch {
            val result: ItemCodeMatch<ScannableCatalogItem>? = try {
                val universe = visibleItemsSnapshot(
                    companyId, "", CatalogFilters(), CatalogSort(),
                ).filter { it.status != "archived" }
                matchItemByCode(universe.map { ScannableCatalogItem(it) }, trimmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            when (result) {
                is ItemCodeMatch.Match -> {
                    _uiState.update { it.copy(scanCandidates = emptyList()) }
                    onEvent(CatalogEvent.ItemClicked(result.items.single().entity.id))
                }
                is ItemCodeMatch.Multiple -> {
                    _uiState.update {
                        it.copy(scanCandidates = result.items.map { item -> item.entity })
                    }
                }
                is ItemCodeMatch.None, null -> {
                    _uiState.update { it.copy(scanCandidates = emptyList()) }
                    _effects.tryEmit(CatalogEffect.ScanNoMatch(trimmed))
                }
            }
        }
    }

    /**
     * Terminal (RESTRICTED) settlement of a scan queued while cold:
     * emit its [CatalogEffect.ScanNoMatch] exactly once. Candidates
     * are already cleared by the RESTRICTED state replacement.
     */
    private fun emitPendingScanNoMatch() {
        val pending = pendingScannedCode ?: return
        pendingScannedCode = null
        _effects.tryEmit(CatalogEffect.ScanNoMatch(pending))
    }

    private fun scanCandidatePicked(itemId: String) {
        _uiState.update { it.copy(scanCandidates = emptyList()) }
        onEvent(CatalogEvent.ItemClicked(itemId))
    }

    private fun onLocked() {
        loadJob?.cancel()
        loadJob = null
        searchJob?.cancel()
        searchJob = null
        countsJob?.cancel()
        countsJob = null
        clearLoadedStateForRestricted()
    }

    /**
     * Drop everything bound to the previous company/role: observers,
     * the applied query (which drives [items] to an empty page), the
     * loaded ids and the UI state. Called for lock AND for a role or
     * company that resolves null on a fresh unlock (C8), so stale rows
     * from an earlier session never survive the access loss.
     */
    private fun clearLoadedStateForRestricted() {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        loadedCompanyId = null
        loadedUserId = null
        loadedRole = null
        pendingScannedCode = null
        bulkJob?.cancel()
        bulkJob = null
        detailJobs.forEach { it.cancel() }
        detailJobs.clear()
        customsState.value = emptyList()
        queryKey.value = null
        _uiState.value = CatalogUiState(access = CatalogAccess.RESTRICTED)
    }

    private fun isStillSessionUser(userId: String): Boolean {
        if (closed) return false
        val current = sessionManager.state.value
        return current is SessionState.Unlocked && current.userId == userId
    }

    private suspend fun loadForUser(userId: String) {
        val role = try {
            loadRole(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (!isStillSessionUser(userId)) return
        if (role == null) {
            emitPendingScanNoMatch()
            clearLoadedStateForRestricted()
            return
        }
        val companyId = try {
            loadCompanyId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (!isStillSessionUser(userId)) return
        if (companyId == null) {
            emitPendingScanNoMatch()
            clearLoadedStateForRestricted()
            return
        }
        loadedCompanyId = companyId
        loadedUserId = userId
        loadedRole = role
        _uiState.update {
            it.copy(
                access = CatalogAccess.READY,
                canCreateItem = allowsCreateItem(role),
                canEditItem = allowsEditItem(role),
            )
        }
        startObservers(companyId, userId)
        if (repository == null) publishQuery()
        refreshParsedChips(companyId, _uiState.value.debouncedSearch)
        // Task 12 deep links: an item clicked before this load
        // finished (shoppi://stock-catalog?item= consumed by the
        // shell host on first composition) recorded its id but
        // could not start observers yet; start them now that the
        // company/session are known.
        _uiState.value.detailItemId?.let { pendingDetailId ->
            startDetailObservers(companyId, pendingDetailId, userId)
        }
        // Task 4 fix round 1: replay a scan delivered while this load
        // was suspended (see scannedCode), mirroring the detail replay
        // above. loadedCompanyId is set, so resolution proceeds now.
        val pendingScan = pendingScannedCode
        pendingScannedCode = null
        if (pendingScan != null) scannedCode(pendingScan)
    }

    private fun startObservers(companyId: String, userId: String) {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        if (repository != null) observerJobs += viewModelScope.launch {
            // Include Room's initial emission so a write during registration cannot be lost.
            repository.observeChanges(companyId).collect {
                val role = try {
                    loadRole(userId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (!isStillSessionUser(userId) || loadedCompanyId != companyId) return@collect
                if (role == null) {
                    clearLoadedStateForRestricted()
                    return@collect
                }
                loadedRole = role
                _uiState.update { state ->
                    state.copy(canCreateItem = allowsCreateItem(role), canEditItem = allowsEditItem(role))
                }
                refresh()
                val search = _uiState.value.debouncedSearch
                if (search.isNotBlank()) refreshParsedChips(companyId, search)
            }
        }
        observerJobs += viewModelScope.launch {
            observeCategories(companyId).collect { categories ->
                if (!isStillSessionUser(userId)) return@collect
                _uiState.update { it.copy(categories = categories) }
                // Chip labels fall back until categories land; reparse
                // once they do so category chips show canonical names.
                if (_uiState.value.debouncedSearch.isNotBlank()) {
                    refreshParsedChips(companyId, _uiState.value.debouncedSearch)
                }
            }
        }
        observerJobs += viewModelScope.launch {
            observeSuppliers(companyId).collect { suppliers ->
                if (!isStillSessionUser(userId)) return@collect
                _uiState.update { it.copy(suppliers = suppliers) }
            }
        }
        observerJobs += viewModelScope.launch {
            observeBrands(companyId).collect { brands ->
                if (!isStillSessionUser(userId)) return@collect
                _uiState.update { it.copy(brands = brands) }
            }
        }
        observerJobs += viewModelScope.launch {
            observeCustomPresets(companyId).collect { customs ->
                if (!isStillSessionUser(userId)) return@collect
                customsState.value = customs
                val detailItemNow = _uiState.value.detailItem
                if (detailItemNow != null) {
                    val (needsNow, customNow, customArchivedNow) = computeDetailFlags(detailItemNow)
                    _uiState.update {
                        it.copy(
                            detailNeedsDetails = needsNow,
                            detailIsCustom = customNow,
                            detailIsCustomArchived = customArchivedNow,
                        )
                    }
                }
            }
        }
    }

    private fun searchChanged(text: String) {
        _uiState.update { it.copy(rawSearch = text) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            _uiState.update { it.copy(debouncedSearch = text) }
            publishQuery()
            loadedCompanyId?.let { companyId -> refreshParsedChips(companyId, text) }
        }
    }

    private fun chipRemoved(chip: CatalogChip) {
        val companyId = loadedCompanyId ?: return
        val newRaw = removeChipFromSearch(_uiState.value.rawSearch, chip, _uiState.value.categories)
        searchJob?.cancel()
        // Chip removal applies immediately (no debounce): the parsed
        // facet is already computed, so waiting would feel broken.
        _uiState.update { it.copy(rawSearch = newRaw, debouncedSearch = newRaw) }
        publishQuery()
        refreshParsedChips(companyId, newRaw)
    }

    private fun clearAll() {
        searchJob?.cancel()
        _uiState.update {
            // Web parity (CatalogFilters.tsx clear): resets search +
            // dropdown filters; the needs toggle is a separate param
            // and survives (fix round 1 ruling).
            it.copy(
                rawSearch = "",
                debouncedSearch = "",
                filters = it.filters.copy(
                    categoryId = null,
                    brand = null,
                    supplierId = null,
                    stockStatus = StockStatusFilter.ALL,
                ),
                parsedChips = emptyList(),
            )
        }
        publishQuery()
    }

    /** Web toggleSort (CatalogTable.tsx:116-121): asc -> desc -> unsorted. */
    private fun sortHeaderClicked(key: CatalogSortKey) {
        val current = _uiState.value.sort
        val next = when {
            current.key != key -> CatalogSort(key = key, ascending = true)
            current.ascending -> CatalogSort(key = key, ascending = false)
            else -> CatalogSort(key = null, ascending = true)
        }
        _uiState.update { it.copy(sort = next) }
        publishQuery()
    }

    private fun publishQuery(clearSelection: Boolean = true) {
        val companyId = loadedCompanyId ?: return
        // Page-local selection (web CatalogTable changePage): a new
        // applied query is a new page set, so selection clears.
        // Refresh-generation republishes pass clearSelection=false.
        if (clearSelection) {
            _uiState.update { it.copy(selectedItemIds = emptySet()) }
        }
        val state = _uiState.value
        val query = QueryKey(
            companyId = companyId,
            search = state.debouncedSearch,
            filters = state.filters,
            sort = state.sort,
            generation = queryGeneration,
            snapshot = repository?.generation(companyId, state.debouncedSearch, state.filters, state.sort),
        )
        queryKey.value = query
        refreshCounts(query)
    }

    private fun refreshCounts(query: QueryKey) {
        countsJob?.cancel()
        countsJob = viewModelScope.launch {
            val counts = try {
                query.snapshot?.counts() ?: checkNotNull(catalogCounts)(query.companyId, query.search, query.filters, query.sort)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return@launch
            if (queryKey.value != query) return@launch
            var total = counts.totalItemCount ?: counts.visibleCount
            if (counts.totalItemCount == null && counts.visibleCount == 0) {
                // Distinguish "no items at all" from "no matches":
                // one unfiltered counts pass when the visible set is
                // empty (web allItems.length check).
                val universe = try {
                    checkNotNull(catalogCounts)(
                        query.companyId,
                        "",
                        CatalogFilters(),
                        CatalogSort(key = null, ascending = true),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (universe != null) total = universe.visibleCount
            }
            // Re-check after the universe await: a newer query may
            // have superseded this job while it was suspended; its
            // (possibly stale) counts must not overwrite newer state.
            if (queryKey.value != query) return@launch
            _uiState.update {
                it.copy(
                    visibleCount = counts.visibleCount,
                    needsDetailsCount = counts.needsDetailsCount,
                    totalItemCount = total,
                )
            }
        }
    }

    private fun refreshParsedChips(companyId: String, rawSearch: String) {
        viewModelScope.launch {
            val parsed = try {
                parsedQuery(companyId, rawSearch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return@launch
            // A newer search superseded this parse; drop the result.
            if (_uiState.value.debouncedSearch != rawSearch) return@launch
            val chips = buildCatalogChips(parsed, _uiState.value.categories)
            _uiState.update {
                if (it.debouncedSearch == rawSearch) it.copy(parsedChips = chips) else it
            }
        }
    }

    // ---------- detail + bulk (Task 9) ----------

    private fun computeDetailFlags(
        item: StockItemEntity,
    ): Triple<Boolean, Boolean, Boolean> {
        val customs = customsState.value
        val preset = item.presetKey?.let { presetResolver.presetFor(it, customs) }
        val custom = item.presetKey?.let { key ->
            customs.firstOrNull { it.key == key && it.deletedAt == null }
        }
        val needs = needsDetails(
            preset,
            PresetAttributeCodec.decodeTolerant(item.attributesJson),
            item.modelNo,
            item.modelNoNotApplicable,
            item.needsReview,
        )
        return Triple(needs, custom != null, custom?.isActive == false)
    }

    private fun startDetailObservers(companyId: String, itemId: String, userId: String) {
        detailJobs.forEach { it.cancel() }
        detailJobs.clear()
        detailJobs += viewModelScope.launch {
            try {
                observeItemFlow(companyId, itemId).collect { item ->
                    if (!isStillSessionUser(userId)) return@collect
                    if (_uiState.value.detailItemId != itemId) return@collect
                    val flags = item?.let { computeDetailFlags(it) }
                    _uiState.update { current ->
                        if (current.detailItemId != itemId) {
                            current
                        } else {
                            current.copy(
                                detailItem = item,
                                detailNeedsDetails = flags?.first ?: false,
                                detailIsCustom = flags?.second ?: false,
                                detailIsCustomArchived = flags?.third ?: false,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow died with the database (lock/teardown race): stop quietly.
            }
        }
        detailJobs += viewModelScope.launch {
            try {
                observeMovementsFlow(companyId, itemId).collect { movements ->
                    if (!isStillSessionUser(userId)) return@collect
                    _uiState.update { current ->
                        if (current.detailItemId != itemId) current
                        else current.copy(detailMovements = movements)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow died with the database (lock/teardown race): stop quietly.
            }
        }
    }

    private fun closeDetail() {
        detailJobs.forEach { it.cancel() }
        detailJobs.clear()
        _uiState.update {
            it.copy(
                detailItemId = null,
                detailItem = null,
                detailMovements = emptyList(),
                detailBusy = false,
                detailError = null,
                detailNeedsDetails = false,
                detailIsCustom = false,
                detailIsCustomArchived = false,
                adjustSheetOpen = false,
                adjustFieldErrors = emptyMap(),
                adjustError = null,
                adjustBusy = false,
            )
        }
    }

    private fun selectionToggled(itemId: String) {
        if (!_uiState.value.canEditItem) return
        _uiState.update { current ->
            val next = current.selectedItemIds.toMutableSet()
            if (itemId in next) next.remove(itemId) else next.add(itemId)
            current.copy(selectedItemIds = next)
        }
    }

    private fun selectAllOnPage(itemIds: List<String>) {
        if (!_uiState.value.canEditItem) return
        _uiState.update { current ->
            // Web header checkbox (CatalogTable.tsx): checking sets
            // exactly the current page ids; unchecking clears.
            val pageIds = itemIds.toSet()
            if (pageIds.isNotEmpty() && current.selectedItemIds.containsAll(pageIds)) {
                current.copy(selectedItemIds = emptySet())
            } else {
                current.copy(selectedItemIds = pageIds)
            }
        }
    }

    private fun saveBarcode(value: String) {
        // Web BarcodeDisplay saveEdit: a trimmed-empty save is ignored
        // entirely (no write); clearing a barcode goes through the form.
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return
        val itemId = _uiState.value.detailItemId ?: return
        val companyId = loadedCompanyId ?: return
        val role = loadedRole ?: return
        if (_uiState.value.detailBusy) return
        _uiState.update { it.copy(detailBusy = true, detailError = null) }
        viewModelScope.launch {
            val result = try {
                updateItem(companyId, role, itemId, ItemPatch(barcode = trimmed), false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ItemResult.Failure(ItemFailure.STORAGE, "Failed to update barcode.")
            }
            _uiState.update { it.copy(detailBusy = false) }
            if (result is ItemResult.Failure) {
                _uiState.update { it.copy(detailError = result.message) }
            }
        }
    }

    private fun archiveDetail() {
        val item = _uiState.value.detailItem ?: return
        val itemId = item.id
        val companyId = loadedCompanyId ?: return
        val role = loadedRole ?: return
        if (_uiState.value.detailBusy) return
        _uiState.update { it.copy(detailBusy = true, detailError = null) }
        viewModelScope.launch {
            val result = try {
                archiveItem(companyId, role, itemId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ItemResult.Failure(
                    ItemFailure.STORAGE,
                    "Failed to archive item."
                )
            }
            _uiState.update { it.copy(detailBusy = false) }
            when (result) {
                is ItemResult.Success -> {
                    closeDetail()
                    refresh()
                    _effects.tryEmit(CatalogEffect.ArchiveCompleted(itemId, item.name))
                }
                is ItemResult.Failure -> {
                    _uiState.update { it.copy(detailError = result.message) }
                }
            }
        }
    }

    private fun adjustStockRequested() {
        val item = _uiState.value.detailItem ?: return
        if (!item.isStockTracked) return
        _uiState.update {
            it.copy(
                adjustSheetOpen = true,
                adjustFieldErrors = emptyMap(),
                adjustError = null,
            )
        }
    }

    private fun adjustStockDismissed() {
        if (_uiState.value.adjustBusy) return
        _uiState.update {
            it.copy(
                adjustSheetOpen = false,
                adjustFieldErrors = emptyMap(),
                adjustError = null,
            )
        }
    }

    private fun adjustStockSave(newStockText: String, note: String?) {
        val itemId = _uiState.value.detailItemId ?: return
        val companyId = loadedCompanyId ?: return
        val role = loadedRole ?: return
        if (_uiState.value.adjustBusy) return
        val itemName = _uiState.value.detailItem?.name.orEmpty()

        fun fieldFailure(key: String, message: String) {
            _uiState.update {
                it.copy(adjustFieldErrors = mapOf(key to message), adjustError = null)
            }
        }

        // Parse order mirrors ItemFormState.numericError: blank,
        // then negative, then invalid quantity (scale > 3 included).
        val trimmedText = newStockText.trim()
        if (trimmedText.isEmpty()) {
            fieldFailure("currentStock", "Enter the new stock quantity.")
            return
        }
        val negative = try {
            BigDecimal(trimmedText).signum() < 0
        } catch (e: NumberFormatException) {
            false
        }
        if (negative) {
            fieldFailure("currentStock", "Current stock cannot be negative")
            return
        }
        val quantity = Quantity.parse(trimmedText)
        if (quantity == null) {
            fieldFailure("currentStock", "Enter a valid quantity.")
            return
        }
        val trimmedNote = note?.trim().orEmpty()
        if (trimmedNote.length > 500) {
            fieldFailure("note", "Note is too long.")
            return
        }
        val noteToSend = trimmedNote.takeIf { it.isNotEmpty() }

        _uiState.update {
            it.copy(adjustBusy = true, adjustFieldErrors = emptyMap(), adjustError = null)
        }
        viewModelScope.launch {
            val result = try {
                adjustStockItem(companyId, role, itemId, quantity, noteToSend)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ItemResult.Failure(ItemFailure.STORAGE, "Failed to adjust stock.")
            }
            // Captured-itemId guard: if the detail moved on while
            // the save was in flight, ignore this completion (no
            // close on the wrong item's sheet, no emit carrying a
            // stale/empty name) — only clear the busy flag so the
            // new detail is not stranded.
            if (_uiState.value.detailItemId != itemId) {
                _uiState.update { it.copy(adjustBusy = false) }
                return@launch
            }
            when (result) {
                is ItemResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            adjustBusy = false,
                            adjustFieldErrors = result.fieldErrors,
                            adjustError = if (result.fieldErrors.isEmpty()) result.message else null,
                        )
                    }
                }
                is ItemResult.Success -> {
                    _uiState.update {
                        it.copy(
                            adjustBusy = false,
                            adjustSheetOpen = false,
                            adjustFieldErrors = emptyMap(),
                            adjustError = null,
                        )
                    }
                    if (result.changed) {
                        refresh()
                        _effects.tryEmit(CatalogEffect.StockAdjusted(itemName))
                    }
                }
            }
        }
    }

    /**
     * Archive-Undo: restore an archived item by a status patch to
     * active (fromFormSave=false, so a pending needs_review survives).
     * Called from the scaffold snackbar action in [CatalogRoute],
     * whose scope outlives the detail pane (Task 8 lesson).
     */
    suspend fun restoreItem(itemId: String): ItemResult {
        val companyId = loadedCompanyId
            ?: return ItemResult.Failure(ItemFailure.STORAGE, "Store not ready.")
        val role = loadedRole
            ?: return ItemResult.Failure(ItemFailure.STORAGE, "Store not ready.")
        val result = updateItem(
            companyId, role, itemId, ItemPatch(status = STATUS_ACTIVE), false,
        )
        if (result is ItemResult.Success) refresh()
        return result
    }

    // ---------- CSV import/export (Task 10) ----------

    /**
     * Visible-row export snapshot (web CSVExportButton data =
     * visibleItems): current applied search/filters/sort via
     * CatalogRepository.visibleItems. Empty when not READY.
     */
    suspend fun exportSnapshotRows(): List<StockItemEntity> {
        // Fix round 1: failures PROPAGATE (only CancellationException
        // is special, by virtue of passing through). The route shows
        // "Export failed. Please try again." - a silent empty would
        // look like a successful no-op export.
        val companyId = loadedCompanyId ?: return emptyList()
        val state = _uiState.value
        return visibleItemsSnapshot(
            companyId, state.debouncedSearch, state.filters, state.sort,
        )
    }

    /**
     * Live SKUs for import validation (web existingSkus). Uses the
     * unfiltered visible snapshot, so archived SKUs are not seen
     * here; a colliding archived SKU then fails per-row at create
     * with the repository duplicate reason (still non-atomic).
     */
    suspend fun importKnownSkus(): List<String> {
        val companyId = loadedCompanyId ?: return emptyList()
        return try {
            visibleItemsSnapshot(companyId, "", CatalogFilters(), CatalogSort(key = null, ascending = true))
                .map { it.sku }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Execute a validated CSV import (valid rows only, sequential
     * creates, per-row reasons; see executeCatalogCsvImport), then
     * refresh() so list/counts republish (Task 8 pointer). Guards
     * mirror the create_item gate: without a loaded company/role or
     * CREATE_ITEM permission every row fails with the repository
     * permission copy.
     */
    suspend fun performCsvImport(
        validRows: List<ValidatedCsvRow>,
        onRowProcessed: (Int) -> Unit = {},
    ): CsvImportOutcome {
        val companyId = loadedCompanyId
        val role = loadedRole
        val actorCompanyId = companyId
        val actorRole = role
        val mayCreate = _uiState.value.canCreateItem
        val categories = _uiState.value.categories
        val suppliers = _uiState.value.suppliers
        val outcome = executeCatalogCsvImport(validRows, categories, suppliers, onRowProcessed) { input ->
            val cid = actorCompanyId
            val actor = actorRole
            if (!mayCreate || cid == null || actor == null) {
                ItemResult.Failure(
                    ItemFailure.PERMISSION_DENIED,
                    "You do not have permission to create items.",
                )
            } else {
                createItemForImport(cid, actor, input)
            }
        }
        if (outcome.created > 0) refresh()
        return outcome
    }

    private fun runBulk(patch: ItemPatch) {
        if (!_uiState.value.canEditItem) return
        if (bulkJob?.isActive == true) return
        val ids = _uiState.value.selectedItemIds.toList()
        if (ids.isEmpty()) return
        val companyId = loadedCompanyId ?: return
        val role = loadedRole ?: return
        bulkJob = viewModelScope.launch {
            _uiState.update { it.copy(bulkBusy = true) }
            var updated = 0
            val messages = mutableListOf<String>()
            // Sequential per-item updates, each its own transaction
            // (web handleBulkUpdate allSettled semantics, Android
            // sequential writes): partial success is reported, every
            // failure counted, messages deduped in the toast text.
            for (id in ids) {
                val result = try {
                    updateItem(companyId, role, id, patch, false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ItemResult.Failure(
                        ItemFailure.STORAGE,
                        e.message ?: "Failed to update item.",
                    )
                }
                when (result) {
                    is ItemResult.Success -> updated++
                    is ItemResult.Failure -> messages += result.message
                }
            }
            // Fix round 1 Important 2: bulk-archiving the item open in
            // the detail pane closes the pane instead of stranding it
            // on Loading (observeItem is live-only; archived reads null).
            val openDetailId = _uiState.value.detailItemId
            if (patch.status == "archived" && openDetailId != null && ids.contains(openDetailId)) {
                closeDetail()
            }
            _uiState.update { it.copy(bulkBusy = false, selectedItemIds = emptySet()) }
            refresh()
            _effects.tryEmit(
                CatalogEffect.BulkCompleted(bulkResultMessage(updated, ids.size, messages)),
            )
        }
    }

}
