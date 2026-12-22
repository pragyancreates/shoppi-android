package com.shoppi.feature.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.analytics.AnalyticsRepository
import com.shoppi.data.analytics.DismissedInsightsRepository
import com.shoppi.data.analytics.ReorderApplyResult
import com.shoppi.data.clock.Clock
import com.shoppi.data.dashboard.DashboardRepository
import com.shoppi.data.dashboard.NeedsAttentionData
import com.shoppi.data.dashboard.NeedsAttentionItem
import com.shoppi.data.dashboard.PoPanelCounts
import com.shoppi.data.dashboard.RecentMovement
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.user.RolePermissions
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.InsightDismissKind
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.analytics.ReorderItemInput
import com.shoppi.data.analytics.InsightWindow
import com.shoppi.model.analytics.analyzeAllItems
import com.shoppi.model.analytics.analyzeMovements
import com.shoppi.model.analytics.anomalyDismissKey
import com.shoppi.model.analytics.isDashboardVisibleReorder
import com.shoppi.model.analytics.reorderDismissKey
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.dashboard.StockSummary
import com.shoppi.model.dashboard.summarizeStock
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.purchase.localDateKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** Permission flags the dashboard sections gate on (spec 5.2-5.4). */
data class DashboardPermissions(
    val canCreateItem: Boolean,
    val canCreatePo: Boolean,
    val canLogReceipt: Boolean,
    /** M19: fail-closed gate for the insight sections (spec 5.4). */
    val canViewAnalytics: Boolean = false,
)

/**
 * Suggested Orders section payload (M19 spec 5.4, web
 * `DashboardReorderSection`): [totalVisible] is the pre-slice
 * visible count for the header badge; [top] is the first 6.
 */
data class ReorderSectionData(
    val totalVisible: Int,
    val top: List<ReorderAnalysis>,
)

/**
 * Unusual stock movements section payload (M19 spec 5.4, web
 * `DashboardAnomalySection`): [count] is the pre-slice undismissed
 * alert count for the header badge; [top] pairs the first 3 alerts
 * (30-day window) with their item names (null when the item row is
 * unavailable).
 */
data class AnomalySectionData(
    val count: Int,
    val top: List<Pair<AnomalyAlert, String?>>,
)

/** One-shot snackbar message (web sonner toast): [hasUndo] adds the Undo action. */
data class DashboardMessage(
    val text: String,
    val hasUndo: Boolean = false,
)

/**
 * Web dashboard visibility + dismissal filter for reorder analyses
 * (spec 5.4): `isDashboardVisibleReorder` (delta strictly > 15% OR
 * stockout strictly < 30d), undismissed only, engine order kept.
 */
internal fun visibleReorderAnalyses(
    analyses: List<ReorderAnalysis>,
    dismissedKeys: Set<String>,
): List<ReorderAnalysis> = analyses
    .filter { isDashboardVisibleReorder(it) }
    .filter { reorderDismissKey(it) !in dismissedKeys }

/** Undismissed-only anomaly filter for the dashboard section (spec 5.4). */
internal fun visibleAnomalyAlerts(
    alerts: List<AnomalyAlert>,
    dismissedKeys: Set<String>,
): List<AnomalyAlert> = alerts.filter { anomalyDismissKey(it) !in dismissedKeys }

/** Per-section load state: never healthy before data arrives (PCL-0021). */
sealed interface DashboardSectionState<out T> {
    data object Loading : DashboardSectionState<Nothing>
    data class Ready<T>(val value: T) : DashboardSectionState<T>
    data object Error : DashboardSectionState<Nothing>
}

/** One quick-add chip with its resolved display label (web presetLabelFor). */
data class QuickAddChipUi(
    val key: String,
    val label: String,
    val isCustom: Boolean,
)

data class QuickAddUiData(
    val chips: List<QuickAddChipUi>,
    val enabledTotal: Int,
)

data class DashboardUiState(
    val greeting: String,
    val permissions: DashboardPermissions,
    val metrics: DashboardSectionState<StockSummary>,
    val needsAttention: DashboardSectionState<NeedsAttentionData>,
    val poCounts: DashboardSectionState<PoPanelCounts>,
    val recentActivity: DashboardSectionState<List<RecentMovement>>,
    val quickAdd: DashboardSectionState<QuickAddUiData>,
    /** M19 insight sections (spec 5.4); Loading while gated/pending. */
    val reorderSuggestions: DashboardSectionState<ReorderSectionData> = DashboardSectionState.Loading,
    val anomalies: DashboardSectionState<AnomalySectionData> = DashboardSectionState.Loading,
    /** One-shot snackbar message (reorder apply/undo results, T9 copy). */
    val message: DashboardMessage? = null,
    /** `(itemId, previousPointMilli)` parked for the 5s Undo window. */
    val pendingUndo: Pair<String, Long>? = null,
    val pendingUndoItemName: String? = null,
    val applyInFlight: Boolean = false,
) {
    /**
     * The healthy empty state is only claimable once needs-attention
     * AND the PO counts have both loaded empty (web: never "all
     * clear" before stock is checked; PO-pending alone is not healthy).
     */
    val needsAttentionHealthy: Boolean
        get() {
            val needs = needsAttention as? DashboardSectionState.Ready ?: return false
            val pos = poCounts as? DashboardSectionState.Ready ?: return false
            return needs.value.outItems.isEmpty() && needs.value.lowItems.isEmpty() &&
                pos.value.pendingCount == 0 && pos.value.overdueCount == 0
        }
}

/** Adaptive restock action for a needs-attention row (spec 5.4). */
enum class DashboardRestockAction { CREATE_PO, LOG_RECEIPT, NONE }

/** PO-create prefill snapshot handed to the shell (consumed by T5). */
data class DashboardRestockTarget(
    val itemId: String,
    val supplierId: String,
    val quantityMilli: Long,
)

/**
 * Web `suggestedQuantity` (RestockAction.tsx:21):
 * `max(1, ceil((reorder - stock) * 1.2))` whole units, in integer
 * milli math: ((diff * 12 + 9_999) / 10_000) coerced to at least 1,
 * times 1_000. Reorder 10 / stock 0 -> 12 units (12_000 milli).
 */
internal fun suggestedRestockQuantityMilli(stockMilli: Long, reorderMilli: Long): Long {
    val diffMilli = reorderMilli - stockMilli
    val units = ((diffMilli * 12 + 9_999) / 10_000).coerceAtLeast(1)
    return units * 1_000
}

internal fun restockActionFor(
    item: NeedsAttentionItem,
    permissions: DashboardPermissions,
): DashboardRestockAction = when {
    item.supplierId != null && permissions.canCreatePo -> DashboardRestockAction.CREATE_PO
    permissions.canLogReceipt -> DashboardRestockAction.LOG_RECEIPT
    else -> DashboardRestockAction.NONE
}

internal fun createPoTargetFor(item: NeedsAttentionItem): DashboardRestockTarget =
    DashboardRestockTarget(
        itemId = item.id,
        supplierId = requireNotNull(item.supplierId) { "Create PO requires a supplier item" },
        quantityMilli = suggestedRestockQuantityMilli(item.stockMilli, item.reorderMilli),
    )

internal fun permissionsForRole(role: Role): DashboardPermissions = DashboardPermissions(
    canCreateItem = RolePermissions.allows(role, Permission.CREATE_ITEM),
    canCreatePo = RolePermissions.allows(role, Permission.PURCHASE_ORDERS),
    canLogReceipt = RolePermissions.allows(role, Permission.EDIT_ITEM),
    canViewAnalytics = RolePermissions.allows(role, Permission.VIEW_ANALYTICS) &&
        !(BuildConfig.DASHBOARD_PERF_PROBES && java.lang.Boolean.getBoolean("shoppi.benchmark.denyAnalytics")),
)

/**
 * Dashboard home ViewModel (M18 spec 5.2-5.5): one [uiState] with
 * per-section Loading/Ready/Error arms (metrics and attention share stock) over the
 * [DashboardRepository] flows, a one-shot PO-count load, the
 * notification-generator trigger and preset seeding on init
 * (spec 5.6: failures are swallowed to a log line, never a crash).
 *
 * Preset seeding completes before the quick-add flow is observed
 * (ensureSeeded-before-observe pin): [seedDone] gates the quick-add
 * collector so a fresh install never flashes the zero-enabled state.
 * Labels resolve system-first from [systemDefinitions], then custom
 * labels, then the raw key (web presetLabelFor parity).
 */
class DashboardViewModel internal constructor(
    private val dashboardRepository: DashboardRepository,
    private val notificationRepository: NotificationRepository,
    private val clock: Clock,
    private val companyId: String,
    private val userId: String,
    displayName: String?,
    permissions: DashboardPermissions,
    systemDefinitions: List<PresetDefinition> = emptyList(),
    private val observeCustomPresetLabels: () -> Flow<Map<String, String>> = { flowOf(emptyMap()) },
    private val analyticsRepository: AnalyticsRepository? = null,
    private val dismissedInsightsRepository: DismissedInsightsRepository? = null,
    actorRole: Role? = null,
    private val insightDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(
        dashboardRepository: DashboardRepository,
        notificationRepository: NotificationRepository,
        clock: Clock,
        companyId: String,
        userId: String,
        displayName: String?,
        role: Role?,
        systemDefinitions: List<PresetDefinition> = emptyList(),
        observeCustomPresetLabels: () -> Flow<Map<String, String>> = { flowOf(emptyMap()) },
        analyticsRepository: AnalyticsRepository? = null,
        dismissedInsightsRepository: DismissedInsightsRepository? = null,
        insightDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) : this(
        dashboardRepository = dashboardRepository,
        notificationRepository = notificationRepository,
        clock = clock,
        companyId = companyId,
        userId = userId,
        displayName = displayName,
        permissions = role?.let { permissionsForRole(it) }
            ?: DashboardPermissions(canCreateItem = false, canCreatePo = false, canLogReceipt = false),
        systemDefinitions = systemDefinitions,
        observeCustomPresetLabels = observeCustomPresetLabels,
        analyticsRepository = analyticsRepository,
        dismissedInsightsRepository = dismissedInsightsRepository,
        actorRole = role,
        insightDispatcher = insightDispatcher,
    )

    private var actorRole: Role? = actorRole

    private var rawInsightItems: List<AnalyticsItemLite> = emptyList()
    private var insightItemsLoaded = false
    private var insightItemsFailed = false
    private var rawInsightSuppliers: List<SupplierListItem> = emptyList()
    private var insightSuppliersLoaded = false
    private var insightSuppliersFailed = false
    private var rawInsightMovements = InsightWindow()
    private var insightMovementsLoaded = false
    private var insightMovementsFailed = false

    private var dismissedReorderKeys: Set<String> = emptySet()
    private var dismissedAnomalyKeys: Set<String> = emptySet()
    private val pendingReorderKeys = mutableSetOf<String>()
    private val pendingAnomalyKeys = mutableSetOf<String>()
    private val pendingMergedKinds = mutableSetOf<InsightDismissKind>()

    private val systemLabels: Map<String, String> = systemDefinitions.associate { it.key to it.label }
    private val seedDone = CompletableDeferred<Unit>()

    private val _uiState = MutableStateFlow(
        DashboardUiState(
            greeting = greetingFor(displayName, clock.nowMillis()),
            permissions = permissions,
            metrics = DashboardSectionState.Loading,
            needsAttention = DashboardSectionState.Loading,
            poCounts = DashboardSectionState.Loading,
            recentActivity = DashboardSectionState.Loading,
            quickAdd = DashboardSectionState.Loading,
        ),
    )
    val uiState: StateFlow<DashboardUiState> = _uiState

    private var stockJob: Job? = null
    private var recentJob: Job? = null
    private var quickAddJob: Job? = null
    private var insightItemsJob: Job? = null
    private var insightSuppliersJob: Job? = null
    private var insightMovementsJob: Job? = null
    private var insightComputationJob: Job? = null
    internal var onAnalysisStart: () -> Unit = {}

    private var dashboardPaused = false
    private var insightsDirty = false
    private var refreshSources = false
    private var awaitingSnapshot = false
    private var analyzedAt: Long? = null
    private var expiresAt = Long.MAX_VALUE
    private var resumeJob: Job? = null

    fun onPause() {
        dashboardPaused = true
        resumeJob?.cancel()
        insightComputationJob?.cancel()
    }
    private var poCountsJob: Job? = null
    private var poCountsRequest = 0L
    private var undoExpiryJob: Job? = null

    init {
        // Generator trigger (web useAlertGenerator on dashboard load):
        // best-effort — a failure logs one line and never blocks the
        // sections below.
        viewModelScope.launch {
            try {
                notificationRepository.generateAlerts(
                    companyId = companyId,
                    userId = userId,
                    todayKey = localDateKey(clock.nowMillis()),
                    nowMillis = clock.nowMillis(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("Dashboard: generateAlerts failed: " + e.message)
            }
        }
        viewModelScope.launch {
            try {
                dashboardRepository.ensurePresetsSeeded(companyId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("Dashboard: ensurePresetsSeeded failed: " + e.message)
            } finally {
                seedDone.complete(Unit)
            }
        }
        startStock()
        startRecentActivity()
        startQuickAdd()
        startInsightItems()
        startInsightSuppliers()
        startInsightMovements()
        if (actorRole != null) loadDismissals()
        loadPoCounts()
    }

    /**
     * Applies a late-arriving role (host null-role gate oscillation).
     * A null role fails every gate closed (including the M19
     * `VIEW_ANALYTICS` insight gate) and re-arms the pre-scope
     * dismissal merge (T9 pattern): dismissals made while unresolved
     * merge into the persisted set on the next resolution.
     */
    fun updateRole(role: Role?) {
        if (role == actorRole && role != null) return
        val wasResolved = actorRole != null
        if (role == null) pendingMergedKinds.clear()
        actorRole = role
        _uiState.value = _uiState.value.copy(
            permissions = role?.let { permissionsForRole(it) }
                ?: DashboardPermissions(canCreateItem = false, canCreatePo = false, canLogReceipt = false),
        )
        if (role != null && !wasResolved) loadDismissals()
        recomputeInsights()
    }

    /**
     * Retry: restarts only the arms currently in Error and always
     * reloads the one-shot PO counts (web retry-only-failed parity).
     */
    fun refresh() {
        if (_uiState.value.metrics is DashboardSectionState.Error) startStock()
        if (_uiState.value.recentActivity is DashboardSectionState.Error) startRecentActivity()
        if (_uiState.value.quickAdd is DashboardSectionState.Error) startQuickAdd()
        if (insightItemsFailed) startInsightItems()
        if (insightSuppliersFailed) startInsightSuppliers()
        if (insightMovementsFailed) startInsightMovements()
        loadPoCounts()
    }

    /**
     * Resume hook: PO counts are a one-shot read, so a PO created while
     * this destination was covered would otherwise stay stale. The other
     * sections are live flows; [refresh] already reloads PO counts too.
     */
    fun onResume() {
        DashboardPerfTrace.resume()
        loadPoCounts()
        if (!dashboardPaused) {
            reloadDismissals()
            return
        }
        // Fold external dismissals and covered Room emissions into one snapshot.
        resumeJob?.cancel()
        resumeJob = viewModelScope.launch {
            if (actorRole != null) readDismissals(unionWithCurrent = true)
            ensureActive()
            dashboardPaused = false
            if (refreshSources) {
                refreshSources = false
                awaitingSnapshot = true
                insightItemsLoaded = false
                insightSuppliersLoaded = false
                insightMovementsLoaded = false
                insightItemsFailed = false
                insightSuppliersFailed = false
                insightMovementsFailed = false
                startInsightItems()
                startInsightSuppliers()
                startInsightMovements()
            } else {
                val now = clock.nowMillis()
                if (insightsDirty || now >= expiresAt || now < (analyzedAt ?: Long.MIN_VALUE)) {
                    recomputeInsights()
                }
            }
        }
    }

    /**
     * Reloads the persisted dismissal sets (host calls this on
     * resume: this VM is retained via the shell's saveState
     * navigation, so a dismissal made on the Insights surface
     * would otherwise resurrect here — M19 final-review fix 2).
     * No-ops while the actor role is unresolved, preserving the
     * pre-scope pending-merge semantics (the merge fires on the
     * next role resolution, T9 pattern).
     */
    fun reloadDismissals() {
        if (actorRole == null || dismissedInsightsRepository == null) return
        loadDismissals(unionWithCurrent = true)
    }

    fun restockActionFor(item: NeedsAttentionItem): DashboardRestockAction =
        restockActionFor(item, _uiState.value.permissions)

    fun createPoTarget(item: NeedsAttentionItem): DashboardRestockTarget = createPoTargetFor(item)

    private fun startStock() {
        stockJob?.cancel()
        stockJob = viewModelScope.launch {
            dashboardRepository.observeStock(companyId)
                .catch { e ->
                    if (e is CancellationException) throw e
                    _uiState.value = _uiState.value.copy(
                        metrics = DashboardSectionState.Error,
                        needsAttention = DashboardSectionState.Error,
                    )
                }
                .collect { data ->
                    _uiState.value = _uiState.value.copy(
                        metrics = DashboardSectionState.Ready(summarizeStock(data.rows)),
                        needsAttention = DashboardSectionState.Ready(data.attention),
                    )
                }
        }
    }

    private fun startRecentActivity() {
        recentJob?.cancel()
        recentJob = viewModelScope.launch {
            dashboardRepository.observeRecentMovements(companyId)
                .catch { e ->
                    if (e is CancellationException) throw e
                    _uiState.value = _uiState.value.copy(recentActivity = DashboardSectionState.Error)
                }
                .collect { movements ->
                    _uiState.value = _uiState.value.copy(
                        recentActivity = DashboardSectionState.Ready(movements),
                    )
                }
        }
    }

    private fun startQuickAdd() {
        quickAddJob?.cancel()
        quickAddJob = viewModelScope.launch {
            seedDone.await()
            combine(
                dashboardRepository.observeQuickAdd(companyId),
                observeCustomPresetLabels(),
            ) { data, customLabels ->
                val chips = data.shownPresets.map { option ->
                    QuickAddChipUi(
                        key = option.key,
                        label = systemLabels[option.key] ?: customLabels[option.key] ?: option.key,
                        isCustom = option.isCustom,
                    )
                }
                QuickAddUiData(chips = chips, enabledTotal = data.enabledTotal)
            }
                .catch { e ->
                    if (e is CancellationException) throw e
                    _uiState.value = _uiState.value.copy(quickAdd = DashboardSectionState.Error)
                }
                .collect { data ->
                    _uiState.value = _uiState.value.copy(
                        quickAdd = DashboardSectionState.Ready(data),
                    )
                }
        }
    }

    private fun loadPoCounts() {
        DashboardPerfTrace.poCountsLoad()
        val request = ++poCountsRequest
        poCountsJob?.cancel()
        poCountsJob = viewModelScope.launch {
            if (request == poCountsRequest && _uiState.value.poCounts !is DashboardSectionState.Ready) {
                _uiState.value = _uiState.value.copy(poCounts = DashboardSectionState.Loading)
            }
            try {
                val counts = dashboardRepository.poPanelCounts(
                    companyId = companyId,
                    todayKey = localDateKey(clock.nowMillis()),
                )
                if (request == poCountsRequest) {
                    _uiState.value = _uiState.value.copy(
                        poCounts = DashboardSectionState.Ready(counts),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (request == poCountsRequest) {
                    _uiState.value = _uiState.value.copy(poCounts = DashboardSectionState.Error)
                }
            }
        }
    }

    /**
     * Applies the analysis' suggested reorder POINT (spec Dv9, T9 copy
     * and semantics): returns false without any write when the
     * suggestion is null (unknown lead time); on success parks the
     * previous point for the 5s Undo and publishes the web success
     * toast; on failure the shipped message wins over the fallback.
     */
    suspend fun onApplyReorder(analysis: ReorderAnalysis): Boolean {
        val suggestedPoint = analysis.suggestedReorderPointMilli
        if (suggestedPoint == null || analysis.suggestedReorderQuantityMilli == null) {
            return false
        }
        val role = actorRole
        val repository = analyticsRepository
        if (role == null || repository == null) {
            setMessage(DashboardMessage(FAILED_UPDATE_MESSAGE))
            return false
        }
        _uiState.value = _uiState.value.copy(applyInFlight = true)
        try {
            return when (val result = repository.applyReorderPoint(
                companyId = companyId,
                actorRole = role,
                itemId = analysis.itemId,
                pointMilli = suggestedPoint,
            )) {
                is ReorderApplyResult.Applied -> {
                    _uiState.value = _uiState.value.copy(
                        pendingUndo = analysis.itemId to result.previousPointMilli,
                        pendingUndoItemName = analysis.itemName,
                    )
                    setMessage(
                        DashboardMessage(
                            text = "Reorder settings updated for ${analysis.itemName}",
                            hasUndo = true,
                        ),
                    )
                    scheduleUndoExpiry()
                    true
                }
                is ReorderApplyResult.Failed -> {
                    setMessage(DashboardMessage(result.message.ifBlank { FAILED_UPDATE_MESSAGE }))
                    false
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setMessage(
                DashboardMessage(e.message?.takeIf { it.isNotBlank() } ?: FAILED_UPDATE_MESSAGE),
            )
            return false
        } finally {
            _uiState.value = _uiState.value.copy(applyInFlight = false)
        }
    }

    /** Undoes the last apply by writing the previous point back (T9/Dv5). */
    fun onUndo() {
        val pending = _uiState.value.pendingUndo ?: return
        val itemName = _uiState.value.pendingUndoItemName
            ?: rawInsightItems.firstOrNull { it.id == pending.first }?.name
            ?: ""
        viewModelScope.launch {
            val role = actorRole
            val repository = analyticsRepository
            if (role == null || repository == null) {
                clearPendingUndo()
                setMessage(DashboardMessage(FAILED_UNDO_MESSAGE))
                return@launch
            }
            _uiState.value = _uiState.value.copy(applyInFlight = true)
            try {
                when (val result = repository.applyReorderPoint(
                    companyId = companyId,
                    actorRole = role,
                    itemId = pending.first,
                    pointMilli = pending.second,
                )) {
                    is ReorderApplyResult.Applied -> {
                        clearPendingUndo()
                        setMessage(DashboardMessage("Reorder settings restored for $itemName"))
                    }
                    is ReorderApplyResult.Failed -> {
                        clearPendingUndo()
                        setMessage(
                            DashboardMessage(result.message.ifBlank { FAILED_UNDO_MESSAGE }),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                clearPendingUndo()
                setMessage(
                    DashboardMessage(e.message?.takeIf { it.isNotBlank() } ?: FAILED_UNDO_MESSAGE),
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
        )
    }

    /** Dismisses a reorder suggestion (milli-valued key, web semantics). */
    fun onDismissReorder(analysis: ReorderAnalysis) {
        val key = reorderDismissKey(analysis)
        if (key in dismissedReorderKeys) return
        dismissedReorderKeys = dismissedReorderKeys + key
        persistDismissal(InsightDismissKind.REORDER, key, dismissedReorderKeys)
        recomputeInsights()
    }

    /** Dismisses an anomaly alert ({type}-{movementId} key). */
    fun onDismissAnomaly(alert: AnomalyAlert) {
        val key = anomalyDismissKey(alert)
        if (key in dismissedAnomalyKeys) return
        dismissedAnomalyKeys = dismissedAnomalyKeys + key
        persistDismissal(InsightDismissKind.ANOMALY, key, dismissedAnomalyKeys)
        recomputeInsights()
    }

    /**
     * Web `writeDismissed` timing (T9 mirror): scoped dismissals
     * persist at once; unresolved-actor dismissals stay in memory
     * (pending set) and merge+persist when the role resolves.
     * Storage failures never undo the in-memory choice.
     */
    private fun persistDismissal(
        kind: InsightDismissKind,
        key: String,
        snapshot: Set<String>,
    ) {
        val store = dismissedInsightsRepository
        if (actorRole == null || store == null) {
            val pending = when (kind) {
                InsightDismissKind.REORDER -> pendingReorderKeys
                InsightDismissKind.ANOMALY -> pendingAnomalyKeys
            }
            pending += key
            return
        }
        viewModelScope.launch {
            try {
                store.save(userId, companyId, kind, snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // In-memory dismissal still applies (web catch parity).
            }
        }
    }

    private fun loadDismissals(unionWithCurrent: Boolean = false) {
        viewModelScope.launch { readDismissals(unionWithCurrent) }
    }

    private suspend fun readDismissals(unionWithCurrent: Boolean) =
        dismissedInsightsRepository?.let { store ->
            DashboardPerfTrace.dismissalLoad()
            val persistedReorder = try {
                store.load(userId, companyId, InsightDismissKind.REORDER)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptySet()
            }
            val persistedAnomaly = try {
                store.load(userId, companyId, InsightDismissKind.ANOMALY)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptySet()
            }
            // The actor un-resolved while the load was in flight.
            if (actorRole == null) return@let

            val mergedReorder = mergePending(
                kind = InsightDismissKind.REORDER,
                persisted = persistedReorder,
                pending = pendingReorderKeys,
                store = store,
            )
            val mergedAnomaly = mergePending(
                kind = InsightDismissKind.ANOMALY,
                persisted = persistedAnomaly,
                pending = pendingAnomalyKeys,
                store = store,
            )
            if (unionWithCurrent) {
                // Resume reload: dismissal sets only ever grow, so
                // union the persisted set with the keys already held
                // here (a same-surface dismissal whose save is still
                // in flight must not be dropped by the reload); the
                // additive store persists the union on the next save.
                if (dismissedReorderKeys.containsAll(mergedReorder) &&
                    dismissedAnomalyKeys.containsAll(mergedAnomaly)
                ) return@let
                dismissedReorderKeys = dismissedReorderKeys + mergedReorder
                dismissedAnomalyKeys = dismissedAnomalyKeys + mergedAnomaly
            } else {
                dismissedReorderKeys = mergedReorder
                dismissedAnomalyKeys = mergedAnomaly
            }
            recomputeInsights()
        }

    /**
     * First scope resolution for [kind] since the scope was last
     * unresolved unions any pre-scope pending dismissals into the
     * persisted set and saves the union (web provider semantics);
     * re-arming happens in [updateRole] on value -> null (T9 fix).
     */
    private suspend fun mergePending(
        kind: InsightDismissKind,
        persisted: Set<String>,
        pending: MutableSet<String>,
        store: DismissedInsightsRepository,
    ): Set<String> {
        if (kind in pendingMergedKinds) return persisted
        pendingMergedKinds += kind
        if (pending.isEmpty()) return persisted
        val merged = persisted + pending
        pending.clear()
        try {
            store.save(userId, companyId, kind, merged)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // In-memory merge still applies below.
        }
        return merged
    }

    // Once a covered source changes, stop reading full tables. Reattach all
    // three on return so a late sibling invalidation cannot mix two versions.
    private fun insightSourceChanged() {
        if (dashboardPaused) {
            refreshSources = true
            insightItemsJob?.cancel()
            insightSuppliersJob?.cancel()
            insightMovementsJob?.cancel()
        }
        recomputeInsights()
    }

    private fun startInsightItems() {
        val repository = analyticsRepository ?: return
        insightItemsJob?.cancel()
        insightItemsJob = viewModelScope.launch {
            repository.observeAllItems(companyId)
                .distinctUntilChanged()
                .catch { e ->
                    if (e is CancellationException) throw e
                    insightItemsLoaded = false
                    insightItemsFailed = true
                    recomputeInsights()
                }
                .collect { rows ->
                    rawInsightItems = rows
                    insightItemsLoaded = true
                    insightItemsFailed = false
                    insightSourceChanged()
                }
        }
    }

    private fun startInsightSuppliers() {
        val repository = analyticsRepository ?: return
        insightSuppliersJob?.cancel()
        insightSuppliersJob = viewModelScope.launch {
            repository.observeSuppliers(companyId)
                .distinctUntilChanged()
                .catch { e ->
                    if (e is CancellationException) throw e
                    insightSuppliersLoaded = false
                    insightSuppliersFailed = true
                    recomputeInsights()
                }
                .collect { rows ->
                    rawInsightSuppliers = rows
                    insightSuppliersLoaded = true
                    insightSuppliersFailed = false
                    insightSourceChanged()
                }
        }
    }

    /**
     * Reorder needs 90 days and earlier confidence history; anomalies
     * window it to 30d in [recomputeInsights]. A sale/receipt/
     * adjustment elsewhere in the session re-emits and recomputes
     * instead of leaving stale suggestions behind this retained VM.
     */
    private fun startInsightMovements() {
        val repository = analyticsRepository ?: return
        insightMovementsLoaded = false
        insightMovementsFailed = false
        recomputeInsights()
        insightMovementsJob?.cancel()
        insightMovementsJob = viewModelScope.launch {
            repository.observeInsightWindow(companyId, clock.nowMillis() - REORDER_WINDOW_DAYS * DAY_MS)
                .distinctUntilChanged()
                .catch { e ->
                    if (e is CancellationException) throw e
                    insightMovementsLoaded = false
                    insightMovementsFailed = true
                    recomputeInsights()
                }
                .collect { rows ->
                    rawInsightMovements = rows
                    insightMovementsLoaded = true
                    insightMovementsFailed = false
                    insightSourceChanged()
                }
        }
    }

    private fun setMessage(message: DashboardMessage) {
        _uiState.value = _uiState.value.copy(message = message)
    }

    private fun clearPendingUndo() {
        undoExpiryJob?.cancel()
        _uiState.value = _uiState.value.copy(
            pendingUndo = null,
            pendingUndoItemName = null,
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
                    message = if (current.message?.hasUndo == true) null else current.message,
                )
            }
        }
    }

    /**
     * Re-derives both M19 insight sections from the cached sources
     * (spec 5.4): reorder over the ACTIVE universe (name order, T9
     * precedent) with the FULL movement history, dashboard-visible
     * and undismissed, top 6 with pre-slice count; anomalies over
     * the caller-windowed last 30 days, undismissed, top 3 with
     * count. Fail-closed: without `VIEW_ANALYTICS` both sections
     * stay pending-hidden (Loading) regardless of cached data.
     */
    private fun recomputeInsights() {
        DashboardPerfTrace.insightRecomputeRequest()
        insightComputationJob?.cancel()
        val current = _uiState.value
        if (!current.permissions.canViewAnalytics) {
            _uiState.value = current.copy(
                reorderSuggestions = DashboardSectionState.Loading,
                anomalies = DashboardSectionState.Loading,
            )
            return
        }
        if (analyticsRepository == null) return

        insightsDirty = true
        if (dashboardPaused) return
        if (awaitingSnapshot) {
            if ((!insightItemsLoaded && !insightItemsFailed) ||
                (!insightSuppliersLoaded && !insightSuppliersFailed) ||
                (!insightMovementsLoaded && !insightMovementsFailed)
            ) return
            awaitingSnapshot = false
        }

        val now = clock.nowMillis()
        val reorderReady = insightItemsLoaded && insightSuppliersLoaded && insightMovementsLoaded
        val anomaliesReady = insightItemsLoaded && insightMovementsLoaded

        val items = rawInsightItems
        val suppliers = rawInsightSuppliers
        val (movements, earlier) = rawInsightMovements
        val reorderKeys = dismissedReorderKeys
        val anomalyKeys = dismissedAnomalyKeys
        val anomaliesFailed = insightItemsFailed || insightMovementsFailed
        val reorderFailed = anomaliesFailed || insightSuppliersFailed

        insightComputationJob = viewModelScope.launch {
            DashboardPerfTrace.insightRecomputeStart()
            val dispatcher = if (BuildConfig.DASHBOARD_PERF_PROBES &&
                android.util.Log.isLoggable("ShoppiMain", android.util.Log.VERBOSE)
            ) Dispatchers.Main.immediate else insightDispatcher
            val (reorderSection, anomalySection, expiry) = withContext(dispatcher) {
                if (BuildConfig.DASHBOARD_PERF_PROBES) {
                    android.util.Log.i("ShoppiProbe", "dashboard=start thread=${Thread.currentThread().name}")
                }
                val worker = coroutineContext
                val reorderSection: DashboardSectionState<ReorderSectionData> = when {
                    reorderReady -> {
                        val activeItems = items
                            .filter { it.status == "active" }
                            .sortedBy { it.name.lowercase() }
                        val leadTimeBySupplierId = suppliers.associate { it.partyId to it.leadTimeDays }
                        val inputs = activeItems.map { item ->
                            ReorderItemInput(
                                id = item.id,
                                name = item.name,
                                sku = item.sku,
                                status = item.status,
                                currentStockMilli = item.currentStockMilli,
                                currentReorderPointMilli = item.reorderPointMilli,
                                supplierId = item.supplierId,
                                oldestBeforeWindowMillis = earlier[item.id],
                            )
                        }
                        worker.ensureActive()
                        onAnalysisStart()
                        val analyses = analyzeAllItems(
                            items = inputs,
                            movements = movements,
                            leadTimeBySupplierId = leadTimeBySupplierId,
                            nowMillis = now,
                            checkCancellation = { worker.ensureActive() },
                        )
                        val visible = visibleReorderAnalyses(analyses, reorderKeys)
                        DashboardSectionState.Ready(
                            ReorderSectionData(totalVisible = visible.size, top = visible.take(REORDER_TOP_COUNT)),
                        )
                    }
                    reorderFailed ->
                        DashboardSectionState.Error
                    else -> DashboardSectionState.Loading
                }

                var next = Long.MAX_VALUE
                val anomalySection: DashboardSectionState<AnomalySectionData> = when {
                    anomaliesReady -> {
                        val cutoff = now - ANOMALY_WINDOW_DAYS * DAY_MS
                        val zone = ZoneId.systemDefault()
                        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                        val windowStart = now - REORDER_WINDOW_DAYS * DAY_MS
                        val transition = zone.rules.nextTransition(Instant.ofEpochMilli(windowStart))
                        val fixedOffset = transition == null || transition.instant.toEpochMilli() > now + DAY_MS
                        // Track time boundaries during the existing window pass.
                        // Ordinary resumes then need only a clock comparison.
                        val recent = movements.filter { movement ->
                            worker.ensureActive()
                            val at = movement.createdAtMillis
                            if (at >= cutoff) next = minOf(next, at + ANOMALY_WINDOW_DAYS * DAY_MS + 1)
                            if (at in windowStart..now) {
                                val bucketEnd = if (fixedOffset) {
                                    now + DAY_MS - (now - at) % DAY_MS
                                } else {
                                    val localTime = Instant.ofEpochMilli(at).atZone(zone).toLocalTime()
                                    val boundary = today.atTime(localTime).atZone(zone)
                                    val millis = boundary.toInstant().toEpochMilli()
                                    if (millis > now) millis else boundary.plusDays(1).toInstant().toEpochMilli()
                                }
                                next = minOf(next, bucketEnd, at + REORDER_WINDOW_DAYS * DAY_MS + 1)
                            }
                            at >= cutoff
                        }
                        val alerts = analyzeMovements(
                            movements = recent,
                            nowMillis = now,
                            checkCancellation = { worker.ensureActive() },
                        )
                        val visible = visibleAnomalyAlerts(alerts, anomalyKeys)
                        val itemsById = items.associateBy { it.id }
                        DashboardSectionState.Ready(
                            AnomalySectionData(
                                count = visible.size,
                                top = visible.take(ANOMALY_TOP_COUNT).map { alert ->
                                    alert to itemsById[alert.itemId]?.name
                                },
                            ),
                        )
                    }
                    anomaliesFailed -> DashboardSectionState.Error
                    else -> DashboardSectionState.Loading
                }

                Triple(reorderSection, anomalySection, next)
            }
            ensureActive()
            val latest = _uiState.value
            if (latest.permissions.canViewAnalytics) {
                insightsDirty = false
                analyzedAt = now
                expiresAt = expiry
                DashboardPerfTrace.insightPublish()
                _uiState.value = latest.copy(
                    reorderSuggestions = reorderSection,
                    anomalies = anomalySection,
                )
            }
        }
    }

    private companion object {
        const val FAILED_UPDATE_MESSAGE = "Failed to update reorder settings."
        const val FAILED_UNDO_MESSAGE = "Failed to undo reorder settings."
        const val DAY_MS = 86_400_000L
        const val UNDO_WINDOW_MS = 5_000L
        const val ANOMALY_WINDOW_DAYS = 30L
        const val REORDER_WINDOW_DAYS = 90L
        const val REORDER_TOP_COUNT = 6
        const val ANOMALY_TOP_COUNT = 3
    }
    private fun greetingFor(displayName: String?, nowMillis: Long): String {
        val hour = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).hour
        val band = when {
            hour < 12 -> "Good morning"
            hour < 17 -> "Good afternoon"
            else -> "Good evening"
        }
        val name = displayName?.takeIf { it.isNotBlank() } ?: "there"
        return "$band, $name."
    }
}
