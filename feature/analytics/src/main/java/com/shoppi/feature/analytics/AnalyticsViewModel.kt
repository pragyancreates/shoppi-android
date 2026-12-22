package com.shoppi.feature.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.analytics.AnalyticsCategoryRow
import com.shoppi.data.analytics.AnalyticsRepository
import com.shoppi.data.clock.Clock
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.Money
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.analytics.CategoryCost
import com.shoppi.model.analytics.CategoryCount
import com.shoppi.model.analytics.MonthSpend
import com.shoppi.model.analytics.StockSummaryMetrics
import com.shoppi.model.analytics.StatusSlice
import com.shoppi.model.analytics.TrendBucket
import com.shoppi.model.analytics.TurnoverRankings
import com.shoppi.model.analytics.costByCategory
import com.shoppi.model.analytics.itemsByCategory
import com.shoppi.model.analytics.monthlySpendSeries
import com.shoppi.model.analytics.movementTrendBuckets
import com.shoppi.model.analytics.stockStatusDistribution
import com.shoppi.model.analytics.summarizeStockCards
import com.shoppi.model.analytics.turnoverRankings
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.SupplierMetric
import com.shoppi.model.purchase.computeSupplierMetrics
import com.shoppi.model.purchase.purchaseSpendEvents
import com.shoppi.model.stock.AnalyticsMovementKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

private const val DAY_MS = 86_400_000L
internal const val EXPORT_LOADING_MESSAGE = "Analytics data is still loading."
internal const val EXPORT_LOAD_FAILED_MESSAGE = "Some analytics data failed to load. Please retry."

/**
 * Export preconditions for the active tab, shared by the ViewModel and the
 * screen button so a disabled control and its error message never disagree.
 * "No data to export" is reserved for sources that are READY and empty: a
 * pending or failed source must never be reported as emptiness.
 */
internal fun analyticsExportBlock(state: AnalyticsUiState): AnalyticsExportState.Error? {
    val loading: Boolean
    val failed: Boolean
    when (state.tab) {
        AnalyticsTab.STOCK -> {
            loading = state.items is AnalyticsSectionState.Loading ||
                state.movements is AnalyticsSectionState.Loading
            failed = state.items is AnalyticsSectionState.Error ||
                state.movements is AnalyticsSectionState.Error
        }
        AnalyticsTab.SUPPLIERS -> {
            // Cost rows use costByCategory when Ready, otherwise the filtered
            // items directly (web handleExportSupplier). Only guard the items
            // fallback when that section is not Ready.
            val costFromItems = state.costByCategory !is AnalyticsSectionState.Ready
            loading = state.supplierMetrics is AnalyticsSectionState.Loading ||
                (costFromItems && state.items is AnalyticsSectionState.Loading)
            failed = state.supplierMetrics is AnalyticsSectionState.Error ||
                (costFromItems && state.items is AnalyticsSectionState.Error)
        }
    }
    return when {
        loading -> AnalyticsExportState.Error(EXPORT_LOADING_MESSAGE)
        failed -> AnalyticsExportState.Error(EXPORT_LOAD_FAILED_MESSAGE)
        else -> null
    }
}

/** Analytics page tabs (web `app.analytics.tsx` Tabs values stock/suppliers). */
enum class AnalyticsTab(val label: String) {
    STOCK("Stock Overview"),
    SUPPLIERS("Suppliers"),
}

/** One day-range preset (web `AnalyticsFilters.tsx` DATE_PRESETS). */
data class AnalyticsDatePreset(
    val days: Int,
    val label: String,
)

/** Web day presets, exact: 30 / 90 / 365 ("This Year" = 365, not calendar YTD). */
val ANALYTICS_DATE_PRESETS: List<AnalyticsDatePreset> = listOf(
    AnalyticsDatePreset(days = 30, label = "Last 30 days"),
    AnalyticsDatePreset(days = 90, label = "Last 90 days"),
    AnalyticsDatePreset(days = 365, label = "This Year"),
)

/**
 * Analytics filter values (web `AnalyticsFilterValues`): item
 * filters start unset, the window defaults to the last 30 days.
 * [clearItemFilters] mirrors web `clearAll`: category and supplier
 * only, never the day range.
 */
data class AnalyticsFilters(
    val categoryId: String? = null,
    val supplierId: String? = null,
    val days: Int = 30,
) {
    fun clearItemFilters(): AnalyticsFilters =
        copy(categoryId = null, supplierId = null)

    /** Active item-filter count shown by the web badge (days excluded). */
    val activeItemFilterCount: Int
        get() = listOf(categoryId, supplierId).count { it != null }
}

/** One Spending-by-Supplier row: summed spend events per supplier (web SpendBySupplierChart). */
data class SupplierSpendRow(
    val supplierId: String,
    val supplierName: String,
    val spendPaise: Long,
)

/**
 * CSV export state machine (web tab-dependent export): [Ready]
 * carries the lazy rows + filename for the screen's SAF
 * CreateDocument write; [Exported] and [Error] are one-shot
 * messages the screen shows via snackbar then consumes back to
 * [Idle] through onExportMessageShown.
 */
sealed interface AnalyticsExportState {
    data object Idle : AnalyticsExportState
    class Ready(val rows: () -> Sequence<List<String>>, val fileName: String) : AnalyticsExportState {
        // A recreated screen may observe the same request before its outcome is delivered.
        private var submitted = false
        internal fun submitOnce(submit: () -> Unit) {
            if (submitted) return
            submitted = true
            submit()
        }
    }
    data object Exported : AnalyticsExportState
    data class Error(val message: String) : AnalyticsExportState
}

/** Per-section load state: never healthy before data arrives (PCL-0021). */
sealed interface AnalyticsSectionState<out T> {
    data object Loading : AnalyticsSectionState<Nothing>
    data class Ready<T>(val value: T) : AnalyticsSectionState<T>
    data object Error : AnalyticsSectionState<Nothing>
}

/**
 * Analytics page state (M19 spec 5.2): the selected [tab], the
 * [filters], the [Permission.VIEW_ANALYTICS] gate, and independent
 * per-section states so one failing source never fabricates zeros
 * in another. [cards] derives from the filtered item set via the
 * shipped `summarizeStockCards` transform; [items]/[movements] carry
 * the filtered sets, and the chart sections ([byCategory],
 * [statusDistribution], [movementTrends], [turnover]) derive from
 * them via the T4 transforms with honest per-section independence.
 */
data class AnalyticsUiState(
    val tab: AnalyticsTab = AnalyticsTab.STOCK,
    val filters: AnalyticsFilters = AnalyticsFilters(),
    val canViewAnalytics: Boolean = false,
    val cards: AnalyticsSectionState<StockSummaryMetrics> = AnalyticsSectionState.Loading,
    val items: AnalyticsSectionState<List<AnalyticsItemLite>> = AnalyticsSectionState.Loading,
    val movements: AnalyticsSectionState<List<ReorderMovementInput>> = AnalyticsSectionState.Loading,
    /** Items-by-category counts (itemsByCategory); needs items + categories. */
    val byCategory: AnalyticsSectionState<List<CategoryCount>> = AnalyticsSectionState.Loading,
    /** Stock-status donut slices (stockStatusDistribution). */
    val statusDistribution: AnalyticsSectionState<List<StatusSlice>> = AnalyticsSectionState.Loading,
    /** Movement-trend buckets (movementTrendBuckets, daily/weekly by range). */
    val movementTrends: AnalyticsSectionState<List<TrendBucket>> = AnalyticsSectionState.Loading,
    /** Turnover rankings (turnoverRankings); needs items + movements. */
    val turnover: AnalyticsSectionState<TurnoverRankings> = AnalyticsSectionState.Loading,
    val categories: AnalyticsSectionState<List<AnalyticsCategoryRow>> = AnalyticsSectionState.Loading,
    val suppliers: AnalyticsSectionState<List<SupplierListItem>> = AnalyticsSectionState.Loading,
    /** Supplier performance metrics (computeSupplierMetrics; ignores filters/days). */
    val supplierMetrics: AnalyticsSectionState<List<SupplierMetric>> = AnalyticsSectionState.Loading,
    /** Spending by supplier (purchaseSpendEvents sums; ignores filters/days). */
    val supplierSpend: AnalyticsSectionState<List<SupplierSpendRow>> = AnalyticsSectionState.Loading,
    /** Cost by category over the FILTERED items (costByCategory). */
    val costByCategory: AnalyticsSectionState<List<CategoryCost>> = AnalyticsSectionState.Loading,
    /** Monthly spend series (monthlySpendSeries; ignores filters/days). */
    val costTrend: AnalyticsSectionState<List<MonthSpend>> = AnalyticsSectionState.Loading,
    /** Tab-dependent CSV export state (screen launches SAF on Ready). */
    val export: AnalyticsExportState = AnalyticsExportState.Idle,
) {
    val activeFilterCount: Int
        get() = filters.activeItemFilterCount

    val hasError: Boolean
        get() = cards is AnalyticsSectionState.Error ||
            items is AnalyticsSectionState.Error ||
            movements is AnalyticsSectionState.Error ||
            byCategory is AnalyticsSectionState.Error ||
            statusDistribution is AnalyticsSectionState.Error ||
            movementTrends is AnalyticsSectionState.Error ||
            turnover is AnalyticsSectionState.Error ||
            categories is AnalyticsSectionState.Error ||
            suppliers is AnalyticsSectionState.Error ||
            supplierMetrics is AnalyticsSectionState.Error ||
            supplierSpend is AnalyticsSectionState.Error ||
            costByCategory is AnalyticsSectionState.Error ||
            costTrend is AnalyticsSectionState.Error
}

private data class StockSources(
    val items: AnalyticsSectionState<List<AnalyticsItemLite>>,
    val movements: AnalyticsSectionState<List<ReorderMovementInput>>,
    val categories: AnalyticsSectionState<List<AnalyticsCategoryRow>>,
)

private data class StockSections(
    val cards: AnalyticsSectionState<StockSummaryMetrics>,
    val items: AnalyticsSectionState<List<AnalyticsItemLite>>,
    val movements: AnalyticsSectionState<List<ReorderMovementInput>>,
    val byCategory: AnalyticsSectionState<List<CategoryCount>>,
    val statusDistribution: AnalyticsSectionState<List<StatusSlice>>,
    val movementTrends: AnalyticsSectionState<List<TrendBucket>>,
    val turnover: AnalyticsSectionState<TurnoverRankings>,
    val costByCategory: AnalyticsSectionState<List<CategoryCost>>,
) {
    fun applyTo(state: AnalyticsUiState): AnalyticsUiState = state.copy(
        cards = cards,
        items = items,
        movements = movements,
        byCategory = byCategory,
        statusDistribution = statusDistribution,
        movementTrends = movementTrends,
        turnover = turnover,
        costByCategory = costByCategory,
    )
}

private data class SupplierSections(
    val metrics: AnalyticsSectionState<List<SupplierMetric>>,
    val spend: AnalyticsSectionState<List<SupplierSpendRow>>,
    val costTrend: AnalyticsSectionState<List<MonthSpend>>,
) {
    fun applyTo(state: AnalyticsUiState): AnalyticsUiState = state.copy(
        supplierMetrics = metrics,
        supplierSpend = spend,
        costTrend = costTrend,
    )
}

/**
 * Shipped money formatter at 0 fraction digits (web
 * `formatRupees(value, { fractionDigits: 0 })`): the paise amount
 * rounds half-up to whole rupees, then renders via [Money.formatInr]
 * without the trailing ".00".
 */
internal fun formatPaiseZeroFraction(paise: Long): String =
    Money(paise).roundToRupee().formatInr().removeSuffix(".00")

/**
 * Analytics ViewModel (M19 spec 5.2, mirroring DashboardViewModel's
 * lifecycle/structure): one [uiState] with per-section
 * Loading/Ready/Error arms over the [AnalyticsRepository] flows.
 * The host pushes
 * scope via [updateCompany] (repeated same-scope calls are no-ops)
 * and the late-arriving role via [updateRole].
 *
 * Filtering follows web `app.analytics.tsx`: items narrow by
 * category and/or supplier; movements are windowed to
 * `createdAt >= now - days` (web `subDays` semantics) and, only
 * when an item filter is active, restricted to the filtered item
 * ids. Changing the day range restarts the movement collector with
 * the new cutoff; [refresh] restarts arms in Error and always
 * reloads the one-shot PO bulk read (M19 final-review fix 4: the
 * Suppliers tab otherwise freezes at first load behind a retained
 * VM).
 */
class AnalyticsViewModel(
    private val repository: AnalyticsRepository,
    private val clock: Clock,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AnalyticsUiState())
    val uiState: StateFlow<AnalyticsUiState> = _uiState

    private var itemsJob: Job? = null
    private var movementsJob: Job? = null
    private var categoriesJob: Job? = null
    private var suppliersJob: Job? = null
    private var purchaseOrdersJob: Job? = null
    private var stockDerivationJob: Job? = null
    private var supplierDerivationJob: Job? = null

    private var companyId: String? = null
    private var actorUserId: String? = null

    private var rawItems: List<AnalyticsItemLite> = emptyList()
    private var itemsLoaded: Boolean = false
    private var itemsFailed: Boolean = false
    private var rawMovements: List<ReorderMovementInput> = emptyList()
    private var movementsLoaded: Boolean = false
    private var movementsFailed: Boolean = false
    private var rawCategories: List<AnalyticsCategoryRow> = emptyList()
    private var categoriesLoaded: Boolean = false
    private var categoriesFailed: Boolean = false
    private var rawSuppliers: List<SupplierListItem> = emptyList()
    private var suppliersLoaded: Boolean = false
    private var suppliersFailed: Boolean = false
    private var rawPurchaseOrders: List<PurchaseOrder> = emptyList()
    private var purchaseOrdersLoaded: Boolean = false
    private var purchaseOrdersFailed: Boolean = false

    /**
     * Scopes (or re-scopes) every collector to [companyId]. A repeat
     * call with the same company and actor is a no-op so a host
     * re-issuing the seam on recomposition never reload-loops. A
     * company switch synchronously resets sections to Loading (no
     * stale-company numbers) and drops item filters, whose ids
     * belong to the previous company; the day range is kept.
     */
    fun updateCompany(companyId: String, actorUserId: String? = null) {
        if (companyId == this.companyId && actorUserId == this.actorUserId && this.companyId != null) {
            return
        }
        stockDerivationJob?.cancel()
        supplierDerivationJob?.cancel()
        val companyChanged = companyId != this.companyId
        this.companyId = companyId
        this.actorUserId = actorUserId
        rawItems = emptyList()
        itemsLoaded = false
        itemsFailed = false
        rawMovements = emptyList()
        movementsLoaded = false
        movementsFailed = false
        rawCategories = emptyList()
        categoriesLoaded = false
        categoriesFailed = false
        rawSuppliers = emptyList()
        suppliersLoaded = false
        suppliersFailed = false
        rawPurchaseOrders = emptyList()
        purchaseOrdersLoaded = false
        purchaseOrdersFailed = false
        val current = _uiState.value
        _uiState.value = AnalyticsUiState(
            tab = current.tab,
            filters = if (companyChanged) {
                current.filters.clearItemFilters()
            } else {
                current.filters
            },
            canViewAnalytics = current.canViewAnalytics,
        )
        startItems()
        startMovements()
        startCategories()
        startSuppliers()
        startPurchaseOrders()
    }

    /** Applies a late-arriving role (host null-role gate oscillation). */
    fun updateRole(role: Role) {
        _uiState.value = _uiState.value.copy(
            canViewAnalytics = RolePermissions.allows(role, Permission.VIEW_ANALYTICS),
        )
    }

    fun selectTab(tab: AnalyticsTab) {
        _uiState.value = _uiState.value.copy(tab = tab)
    }

    fun setCategoryFilter(categoryId: String?) {
        _uiState.value = _uiState.value.copy(
            filters = _uiState.value.filters.copy(categoryId = categoryId),
        )
        recomputeDerived()
    }

    fun setSupplierFilter(supplierId: String?) {
        _uiState.value = _uiState.value.copy(
            filters = _uiState.value.filters.copy(supplierId = supplierId),
        )
        recomputeDerived()
    }

    fun setDayRange(days: Int) {
        if (days == _uiState.value.filters.days) return
        if (BuildConfig.ANALYTICS_PERF_PROBES) RangeProbe.select(days)
        _uiState.value = _uiState.value.copy(
            filters = _uiState.value.filters.copy(days = days),
        )
        startMovements()
    }

    /** Web clear-all: category + supplier only, day range kept. */
    fun clearItemFilters() {
        _uiState.value = _uiState.value.copy(
            filters = _uiState.value.filters.clearItemFilters(),
        )
        recomputeDerived()
    }

    /**
     * Retry/resume: restarts the arms currently in Error (dashboard
     * precedent) and ALWAYS reloads purchase orders — the PO bulk
     * read is one-shot, so gating it on an existing Error froze the
     * Suppliers tab at first load after a PO was created/received
     * elsewhere in the session (M19 final-review fix 4). The host
     * also calls this on resume.
     */
    fun refresh() {
        if (companyId == null) return
        if (_uiState.value.items is AnalyticsSectionState.Error) startItems()
        if (_uiState.value.movements is AnalyticsSectionState.Error) startMovements()
        if (_uiState.value.categories is AnalyticsSectionState.Error) startCategories()
        if (_uiState.value.suppliers is AnalyticsSectionState.Error) startSuppliers()
        startPurchaseOrders()
    }

    private fun sinceMillis(days: Int): Long = clock.nowMillis() - days * DAY_MS

    private fun startItems() {
        val company = companyId ?: return
        itemsJob?.cancel()
        itemsJob = viewModelScope.launch {
            repository.observeAllItems(company)
                .catch { e ->
                    if (e is CancellationException) throw e
                    itemsLoaded = false
                    itemsFailed = true
                    recomputeDerived()
                }
                .collect { rows ->
                    rawItems = rows
                    itemsLoaded = true
                    itemsFailed = false
                    recomputeDerived()
                }
        }
    }

    private fun startMovements() {
        val company = companyId ?: return
        val since = sinceMillis(_uiState.value.filters.days)
        movementsLoaded = false
        movementsFailed = false
        recomputeDerived()
        movementsJob?.cancel()
        movementsJob = viewModelScope.launch {
            repository.observeMovementsSince(company, since)
                .catch { e ->
                    if (e is CancellationException) throw e
                    movementsLoaded = false
                    movementsFailed = true
                    recomputeDerived()
                }
                .collect { rows ->
                    rawMovements = rows
                    movementsLoaded = true
                    movementsFailed = false
                    recomputeDerived()
                }
        }
    }

    private fun startCategories() {
        val company = companyId ?: return
        categoriesJob?.cancel()
        categoriesJob = viewModelScope.launch {
            repository.observeCategories(company)
                .catch { e ->
                    if (e is CancellationException) throw e
                    categoriesLoaded = false
                    categoriesFailed = true
                    _uiState.value = _uiState.value.copy(
                        categories = AnalyticsSectionState.Error,
                    )
                    recomputeDerived()
                }
                .collect { rows ->
                    rawCategories = rows
                    categoriesLoaded = true
                    categoriesFailed = false
                    _uiState.value = _uiState.value.copy(
                        categories = AnalyticsSectionState.Ready(rows),
                    )
                    recomputeDerived()
                }
        }
    }

    private fun startSuppliers() {
        val company = companyId ?: return
        suppliersJob?.cancel()
        suppliersJob = viewModelScope.launch {
            repository.observeSuppliers(company)
                .catch { e ->
                    if (e is CancellationException) throw e
                    suppliersLoaded = false
                    suppliersFailed = true
                    recomputeDerived(supplierSourcesChanged = true)
                }
                .collect { rows ->
                    rawSuppliers = rows
                    suppliersLoaded = true
                    suppliersFailed = false
                    recomputeDerived(supplierSourcesChanged = true)
                }
        }
    }

    /**
     * One-shot PO load (repository bulk read with receipts): feeds
     * supplier metrics, spend sums, and the cost trend. One-shot
     * rather than a Flow because the shipped read is a suspend
     * detail-assembly bulk load (T5); a chart-source failure marks
     * only the PO-derived sections Error.
     */
    private fun startPurchaseOrders() {
        val company = companyId ?: return
        purchaseOrdersJob?.cancel()
        purchaseOrdersJob = viewModelScope.launch {
            try {
                rawPurchaseOrders = repository.purchaseOrdersWithReceipts(company)
                purchaseOrdersLoaded = true
                purchaseOrdersFailed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                purchaseOrdersLoaded = false
                purchaseOrdersFailed = true
            }
            recomputeDerived(supplierSourcesChanged = true)
        }
    }

    /**
     * Tab-dependent CSV export (web handleExportStock /
     * handleExportSupplier): an empty source yields the web error
     * message, otherwise the lazy rows + filename wait in
     * [AnalyticsExportState.Ready] for the screen's SAF write.
     */
    fun onExportCsv() {
        if (_uiState.value.export is AnalyticsExportState.Ready) return
        val current = _uiState.value
        val today = Instant.ofEpochMilli(clock.nowMillis())
            .atZone(ZoneId.systemDefault()).toLocalDate().toString()
        analyticsExportBlock(current)?.let { blocked ->
            _uiState.value = current.copy(export = blocked)
            return
        }
        when (current.tab) {
            AnalyticsTab.STOCK -> {
                val readyItems = (current.items as? AnalyticsSectionState.Ready)?.value
                val readyMovements = (current.movements as? AnalyticsSectionState.Ready)?.value
                if (readyItems == null || readyMovements == null ||
                    (readyItems.isEmpty() && readyMovements.isEmpty())
                ) {
                    _uiState.value = current.copy(
                        export = AnalyticsExportState.Error("No data to export"),
                    )
                    return
                }
                _uiState.value = current.copy(
                    export = AnalyticsExportState.Ready(
                        rows = {
                            val itemsById = readyItems.associateBy { it.id }
                            val csvMovements = readyMovements.asSequence().map { movement ->
                                val item = itemsById[movement.itemId]
                                AnalyticsCsvMovement(
                                    dateMillis = movement.createdAtMillis,
                                    itemName = item?.name ?: "",
                                    itemSku = item?.sku ?: "",
                                    kindLabel = exportKindLabel(movement.kind),
                                    quantityMilli = movement.quantityMilli,
                                    referenceNo = movement.referenceNo,
                                )
                            }
                            stockRows(readyItems, csvMovements)
                        },
                        fileName = "shoppi-analytics-$today.csv",
                    ),
                )
            }
            AnalyticsTab.SUPPLIERS -> {
                val metrics = (current.supplierMetrics as? AnalyticsSectionState.Ready)?.value
                if (metrics == null || metrics.isEmpty()) {
                    _uiState.value = current.copy(
                        export = AnalyticsExportState.Error("No data to export"),
                    )
                    return
                }
                // Web handleExportSupplier builds its cost section straight
                // from items; do the same when the section state is not Ready
                // (e.g. category source failed) so the section never vanishes.
                // analyticsExportBlock already guaranteed a usable source.
                val costs = when (val costState = current.costByCategory) {
                    is AnalyticsSectionState.Ready -> costState.value
                    else -> {
                        val itemsState = current.items
                        check(itemsState is AnalyticsSectionState.Ready) {
                            "analyticsExportBlock must guard non-Ready item sources"
                        }
                        costByCategory(
                            itemsState.value,
                            rawCategories.map { it.id to it.name },
                        )
                    }
                }
                _uiState.value = current.copy(
                    export = AnalyticsExportState.Ready(
                        rows = { supplierRows(metrics, costs) },
                        fileName = "shoppi-supplier-report-$today.csv",
                    ),
                )
            }
        }
    }

    /** Screen SAF write succeeded: surface the web success toast. */
    fun onExportWriteSuccess() {
        // The picker can outlive the original analytics ViewModel after process death.
        _uiState.value = _uiState.value.copy(export = AnalyticsExportState.Exported)
    }

    /** Screen SAF write failed: surface the shipped export-failed message. */
    fun onExportWriteFailure() {
        _uiState.value = _uiState.value.copy(
            export = AnalyticsExportState.Error("Export failed. Please try again."),
        )
    }

    /** Screen SAF picker cancelled: back to Idle with no message. */
    fun onExportCancelled() {
        if (_uiState.value.export is AnalyticsExportState.Ready) {
            _uiState.value = _uiState.value.copy(export = AnalyticsExportState.Idle)
        }
    }

    /** Screen showed a one-shot export message: consume it back to Idle. */
    fun onExportMessageShown() {
        val export = _uiState.value.export
        if (export is AnalyticsExportState.Error || export is AnalyticsExportState.Exported) {
            _uiState.value = _uiState.value.copy(export = AnalyticsExportState.Idle)
        }
    }

    /** Shipped human label per analytics kind (movementTypeLabel grouping). */
    private fun exportKindLabel(kind: AnalyticsMovementKind): String = when (kind) {
        AnalyticsMovementKind.RECEIVED -> "Received"
        AnalyticsMovementKind.SHIPPED -> "Shipped"
        AnalyticsMovementKind.ADJUSTED -> "Adjusted"
    }

    private fun recomputeDerived(supplierSourcesChanged: Boolean = false) {
        stockDerivationJob?.cancel()
        val current = _uiState.value
        val filters = current.filters
        val now = clock.nowMillis()
        val sources = StockSources(
            items = sourceState(rawItems, itemsLoaded, itemsFailed),
            movements = sourceState(rawMovements, movementsLoaded, movementsFailed),
            categories = sourceState(rawCategories, categoriesLoaded, categoriesFailed),
        )
        _uiState.value = current.copy(
            cards = pendingUnlessFailed(sources.items),
            items = pendingUnlessFailed(sources.items),
            movements = pendingUnlessFailed(sources.movements),
            byCategory = pendingUnlessFailed(sources.items, sources.categories),
            statusDistribution = pendingUnlessFailed(sources.items),
            movementTrends = pendingUnlessFailed(sources.movements),
            turnover = pendingUnlessFailed(sources.items, sources.movements),
            costByCategory = pendingUnlessFailed(sources.items, sources.categories),
        )
        stockDerivationJob = viewModelScope.launch {
            val dispatcher = if (BuildConfig.ANALYTICS_PERF_PROBES &&
                android.util.Log.isLoggable("ShoppiMain", android.util.Log.VERBOSE)
            ) Dispatchers.Main.immediate else computationDispatcher
            val resolved = withContext(dispatcher) {
                val computation = coroutineContext
                if (BuildConfig.ANALYTICS_PERF_PROBES) RangeProbe.mark("start", filters.days)
                deriveStock(sources, filters, now) { computation.ensureActive() }.also {
                    if (BuildConfig.ANALYTICS_PERF_PROBES) RangeProbe.mark("end", filters.days)
                }
            }
            // withContext delivers no result to a cancelled Main-side request.
            // Read the latest UI state so concurrent tab, export and role changes survive.
            _uiState.value = resolved.applyTo(_uiState.value)
            if (BuildConfig.ANALYTICS_PERF_PROBES && resolved.movements is AnalyticsSectionState.Ready) {
                RangeProbe.mark("published", filters.days)
            }
        }
        if (supplierSourcesChanged) recomputeSupplierReports()
    }

    private fun <T> sourceState(rows: List<T>, loaded: Boolean, failed: Boolean): AnalyticsSectionState<List<T>> =
        when {
            failed -> AnalyticsSectionState.Error
            loaded -> AnalyticsSectionState.Ready(rows)
            else -> AnalyticsSectionState.Loading
        }

    private fun pendingUnlessFailed(
        primary: AnalyticsSectionState<*>,
        secondary: AnalyticsSectionState<*> = AnalyticsSectionState.Loading,
    ): AnalyticsSectionState<Nothing> =
        if (primary is AnalyticsSectionState.Error || secondary is AnalyticsSectionState.Error) {
            AnalyticsSectionState.Error
        } else {
            AnalyticsSectionState.Loading
        }

    private fun deriveStock(
        sources: StockSources,
        filters: AnalyticsFilters,
        now: Long,
        checkCancellation: () -> Unit,
    ): StockSections {
        val rawItems = (sources.items as? AnalyticsSectionState.Ready)?.value
        val rawMovements = (sources.movements as? AnalyticsSectionState.Ready)?.value
        val rawCategories = (sources.categories as? AnalyticsSectionState.Ready)?.value
        val itemsLoaded = rawItems != null
        val movementsLoaded = rawMovements != null
        val itemsFailed = sources.items is AnalyticsSectionState.Error
        val movementsFailed = sources.movements is AnalyticsSectionState.Error
        val categoriesFailed = sources.categories is AnalyticsSectionState.Error
        val filteredItems = rawItems.orEmpty().filter { item ->
            (filters.categoryId == null || item.categoryId == filters.categoryId) &&
                (filters.supplierId == null || item.supplierId == filters.supplierId)
        }
        checkCancellation()
        val itemsState: AnalyticsSectionState<List<AnalyticsItemLite>> = when {
            itemsFailed -> AnalyticsSectionState.Error
            itemsLoaded -> AnalyticsSectionState.Ready(filteredItems)
            else -> AnalyticsSectionState.Loading
        }
        val cardsState: AnalyticsSectionState<StockSummaryMetrics> = when {
            itemsFailed -> AnalyticsSectionState.Error
            itemsLoaded -> AnalyticsSectionState.Ready(summarizeStockCards(filteredItems))
            else -> AnalyticsSectionState.Loading
        }
        val itemFilterActive = filters.categoryId != null || filters.supplierId != null
        val filteredItemIds = if (itemFilterActive) filteredItems.mapTo(HashSet()) { it.id } else emptySet()
        val since = now - filters.days * DAY_MS
        var processed = 0
        val filteredMovements = rawMovements.orEmpty().filter { movement ->
            if ((processed++ and 255) == 0) checkCancellation()
            movement.createdAtMillis >= since &&
                (!itemFilterActive || movement.itemId in filteredItemIds)
        }
        val movementsState: AnalyticsSectionState<List<ReorderMovementInput>> = when {
            movementsFailed -> AnalyticsSectionState.Error
            movementsLoaded && (!itemFilterActive || itemsLoaded) ->
                AnalyticsSectionState.Ready(filteredMovements)
            else -> AnalyticsSectionState.Loading
        }
        val movementsReady = movementsLoaded && (!itemFilterActive || itemsLoaded)
        val categoryNames = rawCategories.orEmpty().map { it.id to it.name }
        val byCategoryState: AnalyticsSectionState<List<CategoryCount>> = when {
            itemsFailed || categoriesFailed -> AnalyticsSectionState.Error
            itemsLoaded && rawCategories != null -> AnalyticsSectionState.Ready(
                itemsByCategory(
                    filteredItems,
                    categoryNames,
                ),
            )
            else -> AnalyticsSectionState.Loading
        }
        val statusState: AnalyticsSectionState<List<StatusSlice>> = when {
            itemsFailed -> AnalyticsSectionState.Error
            itemsLoaded -> AnalyticsSectionState.Ready(stockStatusDistribution(filteredItems))
            else -> AnalyticsSectionState.Loading
        }
        val trendsState: AnalyticsSectionState<List<TrendBucket>> = when {
            movementsFailed -> AnalyticsSectionState.Error
            movementsReady -> AnalyticsSectionState.Ready(
                movementTrendBuckets(filteredMovements, filters.days, now, checkCancellation),
            )
            else -> AnalyticsSectionState.Loading
        }
        val turnoverState: AnalyticsSectionState<TurnoverRankings> = when {
            itemsFailed || movementsFailed -> AnalyticsSectionState.Error
            itemsLoaded && movementsReady ->
                AnalyticsSectionState.Ready(turnoverRankings(filteredItems, filteredMovements, checkCancellation))
            else -> AnalyticsSectionState.Loading
        }
        // Cost by Category is the ONE supplier-tab section that
        // consumes the filtered item set (builder-verified).
        val costCatState: AnalyticsSectionState<List<CategoryCost>> = when {
            itemsFailed || categoriesFailed -> AnalyticsSectionState.Error
            itemsLoaded && rawCategories != null -> AnalyticsSectionState.Ready(
                costByCategory(
                    filteredItems,
                    categoryNames,
                ),
            )
            else -> AnalyticsSectionState.Loading
        }
        checkCancellation()
        return StockSections(
            cards = cardsState,
            items = itemsState,
            movements = movementsState,
            byCategory = byCategoryState,
            statusDistribution = statusState,
            movementTrends = trendsState,
            turnover = turnoverState,
            costByCategory = costCatState,
        )
    }

    private fun recomputeSupplierReports() {
        supplierDerivationJob?.cancel()
        val suppliers = sourceState(rawSuppliers, suppliersLoaded, suppliersFailed)
        val orders = sourceState(rawPurchaseOrders, purchaseOrdersLoaded, purchaseOrdersFailed)
        val pendingReports = pendingUnlessFailed(suppliers, orders)
        _uiState.value = _uiState.value.copy(
            suppliers = suppliers,
            supplierMetrics = pendingReports,
            supplierSpend = pendingReports,
            costTrend = pendingUnlessFailed(orders),
        )
        supplierDerivationJob = viewModelScope.launch {
            val resolved = withContext(computationDispatcher) {
                val computation = coroutineContext
                deriveSupplierReports(suppliers, orders) { computation.ensureActive() }
            }
            _uiState.value = resolved.applyTo(_uiState.value)
        }
    }

    private fun deriveSupplierReports(
        suppliers: AnalyticsSectionState<List<SupplierListItem>>,
        orders: AnalyticsSectionState<List<PurchaseOrder>>,
        checkCancellation: () -> Unit,
    ): SupplierSections {
        val rawSuppliers = (suppliers as? AnalyticsSectionState.Ready)?.value
        val rawPurchaseOrders = (orders as? AnalyticsSectionState.Ready)?.value
        val suppliersFailed = suppliers is AnalyticsSectionState.Error
        val purchaseOrdersFailed = orders is AnalyticsSectionState.Error
        // Supplier sections ignore item filters and the day range
        // (web-verbatim): they derive from ALL suppliers + POs.
        val supplierPairs = rawSuppliers.orEmpty().map { it.partyId to it.name }
        val metricsState: AnalyticsSectionState<List<SupplierMetric>> = when {
            purchaseOrdersFailed || suppliersFailed -> AnalyticsSectionState.Error
            rawPurchaseOrders != null && rawSuppliers != null -> AnalyticsSectionState.Ready(
                computeSupplierMetrics(supplierPairs, rawPurchaseOrders, checkCancellation),
            )
            else -> AnalyticsSectionState.Loading
        }
        val spendEvents = purchaseSpendEvents(rawPurchaseOrders.orEmpty(), checkCancellation)
        val spendState: AnalyticsSectionState<List<SupplierSpendRow>> = when {
            purchaseOrdersFailed || suppliersFailed -> AnalyticsSectionState.Error
            rawPurchaseOrders != null && rawSuppliers != null -> {
                val namesById = supplierPairs.toMap()
                val sums = linkedMapOf<String, Long>()
                var processed = 0
                for (event in spendEvents) {
                    if ((processed++ and 255) == 0) checkCancellation()
                    sums[event.supplierId] = (sums[event.supplierId] ?: 0L) + event.amountPaise
                }
                AnalyticsSectionState.Ready(
                    sums.entries
                        .mapNotNull { (supplierId, spendPaise) ->
                            namesById[supplierId]?.let { name ->
                                SupplierSpendRow(supplierId, name, spendPaise)
                            }
                        }
                        .sortedByDescending { it.spendPaise },
                )
            }
            else -> AnalyticsSectionState.Loading
        }
        val costTrendState: AnalyticsSectionState<List<MonthSpend>> = when {
            purchaseOrdersFailed -> AnalyticsSectionState.Error
            rawPurchaseOrders != null -> AnalyticsSectionState.Ready(monthlySpendSeries(spendEvents, checkCancellation))
            else -> AnalyticsSectionState.Loading
        }
        checkCancellation()
        return SupplierSections(
            metrics = metricsState,
            spend = spendState,
            costTrend = costTrendState,
        )
    }
}
