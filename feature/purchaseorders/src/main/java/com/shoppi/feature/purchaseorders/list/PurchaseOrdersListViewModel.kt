package com.shoppi.feature.purchaseorders.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.shoppi.data.purchase.PURCHASE_ORDER_PAGE_SIZE
import com.shoppi.data.purchase.PurchaseOrderListItem
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.purchase.PurchaseOrderStats
import com.shoppi.model.purchase.PurchaseOrderFilters
import com.shoppi.model.purchase.activePurchaseOrderFilterCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** Hoisted purchase-order list state (spec Dv10): filters + filtered-set stats. */
data class PurchaseOrdersListUiState(
    val filters: PurchaseOrderFilters = PurchaseOrderFilters(),
    val stats: PurchaseOrderStats? = null,
    val statsLoading: Boolean = true,
    val error: String? = null,
)

/**
 * Purchase-order list ViewModel (M16 Task 6, spec Dv9/Dv10; web
 * parity `src/routes/app.purchase-orders.tsx` +
 * `src/components/purchase-orders/POSummaryStats.tsx` /
 * `PurchaseOrdersFilters.tsx` / `PurchaseOrdersTable.tsx`:
 * status multi-filter, supplier filter, created-date range,
 * stats over the FILTERED set, created-desc order, 20/page).
 *
 * The public constructor takes the session company resolved by
 * the app graph ([PurchaseOrderRepository.pagingSource] /
 * [PurchaseOrderRepository.orderStats] delegate to it). The
 * internal primary constructor takes paging/stats provider
 * seams, mirroring DaybookListViewModel exactly:
 * PurchaseOrderRepository is a concrete final class, so tests
 * cannot subclass it — the seams are the minimal provider
 * interface the daybook precedent uses, and production delegates
 * them to the repository.
 *
 * Query lifecycle: every filter change (and [refresh])
 * publishes a fresh QueryKey carrying the whole
 * [PurchaseOrderFilters] plus a generation; [pagingData]
 * flatMapLatest-creates a new Pager per key and caches pages in
 * the ViewModel scope (cachedIn, daybook precedent). Stats are
 * recomputed per publish in a launched coroutine with a
 * generation guard copied from the daybook VM's shape: a slow
 * stale result completing after a newer one is dropped (and
 * never flips the loading flag). A stats failure is contained
 * per publish — error surfaces, stats stay null — and the next
 * publish recovers.
 */
class PurchaseOrdersListViewModel internal constructor(
    private val companyId: String,
    private val pagingFlow: (
        companyId: String,
        filters: PurchaseOrderFilters,
    ) -> Flow<PagingData<PurchaseOrderListItem>>,
    private val statsLoader: suspend (
        companyId: String,
        filters: PurchaseOrderFilters,
    ) -> PurchaseOrderStats,
) : ViewModel() {

    constructor(
        repository: PurchaseOrderRepository,
        companyId: String,
    ) : this(
        companyId = companyId,
        pagingFlow = { cid, filters ->
            Pager(
                PagingConfig(
                    pageSize = PURCHASE_ORDER_PAGE_SIZE,
                    initialLoadSize = PURCHASE_ORDER_PAGE_SIZE,
                ),
            ) {
                repository.pagingSource(cid, filters)
            }.flow
        },
        statsLoader = repository::orderStats,
    )

    private val _uiState = MutableStateFlow(PurchaseOrdersListUiState())
    val uiState: StateFlow<PurchaseOrdersListUiState> = _uiState.asStateFlow()

    private data class QueryKey(
        val companyId: String,
        val filters: PurchaseOrderFilters,
        val generation: Int = 0,
    )

    private val queryKey = MutableStateFlow<QueryKey?>(null)

    /** Bumped by every publish so an unchanged filter set still republishes. */
    private var queryGeneration = 0

    /** Stale-result guard for the stats loads (daybook generation shape). */
    private var statsGeneration = 0

    /**
     * Paging rows, recreated per filter publish and cached in the
     * ViewModel scope (daybook precedent). Shared as a StateFlow
     * (a [Flow]) so exactly one upstream Pager per publish is
     * collected, eagerly: this ViewModel is scoped to the
     * purchase-orders destination.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val pagingData: StateFlow<PagingData<PurchaseOrderListItem>> = queryKey
        .filterNotNull()
        .flatMapLatest { key ->
            pagingFlow(key.companyId, key.filters)
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PagingData.empty())

    init {
        publishCurrent()
    }

    fun onFiltersChanged(filters: PurchaseOrderFilters) {
        _uiState.update { it.copy(filters = filters) }
        publishCurrent()
    }

    /** Republish the current filters as a new paging/stats generation. */
    fun refresh() {
        publishCurrent()
    }

    /** Active-filter badge count for [state] (model fn, web parity). */
    fun activeFilterCount(state: PurchaseOrdersListUiState): Int =
        activePurchaseOrderFilterCount(state.filters)

    private fun publishCurrent() {
        val filters = _uiState.value.filters
        queryGeneration++
        queryKey.value = QueryKey(
            companyId = companyId,
            filters = filters,
            generation = queryGeneration,
        )
        val generation = ++statsGeneration
        _uiState.update {
            it.copy(stats = null, statsLoading = true, error = null)
        }
        viewModelScope.launch {
            try {
                val stats = statsLoader(companyId, filters)
                if (generation == statsGeneration) {
                    _uiState.update {
                        it.copy(stats = stats, statsLoading = false, error = null)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == statsGeneration) {
                    // Fixed friendly copy only (fix round 1, review
                    // minor): the raw exception never reaches UI
                    // state, and a null exception message can no
                    // longer surface as a silent no-error state.
                    _uiState.update {
                        it.copy(
                            stats = null,
                            statsLoading = false,
                            error = "Couldn't load purchase order summary.",
                        )
                    }
                }
            }
        }
    }
}
