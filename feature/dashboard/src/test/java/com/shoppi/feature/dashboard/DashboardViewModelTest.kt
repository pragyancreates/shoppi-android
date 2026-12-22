package com.shoppi.feature.dashboard

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.dashboard.DashboardRepository
import com.shoppi.data.dashboard.DashboardStock
import com.shoppi.data.dashboard.NeedsAttentionData
import com.shoppi.data.dashboard.NeedsAttentionItem
import com.shoppi.data.dashboard.PoPanelCounts
import com.shoppi.data.dashboard.QuickAddData
import com.shoppi.data.analytics.AnalyticsCategoryRow
import com.shoppi.data.analytics.AnalyticsRepository
import com.shoppi.data.analytics.DismissedInsightsRepository
import com.shoppi.data.analytics.ReorderApplyResult
import com.shoppi.data.dashboard.RecentMovement
import androidx.paging.PagingData
import com.shoppi.data.notification.NotificationTab
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.data.party.SupplierListItem
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.AnomalyType
import com.shoppi.model.analytics.ConfidenceLevel
import com.shoppi.model.analytics.InsightDismissKind
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.analytics.anomalyDismissKey
import com.shoppi.model.analytics.reorderDismissKey
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.stock.AnalyticsMovementKind
import com.shoppi.model.auth.Role
import com.shoppi.model.dashboard.Notification
import com.shoppi.model.dashboard.NotificationPrefs
import com.shoppi.model.dashboard.QuickAddPresetOption
import com.shoppi.model.dashboard.StockSummary
import com.shoppi.model.dashboard.StockSummaryRow
import com.shoppi.model.preset.PresetDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun awaitIgnoringCancellation(
    gate: CompletableDeferred<PoPanelCounts>,
): PoPanelCounts = suspendCoroutine { continuation ->
    gate.invokeOnCompletion { cause ->
        if (cause == null) continuation.resume(gate.getCompleted())
        else continuation.resumeWithException(cause)
    }
}

/**
 * DashboardViewModel state-machine pins (M18 Task 4): per-section
 * Loading/Ready/Error with retry, generator + seed triggers on init,
 * greeting bands, the suggested-restock integer formula, role gating,
 * and the PO-panel-only not-healthy rule. Repositories are the two
 * brief interfaces faked in memory; row-to-summary and DAO behavior
 * are pinned in :core:model and the device suite.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { kotlinx.coroutines.Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class FakeClock(private val millis: Long) : Clock {
        override fun nowMillis(): Long = millis
    }

    private class FakeDashboardRepository : DashboardRepository {
        data class PoCountsCompletion(
            val request: Int,
            val counts: PoPanelCounts? = null,
            val failure: Exception? = null,
        )

        val order = mutableListOf<String>()
        var stockCollections = 0
        var recentCollections = 0
        var quickAddCollections = 0
        var stockFlowFactory: () -> Flow<List<StockSummaryRow>> =
            { MutableStateFlow(FIXTURE_STOCK_ROWS) }
        var needsFlowFactory: () -> Flow<NeedsAttentionData> =
            { MutableStateFlow(FIXTURE_NEEDS) }
        var recentFlowFactory: () -> Flow<List<RecentMovement>> =
            { MutableStateFlow(FIXTURE_RECENT) }
        var quickAddFlowFactory: () -> Flow<QuickAddData> =
            { flowOf(FIXTURE_QUICK_ADD).onStart { order += "quickadd-subscribe" } }
        var poCountsResult: PoPanelCounts = PoPanelCounts(pendingCount = 0, overdueCount = 0)
        var poCountsGate: CompletableDeferred<Unit>? = null
        var poCountsHandler: suspend (Int) -> PoPanelCounts = {
            poCountsGate?.await()
            poCountsResult
        }
        var poCountsCalls = 0
        val poCountsCompletions = mutableListOf<PoCountsCompletion>()
        var poTodayKeys = mutableListOf<String>()
        var ensureSeededCalls = 0

        override fun observeStock(companyId: String): Flow<DashboardStock> =
            kotlinx.coroutines.flow.combine(stockFlowFactory(), needsFlowFactory()) { rows, attention ->
                DashboardStock(rows, attention)
            }
                .onStart { stockCollections++ }

        override suspend fun poPanelCounts(companyId: String, todayKey: String): PoPanelCounts {
            poCountsCalls++
            poTodayKeys += todayKey
            val request = poCountsCalls
            return try {
                poCountsHandler(request).also { counts ->
                    poCountsCompletions += PoCountsCompletion(request = request, counts = counts)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                poCountsCompletions += PoCountsCompletion(request = request, failure = failure)
                throw failure
            }
        }

        override fun observeRecentMovements(companyId: String): Flow<List<RecentMovement>> =
            recentFlowFactory().onStart { recentCollections++ }

        override suspend fun ensurePresetsSeeded(companyId: String) {
            ensureSeededCalls++
            order += "seed"
        }

        override fun observeQuickAdd(companyId: String): Flow<QuickAddData> =
            quickAddFlowFactory().onStart { quickAddCollections++ }
    }

    private class FakeNotificationRepository : NotificationRepository {
        data class GenerateCall(val companyId: String, val userId: String, val todayKey: String, val nowMillis: Long)
        val generateCalls = mutableListOf<GenerateCall>()
        var generateFails = false

        override fun pages(companyId: String, tab: NotificationTab): Flow<PagingData<Notification>> = flowOf(PagingData.empty())
        override fun observeUnreadCount(companyId: String): Flow<Int> = flowOf(0)
        override suspend fun markRead(id: String) = Unit
        override suspend fun markAllRead(companyId: String) = Unit
        override suspend fun dismiss(id: String) = Unit
        override suspend fun loadPrefs(): NotificationPrefs = NotificationPrefs.FACTORY
        override suspend fun savePrefs(prefs: NotificationPrefs) = Unit
        override suspend fun generateAlerts(companyId: String, userId: String, todayKey: String, nowMillis: Long): Int {
            generateCalls += GenerateCall(companyId, userId, todayKey, nowMillis)
            if (generateFails) throw IllegalStateException("generator boom")
            return 0
        }
    }

    private class FakeAnalyticsRepository : AnalyticsRepository {
        var itemsFactory: (String) -> Flow<List<AnalyticsItemLite>> = { flowOf(INSIGHT_ITEMS) }
        val suppliersState = MutableStateFlow(INSIGHT_SUPPLIERS)
        val movementsState = MutableStateFlow(INSIGHT_MOVEMENTS)
        val movementsSinceCalls = mutableListOf<Long>()
        var fullMovements: List<ReorderMovementInput>
            get() = movementsState.value
            set(value) { movementsState.value = value }
        var movementsFails = false
        var applyHandler: suspend (itemId: String, pointMilli: Long) -> ReorderApplyResult =
            { itemId, _ -> ReorderApplyResult.Applied(INSIGHT_PREV[itemId] ?: 0L) }
        val applyCalls = mutableListOf<String>()

        override fun observeAllItems(companyId: String): Flow<List<AnalyticsItemLite>> =
            itemsFactory(companyId)

        override fun observeMovementsSince(
            companyId: String,
            sinceMillis: Long,
        ): Flow<List<ReorderMovementInput>> {
            movementsSinceCalls += sinceMillis
            return if (movementsFails) {
                flow { throw IllegalStateException("movements boom") }
            } else {
                movementsState
            }
        }

        override suspend fun allMovements(companyId: String): List<ReorderMovementInput> {
            if (movementsFails) throw IllegalStateException("movements boom")
            return movementsState.value
        }

        override fun observeCategories(companyId: String): Flow<List<AnalyticsCategoryRow>> =
            flowOf(emptyList())

        override fun observeSuppliers(companyId: String): Flow<List<SupplierListItem>> =
            suppliersState

        override suspend fun purchaseOrdersWithReceipts(companyId: String): List<PurchaseOrder> =
            emptyList()

        override suspend fun applyReorderPoint(
            companyId: String,
            actorRole: Role,
            itemId: String,
            pointMilli: Long,
        ): ReorderApplyResult {
            applyCalls += "$companyId|${actorRole.name}|$itemId|$pointMilli"
            return applyHandler(itemId, pointMilli)
        }
    }

    private class FakeDismissedStore : DismissedInsightsRepository {
        val stored = mutableMapOf<Triple<String, String, InsightDismissKind>, Set<String>>()
        val saves = mutableListOf<Triple<String, String, InsightDismissKind>>()
        val savedKeys = mutableListOf<Set<String>>()

        override suspend fun load(
            userId: String,
            companyId: String,
            kind: InsightDismissKind,
        ): Set<String> = stored[Triple(userId, companyId, kind)] ?: emptySet()

        override suspend fun save(
            userId: String,
            companyId: String,
            kind: InsightDismissKind,
            keys: Set<String>,
        ) {
            val triple = Triple(userId, companyId, kind)
            saves += triple
            savedKeys += keys
            stored[triple] = (stored[triple] ?: emptySet()) + keys
        }
    }

    private fun millisAt(year: Int, month: Int, day: Int, hour: Int): Long =
        LocalDateTime.of(year, month, day, hour, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun newViewModel(
        fake: FakeDashboardRepository = FakeDashboardRepository(),
        notifications: FakeNotificationRepository = FakeNotificationRepository(),
        clockMillis: Long = millisAt(2026, 1, 15, 9),
        displayName: String? = "Aarav",
        role: Role? = Role.ADMIN,
        systemDefinitions: List<PresetDefinition> = FIXTURE_DEFINITIONS,
        customLabels: Map<String, String> = mapOf("custom_my" to "My Custom Preset"),
        analytics: FakeAnalyticsRepository = FakeAnalyticsRepository(),
        dismissedStore: FakeDismissedStore = FakeDismissedStore(),
        clock: Clock = FakeClock(clockMillis),
    ): DashboardViewModel = DashboardViewModel(
        dashboardRepository = fake,
        notificationRepository = notifications,
        clock = clock,
        companyId = "company-1",
        userId = "user-1",
        displayName = displayName,
        role = role,
        systemDefinitions = systemDefinitions,
        observeCustomPresetLabels = { flowOf(customLabels) },
        analyticsRepository = analytics,
        dismissedInsightsRepository = dismissedStore,
        insightDispatcher = dispatcher,
    )

    @Test fun sectionsStartLoadingThenBecomeReady() {
        val viewModel = newViewModel()
        val initial = viewModel.uiState.value
        assertThat(initial.metrics).isEqualTo(DashboardSectionState.Loading)
        assertThat(initial.needsAttention).isEqualTo(DashboardSectionState.Loading)
        assertThat(initial.recentActivity).isEqualTo(DashboardSectionState.Loading)
        assertThat(initial.quickAdd).isEqualTo(DashboardSectionState.Loading)
        assertThat(initial.poCounts).isEqualTo(DashboardSectionState.Loading)

        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.metrics).isEqualTo(
            DashboardSectionState.Ready(StockSummary(total = 3, inStock = 1, lowStock = 1, outOfStock = 1)),
        )
        assertThat(state.needsAttention)
            .isEqualTo(DashboardSectionState.Ready(FIXTURE_NEEDS))
        assertThat(state.recentActivity)
            .isEqualTo(DashboardSectionState.Ready(FIXTURE_RECENT))
        val quickAdd = (state.quickAdd as DashboardSectionState.Ready).value
        assertThat(quickAdd.enabledTotal).isEqualTo(3)
        assertThat(quickAdd.chips.map { it.label })
            .containsExactly("Television", "My Custom Preset", "mystery_key").inOrder()
        assertThat(quickAdd.chips.map { it.isCustom }).containsExactly(false, true, true).inOrder()
    }

    @Test fun stockErrorYieldsErrorWhileOtherSectionsRenderAndRetryRecovers() {
        val fake = FakeDashboardRepository()
        fake.stockFlowFactory = { flow { throw IllegalStateException("stock boom") } }
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()

        var state = viewModel.uiState.value
        assertThat(state.metrics).isEqualTo(DashboardSectionState.Error)
        assertThat(state.needsAttention).isEqualTo(DashboardSectionState.Error)
        assertThat(state.recentActivity).isEqualTo(DashboardSectionState.Ready(FIXTURE_RECENT))

        fake.stockFlowFactory = { MutableStateFlow(FIXTURE_STOCK_ROWS) }
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        state = viewModel.uiState.value
        assertThat(state.needsAttention).isEqualTo(DashboardSectionState.Ready(FIXTURE_NEEDS))
        assertThat(state.metrics).isEqualTo(
            DashboardSectionState.Ready(StockSummary(total = 3, inStock = 1, lowStock = 1, outOfStock = 1)),
        )
    }

    @Test fun poPanelOnlyIsNotHealthyEmpty() {
        val fake = FakeDashboardRepository()
        fake.needsFlowFactory = { MutableStateFlow(NeedsAttentionData(emptyList(), emptyList())) }
        fake.poCountsResult = PoPanelCounts(pendingCount = 2, overdueCount = 0)
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.needsAttentionHealthy).isFalse()

        fake.poCountsResult = PoPanelCounts(pendingCount = 0, overdueCount = 0)
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.needsAttentionHealthy).isTrue()
    }

    @Test fun greetingBandsAndNameFallback() {
        val morning = newViewModel(clockMillis = millisAt(2026, 1, 15, 9), displayName = "Aarav")
        assertThat(morning.uiState.value.greeting).isEqualTo("Good morning, Aarav.")

        val afternoon = newViewModel(clockMillis = millisAt(2026, 1, 15, 13), displayName = null)
        assertThat(afternoon.uiState.value.greeting).isEqualTo("Good afternoon, there.")

        val evening = newViewModel(clockMillis = millisAt(2026, 1, 15, 18), displayName = "")
        assertThat(evening.uiState.value.greeting).isEqualTo("Good evening, there.")
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun suggestedRestockQuantityFormulaPins() {
        // Web: max(1, ceil((reorder - stock) * 1.2)) in whole units.
        assertThat(suggestedRestockQuantityMilli(stockMilli = 0, reorderMilli = 10_000)).isEqualTo(12_000)
        assertThat(suggestedRestockQuantityMilli(stockMilli = 5_000, reorderMilli = 10_000)).isEqualTo(6_000)
        // 1500 * 1.2 = 1800 -> ceil to whole units = 2.
        assertThat(suggestedRestockQuantityMilli(stockMilli = 0, reorderMilli = 1_500)).isEqualTo(2_000)
        // Minimum one whole unit even with no shortfall.
        assertThat(suggestedRestockQuantityMilli(stockMilli = 10_000, reorderMilli = 10_000)).isEqualTo(1_000)
        assertThat(suggestedRestockQuantityMilli(stockMilli = 20_000, reorderMilli = 10_000)).isEqualTo(1_000)
    }

    @Test fun restockActionGatingFollowsSupplierAndPermissions() {
        val withSupplier = NeedsAttentionItem(
            id = "item-1", name = "Out Item", sku = "SKU-1",
            stockMilli = 0, reorderMilli = 10_000, supplierId = "supplier-1",
        )
        val withoutSupplier = withSupplier.copy(supplierId = null)

        val admin = newViewModel()
        assertThat(admin.restockActionFor(withSupplier)).isEqualTo(DashboardRestockAction.CREATE_PO)
        assertThat(admin.restockActionFor(withoutSupplier)).isEqualTo(DashboardRestockAction.LOG_RECEIPT)
        assertThat(admin.createPoTarget(withSupplier)).isEqualTo(
            DashboardRestockTarget(itemId = "item-1", supplierId = "supplier-1", quantityMilli = 12_000),
        )

        val noPermissions = DashboardViewModel(
            dashboardRepository = FakeDashboardRepository(),
            notificationRepository = FakeNotificationRepository(),
            clock = FakeClock(millisAt(2026, 1, 15, 9)),
            companyId = "company-1", userId = "user-1", displayName = null,
            permissions = DashboardPermissions(canCreateItem = false, canCreatePo = false, canLogReceipt = false),
        )
        assertThat(noPermissions.uiState.value.permissions.canCreateItem).isFalse()
        assertThat(noPermissions.restockActionFor(withSupplier)).isEqualTo(DashboardRestockAction.NONE)
        assertThat(noPermissions.restockActionFor(withoutSupplier)).isEqualTo(DashboardRestockAction.NONE)

        val logOnly = DashboardViewModel(
            dashboardRepository = FakeDashboardRepository(),
            notificationRepository = FakeNotificationRepository(),
            clock = FakeClock(millisAt(2026, 1, 15, 9)),
            companyId = "company-1", userId = "user-1", displayName = null,
            permissions = DashboardPermissions(canCreateItem = false, canCreatePo = false, canLogReceipt = true),
        )
        assertThat(logOnly.restockActionFor(withSupplier)).isEqualTo(DashboardRestockAction.LOG_RECEIPT)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun generatorRunsOnInitWithTodayKeyAndFailureIsSwallowed() {
        val notifications = FakeNotificationRepository().apply { generateFails = true }
        val viewModel = newViewModel(notifications = notifications)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(notifications.generateCalls).hasSize(1)
        val call = notifications.generateCalls.single()
        assertThat(call.companyId).isEqualTo("company-1")
        assertThat(call.userId).isEqualTo("user-1")
        assertThat(call.todayKey).isEqualTo("2026-01-15")
        assertThat(call.nowMillis).isEqualTo(millisAt(2026, 1, 15, 9))
        assertThat(viewModel.uiState.value.metrics)
            .isEqualTo(DashboardSectionState.Ready(StockSummary(total = 3, inStock = 1, lowStock = 1, outOfStock = 1)))
    }


    @Test fun presetsSeedBeforeQuickAddIsObserved() {
        val fake = FakeDashboardRepository()
        newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.ensureSeededCalls).isEqualTo(1)
        assertThat(fake.order).containsExactly("seed", "quickadd-subscribe").inOrder()
    }

    @Test fun poCountsLoadOnInitAndReloadOnRefresh() {
        val fake = FakeDashboardRepository()
        fake.poCountsResult = PoPanelCounts(pendingCount = 3, overdueCount = 1)
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.poCountsCalls).isEqualTo(1)
        assertThat(fake.poTodayKeys).containsExactly("2026-01-15")
        assertThat(viewModel.uiState.value.poCounts)
            .isEqualTo(DashboardSectionState.Ready(PoPanelCounts(pendingCount = 3, overdueCount = 1)))

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.poCountsCalls).isEqualTo(2)
    }

    @Test fun refreshDoesNotRestartHealthyDashboardFlows() {
        val fake = FakeDashboardRepository()
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.stockCollections).isEqualTo(1)
        assertThat(fake.recentCollections).isEqualTo(1)
        assertThat(fake.quickAddCollections).isEqualTo(1)
        assertThat(fake.poCountsCalls).isEqualTo(1)

        // Refresh reloads the one-shot PO panel, but leaves healthy live
        // subscriptions alone rather than re-reading/re-subscribing them.
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.stockCollections).isEqualTo(1)
        assertThat(fake.recentCollections).isEqualTo(1)
        assertThat(fake.quickAddCollections).isEqualTo(1)
        assertThat(fake.poCountsCalls).isEqualTo(2)
        assertThat(viewModel.uiState.value.metrics).isEqualTo(
            DashboardSectionState.Ready(
                StockSummary(total = 3, inStock = 1, lowStock = 1, outOfStock = 1),
            ),
        )
    }

    @Test fun refreshRestartsOnlyFailedLiveDashboardFlow() {
        val fake = FakeDashboardRepository().apply {
            stockFlowFactory = { flow { throw IllegalStateException("stock boom") } }
        }
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.stockCollections).isEqualTo(1)
        assertThat(fake.recentCollections).isEqualTo(1)
        assertThat(fake.quickAddCollections).isEqualTo(1)

        fake.stockFlowFactory = { MutableStateFlow(FIXTURE_STOCK_ROWS) }
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.stockCollections).isEqualTo(2)
        assertThat(fake.recentCollections).isEqualTo(1)
        assertThat(fake.quickAddCollections).isEqualTo(1)
        assertThat(viewModel.uiState.value.metrics).isEqualTo(
            DashboardSectionState.Ready(
                StockSummary(total = 3, inStock = 1, lowStock = 1, outOfStock = 1),
            ),
        )
    }

    @Test fun resumeReloadsPoCounts() {
        val fake = FakeDashboardRepository()
        fake.poCountsResult = PoPanelCounts(pendingCount = 1, overdueCount = 0)
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.poCountsCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.poCounts).isEqualTo(
            DashboardSectionState.Ready(PoPanelCounts(pendingCount = 1, overdueCount = 0)),
        )

        // A PO was created while the dashboard destination was paused.
        val retained = viewModel.uiState.value.poCounts
        val gate = CompletableDeferred<Unit>()
        fake.poCountsGate = gate
        fake.poCountsResult = PoPanelCounts(pendingCount = 2, overdueCount = 1)
        viewModel.onResume()
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.poCounts).isEqualTo(retained)
        gate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.poCountsCalls).isEqualTo(2)
        assertThat(viewModel.uiState.value.poCounts).isEqualTo(
            DashboardSectionState.Ready(PoPanelCounts(pendingCount = 2, overdueCount = 1)),
        )
    }

    @Test fun latestPoCountsRequestWinsEvenWhenCancelledReadCompletesLate() {
        val fake = FakeDashboardRepository()
        val oldRead = CompletableDeferred<PoPanelCounts>()
        val newRead = CompletableDeferred<PoPanelCounts>()
        fake.poCountsHandler = { request ->
            val gate = if (request == 1) oldRead else newRead
            awaitIgnoringCancellation(gate)
        }
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.poCountsCalls).isEqualTo(1)

        // Resume supersedes the initial request. Model a repository read
        // that ignores cancellation and returns after the newer read.
        viewModel.onResume()
        dispatcher.scheduler.runCurrent()
        assertThat(fake.poCountsCalls).isEqualTo(2)
        newRead.complete(PoPanelCounts(pendingCount = 2, overdueCount = 1))
        dispatcher.scheduler.runCurrent()
        val latestCounts = PoPanelCounts(pendingCount = 2, overdueCount = 1)
        assertThat(fake.poCountsCompletions).containsExactly(
            FakeDashboardRepository.PoCountsCompletion(request = 2, counts = latestCounts),
        ).inOrder()
        assertThat(viewModel.uiState.value.poCounts).isEqualTo(
            DashboardSectionState.Ready(latestCounts),
        )

        val staleCounts = PoPanelCounts(pendingCount = 1, overdueCount = 0)
        oldRead.complete(staleCounts)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.poCountsCompletions).containsExactly(
            FakeDashboardRepository.PoCountsCompletion(request = 2, counts = latestCounts),
            FakeDashboardRepository.PoCountsCompletion(request = 1, counts = staleCounts),
        ).inOrder()
        assertThat(viewModel.uiState.value.poCounts).isEqualTo(
            DashboardSectionState.Ready(PoPanelCounts(pendingCount = 2, overdueCount = 1)),
        )
    }

    @Test fun stalePoCountsFailureCannotReplaceLatestReadyState() {
        val fake = FakeDashboardRepository()
        val oldRead = CompletableDeferred<PoPanelCounts>()
        fake.poCountsHandler = { request ->
            if (request == 1) {
                awaitIgnoringCancellation(oldRead)
            } else {
                PoPanelCounts(pendingCount = 3, overdueCount = 2)
            }
        }
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.runCurrent()
        viewModel.refresh()
        dispatcher.scheduler.runCurrent()

        val latestCounts = PoPanelCounts(pendingCount = 3, overdueCount = 2)
        assertThat(fake.poCountsCompletions).containsExactly(
            FakeDashboardRepository.PoCountsCompletion(request = 2, counts = latestCounts),
        ).inOrder()
        val latest = DashboardSectionState.Ready(latestCounts)
        assertThat(viewModel.uiState.value.poCounts).isEqualTo(latest)
        val staleFailure = IllegalStateException("stale read failed")
        oldRead.completeExceptionally(staleFailure)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.poCountsCompletions).containsExactly(
            FakeDashboardRepository.PoCountsCompletion(request = 2, counts = latestCounts),
            FakeDashboardRepository.PoCountsCompletion(request = 1, failure = staleFailure),
        ).inOrder()
        assertThat(viewModel.uiState.value.poCounts).isEqualTo(latest)
    }

    @Test fun nullRoleStartsPermissionlessAndUpdateRoleGrants() {
        val viewModel = newViewModel(role = null)
        assertThat(viewModel.uiState.value.permissions)
            .isEqualTo(DashboardPermissions(canCreateItem = false, canCreatePo = false, canLogReceipt = false))

        viewModel.updateRole(Role.ADMIN)
        assertThat(viewModel.uiState.value.permissions)
            .isEqualTo(DashboardPermissions(canCreateItem = true, canCreatePo = true, canLogReceipt = true, canViewAnalytics = true))
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun coveredWritesAnalyzeOnlyOnceOnReturnAndUnchangedReturnsSkipAnalysis() {
        val items = MutableStateFlow(INSIGHT_ITEMS)
        val analytics = FakeAnalyticsRepository().apply { itemsFactory = { items } }
        val vm = newViewModel(analytics = analytics, clockMillis = INSIGHT_NOW)
        var starts = 0
        vm.onAnalysisStart = { starts++ }
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(starts).isGreaterThan(0)
        starts = 0
        fun resume() {
            vm.updateRole(Role.ADMIN)
            vm.onResume()
            dispatcher.scheduler.advanceUntilIdle()
        }
        vm.onPause()
        resume()
        assertThat(starts).isEqualTo(0)
        vm.onPause()
        items.value = INSIGHT_ITEMS.filterNot { it.id == "item-v1" }
        dispatcher.scheduler.advanceUntilIdle()
        items.value = emptyList()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(starts).isEqualTo(0)
        resume()
        assertThat(starts).isEqualTo(1)
        assertThat((vm.uiState.value.reorderSuggestions as DashboardSectionState.Ready).value.totalVisible)
            .isEqualTo(0)
    }

    @Test fun coveredWriteUsesFreshMovementSnapshotBeforeStartingAnalysis() {
        val items = MutableStateFlow(INSIGHT_ITEMS)
        val analytics = FakeAnalyticsRepository().apply { itemsFactory = { items } }
        val vm = newViewModel(analytics = analytics, clockMillis = INSIGHT_NOW)
        dispatcher.scheduler.advanceUntilIdle()
        var starts = 0
        vm.onAnalysisStart = { starts++ }
        vm.onPause()
        items.value = INSIGHT_ITEMS.drop(1)
        dispatcher.scheduler.advanceUntilIdle()
        analytics.fullMovements = emptyList()
        vm.onResume()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(starts).isEqualTo(1)
        assertThat((vm.uiState.value.anomalies as DashboardSectionState.Ready).value.count).isEqualTo(0)
    }

    @Test fun expiredMovementsDropOnResumeWithoutAWrite() {
        var now = INSIGHT_NOW
        val vm = newViewModel(clock = object : Clock { override fun nowMillis() = now })
        dispatcher.scheduler.advanceUntilIdle()
        assertThat((vm.uiState.value.anomalies as DashboardSectionState.Ready).value.count).isGreaterThan(0)
        vm.onPause()
        now += 31L * 86_400_000
        vm.onResume()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat((vm.uiState.value.anomalies as DashboardSectionState.Ready).value.count).isEqualTo(0)
    }

    @Test fun insightSectionsStartLoadingThenReadyWithCapsAndCounts() {
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW)
        val initial = viewModel.uiState.value
        assertThat(initial.reorderSuggestions).isEqualTo(DashboardSectionState.Loading)
        assertThat(initial.anomalies).isEqualTo(DashboardSectionState.Loading)

        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        val reorder = (state.reorderSuggestions as DashboardSectionState.Ready).value
        // 9 visible (v1..v8 + zulu via stockout), top 6 in engine order.
        assertThat(reorder.totalVisible).isEqualTo(9)
        assertThat(reorder.top.map { it.itemId }).containsExactly(
            "item-v1", "item-v2", "item-v3", "item-v4", "item-z", "item-v5",
        ).inOrder()
        val anomalies = (state.anomalies as DashboardSectionState.Ready).value
        // 4 spike alerts inside the 30d window (the 35d-old spike is out);
        // criticals newest-first, then the warning.
        assertThat(anomalies.count).isEqualTo(4)
        assertThat(anomalies.top.map { it.first.movementId }).containsExactly(
            "s-sp3", "s-sp2", "s-sp1",
        ).inOrder()
        assertThat(anomalies.top.map { it.second }).containsExactly(
            "Spike Item", "Spike Item", "Spike Item",
        ).inOrder()
    }

    @Test fun dashboardVisibilityBoundariesPinStrictDeltaAndStockout() {
        val analyses = listOf(
            analysisStatic("exact-15", currentMilli = 100_000, suggestedMilli = 115_000, stockoutDays = null),
            analysisStatic("just-over", currentMilli = 100_000, suggestedMilli = 115_001, stockoutDays = null),
            analysisStatic("null-30", currentMilli = 100_000, suggestedMilli = null, stockoutDays = 30),
            analysisStatic("null-29", currentMilli = 100_000, suggestedMilli = null, stockoutDays = 29),
            analysisStatic("zero-delta-29", currentMilli = 100_000, suggestedMilli = 100_000, stockoutDays = 29),
        )
        assertThat(visibleReorderAnalyses(analyses, emptySet()).map { it.itemId })
            .containsExactly("just-over", "null-29", "zero-delta-29").inOrder()
        val dismissed = analyses.first { it.itemId == "just-over" }
        assertThat(
            visibleReorderAnalyses(analyses, setOf(reorderDismissKey(dismissed))).map { it.itemId },
        ).containsExactly("null-29", "zero-delta-29").inOrder()
    }

    @Test fun insightSectionsExcludePreDismissedKeys() {
        val store = FakeDismissedStore()
        store.stored[Triple("user-1", "company-1", InsightDismissKind.REORDER)] =
            setOf("item-v2:44440:37000")
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, dismissedStore = store)
        dispatcher.scheduler.advanceUntilIdle()

        val reorder = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready).value
        assertThat(reorder.totalVisible).isEqualTo(8)
        assertThat(reorder.top.map { it.itemId }).containsExactly(
            "item-v1", "item-v3", "item-v4", "item-z", "item-v5", "item-v6",
        ).inOrder()
    }

    @Test fun nullRoleKeepsInsightSectionsPendingHiddenUntilRoleArrives() {
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, role = null)
        dispatcher.scheduler.advanceUntilIdle()

        var state = viewModel.uiState.value
        assertThat(state.permissions.canViewAnalytics).isFalse()
        assertThat(state.reorderSuggestions).isEqualTo(DashboardSectionState.Loading)
        assertThat(state.anomalies).isEqualTo(DashboardSectionState.Loading)

        viewModel.updateRole(Role.INVENTOR)
        dispatcher.scheduler.advanceUntilIdle()

        state = viewModel.uiState.value
        assertThat(state.permissions.canViewAnalytics).isTrue()
        assertThat((state.reorderSuggestions as DashboardSectionState.Ready).value.totalVisible)
            .isEqualTo(9)
        assertThat((state.anomalies as DashboardSectionState.Ready).value.count).isEqualTo(4)
    }

    @Test fun insightDismissalRearmsMergeWhenActorUnresolves() {
        val store = FakeDismissedStore()
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, dismissedStore = store)
        dispatcher.scheduler.advanceUntilIdle()

        val bravoTop = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
            .value.top.first { it.itemId == "item-v1" }
        viewModel.onDismissReorder(bravoTop)
        dispatcher.scheduler.runCurrent()
        assertThat(store.saves).hasSize(1)

        viewModel.updateRole(null)
        assertThat(viewModel.uiState.value.reorderSuggestions)
            .isEqualTo(DashboardSectionState.Loading)
        viewModel.onDismissReorder(
            analysisStatic("item-v2", currentMilli = 0, suggestedMilli = 44_440, stockoutDays = 3),
        )
        dispatcher.scheduler.runCurrent()
        assertThat(store.saves).hasSize(1)

        viewModel.updateRole(Role.ADMIN)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(store.savedKeys.last()).containsExactly(
            "item-v1:44440:37000", "item-v2:44440:37000",
        )
        val reorder = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready).value
        assertThat(reorder.totalVisible).isEqualTo(7)
    }

    @Test fun unchangedDismissalsDoNotStartAnotherInsightWindow() {
        var reads = 0
        val vm = newViewModel(clock = object : Clock {
            override fun nowMillis(): Long {
                reads++
                return INSIGHT_NOW
            }
        })
        dispatcher.scheduler.advanceUntilIdle()
        val before = reads
        assertThat(before).isGreaterThan(0)
        vm.reloadDismissals()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(reads).isEqualTo(before)
    }

    @Test fun insightReloadDismissalsPicksUpDismissalsMadeOnOtherSurface() {
        val store = FakeDismissedStore()
        val retained = newViewModel(clockMillis = INSIGHT_NOW, dismissedStore = store)
        dispatcher.scheduler.advanceUntilIdle()
        // A second retained VM (the Insights surface) dismisses V1
        // and the top anomaly, persisting through the shared store.
        val other = newViewModel(clockMillis = INSIGHT_NOW, dismissedStore = store)
        dispatcher.scheduler.advanceUntilIdle()
        val v1There = (other.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
            .value.top.first { it.itemId == "item-v1" }
        other.onDismissReorder(v1There)
        dispatcher.scheduler.runCurrent()
        val alertThere = (other.uiState.value.anomalies as DashboardSectionState.Ready)
            .value.top.first().first
        other.onDismissAnomaly(alertThere)
        dispatcher.scheduler.runCurrent()
        // Retained VM still caches its own sets until reload.
        assertThat(
            (retained.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
                .value.totalVisible,
        ).isEqualTo(9)

        retained.reloadDismissals()
        dispatcher.scheduler.advanceUntilIdle()

        val reorder = (retained.uiState.value.reorderSuggestions as DashboardSectionState.Ready).value
        assertThat(reorder.totalVisible).isEqualTo(8)
        assertThat(reorder.top.map { it.itemId }).doesNotContain("item-v1")
        val anomalies = (retained.uiState.value.anomalies as DashboardSectionState.Ready).value
        assertThat(anomalies.count).isEqualTo(3)
    }

    @Test fun insightReloadDismissalsIsNoOpWhileRoleUnresolved() {
        val store = FakeDismissedStore()
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, dismissedStore = store)
        dispatcher.scheduler.advanceUntilIdle()
        val v1 = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
            .value.top.first { it.itemId == "item-v1" }
        viewModel.onDismissReorder(v1)
        dispatcher.scheduler.runCurrent()
        assertThat(store.saves).hasSize(1)

        viewModel.updateRole(null)
        viewModel.onDismissReorder(
            analysisStatic("item-v2", currentMilli = 0, suggestedMilli = 44_440, stockoutDays = 3),
        )
        dispatcher.scheduler.runCurrent()

        // Unresolved reload must not drop/persist the pending key (T9).
        viewModel.reloadDismissals()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(store.saves).hasSize(1)

        viewModel.updateRole(Role.ADMIN)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(store.savedKeys.last()).containsExactly(
            "item-v1:44440:37000", "item-v2:44440:37000",
        )
    }

    @Test fun insightMovementFlowEmissionRecomputesWithoutRecreation() {
        val repo = FakeAnalyticsRepository()
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, analytics = repo)
        dispatcher.scheduler.advanceUntilIdle()
        val before = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
            .value.top.first { it.itemId == "item-v1" }
        assertThat(before.daysUntilStockout).isEqualTo(2)
        assertThat(repo.movementsSinceCalls).contains(INSIGHT_NOW - 90L * 86_400_000L)

        // A sale recorded elsewhere: V1 ships another 90u -> avg
        // 1/day becomes 2/day, stockout 2d becomes 1d, no VM recreation.
        repo.movementsState.value = INSIGHT_MOVEMENTS + insightMovement(
            "v1-ship-2", "item-v1", AnalyticsMovementKind.SHIPPED, -90_000, 1,
        )
        dispatcher.scheduler.advanceUntilIdle()

        val after = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
            .value.top.first { it.itemId == "item-v1" }
        assertThat(after.daysUntilStockout).isEqualTo(1)
    }

    @Test fun insightDismissPersistsMilliKeysAndHidesFromSections() {
        val store = FakeDismissedStore()
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, dismissedStore = store)
        dispatcher.scheduler.advanceUntilIdle()

        val first = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
            .value.top.first()
        viewModel.onDismissReorder(first)
        dispatcher.scheduler.runCurrent()

        assertThat(store.saves).containsExactly(
            Triple("user-1", "company-1", InsightDismissKind.REORDER),
        )
        assertThat(store.savedKeys.single()).contains("item-v1:44440:37000")
        var reorder = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready).value
        assertThat(reorder.totalVisible).isEqualTo(8)
        assertThat(reorder.top.map { it.itemId }).containsExactly(
            "item-v2", "item-v3", "item-v4", "item-z", "item-v5", "item-v6",
        ).inOrder()

        val alert = (viewModel.uiState.value.anomalies as DashboardSectionState.Ready)
            .value.top.first().first
        viewModel.onDismissAnomaly(alert)
        dispatcher.scheduler.runCurrent()

        assertThat(store.saves.last()).isEqualTo(
            Triple("user-1", "company-1", InsightDismissKind.ANOMALY),
        )
        assertThat(store.savedKeys.last()).contains(anomalyDismissKey(alert))
        val anomalies = (viewModel.uiState.value.anomalies as DashboardSectionState.Ready).value
        assertThat(anomalies.count).isEqualTo(3)
        assertThat(anomalies.top.map { it.first.movementId }).containsExactly(
            "s-sp2", "s-sp1", "s-sp4",
        ).inOrder()
        reorder = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready).value
        assertThat(reorder.totalVisible).isEqualTo(8)
    }

    @Test fun insightApplyAndUndoRoundTripPointOnly() = runTest {
        val repo = FakeAnalyticsRepository()
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, analytics = repo)
        dispatcher.scheduler.advanceUntilIdle()
        val v1 = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
            .value.top.first { it.itemId == "item-v1" }
        assertThat(v1.suggestedReorderPointMilli).isEqualTo(44_440L)
        assertThat(v1.suggestedReorderQuantityMilli).isEqualTo(37_000L)

        assertThat(viewModel.onApplyReorder(v1)).isTrue()

        var state = viewModel.uiState.value
        assertThat(state.message?.text).isEqualTo("Reorder settings updated for Item V1")
        assertThat(state.message?.hasUndo).isTrue()
        assertThat(state.pendingUndo).isEqualTo("item-v1" to 0L)
        assertThat(repo.applyCalls).containsExactly("company-1|ADMIN|item-v1|44440")

        viewModel.onUndo()
        dispatcher.scheduler.runCurrent()

        state = viewModel.uiState.value
        assertThat(state.message?.text).isEqualTo("Reorder settings restored for Item V1")
        assertThat(state.pendingUndo).isNull()
        assertThat(state.pendingUndoItemName).isNull()
        assertThat(repo.applyCalls).containsExactly(
            "company-1|ADMIN|item-v1|44440",
            "company-1|ADMIN|item-v1|0",
        ).inOrder()

        dispatcher.scheduler.advanceTimeBy(5_001)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.pendingUndo).isNull()
    }

    @Test fun insightApplyNullSuggestionRefusedWithoutWrite() = runTest {
        val repo = FakeAnalyticsRepository()
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, analytics = repo)
        dispatcher.scheduler.advanceUntilIdle()
        val zulu = (viewModel.uiState.value.reorderSuggestions as DashboardSectionState.Ready)
            .value.top.first { it.itemId == "item-z" }
        assertThat(zulu.suggestedReorderPointMilli).isNull()

        assertThat(viewModel.onApplyReorder(zulu)).isFalse()
        assertThat(repo.applyCalls).isEmpty()
        assertThat(viewModel.uiState.value.pendingUndo).isNull()
    }

    @Test fun insightMovementsFailureErrorsBothSectionsAndRefreshRecovers() {
        val repo = FakeAnalyticsRepository().apply { movementsFails = true }
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, analytics = repo)
        dispatcher.scheduler.advanceUntilIdle()

        var state = viewModel.uiState.value
        assertThat(state.reorderSuggestions).isEqualTo(DashboardSectionState.Error)
        assertThat(state.anomalies).isEqualTo(DashboardSectionState.Error)

        repo.movementsFails = false
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        state = viewModel.uiState.value
        assertThat((state.reorderSuggestions as DashboardSectionState.Ready).value.totalVisible)
            .isEqualTo(9)
        assertThat((state.anomalies as DashboardSectionState.Ready).value.count).isEqualTo(4)
    }

    @Test fun insightSectionsReadyEmptyWhenNothingVisible() {
        val repo = FakeAnalyticsRepository().apply {
            itemsFactory = { flowOf(emptyList()) }
            suppliersState.value = emptyList()
            fullMovements = emptyList()
        }
        val viewModel = newViewModel(clockMillis = INSIGHT_NOW, analytics = repo)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        val reorder = (state.reorderSuggestions as DashboardSectionState.Ready).value
        assertThat(reorder.totalVisible).isEqualTo(0)
        assertThat(reorder.top).isEmpty()
        val anomalies = (state.anomalies as DashboardSectionState.Ready).value
        assertThat(anomalies.count).isEqualTo(0)
        assertThat(anomalies.top).isEmpty()
    }

    private companion object {
        val FIXTURE_STOCK_ROWS = listOf(
            StockSummaryRow(stockMilli = 50_000, reorderMilli = 10_000, isStockTracked = true),
            StockSummaryRow(stockMilli = 5_000, reorderMilli = 10_000, isStockTracked = true),
            StockSummaryRow(stockMilli = 0, reorderMilli = 10_000, isStockTracked = true),
        )
        val FIXTURE_NEEDS = NeedsAttentionData(
            outItems = listOf(
                NeedsAttentionItem(
                    id = "item-out", name = "Out Item", sku = "SKU-OUT",
                    stockMilli = 0, reorderMilli = 10_000, supplierId = "supplier-1",
                ),
            ),
            lowItems = listOf(
                NeedsAttentionItem(
                    id = "item-low", name = "Low Item", sku = "SKU-LOW",
                    stockMilli = 5_000, reorderMilli = 10_000, supplierId = null,
                ),
            ),
        )
        val FIXTURE_RECENT = listOf(
            RecentMovement(
                itemId = "item-1", itemName = "Widget", itemUnit = "Nos", typeWire = "purchase",
                quantityMilli = 5_000, performedBy = null, createdAtMillis = 1_700_000_000_000L,
            ),
        )
        val FIXTURE_QUICK_ADD = QuickAddData(
            shownPresets = listOf(
                QuickAddPresetOption(key = "television", isCustom = false),
                QuickAddPresetOption(key = "custom_my", isCustom = true),
                QuickAddPresetOption(key = "mystery_key", isCustom = true),
            ),
            enabledTotal = 3,
        )
        // Insight fixture (hand-computed, NOW = Mon 2026-12-14 12:00 local,
        // T9 consumption pattern): each consumption item ships 90_000 milli
        // once, 10d ago -> avg exactly 1 unit/day, suggested point (lead 7)
        // 44_440 milli, suggested qty 37_000 milli.
        // - V1..V8 active, stock 2..9 units, reorder 0, sup-1: stockout
        //   2..9d, all dashboard-visible via delta and stockout.
        // - Xray: stock 40u, reorder 44_440 (== suggested), 40d -> hidden.
        // - Yankee: sup-2 (null lead -> null suggestion), 40d -> hidden.
        // - Zulu: sup-2 null suggestion, stock 5u -> 5d visible (stockout).
        // Visible reorder: 9 (V1..V8 + Zulu), engine order V1,V2,V3,V4,Zulu,
        // V5,V6,V7,V8; top-6 cuts after V5.
        // - Spike Item (archived): 10x 1u received 29..20d ago, then 100u
        //   shipped spikes 10/7/4/3d ago -> 3 critical + 1 warning alerts,
        //   all inside the dashboard 30d window; top-3 = 4d,7d,10d spikes.
        // - Old Spike (archived): 5 priors 60..40d ago + 100u spike 35d ago
        //   -> alert exists at 90d but outside the dashboard 30d window.
        val INSIGHT_NOW: Long = LocalDateTime.of(2026, 12, 14, 12, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        val INSIGHT_SUPPLIERS = listOf(
            insightSupplier("sup-1", 7),
            insightSupplier("sup-2", null),
        )

        val INSIGHT_ITEMS = listOf(
            insightItem("item-v1", "Item V1", "active", 2_000, 0, "sup-1"),
            insightItem("item-v2", "Item V2", "active", 3_000, 0, "sup-1"),
            insightItem("item-v3", "Item V3", "active", 4_000, 0, "sup-1"),
            insightItem("item-v4", "Item V4", "active", 5_000, 0, "sup-1"),
            insightItem("item-v5", "Item V5", "active", 6_000, 0, "sup-1"),
            insightItem("item-v6", "Item V6", "active", 7_000, 0, "sup-1"),
            insightItem("item-v7", "Item V7", "active", 8_000, 0, "sup-1"),
            insightItem("item-v8", "Item V8", "active", 9_000, 0, "sup-1"),
            insightItem("item-x", "Item Xray", "active", 40_000, 44_440, "sup-1"),
            insightItem("item-y", "Item Yankee", "active", 40_000, 10_000, "sup-2"),
            insightItem("item-z", "Item Zulu", "active", 5_000, 10_000, "sup-2"),
            insightItem("item-spike", "Spike Item", "archived", 500_000, 0, "sup-1"),
            insightItem("item-old", "Old Spike", "archived", 500_000, 0, "sup-1"),
        )

        val INSIGHT_PREV: Map<String, Long> =
            INSIGHT_ITEMS.associate { it.id to it.reorderPointMilli }

        val INSIGHT_MOVEMENTS: List<ReorderMovementInput> = buildList {
            fun consumption(itemId: String, prefix: String) {
                add(insightMovement("$prefix-rec", itemId, AnalyticsMovementKind.RECEIVED, 1_000, 10, hour = 9))
                add(insightMovement("$prefix-ship", itemId, AnalyticsMovementKind.SHIPPED, -90_000, 10))
            }
            consumption("item-v1", "v1")
            consumption("item-v2", "v2")
            consumption("item-v3", "v3")
            consumption("item-v4", "v4")
            consumption("item-v5", "v5")
            consumption("item-v6", "v6")
            consumption("item-v7", "v7")
            consumption("item-v8", "v8")
            consumption("item-x", "x")
            consumption("item-y", "y")
            consumption("item-z", "z")
            // Spike Item priors 29..20d ago, weekday spikes 10/7/4/3d ago.
            for (daysAgo in 29 downTo 20) {
                add(insightMovement("s-p$daysAgo", "item-spike", AnalyticsMovementKind.RECEIVED, 1_000, daysAgo.toLong()))
            }
            add(insightMovement("s-sp1", "item-spike", AnalyticsMovementKind.SHIPPED, -100_000, 10))
            add(insightMovement("s-sp2", "item-spike", AnalyticsMovementKind.SHIPPED, -100_000, 7))
            add(insightMovement("s-sp3", "item-spike", AnalyticsMovementKind.SHIPPED, -100_000, 4))
            add(insightMovement("s-sp4", "item-spike", AnalyticsMovementKind.SHIPPED, -100_000, 3))
            // Old Spike: priors 60..40d ago + spike 35d ago (outside 30d).
            for (daysAgo in listOf(60L, 55L, 50L, 45L, 40L)) {
                add(insightMovement("o-p$daysAgo", "item-old", AnalyticsMovementKind.RECEIVED, 1_000, daysAgo))
            }
            add(insightMovement("o-sp1", "item-old", AnalyticsMovementKind.SHIPPED, -100_000, 35))
        }

        fun insightItem(
            id: String, name: String, status: String,
            stockMilli: Long, reorderMilli: Long, supplierId: String?,
        ) = AnalyticsItemLite(
            id = id, name = name, sku = "SKU-$id", status = status, categoryId = null,
            supplierId = supplierId, currentStockMilli = stockMilli,
            reorderPointMilli = reorderMilli, costPricePaise = 1_000,
        )

        fun insightSupplier(id: String, leadTimeDays: Int?) = SupplierListItem(
            partyId = id, name = "Supplier $id", contactPerson = null, email = null,
            phone = null, address = null, city = null, state = null, stateCode = null,
            gstin = null, paymentTerms = null, leadTimeDays = leadTimeDays,
            minOrderQtyMilli = null, notes = null, isActive = true, itemCount = 0,
        )

        fun insightMovement(
            id: String, itemId: String, kind: AnalyticsMovementKind,
            quantityMilli: Long, daysAgo: Long, hour: Int = 12,
        ) = ReorderMovementInput(
            id = id, itemId = itemId, kind = kind, quantityMilli = quantityMilli,
            createdAtMillis = LocalDateTime.of(2026, 12, 14, hour, 0)
                .minusDays(daysAgo)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        )

        fun analysisStatic(
            itemId: String, currentMilli: Long, suggestedMilli: Long?, stockoutDays: Int?,
        ) = ReorderAnalysis(
            itemId = itemId, itemName = itemId, sku = "SKU-$itemId",
            currentStockMilli = 0, currentReorderPointMilli = currentMilli,
            suggestedReorderPointMilli = suggestedMilli,
            suggestedReorderQuantityMilli = suggestedMilli?.let { 37_000L },
            avgDailyConsumptionMilli = 1_000.0, daysUntilStockout = stockoutDays,
            confidence = ConfidenceLevel.HIGH, leadTimeDays = 7,
        )
        val FIXTURE_DEFINITIONS = listOf(
            presetDefinition(key = "television", label = "Television"),
            presetDefinition(key = "radio", label = "Radio"),
        )

        fun presetDefinition(key: String, label: String): PresetDefinition = PresetDefinition(
            key = key, label = label, displayNoun = label, shopType = "electronics",
            group = "home_appliances", categorySlug = key, aliases = emptyList(), keywords = emptyList(),
            fields = emptyList(), hasBrand = true, hasModelNo = false, modelNoRequired = false,
            defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = emptyList(),
        )
    }
}
