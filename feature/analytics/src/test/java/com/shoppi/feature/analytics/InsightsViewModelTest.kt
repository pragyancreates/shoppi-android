package com.shoppi.feature.analytics

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.analytics.AnalyticsCategoryRow
import com.shoppi.data.analytics.AnalyticsRepository
import com.shoppi.data.analytics.ReorderApplyResult
import com.shoppi.data.clock.Clock
import com.shoppi.data.party.SupplierListItem
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.AnomalySeverity
import com.shoppi.model.analytics.AnomalyType
import com.shoppi.model.analytics.ForecastSummaryMetrics
import com.shoppi.model.analytics.InsightDismissKind
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.analytics.reorderDismissKey
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.stock.AnalyticsMovementKind
import com.shoppi.data.analytics.DismissedInsightsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * InsightsViewModel pins (M19 Task 9): engine-fed analyses over the
 * full movement history, web urgency/confidence/delta filtering,
 * forecast summary over ALL analyses, point-only apply + 5s Undo
 * with web toast copies, and dismissal persistence incl. the
 * pre-scope in-memory merge (web `useDismissedInsights` semantics).
 *
 * Hand-computed fixture (NOW = Mon 2026-12-14 12:00 local): every
 * consumption item ships 90_000 milli once, 10d ago -> avg exactly
 * 1 unit/day, suggested point (lead 7) 44_440 milli, suggested qty
 * 37_000 milli (sd = sqrt(89_000_000) milli, population).
 * - Alpha    stock 7  -> 7d moderate, HIGH conf (oldest 70d), reorder 0
 * - Bravo    stock 6  -> 6d critical, MEDIUM (40d), reorder 40_000
 * - Charlie  stock 15 -> 15d low, LOW (10d), reorder 44_000
 * - Delta    stock 20 -> null (no outbound; adj. only), HIGH (80d),
 *                        suggested 0 qty 1_000, reorder 5_000
 * - Echo     stock 5  -> 5d critical, LOW, null lead -> null suggestion
 * - Golf     stock 14 -> 14d moderate, LOW, reorder 20_000
 * - Hotel    ARCHIVED with a critical quantity spike (excluded from
 *            analyses/picker; present in anomalies)
 * Delta: 4 adjustments in the last 7d -> warning frequent-adjustments.
 * Forecast summary over all 6 analyses: at-risk 5, avg supply 47/5=9,
 * units 37_000*4 + 1_000 = 149_000, attention 3 (Alpha, Delta, Golf).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InsightsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { kotlinx.coroutines.Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class FakeClock(private val millis: Long) : Clock {
        override fun nowMillis(): Long = millis
    }

    private class FakeAnalyticsRepository : AnalyticsRepository {
        var itemsFactory: (String) -> Flow<List<AnalyticsItemLite>> = { flowOf(FIXTURE_ITEMS) }
        val suppliersState = MutableStateFlow(FIXTURE_SUPPLIERS)
        val movementsState = MutableStateFlow(FIXTURE_MOVEMENTS)
        val movementsSinceCalls = mutableListOf<Long>()
        var movementsFails = false
        var fullMovements: List<ReorderMovementInput>
            get() = movementsState.value
            set(value) { movementsState.value = value }
        var applyHandler: suspend (itemId: String, pointMilli: Long) -> ReorderApplyResult =
            { itemId, _ -> ReorderApplyResult.Applied(PREV_POINT[itemId] ?: 0L) }
        val applyCalls = mutableListOf<String>()
        var allMovementsCalls = 0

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
            allMovementsCalls++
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

    private fun newViewModel(
        repo: FakeAnalyticsRepository = FakeAnalyticsRepository(),
        store: FakeDismissedStore = FakeDismissedStore(),
        actorUserId: String? = "user-1",
    ): InsightsViewModel {
        val vm = InsightsViewModel(
            repository = repo,
            dismissedStore = store,
            clock = FakeClock(NOW),
            computationDispatcher = dispatcher,
        )
        vm.updateCompany(COMPANY, actorUserId)
        vm.updateRole(Role.ADMIN)
        dispatcher.scheduler.advanceUntilIdle()
        return vm
    }

    private fun analysis(vm: InsightsViewModel, itemId: String): ReorderAnalysis =
        vm.uiState.value.analyses.first { it.itemId == itemId }

    @Test fun initialStateIsPendingWithNoFabricatedSummary() {
        val vm = InsightsViewModel(
            repository = FakeAnalyticsRepository(),
            dismissedStore = FakeDismissedStore(),
            clock = FakeClock(NOW),
        )
        val state = vm.uiState.value
        assertThat(state.canViewAnalytics).isFalse()
        assertThat(state.isLoading).isTrue()
        assertThat(state.forecastSummary).isNull()
        assertThat(state.analyses).isEmpty()
        assertThat(state.anomalies).isEmpty()
        assertThat(state.selectedForecastItemId).isNull()
        assertThat(state.applyInFlight).isFalse()
        assertThat(state.pendingUndo).isNull()
    }

    @Test fun loadsAnalysesInStockoutOrderWithHandComputedSummary() {
        val vm = newViewModel()
        val state = vm.uiState.value
        assertThat(state.canViewAnalytics).isTrue()
        assertThat(state.hasError).isFalse()
        // Engine default: daysUntilStockout asc, nulls last (stable).
        assertThat(state.analyses.map { it.itemId }).containsExactly(
            "item-e", "item-b", "item-a", "item-g", "item-c", "item-d",
        ).inOrder()
        assertThat(state.forecastSummary).isEqualTo(
            ForecastSummaryMetrics(
                atRiskCount = 5,
                avgDaysOfSupply = 9,
                suggestedReorderUnitsMilli = 149_000,
                needsAttentionCount = 3,
            ),
        )
        // Archived Hotel is in neither analyses nor the picker.
        assertThat(state.activeItems.map { it.name }).containsExactly(
            "Alpha", "Bravo", "Charlie", "Delta", "Echo", "Golf",
        ).inOrder()
        assertThat(state.allAnomalies.map { it.type }).containsExactly(
            AnomalyType.QUANTITY_SPIKE, AnomalyType.FREQUENT_ADJUSTMENTS,
        ).inOrder()
    }

    @Test fun urgencyBucketsPinBoundaries() {
        val vm = newViewModel()
        vm.setUrgencyFilter(UrgencyFilter.CRITICAL)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses.map { it.itemId })
            .containsExactly("item-e", "item-b").inOrder()
        vm.setUrgencyFilter(UrgencyFilter.MODERATE)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses.map { it.itemId })
            .containsExactly("item-a", "item-g").inOrder()
        vm.setUrgencyFilter(UrgencyFilter.LOW)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses.map { it.itemId })
            .containsExactly("item-c", "item-d").inOrder()
        vm.setUrgencyFilter(UrgencyFilter.ALL)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses).hasSize(6)
    }

    @Test fun confidenceFilterPins() {
        val vm = newViewModel()
        vm.setConfidenceFilter(ConfidenceFilter.HIGH)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses.map { it.itemId })
            .containsExactly("item-a", "item-d").inOrder()
        vm.setConfidenceFilter(ConfidenceFilter.MEDIUM)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses.map { it.itemId })
            .containsExactly("item-b").inOrder()
        vm.setConfidenceFilter(ConfidenceFilter.LOW)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses.map { it.itemId })
            .containsExactly("item-e", "item-g", "item-c").inOrder()
    }

    @Test fun deltaSortDescendingPins() {
        val vm = newViewModel()
        vm.setSortBy(InsightsSort.DELTA)
        dispatcher.scheduler.advanceUntilIdle()
        // |suggested-current|: a 44440, g 24446, d 5000, b 4446, c 446, e 0.
        assertThat(vm.uiState.value.analyses.map { it.itemId }).containsExactly(
            "item-a", "item-g", "item-d", "item-b", "item-c", "item-e",
        ).inOrder()
        vm.setSortBy(InsightsSort.STOCKOUT)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses.map { it.itemId }).containsExactly(
            "item-e", "item-b", "item-a", "item-g", "item-c", "item-d",
        ).inOrder()
    }

    @Test fun emptyFilteredResultKeepsFullSummary() {
        val vm = newViewModel()
        vm.setUrgencyFilter(UrgencyFilter.CRITICAL)
        vm.setConfidenceFilter(ConfidenceFilter.HIGH)
        dispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.analyses).isEmpty()
        assertThat(state.forecastSummary?.atRiskCount).isEqualTo(5)
    }

    @Test fun demandPickerDefaultsToFirstActiveAndSelectionRecomputes() {
        val vm = newViewModel()
        var state = vm.uiState.value
        assertThat(state.selectedForecastItemId).isEqualTo("item-a")
        assertThat(state.demandSeries?.stockoutDay).isEqualTo(7)
        assertThat(state.demandSeries?.avgDailyMilli).isEqualTo(1_000.0)

        vm.selectForecastItem("item-c")
        dispatcher.scheduler.advanceUntilIdle()
        state = vm.uiState.value
        assertThat(state.selectedForecastItemId).isEqualTo("item-c")
        assertThat(state.demandSeries?.stockoutDay).isEqualTo(15)
    }

    @Test fun anomalySeverityAndTypeFiltersPin() {
        val vm = newViewModel()
        vm.setAnomalySeverityFilter(AnomalySeverityFilter.CRITICAL)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.anomalies.map { it.type })
            .containsExactly(AnomalyType.QUANTITY_SPIKE)
        vm.setAnomalySeverityFilter(AnomalySeverityFilter.WARNING)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.anomalies.map { it.type })
            .containsExactly(AnomalyType.FREQUENT_ADJUSTMENTS)
        vm.setAnomalySeverityFilter(AnomalySeverityFilter.ALL)
        vm.setAnomalyTypeFilter(AnomalyTypeFilter.FREQUENT_ADJUSTMENTS)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.anomalies.map { it.itemId })
            .containsExactly("item-d")
        vm.setAnomalyTypeFilter(AnomalyTypeFilter.ALL)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.anomalies).hasSize(2)
        assertThat(vm.uiState.value.anomalies.first().severity)
            .isEqualTo(AnomalySeverity.CRITICAL)
    }

    @Test fun dismissHidesBothListsAndShowDismissedRestores() {
        val store = FakeDismissedStore()
        val vm = newViewModel(store = store)
        val bravo = analysis(vm, "item-b")
        val freq = vm.uiState.value.anomalies.first { it.itemId == "item-d" }

        vm.onDismissReorder(bravo)
        dispatcher.scheduler.runCurrent()
        vm.onDismissAnomaly(freq)
        dispatcher.scheduler.runCurrent()

        var state = vm.uiState.value
        assertThat(state.analyses.map { it.itemId }).doesNotContain("item-b")
        assertThat(state.anomalies.map { it.itemId }).doesNotContain("item-d")
        assertThat(state.dismissedReorderKeys).contains(reorderDismissKey(bravo))
        // Summary still covers ALL analyses (dismissed included).
        assertThat(state.forecastSummary?.atRiskCount).isEqualTo(5)

        vm.setShowDismissed(true)
        dispatcher.scheduler.advanceUntilIdle()
        state = vm.uiState.value
        assertThat(state.analyses.map { it.itemId }).contains("item-b")
        assertThat(state.anomalies.map { it.itemId }).contains("item-d")
    }

    @Test fun scopedDismissWritesMilliKeyToStore() {
        val store = FakeDismissedStore()
        val vm = newViewModel(store = store)
        val golf = analysis(vm, "item-g")
        assertThat(golf.suggestedReorderPointMilli).isEqualTo(44_440L)
        assertThat(golf.suggestedReorderQuantityMilli).isEqualTo(37_000L)

        vm.onDismissReorder(golf)
        dispatcher.scheduler.runCurrent()

        assertThat(store.saves).containsExactly(
            Triple("user-1", COMPANY, InsightDismissKind.REORDER),
        )
        assertThat(store.savedKeys.single()).contains("item-g:44440:37000")
    }

    @Test fun actorLateMergePersistsPreScopeDismissal() {
        val store = FakeDismissedStore()
        store.stored[Triple("user-1", COMPANY, InsightDismissKind.REORDER)] =
            setOf("pre-existing-key")
        val vm = newViewModel(store = store, actorUserId = null)
        val bravo = vm.uiState.value.analyses.first { it.itemId == "item-b" }

        vm.onDismissReorder(bravo)
        dispatcher.scheduler.runCurrent()
        // No scope yet: nothing persisted, choice applies in memory.
        assertThat(store.saves).isEmpty()
        assertThat(vm.uiState.value.analyses.map { it.itemId }).doesNotContain("item-b")

        vm.updateCompany(COMPANY, "user-1")
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(store.saves).containsExactly(
            Triple("user-1", COMPANY, InsightDismissKind.REORDER),
        )
        assertThat(store.savedKeys.single()).containsExactly(
            "pre-existing-key", reorderDismissKey(bravo),
        )
        assertThat(vm.uiState.value.dismissedReorderKeys).containsExactly(
            "pre-existing-key", reorderDismissKey(bravo),
        )
        assertThat(vm.uiState.value.analyses.map { it.itemId }).doesNotContain("item-b")
    }

    @Test fun actorReResolutionMergesDismissalMadeWhileUnresolved() {
        val store = FakeDismissedStore()
        val vm = newViewModel(store = store)
        val bravo = analysis(vm, "item-b")

        // Scoped dismissal persists immediately.
        vm.onDismissReorder(bravo)
        dispatcher.scheduler.runCurrent()
        assertThat(store.saves).containsExactly(
            Triple("user-1", COMPANY, InsightDismissKind.REORDER),
        )
        assertThat(store.savedKeys.single()).containsExactly(reorderDismissKey(bravo))

        // Actor un-resolves, then a dismissal is made with no scope:
        // held in memory only, nothing new persisted yet.
        vm.updateCompany(COMPANY, null)
        val alpha = analysis(vm, "item-a")
        vm.onDismissReorder(alpha)
        dispatcher.scheduler.runCurrent()
        assertThat(store.saves).hasSize(1)
        assertThat(vm.uiState.value.analyses.map { it.itemId }).doesNotContain("item-a")

        // Re-resolution re-arms the merge: the union (scoped bravo +
        // pre-scope alpha) is persisted and both stay dismissed.
        vm.updateCompany(COMPANY, "user-1")
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(store.savedKeys.last()).containsExactly(
            reorderDismissKey(bravo), reorderDismissKey(alpha),
        )
        assertThat(vm.uiState.value.dismissedReorderKeys).containsExactly(
            reorderDismissKey(bravo), reorderDismissKey(alpha),
        )
        assertThat(vm.uiState.value.analyses.map { it.itemId })
            .doesNotContain("item-a")
        assertThat(vm.uiState.value.analyses.map { it.itemId })
            .doesNotContain("item-b")
    }

    @Test fun reloadDismissalsPicksUpDismissalsMadeOnOtherSurface() {
        val store = FakeDismissedStore()
        val retained = newViewModel(store = store)
        // A second retained VM (the Dashboard surface) dismisses
        // Bravo + Delta's frequent-adjustments anomaly and persists.
        val other = newViewModel(store = store)
        val bravoThere = analysis(other, "item-b")
        other.onDismissReorder(bravoThere)
        dispatcher.scheduler.runCurrent()
        val freqThere = other.uiState.value.anomalies.first { it.itemId == "item-d" }
        other.onDismissAnomaly(freqThere)
        dispatcher.scheduler.runCurrent()
        // The retained VM still caches its own sets: stale until reload.
        assertThat(retained.uiState.value.analyses.map { it.itemId }).contains("item-b")

        retained.reloadDismissals()
        dispatcher.scheduler.advanceUntilIdle()

        val state = retained.uiState.value
        assertThat(state.analyses.map { it.itemId }).doesNotContain("item-b")
        assertThat(state.anomalies.map { it.itemId }).doesNotContain("item-d")
        assertThat(state.dismissedReorderKeys).contains(reorderDismissKey(bravoThere))
    }

    @Test fun reloadDismissalsIsNoOpWhileUnresolvedAndPendingStillMerges() {
        val store = FakeDismissedStore()
        val vm = newViewModel(store = store, actorUserId = null)
        val bravo = vm.uiState.value.analyses.first { it.itemId == "item-b" }
        vm.onDismissReorder(bravo)
        dispatcher.scheduler.runCurrent()
        assertThat(store.saves).isEmpty()

        // Unresolved reload must not drop the pending dismissal or persist.
        vm.reloadDismissals()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(store.saves).isEmpty()
        assertThat(vm.uiState.value.analyses.map { it.itemId }).doesNotContain("item-b")

        // Scope resolution still merges+persist the pending key (T9).
        vm.updateCompany(COMPANY, "user-1")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(store.savedKeys.last()).containsExactly(reorderDismissKey(bravo))
    }

    @Test fun movementFlowEmissionRecomputesAnalysesWithoutRecreation() {
        val repo = FakeAnalyticsRepository()
        val vm = newViewModel(repo = repo)
        assertThat(analysis(vm, "item-e").daysUntilStockout).isEqualTo(5)
        assertThat(repo.movementsSinceCalls).contains(NOW - 90L * 86_400_000L)
        assertThat(repo.allMovementsCalls).isEqualTo(0)

        // A sale recorded elsewhere in the session: Echo ships another
        // 90u -> avg 1/day becomes 2/day, stockout 5d becomes 2d.
        repo.movementsState.value = FIXTURE_MOVEMENTS + movementStatic(
            "e-ship-2", "item-e", AnalyticsMovementKind.SHIPPED, -90_000, 1,
        )
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(analysis(vm, "item-e").daysUntilStockout).isEqualTo(2)
    }

    @Test fun movementFlowFailureErrorsAndRefreshRecovers() {
        val repo = FakeAnalyticsRepository().apply { movementsFails = true }
        val vm = newViewModel(repo = repo)
        var state = vm.uiState.value
        assertThat(state.isLoading).isTrue()
        assertThat(state.hasError).isTrue()
        assertThat(state.forecastSummary).isNull()

        repo.movementsFails = false
        vm.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        state = vm.uiState.value
        assertThat(state.hasError).isFalse()
        assertThat(state.forecastSummary?.atRiskCount).isEqualTo(5)
    }

    @Test fun changedSuggestionResurfacesAfterDismiss() {
        val repo = FakeAnalyticsRepository()
        val vm = newViewModel(repo = repo)
        vm.onDismissReorder(analysis(vm, "item-a"))
        dispatcher.scheduler.runCurrent()
        assertThat(vm.uiState.value.analyses.map { it.itemId }).doesNotContain("item-a")

        // Lead 7 -> 14 changes the suggested point, hence the key.
        repo.suppliersState.value = FIXTURE_SUPPLIERS.map { supplier ->
            if (supplier.partyId == "sup-1") supplier.copy(leadTimeDays = 14) else supplier
        }
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.analyses.map { it.itemId }).contains("item-a")
    }

    @Test fun applySuccessSetsUndoMessageAndRepoCall() = runTest {
        val repo = FakeAnalyticsRepository()
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }
        assertThat(alpha.suggestedReorderPointMilli).isEqualTo(44_440L)

        val ok = vm.onApply(alpha)

        assertThat(ok).isTrue()
        val state = vm.uiState.value
        assertThat(state.message?.text).isEqualTo("Reorder settings updated for Alpha")
        assertThat(state.message?.hasUndo).isTrue()
        assertThat(state.pendingUndo).isEqualTo("item-a" to 0L)
        assertThat(state.applyInFlight).isFalse()
        assertThat(repo.applyCalls).containsExactly("$COMPANY|ADMIN|item-a|44440")
    }

    @Test fun applyNullSuggestionIsRefusedWithoutWrite() = runTest {
        val repo = FakeAnalyticsRepository()
        val vm = newViewModel(repo = repo)
        val echo = vm.uiState.value.analyses.first { it.itemId == "item-e" }
        assertThat(echo.suggestedReorderPointMilli).isNull()

        assertThat(vm.onApply(echo)).isFalse()
        assertThat(repo.applyCalls).isEmpty()
        assertThat(vm.uiState.value.pendingUndo).isNull()
    }

    @Test fun applyFailureSurfacesRepoMessage() = runTest {
        val repo = FakeAnalyticsRepository()
        repo.applyHandler = { _, _ -> ReorderApplyResult.Failed("Write failed hard") }
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }

        assertThat(vm.onApply(alpha)).isFalse()
        val state = vm.uiState.value
        assertThat(state.message?.text).isEqualTo("Write failed hard")
        assertThat(state.message?.hasUndo).isFalse()
        assertThat(state.pendingUndo).isNull()
    }

    @Test fun applyFailureBlankMessageFallsBackToWebCopy() = runTest {
        val repo = FakeAnalyticsRepository()
        repo.applyHandler = { _, _ -> ReorderApplyResult.Failed("") }
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }

        assertThat(vm.onApply(alpha)).isFalse()
        assertThat(vm.uiState.value.message?.text)
            .isEqualTo("Failed to update reorder settings.")
    }

    @Test fun undoRestoresPreviousPointAndMessages() = runTest {
        val repo = FakeAnalyticsRepository()
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }
        assertThat(vm.onApply(alpha)).isTrue()

        vm.onUndo()
        dispatcher.scheduler.runCurrent()

        val state = vm.uiState.value
        assertThat(state.message?.text).isEqualTo("Reorder settings restored for Alpha")
        assertThat(state.pendingUndo).isNull()
        assertThat(repo.applyCalls).containsExactly(
            "$COMPANY|ADMIN|item-a|44440",
            "$COMPANY|ADMIN|item-a|0",
        ).inOrder()
    }

    @Test fun undoFailureBlankMessageFallsBackToWebCopy() = runTest {
        val repo = FakeAnalyticsRepository()
        var calls = 0
        repo.applyHandler = { _, _ ->
            calls++
            if (calls == 1) ReorderApplyResult.Applied(0L)
            else ReorderApplyResult.Failed("")
        }
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }
        assertThat(vm.onApply(alpha)).isTrue()

        vm.onUndo()
        dispatcher.scheduler.runCurrent()

        assertThat(vm.uiState.value.message?.text)
            .isEqualTo("Failed to undo reorder settings.")
        assertThat(vm.uiState.value.pendingUndo).isNull()
    }

    @Test fun undoExpiresAfterFiveSeconds() = runTest {
        val repo = FakeAnalyticsRepository()
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }
        assertThat(vm.onApply(alpha)).isTrue()
        assertThat(vm.uiState.value.pendingUndo).isNotNull()

        dispatcher.scheduler.advanceTimeBy(5_001)
        dispatcher.scheduler.runCurrent()
        assertThat(vm.uiState.value.pendingUndo).isNull()
    }

    // Applied-card state is keyed by (itemId, suggested point, suggested
    // qty) and hoisted into VM state so it survives recomposition but is
    // cleared by Undo and by a changed suggestion.
    @Test fun undoClearsAppliedStateAndRestoresApplyButtons() = runTest {
        val repo = FakeAnalyticsRepository()
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }
        assertThat(vm.uiState.value.appliedReorderKeys).isEmpty()

        assertThat(vm.onApply(alpha)).isTrue()
        val appliedKey = reorderApplyKey(alpha)
        assertThat(vm.uiState.value.appliedReorderKeys).contains(appliedKey)
        assertThat(vm.uiState.value.pendingUndoAppliedKey).isEqualTo(appliedKey)

        vm.onUndo()
        dispatcher.scheduler.runCurrent()

        assertThat(vm.uiState.value.appliedReorderKeys).doesNotContain(appliedKey)
        assertThat(vm.uiState.value.pendingUndoAppliedKey).isNull()
        // The current suggestion is unchanged by undo, so the card shows
        // the Apply/Dismiss buttons again with that same suggestion.
        val restored = analysis(vm, "item-a")
        assertThat(restored.suggestedReorderPointMilli)
            .isEqualTo(alpha.suggestedReorderPointMilli)
        assertThat(reorderApplyKey(restored)).isEqualTo(appliedKey)
    }

    @Test fun undoFailureKeepsAppliedState() = runTest {
        val repo = FakeAnalyticsRepository()
        var calls = 0
        repo.applyHandler = { _, _ ->
            calls++
            if (calls == 1) ReorderApplyResult.Applied(0L)
            else ReorderApplyResult.Failed("undo failed")
        }
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }
        assertThat(vm.onApply(alpha)).isTrue()
        val appliedKey = reorderApplyKey(alpha)
        assertThat(vm.uiState.value.appliedReorderKeys).contains(appliedKey)

        vm.onUndo()
        dispatcher.scheduler.runCurrent()

        // The write failed: settings are still applied, so the Updated chip
        // must remain; only the parked exact key is discarded.
        assertThat(vm.uiState.value.appliedReorderKeys).contains(appliedKey)
        assertThat(vm.uiState.value.pendingUndoAppliedKey).isNull()
        assertThat(vm.uiState.value.message?.text).isEqualTo("undo failed")
    }

    @Test fun newSuggestionResetsAppliedState() = runTest {
        val repo = FakeAnalyticsRepository()
        val vm = newViewModel(repo = repo)
        val alpha = vm.uiState.value.analyses.first { it.itemId == "item-a" }
        assertThat(vm.onApply(alpha)).isTrue()
        val oldKey = reorderApplyKey(alpha)
        assertThat(vm.uiState.value.appliedReorderKeys).contains(oldKey)

        // Lead 7 -> 14 changes the suggested point, hence the apply key;
        // the stale applied state must not dim the re-suggested card.
        repo.suppliersState.value = FIXTURE_SUPPLIERS.map { supplier ->
            if (supplier.partyId == "sup-1") supplier.copy(leadTimeDays = 14) else supplier
        }
        dispatcher.scheduler.advanceUntilIdle()

        val changed = analysis(vm, "item-a")
        assertThat(changed.suggestedReorderPointMilli)
            .isNotEqualTo(alpha.suggestedReorderPointMilli)
        assertThat(vm.uiState.value.appliedReorderKeys).doesNotContain(oldKey)
        assertThat(vm.uiState.value.appliedReorderKeys).isEmpty()
    }

    @Test fun pendingItemsKeepSummaryNullAndLoading() {
        val repo = FakeAnalyticsRepository()
        val gate = CompletableDeferred<Unit>()
        repo.itemsFactory = { flow { gate.await(); emit(FIXTURE_ITEMS) } }
        val vm = newViewModel(repo = repo)

        val state = vm.uiState.value
        assertThat(state.isLoading).isTrue()
        assertThat(state.forecastSummary).isNull()
        assertThat(state.analyses).isEmpty()
    }

    private companion object {
        const val COMPANY = "company-1"
        val NOW: Long = LocalDateTime.of(2026, 12, 14, 12, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        val FIXTURE_ITEMS = listOf(
            itemStatic("item-a", "Alpha", "A-1", "active", 7_000, 0, "sup-1"),
            itemStatic("item-b", "Bravo", "B-1", "active", 6_000, 40_000, "sup-1"),
            itemStatic("item-c", "Charlie", "C-1", "active", 15_000, 44_000, "sup-1"),
            itemStatic("item-d", "Delta", "D-1", "active", 20_000, 5_000, "sup-1"),
            itemStatic("item-e", "Echo", "E-1", "active", 5_000, 10_000, "sup-2"),
            itemStatic("item-g", "Golf", "G-1", "active", 14_000, 20_000, "sup-1"),
            itemStatic("item-f", "Hotel", "H-1", "archived", 0, 0, "sup-1"),
        )

        val PREV_POINT: Map<String, Long> =
            FIXTURE_ITEMS.associate { it.id to it.reorderPointMilli }

        val FIXTURE_SUPPLIERS = listOf(
            supplierStatic("sup-1", 7),
            supplierStatic("sup-2", null),
        )

        val FIXTURE_MOVEMENTS = listOf(
            // Alpha: shipped 90u @10d (avg 1/day), received @70d -> HIGH.
            movementStatic("a-rec", "item-a", AnalyticsMovementKind.RECEIVED, 1_000, 70),
            movementStatic("a-ship", "item-a", AnalyticsMovementKind.SHIPPED, -90_000, 10),
            // Bravo: MEDIUM (oldest 40d).
            movementStatic("b-rec", "item-b", AnalyticsMovementKind.RECEIVED, 1_000, 40),
            movementStatic("b-ship", "item-b", AnalyticsMovementKind.SHIPPED, -90_000, 10),
            // Charlie: LOW (oldest 10d).
            movementStatic("c-rec", "item-c", AnalyticsMovementKind.RECEIVED, 1_000, 10, hour = 9),
            movementStatic("c-ship", "item-c", AnalyticsMovementKind.SHIPPED, -90_000, 10),
            // Delta: received @80d + 4 positive adjustments in 7d.
            movementStatic("d-rec", "item-d", AnalyticsMovementKind.RECEIVED, 1_000, 80),
            movementStatic("d-adj-1", "item-d", AnalyticsMovementKind.ADJUSTED, 500, 6),
            movementStatic("d-adj-2", "item-d", AnalyticsMovementKind.ADJUSTED, 500, 5),
            movementStatic("d-adj-3", "item-d", AnalyticsMovementKind.ADJUSTED, 500, 4),
            movementStatic("d-adj-4", "item-d", AnalyticsMovementKind.ADJUSTED, 500, 3),
            // Echo: null-lead supplier.
            movementStatic("e-rec", "item-e", AnalyticsMovementKind.RECEIVED, 1_000, 10, hour = 9),
            movementStatic("e-ship", "item-e", AnalyticsMovementKind.SHIPPED, -90_000, 10),
            // Golf: LOW.
            movementStatic("g-rec", "item-g", AnalyticsMovementKind.RECEIVED, 1_000, 10, hour = 9),
            movementStatic("g-ship", "item-g", AnalyticsMovementKind.SHIPPED, -90_000, 10),
            // Hotel (archived): 5x 1u received, then a 20u shipped spike.
            movementStatic("f-r1", "item-f", AnalyticsMovementKind.RECEIVED, 1_000, 80),
            movementStatic("f-r2", "item-f", AnalyticsMovementKind.RECEIVED, 1_000, 70),
            movementStatic("f-r3", "item-f", AnalyticsMovementKind.RECEIVED, 1_000, 60),
            movementStatic("f-r4", "item-f", AnalyticsMovementKind.RECEIVED, 1_000, 50),
            movementStatic("f-r5", "item-f", AnalyticsMovementKind.RECEIVED, 1_000, 40),
            movementStatic("f-ship", "item-f", AnalyticsMovementKind.SHIPPED, -20_000, 5),
        )

        fun itemStatic(
            id: String, name: String, sku: String, status: String,
            stockMilli: Long, reorderMilli: Long, supplierId: String?,
        ) = AnalyticsItemLite(
            id = id, name = name, sku = sku, status = status, categoryId = null,
            supplierId = supplierId, currentStockMilli = stockMilli,
            reorderPointMilli = reorderMilli, costPricePaise = 1_000,
        )

        fun supplierStatic(id: String, leadTimeDays: Int?) = SupplierListItem(
            partyId = id, name = "Supplier $id", contactPerson = null, email = null,
            phone = null, address = null, city = null, state = null, stateCode = null,
            gstin = null, paymentTerms = null, leadTimeDays = leadTimeDays,
            minOrderQtyMilli = null, notes = null, isActive = true, itemCount = 0,
        )

        fun movementStatic(
            id: String, itemId: String, kind: AnalyticsMovementKind,
            quantityMilli: Long, daysAgo: Long, hour: Int = 12,
        ) = ReorderMovementInput(
            id = id, itemId = itemId, kind = kind, quantityMilli = quantityMilli,
            createdAtMillis = LocalDateTime.of(2026, 12, 14, hour, 0)
                .minusDays(daysAgo)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        )
    }
}
