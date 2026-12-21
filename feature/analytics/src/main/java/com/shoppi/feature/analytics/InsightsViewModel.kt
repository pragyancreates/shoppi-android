package com.shoppi.feature.analytics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.analytics.AnalyticsRepository
import com.shoppi.data.analytics.DismissedInsightsRepository
import com.shoppi.data.analytics.ReorderApplyResult
import com.shoppi.data.clock.Clock
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.AnomalySeverity
import com.shoppi.model.analytics.AnomalyType
import com.shoppi.model.analytics.ConfidenceLevel
import com.shoppi.model.analytics.DemandSeries
import com.shoppi.model.analytics.ForecastSummaryMetrics
import com.shoppi.model.analytics.InsightDismissKind
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.analytics.ReorderItemInput
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.analytics.analyzeAllItems
import com.shoppi.model.analytics.analyzeMovements
import com.shoppi.model.analytics.anomalyDismissKey
import com.shoppi.model.analytics.demandSeries
import com.shoppi.model.analytics.forecastSummary
import com.shoppi.model.analytics.reorderDismissKey
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

private const val DAY_MS = 86_400_000L
private const val UNDO_WINDOW_MS = 5_000L
private const val ANOMALY_WINDOW_DAYS = 90L

/** Reorder urgency filter (web `UrgencyFilter` in app.ai-insights.tsx). */
enum class UrgencyFilter(val label: String) {
    ALL("All Urgency"),
    CRITICAL("Critical (<7d)"),
    MODERATE("Moderate (7-14d)"),
    LOW("Low (>14d)"),
}

/** Reorder confidence filter (web `ConfidenceFilter`). */
enum class ConfidenceFilter(val label: String, val level: ConfidenceLevel?) {
    ALL("All Confidence", null),
    HIGH("High", ConfidenceLevel.HIGH),
    MEDIUM("Medium", ConfidenceLevel.MEDIUM),
    LOW("Low", ConfidenceLevel.LOW),
}

/** Reorder suggestion sort (web `SortBy`): engine stockout order or |delta| desc. */
enum class InsightsSort(val label: String) {
    STOCKOUT("Days to Stockout"),
    DELTA("Order delta"),
}

/** Anomaly severity filter (web `AnomalySeverityFilter`). */
enum class AnomalySeverityFilter(val label: String) {
    ALL("All Severity"),
    CRITICAL("Critical"),
    WARNING("Warning"),
}

/** Anomaly type filter (web `AnomalyTypeFilter`). */
enum class AnomalyTypeFilter(val label: String, val type: AnomalyType?) {
    ALL("All Types", null),
    QUANTITY_SPIKE("Quantity Spike", AnomalyType.QUANTITY_SPIKE),
    FREQUENT_ADJUSTMENTS("Frequent Adjustments", AnomalyType.FREQUENT_ADJUSTMENTS),
    UNUSUAL_TIMING("Unusual Timing", AnomalyType.UNUSUAL_TIMING),
}

/** One-shot snackbar message (web sonner toast): [hasUndo] adds the Undo action. */
data class InsightsMessage(
    val text: String,
    val hasUndo: Boolean = false,
)

/**
 * Insights page state (M19 spec 5.3): analyses are the
 * engine-ordered, filter-applied [analyses] over the ACTIVE item
 * universe with the FULL movement history supplied to the reorder
 * engine; [forecastSummary] always covers ALL analyses (dismissed
 * included, web `allAnalyses`). [anomalies] is the 90-day-windowed
 * alert list after dismissal/severity/type filtering, with
 * [allAnomalies] unfiltered behind the summary line. Pending is
 * honest: [forecastSummary] stays null and [isLoading] true until
 * items, suppliers and movements have all arrived.
 *
 * [pendingUndo] is the `(itemId, previousPointMilli)` pair of the
 * most recent successful apply, with its item name for the web
 * toast copy; it expires after 5 seconds (web toast duration).
 */
data class InsightsUiState(
    val canViewAnalytics: Boolean = false,
    val isLoading: Boolean = true,
    val hasError: Boolean = false,
    val forecastSummary: ForecastSummaryMetrics? = null,
    /** Filtered suggestion analyses (dismissals hidden unless [showDismissed]). */
    val analyses: List<ReorderAnalysis> = emptyList(),
    /** Filtered anomaly alerts. */
    val anomalies: List<AnomalyAlert> = emptyList(),
    /** All 90d-windowed anomalies before dismissal/filtering (summary counts). */
    val allAnomalies: List<AnomalyAlert> = emptyList(),
    /** Active items in name order (demand-forecast picker universe). */
    val activeItems: List<AnalyticsItemLite> = emptyList(),
    /** Every loaded item by id incl. archived (anomaly name/SKU lookup). */
    val itemsById: Map<String, AnalyticsItemLite> = emptyMap(),
    val selectedForecastItemId: String? = null,
    val demandSeries: DemandSeries? = null,
    val urgencyFilter: UrgencyFilter = UrgencyFilter.ALL,
    val confidenceFilter: ConfidenceFilter = ConfidenceFilter.ALL,
    val sortBy: InsightsSort = InsightsSort.STOCKOUT,
    val anomalySeverityFilter: AnomalySeverityFilter = AnomalySeverityFilter.ALL,
    val anomalyTypeFilter: AnomalyTypeFilter = AnomalyTypeFilter.ALL,
    val showDismissed: Boolean = false,
    val dismissedReorderKeys: Set<String> = emptySet(),
    val dismissedAnomalyKeys: Set<String> = emptySet(),
    /** Apply-display keys (itemId:suggestedPoint:suggestedQty) with the Updated chip. */
    val appliedReorderKeys: Set<String> = emptySet(),
    val pendingUndo: Pair<String, Long>? = null,
    val pendingUndoItemName: String? = null,
    /** Exact apply key retirement on Undo (never a lossy itemId prefix match). */
    val pendingUndoAppliedKey: String? = null,
    val message: InsightsMessage? = null,
    val applyInFlight: Boolean = false,
)

/**
 * Insights ViewModel (M19 spec 5.3, mirroring AnalyticsViewModel's
 * lifecycle): construction takes the repository, the dismissed-
 * insights store and the clock; the host pushes scope via
 * [updateCompany] (actor may arrive late — pre-scope dismissals are
 * held in memory and merged+persisted on resolution, web
 * `useDismissedInsights` semantics) and the role via [updateRole].
 *
 * Apply is point-only (spec Dv9): [onApply] persists the suggested
 * reorder point through `AnalyticsRepository.applyReorderPoint`
 * and returns whether the write succeeded (the suggestion card's
 * confirm dialog holds open on that result, web semantics);
 * [applyInFlight] is exposed in state while a write runs. [onUndo]
 * writes the previous point back within the 5s toast window.
 */
class InsightsViewModel(
    private val repository: AnalyticsRepository,
    private val dismissedStore: DismissedInsightsRepository,
    private val clock: Clock,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val _uiState = MutableStateFlow(InsightsUiState())
    val uiState: StateFlow<InsightsUiState> = _uiState

    private var itemsJob: Job? = null
    private var suppliersJob: Job? = null
    private var movementsJob: Job? = null
    private var undoExpiryJob: Job? = null
    private var recomputeJob: Job? = null
    @Volatile private var recomputeRevision = 0L

    private var companyId: String? = null
    private var actorUserId: String? = null
    private var actorRole: Role? = null

    private var rawItems: List<AnalyticsItemLite> = emptyList()
    private var itemsLoaded = false
    private var itemsFailed = false
    private var rawSuppliers: List<SupplierListItem> = emptyList()
    private var suppliersLoaded = false
    private var suppliersFailed = false
    private var rawMovements: List<ReorderMovementInput> = emptyList()
    private var movementsLoaded = false
    private var movementsFailed = false

    private var dismissedReorderKeys: Set<String> = emptySet()
    private var dismissedAnomalyKeys: Set<String> = emptySet()
    private val pendingReorderKeys = mutableSetOf<String>()
    private val pendingAnomalyKeys = mutableSetOf<String>()
    private val pendingMergedKinds = mutableSetOf<InsightDismissKind>()

    /**
     * Scopes (or re-scopes) the collectors to [companyId]; [actorUserId]
     * may be null on first call and arrive later (host scope resolution).
     * A repeat call with the same company and actor is a no-op. A company
     * switch resets data to Loading; an actor-only resolution just loads
     * (and merges pending) the dismissal sets.
     */
    fun updateCompany(companyId: String, actorUserId: String? = null) {
        if (companyId == this.companyId && actorUserId == this.actorUserId && this.companyId != null) {
            return
        }
        val companyChanged = companyId != this.companyId
        val actorChanged = actorUserId != this.actorUserId
        // Re-arm the pre-scope merge on every value -> null transition
        // (web merges on each null -> value scope change): dismissals
        // made while unresolved must merge+persist when scope resolves
        // again, not be dropped by a stale merged marker.
        if (actorChanged && actorUserId == null) {
            pendingMergedKinds.clear()
        }
        this.companyId = companyId
        this.actorUserId = actorUserId
        if (companyChanged) {
            rawItems = emptyList()
            itemsLoaded = false
            itemsFailed = false
            rawSuppliers = emptyList()
            suppliersLoaded = false
            suppliersFailed = false
            rawMovements = emptyList()
            movementsLoaded = false
            movementsFailed = false
            dismissedReorderKeys = pendingReorderKeys.toSet()
            dismissedAnomalyKeys = pendingAnomalyKeys.toSet()
            val current = _uiState.value
            _uiState.value = InsightsUiState(
                canViewAnalytics = current.canViewAnalytics,
                urgencyFilter = current.urgencyFilter,
                confidenceFilter = current.confidenceFilter,
                sortBy = current.sortBy,
                anomalySeverityFilter = current.anomalySeverityFilter,
                anomalyTypeFilter = current.anomalyTypeFilter,
                showDismissed = current.showDismissed,
                applyInFlight = current.applyInFlight,
            )
            startItems()
            startSuppliers()
            startMovements()
        }
        if (actorUserId != null && (companyChanged || actorChanged)) {
            loadDismissals(actorUserId, companyId)
        }
    }

    /** Applies a late-arriving role (host null-role gate oscillation). */
    fun updateRole(role: Role) {
        actorRole = role
        val canView = RolePermissions.allows(role, Permission.VIEW_ANALYTICS)
        if (!canView) {
            recomputeRevision++
            recomputeJob?.cancel()
        }
        _uiState.value = _uiState.value.copy(
            canViewAnalytics = canView,
            analyses = if (canView) _uiState.value.analyses else emptyList(),
            anomalies = if (canView) _uiState.value.anomalies else emptyList(),
            allAnomalies = if (canView) _uiState.value.allAnomalies else emptyList(),
            activeItems = if (canView) _uiState.value.activeItems else emptyList(),
            itemsById = if (canView) _uiState.value.itemsById else emptyMap(),
            forecastSummary = if (canView) _uiState.value.forecastSummary else null,
            demandSeries = if (canView) _uiState.value.demandSeries else null,
            selectedForecastItemId = if (canView) _uiState.value.selectedForecastItemId else null,
        )
        if (canView) recompute()
    }

    fun setUrgencyFilter(filter: UrgencyFilter) {
        _uiState.value = _uiState.value.copy(urgencyFilter = filter)
        recompute()
    }

    fun setConfidenceFilter(filter: ConfidenceFilter) {
        _uiState.value = _uiState.value.copy(confidenceFilter = filter)
        recompute()
    }

    fun setSortBy(sort: InsightsSort) {
        _uiState.value = _uiState.value.copy(sortBy = sort)
        recompute()
    }

    fun setShowDismissed(show: Boolean) {
        _uiState.value = _uiState.value.copy(showDismissed = show)
        recompute()
    }

    fun setAnomalySeverityFilter(filter: AnomalySeverityFilter) {
        _uiState.value = _uiState.value.copy(anomalySeverityFilter = filter)
        recompute()
    }

    fun setAnomalyTypeFilter(filter: AnomalyTypeFilter) {
        _uiState.value = _uiState.value.copy(anomalyTypeFilter = filter)
        recompute()
    }

    fun selectForecastItem(itemId: String) {
        _uiState.value = _uiState.value.copy(selectedForecastItemId = itemId)
        recompute()
    }

    /** Retry: restarts only the sources currently in Error. */
    fun refresh() {
        if (companyId == null) return
        if (itemsFailed) startItems()
        if (suppliersFailed) startSuppliers()
        if (movementsFailed) startMovements()
    }

    /**
     * Reloads the persisted dismissal sets (host calls this on
     * resume: retained VMs under the shell's saveState navigation
     * do not remount, so a dismissal made on the Dashboard surface
     * would otherwise resurrect here — M19 final-review fix 2).
     * No-ops while the actor scope is unresolved, preserving the
     * pre-scope pending-merge semantics: pending keys are merged
     * by the normal load path when the scope resolves.
     */
    fun reloadDismissals() {
        val userId = actorUserId ?: return
        val company = companyId ?: return
        loadDismissals(userId, company, unionWithCurrent = true)
    }

    /**
     * Applies the analysis' suggested reorder POINT (spec Dv9: the
     * quantity is never persisted). Returns false without any write
     * when the suggestion is null (unknown lead time, web guard).
     * On success the previous point is parked for the 5s Undo and
     * the web success toast text is published; on failure the
     * returned/raised message wins over the web fallback copy.
     */
    suspend fun onApply(analysis: ReorderAnalysis): Boolean {
        val suggestedPoint = analysis.suggestedReorderPointMilli
        if (suggestedPoint == null || analysis.suggestedReorderQuantityMilli == null) {
            return false
        }
        val company = companyId
        val role = actorRole
        if (company == null || role == null) {
            setMessage(InsightsMessage(FAILED_UPDATE_MESSAGE))
            return false
        }
        _uiState.value = _uiState.value.copy(applyInFlight = true)
        try {
            return when (val result = repository.applyReorderPoint(
                companyId = company,
                actorRole = role,
                itemId = analysis.itemId,
                pointMilli = suggestedPoint,
            )) {
                is ReorderApplyResult.Applied -> {
                    _uiState.value = _uiState.value.copy(
                        pendingUndo = analysis.itemId to result.previousPointMilli,
                        pendingUndoItemName = analysis.itemName,
                        pendingUndoAppliedKey = reorderApplyKey(analysis),
                        appliedReorderKeys = _uiState.value.appliedReorderKeys +
                            reorderApplyKey(analysis),
                    )
                    setMessage(
                        InsightsMessage(
                            text = "Reorder settings updated for ${analysis.itemName}",
                            hasUndo = true,
                        ),
                    )
                    scheduleUndoExpiry()
                    true
                }
                is ReorderApplyResult.Failed -> {
                    setMessage(InsightsMessage(result.message.ifBlank { FAILED_UPDATE_MESSAGE }))
                    false
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setMessage(
                InsightsMessage(
                    e.message?.takeIf { it.isNotBlank() } ?: FAILED_UPDATE_MESSAGE,
                ),
            )
            return false
        } finally {
            _uiState.value = _uiState.value.copy(applyInFlight = false)
        }
    }

    /**
     * Undoes the last apply by writing the previous point back
     * (spec Dv5: a second item write, not a journal) and publishes
     * the web restored/failed toast copy.
     */
    fun onUndo() {
        val pending = _uiState.value.pendingUndo ?: return
        // Exact key captured up front: clearPendingUndo() drops the parked
        // key before the async write settles, and only a successful undo
        // retires the Updated chip (a failed undo leaves the apply in place).
        val appliedKey = _uiState.value.pendingUndoAppliedKey
        val itemName = _uiState.value.pendingUndoItemName
            ?: rawItems.firstOrNull { it.id == pending.first }?.name
            ?: ""
        viewModelScope.launch {
            val company = companyId
            val role = actorRole
            if (company == null || role == null) {
                clearPendingUndo()
                setMessage(InsightsMessage(FAILED_UNDO_MESSAGE))
                return@launch
            }
            _uiState.value = _uiState.value.copy(applyInFlight = true)
            try {
                when (val result = repository.applyReorderPoint(
                    companyId = company,
                    actorRole = role,
                    itemId = pending.first,
                    pointMilli = pending.second,
                )) {
                    is ReorderApplyResult.Applied -> {
                        clearPendingUndo()
                        if (appliedKey != null) {
                            _uiState.value = _uiState.value.copy(
                                appliedReorderKeys = _uiState.value.appliedReorderKeys -
                                    appliedKey,
                            )
                        }
                        setMessage(
                            InsightsMessage("Reorder settings restored for $itemName"),
                        )
                    }
                    is ReorderApplyResult.Failed -> {
                        clearPendingUndo()
                        setMessage(
                            InsightsMessage(result.message.ifBlank { FAILED_UNDO_MESSAGE }),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                clearPendingUndo()
                setMessage(
                    InsightsMessage(
                        e.message?.takeIf { it.isNotBlank() } ?: FAILED_UNDO_MESSAGE,
                    ),
                )
            } finally {
                _uiState.value = _uiState.value.copy(applyInFlight = false)
            }
        }
    }

    /** Screen consumed the snackbar: drop the message (and its Undo). */
    fun onMessageShown() {
        val current = _uiState.value
        val hadUndo = current.message?.hasUndo == true
        if (hadUndo) undoExpiryJob?.cancel()
        _uiState.value = current.copy(
            message = null,
            pendingUndo = if (hadUndo) null else current.pendingUndo,
            pendingUndoItemName = if (hadUndo) null else current.pendingUndoItemName,
            pendingUndoAppliedKey = if (hadUndo) null else current.pendingUndoAppliedKey,
        )
    }

    /** Dismisses a reorder suggestion (milli-valued key, web semantics). */
    fun onDismissReorder(analysis: ReorderAnalysis) {
        val key = reorderDismissKey(analysis)
        if (key in dismissedReorderKeys) return
        dismissedReorderKeys = dismissedReorderKeys + key
        persistDismissal(InsightDismissKind.REORDER, key, dismissedReorderKeys)
        recompute()
    }

    /** Dismisses an anomaly alert ({type}-{movementId} key). */
    fun onDismissAnomaly(alert: AnomalyAlert) {
        val key = anomalyDismissKey(alert)
        if (key in dismissedAnomalyKeys) return
        dismissedAnomalyKeys = dismissedAnomalyKeys + key
        persistDismissal(InsightDismissKind.ANOMALY, key, dismissedAnomalyKeys)
        recompute()
    }

    /**
     * Web `writeDismissed` timing: scoped dismissals persist at once;
     * pre-scope dismissals stay in memory (recorded in the pending
     * set) and merge into the persisted set when the actor resolves.
     * Storage failures never undo the in-memory choice.
     */
    private fun persistDismissal(
        kind: InsightDismissKind,
        key: String,
        snapshot: Set<String>,
    ) {
        val userId = actorUserId
        val company = companyId
        if (userId == null || company == null) {
            val pending = when (kind) {
                InsightDismissKind.REORDER -> pendingReorderKeys
                InsightDismissKind.ANOMALY -> pendingAnomalyKeys
            }
            pending += key
            return
        }
        viewModelScope.launch {
            try {
                dismissedStore.save(userId, company, kind, snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // In-memory dismissal still applies (web catch parity).
            }
        }
    }

    private fun loadDismissals(userId: String, company: String, unionWithCurrent: Boolean = false) {
        viewModelScope.launch {
            val persistedReorder = try {
                dismissedStore.load(userId, company, InsightDismissKind.REORDER)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptySet()
            }
            val persistedAnomaly = try {
                dismissedStore.load(userId, company, InsightDismissKind.ANOMALY)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptySet()
            }
            // A newer scope superseded this load while it was in flight.
            if (companyId != company || actorUserId != userId) return@launch

            val mergedReorder = mergePending(
                kind = InsightDismissKind.REORDER,
                persisted = persistedReorder,
                pending = pendingReorderKeys,
                userId = userId,
                company = company,
            )
            val mergedAnomaly = mergePending(
                kind = InsightDismissKind.ANOMALY,
                persisted = persistedAnomaly,
                pending = pendingAnomalyKeys,
                userId = userId,
                company = company,
            )
            if (unionWithCurrent) {
                // Resume reload: dismissal sets only ever grow, so
                // union the persisted set with the keys already held
                // here (a same-surface dismissal whose save is still
                // in flight must not be dropped by the reload); the
                // additive store persists the union on the next save.
                dismissedReorderKeys = dismissedReorderKeys + mergedReorder
                dismissedAnomalyKeys = dismissedAnomalyKeys + mergedAnomaly
            } else {
                dismissedReorderKeys = mergedReorder
                dismissedAnomalyKeys = mergedAnomaly
            }
            recompute()
        }
    }

    /**
     * First scope resolution for [kind] since the scope was last
     * unresolved unions any pre-scope pending dismissals into the
     * persisted set and saves the union (web provider semantics:
     * every null -> value transition merges); resolutions while
     * already resolved replace, never merge.
     */
    private suspend fun mergePending(
        kind: InsightDismissKind,
        persisted: Set<String>,
        pending: MutableSet<String>,
        userId: String,
        company: String,
    ): Set<String> {
        if (kind in pendingMergedKinds) return persisted
        pendingMergedKinds += kind
        if (pending.isEmpty()) return persisted
        val merged = persisted + pending
        pending.clear()
        try {
            dismissedStore.save(userId, company, kind, merged)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // In-memory merge still applies below.
        }
        return merged
    }

    private fun startItems() {
        val company = companyId ?: return
        itemsJob?.cancel()
        itemsJob = viewModelScope.launch {
            repository.observeAllItems(company)
                .catch { e ->
                    if (e is CancellationException) throw e
                    itemsLoaded = false
                    itemsFailed = true
                    recompute()
                }
                .collect { rows ->
                    rawItems = rows
                    itemsLoaded = true
                    itemsFailed = false
                    recompute()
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
                    recompute()
                }
                .collect { rows ->
                    rawSuppliers = rows
                    suppliersLoaded = true
                    suppliersFailed = false
                    recompute()
                }
        }
    }

    /**
     * Full movement history as a live Flow (M19 final-review fix 3):
     * the reorder engine windows internally, so the collector reads
     * since Long.MIN_VALUE; a sale/receipt/adjustment made elsewhere
     * in the session re-emits and recomputes instead of leaving
     * stale suggestions behind a retained VM.
     */
    private fun startMovements() {
        val company = companyId ?: return
        movementsLoaded = false
        movementsFailed = false
        recompute()
        movementsJob?.cancel()
        movementsJob = viewModelScope.launch {
            repository.observeMovementsSince(company, Long.MIN_VALUE)
                .catch { e ->
                    if (e is CancellationException) throw e
                    if (companyId == company) {
                        movementsLoaded = false
                        movementsFailed = true
                    }
                    recompute()
                }
                .collect { rows ->
                    if (companyId == company) {
                        rawMovements = rows
                        movementsLoaded = true
                        movementsFailed = false
                    }
                    recompute()
                }
        }
    }

    private fun setMessage(message: InsightsMessage) {
        _uiState.value = _uiState.value.copy(message = message)
    }

    private fun clearPendingUndo() {
        undoExpiryJob?.cancel()
        _uiState.value = _uiState.value.copy(
            pendingUndo = null,
            pendingUndoItemName = null,
            pendingUndoAppliedKey = null,
        )
    }

    /** The web toast's 5s Undo window: expiry drops the parked pair. */
    private fun scheduleUndoExpiry() {
        undoExpiryJob?.cancel()
        undoExpiryJob = viewModelScope.launch {
            delay(UNDO_WINDOW_MS)
            val current = _uiState.value
            if (current.pendingUndo != null) {
                _uiState.value = current.copy(
                    pendingUndo = null,
                    pendingUndoItemName = null,
                    pendingUndoAppliedKey = null,
                    message = if (current.message?.hasUndo == true) null else current.message,
                )
            }
        }
    }

    /** Web urgency buckets: <7 critical, 7..14 moderate, >14 or null low. */
    private fun matchesUrgency(analysis: ReorderAnalysis, filter: UrgencyFilter): Boolean {
        val days = analysis.daysUntilStockout
        return when (filter) {
            UrgencyFilter.ALL -> true
            UrgencyFilter.CRITICAL -> days != null && days < 7
            UrgencyFilter.MODERATE -> days != null && days in 7..14
            UrgencyFilter.LOW -> days == null || days > 14
        }
    }

    /** |suggested - current| in milli (null suggestion counts as no delta). */
    private fun deltaMilli(analysis: ReorderAnalysis): Long =
        abs((analysis.suggestedReorderPointMilli ?: analysis.currentReorderPointMilli) -
            analysis.currentReorderPointMilli)

    /** Snapshot inputs on Main, derive away from it, and publish only the latest revision. */
    private fun recompute() {
        val current = _uiState.value
        if (!current.canViewAnalytics) return
        val revision = ++recomputeRevision
        recomputeJob?.cancel()
        // Repository emissions are immutable snapshots. Capture their references to
        // avoid duplicating the 50k-row movement history while analysis is pending.
        val items = rawItems
        val suppliers = rawSuppliers
        val movements = rawMovements
        val dismissedReorders = dismissedReorderKeys.toSet()
        val dismissedAnomalies = dismissedAnomalyKeys.toSet()
        val itemsReady = itemsLoaded
        val suppliersReady = suppliersLoaded
        val movementsReady = movementsLoaded
        val itemsError = itemsFailed
        val suppliersError = suppliersFailed
        val movementsError = movementsFailed
        val now = clock.nowMillis()
        _uiState.value = current.copy(isLoading = true)
        recomputeJob = viewModelScope.launch(computationDispatcher) {
            val computationContext = coroutineContext
            val checkCancellation = { computationContext.ensureActive() }
            val ready = itemsReady && suppliersReady && movementsReady
            val activeItems = if (itemsReady) {
                items.filter { it.status == "active" }.sortedBy { it.name.lowercase() }
            } else emptyList()
            val leadTimes = suppliers.associate { it.partyId to it.leadTimeDays }
            val allAnalyses = if (ready) analyzeAllItems(
                items = activeItems.map { item ->
                    ReorderItemInput(
                        id = item.id,
                        name = item.name,
                        sku = item.sku,
                        status = item.status,
                        currentStockMilli = item.currentStockMilli,
                        currentReorderPointMilli = item.reorderPointMilli,
                        supplierId = item.supplierId,
                    )
                },
                movements = movements,
                leadTimeBySupplierId = leadTimes,
                nowMillis = now,
                checkCancellation = checkCancellation,
            ) else emptyList()
            val confidenceLevel = current.confidenceFilter.level
            var filteredAnalyses = allAnalyses
                .filter { current.showDismissed || reorderDismissKey(it) !in dismissedReorders }
                .filter { matchesUrgency(it, current.urgencyFilter) }
                .filter { confidenceLevel == null || it.confidence == confidenceLevel }
            if (current.sortBy == InsightsSort.DELTA) {
                filteredAnalyses = filteredAnalyses.sortedByDescending { deltaMilli(it) }
            }
            coroutineContext.ensureActive()
            val anomalyCutoff = now - ANOMALY_WINDOW_DAYS * DAY_MS
            val allAnomalies = if (movementsReady) analyzeMovements(
                movements.filter { it.createdAtMillis >= anomalyCutoff },
                nowMillis = now,
                checkCancellation = checkCancellation,
            ) else emptyList()
            val filteredAnomalies = allAnomalies
                .filter { current.showDismissed || anomalyDismissKey(it) !in dismissedAnomalies }
                .filter { alert ->
                    when (current.anomalySeverityFilter) {
                        AnomalySeverityFilter.ALL -> true
                        AnomalySeverityFilter.CRITICAL ->
                            alert.severity == AnomalySeverity.CRITICAL
                        AnomalySeverityFilter.WARNING ->
                            alert.severity == AnomalySeverity.WARNING
                    }
                }
                .filter { alert ->
                    val type = current.anomalyTypeFilter.type
                    type == null || alert.type == type
                }
            val selectedItem = activeItems.firstOrNull { it.id == current.selectedForecastItemId }
                ?: activeItems.firstOrNull()
            val demand = if (movementsReady) {
                selectedItem?.let { demandSeries(it, movements, now) }
            } else {
                null
            }
            val result = current.copy(
                isLoading = !ready,
                hasError = itemsError || suppliersError || movementsError,
                forecastSummary = if (ready) forecastSummary(allAnalyses) else null,
                analyses = filteredAnalyses,
                anomalies = filteredAnomalies,
                allAnomalies = allAnomalies,
                activeItems = activeItems,
                itemsById = if (itemsReady) items.associateBy { it.id } else emptyMap(),
                selectedForecastItemId = selectedItem?.id,
                demandSeries = demand,
                dismissedReorderKeys = dismissedReorders,
                dismissedAnomalyKeys = dismissedAnomalies,
                appliedReorderKeys = current.appliedReorderKeys.filter { key ->
                    allAnalyses.any { reorderApplyKey(it) == key }
                }.toSet(),
            )
            coroutineContext.ensureActive()
            withContext(Dispatchers.Main.immediate) {
                if (revision == recomputeRevision && _uiState.value.canViewAnalytics) {
                    _uiState.value = result
                }
            }
        }
    }

    private companion object {
        const val FAILED_UPDATE_MESSAGE = "Failed to update reorder settings."
        const val FAILED_UNDO_MESSAGE = "Failed to undo reorder settings."
    }
}
