package com.shoppi.feature.receipts.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.shoppi.data.receipt.ReceiptListItem
import com.shoppi.data.receipt.ReceiptRepository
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
import java.util.Locale

/** Web list page size as the paging page size (invoices precedent). */
internal const val RECEIPT_PAGE_SIZE = 25

/**
 * Caller-escaped LIKE pattern for
 * [ReceiptRepository.receiptPagingSource] (M13 spec section 6.6):
 * the repository pattern is caller-escaped, so the list
 * ViewModel owns escaping - trim, lowercase (ROOT), escape
 * backslash first, then % and _, and wrap in %term%. Mirrors
 * InvoiceRepository.searchPattern exactly (invoices precedent);
 * blank input publishes null (no filter).
 */
internal fun receiptSearchPattern(query: String): String? {
    val q = query.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) return null
    val escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    return "%" + escaped + "%"
}

/** Hoisted receipt list state (spec section 8): the search [query]. */
data class ReceiptListUiState(
    val query: String = "",
)

/**
 * Receipt list ViewModel (M13 Task 7, spec section 8).
 *
 * The public constructor takes the session company resolved by
 * the app graph ([ReceiptRepository.receiptPagingSource] calls
 * delegate to it). The internal primary constructor takes a
 * paging seam, mirroring InvoiceListViewModel: tests drive
 * fakes, production delegates to the repository.
 *
 * Query lifecycle: every search change publishes a fresh
 * QueryKey carrying the caller-escaped pattern
 * ([receiptSearchPattern]); [items] flatMapLatest-creates a new
 * Pager per key and caches pages in the ViewModel scope
 * (cachedIn, invoices precedent). [refresh] bumps the generation
 * so an unchanged query still republishes.
 */
class ReceiptListViewModel internal constructor(
    private val companyId: String,
    private val pagingFlow: (
        companyId: String,
        pattern: String?,
    ) -> Flow<PagingData<ReceiptListItem>>,
) : ViewModel() {

    constructor(
        repository: ReceiptRepository,
        companyId: String,
    ) : this(
        companyId = companyId,
        pagingFlow = { cid, pattern ->
            Pager(
                PagingConfig(
                    pageSize = RECEIPT_PAGE_SIZE,
                    initialLoadSize = RECEIPT_PAGE_SIZE,
                ),
            ) {
                repository.receiptPagingSource(cid, pattern)
            }.flow
        },
    )

    private val _uiState = MutableStateFlow(ReceiptListUiState())
    val uiState: StateFlow<ReceiptListUiState> = _uiState.asStateFlow()

    private data class QueryKey(
        val companyId: String,
        val pattern: String?,
        val generation: Int = 0,
    )

    private val queryKey = MutableStateFlow<QueryKey?>(null)

    /** Bumped by [refresh] so an unchanged query still republishes. */
    private var queryGeneration = 0

    /**
     * Wave #4 receipts-list freshness (follows InvoiceListViewModel precedent):
     * true once the list destination has resumed or left at least once. The
     * first resume coalesces with init's publish; every later resume republishes
     * so receipts created via the receive flow are visible without restart.
     */
    private var listVisited = false

    /**
     * Paging rows, shared as a StateFlow so the screen collects one
     * upstream Pager per query (invoices precedent). Eagerly
     * started: this ViewModel is scoped to the receipts
     * destination.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val items: StateFlow<PagingData<ReceiptListItem>> = queryKey
        .filterNotNull()
        .flatMapLatest { query ->
            pagingFlow(query.companyId, query.pattern)
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PagingData.empty())

    init {
        publishQuery()
    }

    fun onQueryChange(text: String) {
        _uiState.update { it.copy(query = text) }
        publishQuery()
    }

    /**
     * List destination resumed: first resume skips (init already published),
     * every later resume republishes the current query so in-session saves are
     * visible on return without a process restart.
     */
    fun onListResumed() {
        if (listVisited) {
            refresh()
        } else {
            listVisited = true
        }
    }

    /** Seed the visited flag when restored on a non-list destination. */
    fun markVisitedForRestoredBackStack() {
        listVisited = true
    }

    /** List destination left composition (navigated to receive/detail). */
    fun onListLeft() {
        markVisitedForRestoredBackStack()
    }

    /** Republish the current query as a new paging generation. */
    fun refresh() {
        queryGeneration++
        publishQuery()
    }

    private fun publishQuery() {
        val state = _uiState.value
        queryKey.value = QueryKey(
            companyId = companyId,
            pattern = receiptSearchPattern(state.query),
            generation = queryGeneration,
        )
    }
}
