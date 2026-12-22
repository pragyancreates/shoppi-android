package com.shoppi.feature.ledgers.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.shoppi.data.ledger.LedgerHeaderTotals
import com.shoppi.data.ledger.LedgerListRow
import com.shoppi.data.ledger.LedgerRepository
import com.shoppi.model.ledger.LedgerQuery
import com.shoppi.model.ledger.LedgerTypeFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Web list page size as the paging page size (receipts precedent). */
internal const val LEDGER_PAGE_SIZE = 25

/**
 * Ledger list ViewModel (M14 Task 4, spec section 5; web parity
 * `src/routes/app.ledgers.tsx` + `src/lib/ledger-filters.ts`:
 * search by name/phone, All/Sales only/Receipt only/Both chips,
 * With-debt-only toggle, 25/page, header totals independent of
 * the list filters — spec Dv4).
 *
 * The public constructor takes the session company resolved by
 * the app graph ([LedgerRepository.ledgerPagingSource] /
 * [LedgerRepository.observeHeaderTotals] delegate to it). The
 * internal primary constructor takes paging/header provider
 * seams, mirroring ReceiptListViewModel exactly:
 * LedgerRepository is a concrete final class, so tests cannot
 * subclass it — the seams are the minimal provider interface the
 * receipts precedent uses, and production delegates them to the
 * repository.
 *
 * Query lifecycle: every settled search or chip/debt-only change publishes
 * a fresh QueryKey carrying the whole [LedgerQuery] (each handler
 * preserves the other two fields — web chips+toggle compose);
 * [items] flatMapLatest-creates a new Pager per key and caches
 * pages in the ViewModel scope (cachedIn, receipts precedent).
 * [refresh] bumps the generation so an unchanged query still
 * republishes.
 *
 * Header totals: observed for the ViewModel's lifetime into
 * [headerTotals]; null until the first emission (the screen
 * hides the totals box while null rather than showing
 * misleading zeros). A header-flow failure leaves the last
 * known value in place (null if none yet) and never crashes
 * the list — the InvoiceListViewModel draft precedent.
 */
class LedgerListViewModel internal constructor(
    private val companyId: String,
    private val pagingFlow: (
        companyId: String,
        query: LedgerQuery,
    ) -> Flow<PagingData<LedgerListRow>>,
    private val headerTotalsFlow: (
        companyId: String,
    ) -> Flow<LedgerHeaderTotals>,
) : ViewModel() {

    constructor(
        repository: LedgerRepository,
        companyId: String,
    ) : this(
        companyId = companyId,
        pagingFlow = { cid, query ->
            Pager(
                PagingConfig(
                    pageSize = LEDGER_PAGE_SIZE,
                    initialLoadSize = LEDGER_PAGE_SIZE,
                ),
            ) {
                repository.ledgerPagingSource(cid, query)
            }.flow
        },
        headerTotalsFlow = repository::observeHeaderTotals,
    )

    private val _query = MutableStateFlow(LedgerQuery())
    private val _searchText = MutableStateFlow("")
    val searchText = _searchText.asStateFlow()
    private var pendingSearch: Job? = null
    val query: StateFlow<LedgerQuery> = _query.asStateFlow()

    private val _headerTotals = MutableStateFlow<LedgerHeaderTotals?>(null)

    /** Live header totals (spec Dv4, filter-independent); null while loading. */
    val headerTotals: StateFlow<LedgerHeaderTotals?> = _headerTotals.asStateFlow()

    private data class QueryKey(
        val companyId: String,
        val query: LedgerQuery,
        val generation: Int = 0,
    )

    private val queryKey = MutableStateFlow<QueryKey?>(null)

    /** Bumped by [refresh] so an unchanged query still republishes. */
    private var queryGeneration = 0

    /**
     * Paging rows, shared as a StateFlow so the screen collects one
     * upstream Pager per query (receipts precedent). Eagerly
     * started: this ViewModel is scoped to the ledgers
     * destination.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val items: StateFlow<PagingData<LedgerListRow>> = queryKey
        .filterNotNull()
        .flatMapLatest { key ->
            pagingFlow(key.companyId, key.query)
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PagingData.empty())

    init {
        publishQuery()
        viewModelScope.launch {
            try {
                headerTotalsFlow(companyId).collect { totals ->
                    _headerTotals.value = totals
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Header observation failing must not crash the
                // list; the box simply stays hidden / last known.
            }
        }
    }

    fun onSearchChange(text: String) {
        _searchText.value = text
        pendingSearch?.cancel()
        pendingSearch = viewModelScope.launch {
            delay(275)
            _query.update { it.copy(search = text) }
            publishQuery()
        }
    }

    fun onFilterChange(filter: LedgerTypeFilter) {
        _query.update { it.copy(filter = filter) }
        publishQuery()
    }

    fun onDebtOnlyChange(debtOnly: Boolean) {
        _query.update { it.copy(debtOnly = debtOnly) }
        publishQuery()
    }

    /** Republish the current query as a new paging generation. */
    fun refresh() {
        queryGeneration++
        publishQuery()
    }

    /**
     * Resume hook: invalidate the cached Pager generation so a receipt
     * posted while the ledger detail was covered is refetched. Called
     * from a LifecycleResumeEffect, never from recomposition.
     */
    fun onResume() {
        refresh()
    }

    private fun publishQuery() {
        queryKey.value = QueryKey(
            companyId = companyId,
            query = _query.value,
            generation = queryGeneration,
        )
    }
}
