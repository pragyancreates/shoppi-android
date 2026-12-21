package com.shoppi.feature.invoices.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.database.entity.InvoiceDraftEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Web list page size as the paging page size (customers precedent). */
internal const val INVOICE_PAGE_SIZE = 25

/**
 * Hoisted invoice list state (spec section 12.1): the search
 * [query], the derived-status filter [status] (null = all), and
 * whether the single company draft exists ([hasDraft], drives the
 * resume banner).
 */
data class InvoiceListUiState(
    val query: String = "",
    val status: PaymentStatus? = null,
    val hasDraft: Boolean = false,
)

/**
 * Invoice list ViewModel (M11 Task 6).
 *
 * The public constructor takes the session company resolved by the
 * app graph ([InvoiceRepository] paging/draft calls delegate to
 * it). The internal primary constructor takes paging/draft seams,
 * mirroring CustomersViewModel: tests drive fakes, production
 * delegates to the repository.
 *
 * Query lifecycle: settled text and immediate status changes publish a fresh
 * QueryKey; [items] flatMapLatest-creates a new Pager per key and
 * caches pages in the ViewModel scope (cachedIn, catalog/parties
 * precedent). [refresh] bumps the generation so an unchanged query
 * still republishes.
 *
 * Draft lifecycle: the company's single draft is observed for the
 * ViewModel's lifetime and only its presence is surfaced (the
 * editor owns the payload). [discardDraft] deletes through the
 * repository; the banner clears when the observed flow emits null.
 * A delete failure leaves the banner in place (the draft still
 * exists) and never crashes the list.
 */
class InvoiceListViewModel internal constructor(
    private val companyId: String,
    private val pagingFlow: (
        companyId: String,
        query: String,
        status: PaymentStatus?,
        initialSize: Int,
    ) -> Flow<PagingData<InvoiceListRow>>,
    private val observeDraft: (companyId: String) -> Flow<InvoiceDraftEntity?>,
    private val deleteDraft: suspend (companyId: String) -> Unit,
) : ViewModel() {

    constructor(
        repository: InvoiceRepository,
        companyId: String,
    ) : this(
        companyId = companyId,
        pagingFlow = { cid, query, status, initialSize ->
            Pager(
                PagingConfig(
                    pageSize = INVOICE_PAGE_SIZE,
                    initialLoadSize = initialSize,
                ),
            ) {
                repository.invoicePagingSource(cid, query, status)
            }.flow
        },
        observeDraft = repository::observeDraft,
        deleteDraft = repository::deleteDraft,
    )

    private val _uiState = MutableStateFlow(InvoiceListUiState())
    val uiState: StateFlow<InvoiceListUiState> = _uiState.asStateFlow()

    private data class QueryKey(
        val initialSize: Int,
        val companyId: String,
        val query: String,
        val status: PaymentStatus?,
        val generation: Int = 0,
    )

    private val queryKey = MutableStateFlow<QueryKey?>(null)
    private var appliedQuery = ""
    private var pendingSearch: Job? = null

    /** Bumped by [refresh] so an unchanged query still republishes. */
    private var queryGeneration = 0

    /**
     * True once the list destination has resumed or left at least
     * once (M21 final-review fix). Lets the first resume coalesce
     * with the init publish while any return to the list refreshes.
     */
    private var listVisited = false

    /**
     * Paging rows, shared as a StateFlow so the screen collects one
     * upstream Pager per query (parties precedent). Eagerly started:
     * this ViewModel is scoped to the invoices destination.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val items: StateFlow<PagingData<InvoiceListRow>> = queryKey
        .filterNotNull()
        .flatMapLatest { query ->
            pagingFlow(query.companyId, query.query, query.status, query.initialSize)
        }
        .cachedIn(viewModelScope)
        .stateIn(viewModelScope, SharingStarted.Eagerly, PagingData.empty())

    init {
        publishQuery()
        viewModelScope.launch {
            try {
                observeDraft(companyId).collect { draft ->
                    _uiState.update { it.copy(hasDraft = draft != null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Draft observation failing must not crash the list;
                // the banner simply stays as last known.
            }
        }
    }

    fun onQueryChange(text: String) {
        if (text == _uiState.value.query) return
        _uiState.update { it.copy(query = text) }
        pendingSearch?.cancel()
        if (text == appliedQuery) return
        pendingSearch = viewModelScope.launch {
            delay(300)
            appliedQuery = text
            publishQuery()
        }
    }

    fun onStatusChange(status: PaymentStatus?) {
        _uiState.update { it.copy(status = status) }
        publishQuery()
    }

    /** Discard the observed draft; the banner clears on the null emission. */
    fun discardDraft() {
        viewModelScope.launch {
            try {
                deleteDraft(companyId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The draft still exists, so the banner stays; the
                // list remains usable either way.
            }
        }
    }

    /**
     * List destination resumed (M21 final-review fix). The list VM
     * outlives editor/detail navigation and cachedIn never re-queries
     * the snapshot PagingSource on its own; the first resume skips
     * (init already started the initial load) and every later resume
     * republishes the current query so in-session saves, deletes and
     * payment changes are visible on return.
     */
    fun onListResumed() {
        if (listVisited) {
            queryGeneration++
            publishQuery(returnSize)
            returnSize = INVOICE_PAGE_SIZE
        } else {
            listVisited = true
        }
    }

    /**
     * Seed the visited flag when the host is created on a restored
     * back stack topped by a non-list destination (M21 fix round 2).
     * In that lifetime the list composable is never entered, so the
     * normal leave/resume effects cannot seed it; the first real
     * pop-back resume must republish instead of coalescing with the
     * VM-init snapshot. Cold start at the list (or a restore topped
     * at the list) leaves the flag clear and still coalesces once.
     */
    fun markVisitedForRestoredBackStack() {
        listVisited = true
    }

    /** List destination left composition (navigated to editor/detail). */
    fun onListLeft() {
        markVisitedForRestoredBackStack()
    }

    /** Republish the current query as a new paging generation. */
    fun refresh() {
        queryGeneration++
        publishQuery()
    }

    private var returnSize = INVOICE_PAGE_SIZE

    // A fresh snapshot smaller than the restored viewport clamps the list to
    // the end of page one. Refill only the pages already shown on this visit.
    fun onDetailOpened(loadedRows: Int) {
        returnSize = maxOf(INVOICE_PAGE_SIZE, loadedRows)
    }

    private fun publishQuery(initialSize: Int = INVOICE_PAGE_SIZE) {
        InvoiceListPerfTrace.publishQuery()
        val state = _uiState.value
        queryKey.value = QueryKey(
            initialSize = initialSize,
            companyId = companyId,
            query = appliedQuery,
            status = state.status,
            generation = queryGeneration,
        )
    }
}
