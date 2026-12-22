package com.shoppi.feature.dashboard.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.search.GlobalSearchRepository
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.dashboard.SearchCustomerResult
import com.shoppi.model.dashboard.SearchInvoiceResult
import com.shoppi.model.dashboard.SearchItemResult
import com.shoppi.model.dashboard.SearchPoResult
import com.shoppi.model.dashboard.SearchSupplierResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import java.util.Locale

/** Immutable search screen state; [query] is the debounced/applied query. */
data class GlobalSearchUiState(
    val query: String = "",
    val items: List<SearchItemResult> = emptyList(),
    val customers: List<SearchCustomerResult> = emptyList(),
    val invoices: List<SearchInvoiceResult> = emptyList(),
    val suppliers: List<SearchSupplierResult> = emptyList(),
    val purchaseOrders: List<SearchPoResult> = emptyList(),
    val pages: List<SearchPageKind> = emptyList(),
    val actions: List<SearchActionKind> = emptyList(),
) {
    val totalResults: Int
        get() = items.size + customers.size + invoices.size + suppliers.size +
            purchaseOrders.size + pages.size + actions.size

    /** Whole-screen empty state: non-blank query, zero hits everywhere. */
    val showNoResults: Boolean
        get() = query.isNotBlank() && totalResults == 0
}

/**
 * Global search ViewModel (M18 spec 5.9): the query is debounced
 * 300ms and each new debounced value flatMapLatest-cancels the
 * in-flight load, so stale responses can never overwrite a newer
 * query's state. A blank/whitespace query shows Pages + Actions
 * only (permission-filtered, no repository calls); a non-blank
 * query label-filters pages/actions and loads the
 * permission-shaped entity sections. A failing section degrades
 * to empty - search never crashes the screen.
 */
class GlobalSearchViewModel(
    private val repository: GlobalSearchRepository,
    private val companyId: String,
    private val role: Role,
) : ViewModel() {

    private val queryFlow = MutableStateFlow("")
    val query: StateFlow<String> = queryFlow.asStateFlow()

    fun onQueryChange(value: String) {
        queryFlow.value = value
    }

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<GlobalSearchUiState> = queryFlow
        .debounce(DEBOUNCE_MILLIS)
        .flatMapLatest { rawQuery -> flow { emit(loadState(rawQuery)) } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = blankState(),
        )

    private fun allows(permission: Permission?): Boolean =
        permission == null || RolePermissions.allows(role, permission)

    private fun blankState(): GlobalSearchUiState = loadPagesActions(query = "")

    private fun loadPagesActions(query: String): GlobalSearchUiState {
        val needle = query.trim().lowercase(Locale.ROOT)
        val pages = SearchPageKind.entries.filter { page ->
            allows(page.permission) &&
                (needle.isEmpty() || page.label.lowercase(Locale.ROOT).contains(needle))
        }
        val actions = SearchActionKind.entries.filter { action ->
            allows(action.permission) &&
                (needle.isEmpty() || action.label.lowercase(Locale.ROOT).contains(needle))
        }
        return GlobalSearchUiState(query = query, pages = pages, actions = actions)
    }

    private suspend fun loadState(rawQuery: String): GlobalSearchUiState {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return loadPagesActions(rawQuery)
        val base = loadPagesActions(rawQuery)
        return coroutineScope {
            fun <T> section(permission: Permission, read: suspend (String, String) -> List<T>) =
                if (allows(permission)) async { searchOrEmpty { read(companyId, trimmed) } } else null

            val items = section(Permission.CATALOG, repository::searchItems)
            val customers = section(Permission.CUSTOMERS, repository::searchCustomers)
            val invoices = section(Permission.BILLING, repository::searchInvoices)
            val suppliers = section(Permission.SUPPLIERS, repository::searchSuppliers)
            val orders = section(Permission.PURCHASE_ORDERS, repository::searchPurchaseOrders)
            base.copy(
                items = items?.await().orEmpty(),
                customers = customers?.await().orEmpty(),
                invoices = invoices?.await().orEmpty(),
                suppliers = suppliers?.await().orEmpty(),
                purchaseOrders = orders?.await().orEmpty(),
            )
        }
    }

    private suspend fun <T> searchOrEmpty(block: suspend () -> List<T>): List<T> =
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            emptyList()
        }

    private companion object {
        const val DEBOUNCE_MILLIS = 300L
    }
}
