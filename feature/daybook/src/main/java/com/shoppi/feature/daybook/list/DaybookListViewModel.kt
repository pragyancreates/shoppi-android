package com.shoppi.feature.daybook.list

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.shoppi.data.daybook.DaybookHeader
import com.shoppi.data.daybook.DaybookRepository
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookPreset
import com.shoppi.model.daybook.DaybookQuery
import com.shoppi.model.daybook.DaybookTypeFilter
import com.shoppi.model.daybook.daybookRangeFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.LocalDate

/** Web list page size as the paging page size (ledgers precedent). */
internal const val DAYBOOK_PAGE_SIZE = 50

/** SavedStateHandle keys for process-death query restoration. */
private const val KEY_PRESET = "daybookPreset"
private const val KEY_FROM = "daybookFromIso"
private const val KEY_TO = "daybookToIso"
private const val KEY_TYPE = "daybookType"
private const val KEY_SEARCH = "daybookSearch"
private const val KEY_GENERATION = "daybookGeneration"

/**
 * Daybook list ViewModel (M15 Task 7, spec Dv5-Dv7; web parity
 * `src/routes/app.daybook.tsx` + `src/lib/daybook-range.ts`:
 * Today default preset, This month / All / Custom ranges, type
 * chips, search, 50/page, filtered Dr/Cr totals + range count).
 *
 * The public constructor takes the session company resolved by
 * the app graph and builds a [Pager] over
 * [DaybookRepository.pagingSource] at the repository's fixed page
 * size. The internal primary constructor takes paging/header/
 * all-filtered provider seams, mirroring LedgerListViewModel
 * exactly: DaybookRepository is a concrete final class, so tests
 * cannot subclass it — the seams are the minimal provider
 * interface the ledgers precedent uses, and production delegates
 * them to the repository.
 *
 * Query lifecycle: every preset/range/type change or settled search
 * publishes a fresh QueryKey carrying the whole [DaybookQuery]
 * plus the [DaybookPreset] (the model query has no preset field;
 * the ViewModel tracks it alongside). [items] flatMapLatest-
 * creates a new Pager per key and caches pages in the ViewModel
 * scope (cachedIn, ledgers precedent). Every publish — handler
 * edits (including equal-value republications) and [refresh]
 * alike — advances [queryGeneration], so the screen can observe
 * republications the query StateFlow itself conflates and reset
 * its scroll/pager state on each one.
 *
 * Search stores the raw text the user typed; the model
 * `trimmedSearch` trims for matching (spec Dv5 deliberate
 * deviation from web).
 *
 * Header: observed per query (totals depend on type/search,
 * the range count on the bounds) into [header]; null until the
 * first emission for the current query (the screen hides the
 * totals box while null). A header-flow failure is contained
 * per query — the header becomes null and never crashes the
 * list; the next query change resubscribes (ledgers precedent).
 */
class DaybookListViewModel internal constructor(
    private val companyId: String,
    private val pagingFlow: (
        companyId: String,
        query: DaybookQuery,
    ) -> Flow<PagingData<DaybookEntry>>,
    private val headerFlow: (
        companyId: String,
        query: DaybookQuery,
    ) -> Flow<DaybookHeader>,
    private val allFiltered: suspend (
        companyId: String,
        query: DaybookQuery,
    ) -> List<DaybookEntry>,
    private val todayProvider: () -> LocalDate,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {

    constructor(
        repository: DaybookRepository,
        companyId: String,
        todayProvider: () -> LocalDate = LocalDate::now,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ) : this(
        companyId = companyId,
        savedStateHandle = savedStateHandle,
        pagingFlow = { cid, query ->
            Pager(
                PagingConfig(
                    pageSize = DAYBOOK_PAGE_SIZE,
                    initialLoadSize = DAYBOOK_PAGE_SIZE,
                ),
            ) {
                repository.pagingSource(cid, query)
            }.flow
        },
        headerFlow = repository::observeHeader,
        allFiltered = repository::allFiltered,
        todayProvider = todayProvider,
    )

    /**
     * Process death: the host injects a [SavedStateHandle] so a
     * replacement ViewModel comes back with the EXACT saved
     * preset/from/to/type/search instead of recomputing "today".
     * A missing (or corrupt) key falls back to the same default a
     * cold start gets.
     */
    private val restoredPreset: DaybookPreset = runCatching {
        savedStateHandle.get<String>(KEY_PRESET)?.let { DaybookPreset.valueOf(it) }
    }.getOrNull() ?: DaybookPreset.TODAY

    private fun defaultQuery(preset: DaybookPreset): DaybookQuery {
        val range = daybookRangeFor(preset, todayProvider())
        return DaybookQuery(fromIso = range.fromIso, toIso = range.toIso)
    }

    private val restoredQuery: DaybookQuery = if (
        listOf(KEY_FROM, KEY_TO, KEY_TYPE, KEY_SEARCH).all { savedStateHandle.contains(it) }
    ) {
        runCatching {
            DaybookQuery(
                fromIso = savedStateHandle.get<String>(KEY_FROM)?.takeIf { it.isNotEmpty() },
                toIso = savedStateHandle.get<String>(KEY_TO)?.takeIf { it.isNotEmpty() },
                type = DaybookTypeFilter.valueOf(
                    savedStateHandle.get<String>(KEY_TYPE) ?: DaybookTypeFilter.ALL.name,
                ),
                search = savedStateHandle.get<String>(KEY_SEARCH).orEmpty(),
            )
        }.getOrElse { defaultQuery(restoredPreset) }
    } else {
        defaultQuery(restoredPreset)
    }

    private val _preset = MutableStateFlow(restoredPreset)
    val preset: StateFlow<DaybookPreset> = _preset.asStateFlow()

    private val _query = MutableStateFlow(restoredQuery)
    private val _searchText = MutableStateFlow(restoredQuery.search)
    val searchText = _searchText.asStateFlow()
    private var pendingSearch: Job? = null
    val query: StateFlow<DaybookQuery> = _query.asStateFlow()

    /** True while the resolved bounds are reversed (`from > to`). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val reversedRange: StateFlow<Boolean> = _query
        .map { it.isReversedRange }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private data class QueryKey(
        val companyId: String,
        val query: DaybookQuery,
        val generation: Int = 0,
    )

    private val queryKey = MutableStateFlow<QueryKey?>(null)

    private val _queryGeneration = MutableStateFlow(
        runCatching { savedStateHandle.get<Int>(KEY_GENERATION) ?: 0 }
            .getOrDefault(0)
            .coerceAtLeast(0),
    )

    /**
     * Publication counter: restored from the saved-state holder,
     * so the initial publish in init() re-observes the query
     * WITHOUT advancing it (a restoration is not a query change).
     * Every subsequent publish — handler edits (including
     * equal-value republications the [query] flow conflates) and
     * [refresh] — advances it by one. The screen keys its scroll
     * reset and pending-pager cancellation on (query,
     * queryGeneration); same-query append loads never publish, so
     * a legitimate Next/Previous jump is never cancelled.
     */
    val queryGeneration: StateFlow<Int> = _queryGeneration.asStateFlow()

    /**
     * Paging rows, shared as a StateFlow so the screen collects one
     * upstream Pager per query (ledgers precedent). Eagerly
     * started: this ViewModel is scoped to the daybook destination.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val items: StateFlow<PagingData<DaybookEntry>> = queryKey
        .filterNotNull()
        .flatMapLatest { key ->
            pagingFlow(key.companyId, key.query)
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PagingData.empty())

    /**
     * Live header (filtered Dr/Cr totals + range count) for the
     * current query; null until the first emission. Failures are
     * caught per query and surface as null — never a crash, and
     * the next query change resubscribes.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val header: StateFlow<DaybookHeader?> = queryKey
        .filterNotNull()
        .flatMapLatest { key ->
            flow {
                // Clear the previous query's totals immediately: the
                // downstream stateIn would otherwise keep showing a
                // stale header until the new flow emits. Null stays
                // until the new query's header actually arrives.
                emit(null)
                emitAll(
                    headerFlow(key.companyId, key.query)
                        .map { it as DaybookHeader? }
                        .catch { e ->
                            if (e is CancellationException) throw e
                            emit(null)
                        },
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        // Re-observe the restored query WITHOUT advancing the
        // screen-visible generation: a fresh composition after
        // rotation/process death must not treat the restore as a
        // query change and reset the list scroll.
        queryKey.value = QueryKey(
            companyId = companyId,
            query = _query.value,
            generation = _queryGeneration.value,
        )
        persistQuery()
    }

    /**
     * Preset change (web `applyPreset`): TODAY/MONTH/ALL resolve
     * fresh bounds from the injected today; CUSTOM keeps the
     * existing bounds (the From/To editors own them then).
     */
    fun onPresetChange(preset: DaybookPreset) {
        _preset.value = preset
        if (preset != DaybookPreset.CUSTOM) {
            val range = daybookRangeFor(preset, todayProvider())
            _query.update { it.copy(fromIso = range.fromIso, toIso = range.toIso) }
        }
        publishQuery()
    }

    /**
     * From/To editor change (web `setManualRange`, app.daybook.tsx:124-127):
     * switches to CUSTOM. A blank bound (either `null` or an empty string,
     * the C10 empty-wire form) is an OPEN interval side — web writes
     * `value || null`. Normalizing here guarantees the model/DAO inclusive
     * matching, the SavedStateHandle empty-string encoding and the CSV
     * "All" sentinel all agree regardless of how a caller represents a
     * cleared date input.
     */
    fun onCustomRangeChange(fromIso: String?, toIso: String?) {
        _preset.value = DaybookPreset.CUSTOM
        _query.update {
            it.copy(
                fromIso = fromIso?.takeIf { iso -> iso.isNotEmpty() },
                toIso = toIso?.takeIf { iso -> iso.isNotEmpty() },
            )
        }
        publishQuery()
    }

    fun onTypeChange(type: DaybookTypeFilter) {
        _query.update { it.copy(type = type) }
        publishQuery()
    }

    fun onSearchChange(text: String) {
        _searchText.value = text
        savedStateHandle[KEY_SEARCH] = text
        pendingSearch?.cancel()
        pendingSearch = viewModelScope.launch {
            delay(275)
            _query.update { it.copy(search = text) }
            publishQuery()
        }
    }

    /** Republish the current query as a new paging generation. */
    fun refresh() {
        publishQuery()
    }

    /** Every row matching the current query (CSV/PDF export seam). */
    suspend fun allFilteredEntries(query: DaybookQuery = _query.value): List<DaybookEntry> =
        allFiltered(companyId, query)

    private fun publishQuery() {
        _queryGeneration.value += 1
        queryKey.value = QueryKey(
            companyId = companyId,
            query = _query.value,
            generation = _queryGeneration.value,
        )
        persistQuery()
    }

    /** Mirror the whole query + generation into the death holder. */
    private fun persistQuery() {
        savedStateHandle[KEY_PRESET] = _preset.value.name
        // Empty string is the wire form of an unbounded (null) bound:
        // SavedStateHandle must hold a non-null Bundle-compatible value.
        savedStateHandle[KEY_FROM] = _query.value.fromIso.orEmpty()
        savedStateHandle[KEY_TO] = _query.value.toIso.orEmpty()
        savedStateHandle[KEY_TYPE] = _query.value.type.name
        savedStateHandle[KEY_SEARCH] = searchText.value
        savedStateHandle[KEY_GENERATION] = _queryGeneration.value
    }
}
