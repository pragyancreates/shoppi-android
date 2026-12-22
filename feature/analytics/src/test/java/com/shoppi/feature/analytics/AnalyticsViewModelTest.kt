package com.shoppi.feature.analytics

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.analytics.AnalyticsCategoryRow
import com.shoppi.data.analytics.AnalyticsRepository
import com.shoppi.data.analytics.ReorderApplyResult
import com.shoppi.data.clock.Clock
import com.shoppi.data.party.SupplierListItem
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.analytics.CategoryCount
import com.shoppi.model.analytics.StockSummaryMetrics
import com.shoppi.model.analytics.StatusSlice
import com.shoppi.model.analytics.TrendBucket
import com.shoppi.model.catalog.StockStatus
import com.shoppi.model.auth.Role
import com.shoppi.model.analytics.CategoryCost
import com.shoppi.model.analytics.MonthSpend
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderReceipt
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.SupplierMetric
import com.shoppi.model.stock.AnalyticsMovementKind
import com.shoppi.model.stock.formatQuantityMilli
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * AnalyticsViewModel pins (M19 Task 6): filter application over the
 * archived-inclusive item universe, movement windowing at now-days
 * with item-set restriction, clear-keeps-days, honest pending (no
 * fabricated zeros), per-section errors with retry, and the
 * updateCompany/updateRole lifecycle seams mirroring
 * DashboardViewModel. Hand-computed fixture:
 * - item-1 cat-1/sup-1 stock 10 reorder 5 cost Rs.100 -> Rs.1000
 * - item-2 cat-1/sup-2 stock 2 reorder 5 cost Rs.250 -> Rs.500 (below)
 * - item-3 cat-2/sup-1 stock 0 reorder 1 cost Rs.50 -> Rs.0 (below)
 * - item-4 cat-2/sup-2 stock 9 reorder 3 cost Rs.20 -> Rs.180
 * Totals: value 168000 paise, SKUs 4, avg stock 5250 milli, below 2.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AnalyticsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { kotlinx.coroutines.Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class FakeClock(private val millis: Long) : Clock {
        override fun nowMillis(): Long = millis
    }

    private class FakeAnalyticsRepository : AnalyticsRepository {
        var itemsFactory: (String) -> Flow<List<AnalyticsItemLite>> =
            { flowOf(FIXTURE_ITEMS) }
        var movementsFactory: (String, Long) -> Flow<List<ReorderMovementInput>> =
            { _, _ -> flowOf(FIXTURE_MOVEMENTS) }
        var categoriesFactory: (String) -> Flow<List<AnalyticsCategoryRow>> =
            { flowOf(FIXTURE_CATEGORIES) }
        var suppliersFactory: (String) -> Flow<List<SupplierListItem>> =
            { flowOf(FIXTURE_SUPPLIERS) }
        var purchaseOrdersFactory: suspend () -> List<PurchaseOrder> = { emptyList() }
        val itemsCompanies = mutableListOf<String>()
        val movementsCalls = mutableListOf<Pair<String, Long>>()
        val categoriesCompanies = mutableListOf<String>()
        val suppliersCompanies = mutableListOf<String>()

        override fun observeAllItems(companyId: String): Flow<List<AnalyticsItemLite>> {
            itemsCompanies += companyId
            return itemsFactory(companyId)
        }

        override fun observeMovementsSince(
            companyId: String,
            sinceMillis: Long,
        ): Flow<List<ReorderMovementInput>> {
            movementsCalls += companyId to sinceMillis
            return movementsFactory(companyId, sinceMillis)
        }

        override suspend fun allMovements(companyId: String): List<ReorderMovementInput> =
            emptyList()

        override fun observeCategories(companyId: String): Flow<List<AnalyticsCategoryRow>> {
            categoriesCompanies += companyId
            return categoriesFactory(companyId)
        }

        override fun observeSuppliers(companyId: String): Flow<List<SupplierListItem>> {
            suppliersCompanies += companyId
            return suppliersFactory(companyId)
        }

        override suspend fun purchaseOrdersWithReceipts(companyId: String): List<PurchaseOrder> =
            purchaseOrdersFactory()

        override suspend fun applyReorderPoint(
            companyId: String,
            actorRole: Role,
            itemId: String,
            pointMilli: Long,
        ): ReorderApplyResult = ReorderApplyResult.Failed("unused in T6 pins")
    }

    private fun millisAt(year: Int, month: Int, day: Int, hour: Int): Long =
        LocalDateTime.of(year, month, day, hour, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun newViewModel(
        fake: FakeAnalyticsRepository = FakeAnalyticsRepository(),
        nowMillis: Long = NOW,
    ): AnalyticsViewModel = AnalyticsViewModel(
        repository = fake,
        clock = FakeClock(nowMillis),
        computationDispatcher = StandardTestDispatcher(dispatcher.scheduler),
    )

    private fun readyItems(vm: AnalyticsViewModel): List<AnalyticsItemLite> =
        (vm.uiState.value.items as AnalyticsSectionState.Ready).value

    private fun readyMovements(vm: AnalyticsViewModel): List<ReorderMovementInput> =
        (vm.uiState.value.movements as AnalyticsSectionState.Ready).value

    private fun readyByCategory(vm: AnalyticsViewModel): List<CategoryCount> =
        (vm.uiState.value.byCategory as AnalyticsSectionState.Ready).value

    private fun readyStatus(vm: AnalyticsViewModel): List<StatusSlice> =
        (vm.uiState.value.statusDistribution as AnalyticsSectionState.Ready).value

    private fun readyTrends(vm: AnalyticsViewModel): List<TrendBucket> =
        (vm.uiState.value.movementTrends as AnalyticsSectionState.Ready).value

    private fun readyTurnover(vm: AnalyticsViewModel) =
        (vm.uiState.value.turnover as AnalyticsSectionState.Ready).value

    private fun readySupplierMetrics(vm: AnalyticsViewModel): List<SupplierMetric> =
        (vm.uiState.value.supplierMetrics as AnalyticsSectionState.Ready).value

    private fun readySupplierSpend(vm: AnalyticsViewModel): List<SupplierSpendRow> =
        (vm.uiState.value.supplierSpend as AnalyticsSectionState.Ready).value

    private fun readyCostByCategory(vm: AnalyticsViewModel): List<CategoryCost> =
        (vm.uiState.value.costByCategory as AnalyticsSectionState.Ready).value

    private fun readyCostTrend(vm: AnalyticsViewModel): List<MonthSpend> =
        (vm.uiState.value.costTrend as AnalyticsSectionState.Ready).value

    private fun poLine(orderedMilli: Long, receivedMilli: Long) = PurchaseOrderLine(
        id = "line-1",
        purchaseOrderId = "po",
        itemId = "item-1",
        itemName = "Alpha Mouse",
        sku = null,
        modelNo = null,
        quantityOrderedMilli = orderedMilli,
        quantityReceivedMilli = receivedMilli,
        unitCostPaise = 1_000,
        lineTotalPaise = orderedMilli,
    )

    private fun poReceipt(amountPaise: Long, createdAtMillis: Long) = PurchaseOrderReceipt(
        id = "receipt-1",
        receiptNumber = 1,
        voucherId = null,
        voucherNo = null,
        totalAmountPaise = amountPaise,
        notes = null,
        createdAtMillis = createdAtMillis,
        lines = emptyList(),
    )

    private fun fixturePo(
        id: String,
        supplierId: String,
        supplierName: String,
        createdAtMillis: Long,
        receivedAtMillis: Long,
        expectedDeliveryDateIso: String?,
        totalCostPaise: Long,
        receipts: List<PurchaseOrderReceipt> = emptyList(),
    ): PurchaseOrder = PurchaseOrder(
        id = id,
        poNumber = "PO-$id",
        supplierId = supplierId,
        supplierName = supplierName,
        status = PurchaseOrderStatus.RECEIVED,
        expectedDeliveryDateIso = expectedDeliveryDateIso,
        notes = null,
        totalCostPaise = totalCostPaise,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = receivedAtMillis,
        receivedAtMillis = receivedAtMillis,
        cancelledAtMillis = null,
        items = listOf(poLine(1_000, 1_000)),
        receipts = receipts,
    )

    private fun dayStartMillis(date: LocalDate): Long =
        date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun initialStateIsPendingWithDefaultsAndNoZeros() {
        val vm = newViewModel()
        val state = vm.uiState.value
        assertThat(state.tab).isEqualTo(AnalyticsTab.STOCK)
        assertThat(state.filters).isEqualTo(AnalyticsFilters())
        assertThat(state.filters.categoryId).isNull()
        assertThat(state.filters.supplierId).isNull()
        assertThat(state.filters.days).isEqualTo(30)
        assertThat(state.canViewAnalytics).isFalse()
        assertThat(state.cards).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(state.items).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(state.movements).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(state.categories).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(state.suppliers).isEqualTo(AnalyticsSectionState.Loading)
    }

    @Test fun presetsAndClearItemFiltersPin() {
        assertThat(ANALYTICS_DATE_PRESETS.map { it.days to it.label }).containsExactly(
            30 to "Last 30 days",
            90 to "Last 90 days",
            365 to "This Year",
        ).inOrder()
        val filters = AnalyticsFilters(categoryId = "cat-1", supplierId = "sup-1", days = 90)
        assertThat(filters.activeItemFilterCount).isEqualTo(2)
        assertThat(filters.clearItemFilters()).isEqualTo(
            AnalyticsFilters(categoryId = null, supplierId = null, days = 90),
        )
        assertThat(AnalyticsFilters().activeItemFilterCount).isEqualTo(0)
    }

    @Test fun cardsReadyHandComputedAfterCompany() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.cards).isEqualTo(
            AnalyticsSectionState.Ready(
                StockSummaryMetrics(
                    totalValuePaise = 168_000,
                    totalSkus = 4,
                    avgStockMilli = 5_250,
                    belowReorderCount = 2,
                ),
            ),
        )
        assertThat(readyItems(vm).map { it.id })
            .containsExactly("item-1", "item-2", "item-3", "item-4").inOrder()
        assertThat(state.categories).isEqualTo(
            AnalyticsSectionState.Ready(FIXTURE_CATEGORIES),
        )
        assertThat(state.suppliers).isEqualTo(
            AnalyticsSectionState.Ready(FIXTURE_SUPPLIERS),
        )
        assertThat(fake.itemsCompanies).containsExactly(COMPANY)
        assertThat(fake.movementsCalls).containsExactly(COMPANY to (NOW - 30 * DAY_MS))
    }

    @Test fun categoryAndSupplierFiltersBothNarrowItemsAndCards() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        vm.setCategoryFilter("cat-1")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(readyItems(vm).map { it.id })
            .containsExactly("item-1", "item-2").inOrder()
        assertThat(vm.uiState.value.cards).isEqualTo(
            AnalyticsSectionState.Ready(
                StockSummaryMetrics(150_000, 2, 6_000, 1),
            ),
        )

        vm.setSupplierFilter("sup-1")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(readyItems(vm).map { it.id }).containsExactly("item-1")
        assertThat(vm.uiState.value.cards).isEqualTo(
            AnalyticsSectionState.Ready(
                StockSummaryMetrics(100_000, 1, 10_000, 0),
            ),
        )

        vm.setCategoryFilter(null)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(readyItems(vm).map { it.id })
            .containsExactly("item-1", "item-3").inOrder()
        assertThat(vm.uiState.value.cards).isEqualTo(
            AnalyticsSectionState.Ready(
                StockSummaryMetrics(100_000, 2, 5_000, 1),
            ),
        )
    }

    @Test fun movementsWindowBoundaryAndItemSetRestriction() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        // No item filter: last-30d window, boundary instant included,
        // the null-item row kept (trend counts), m4 (45d) excluded.
        assertThat(readyMovements(vm).map { it.id })
            .containsExactly("m-now", "m-boundary", "m-null").inOrder()

        vm.setCategoryFilter("cat-1")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(readyMovements(vm).map { it.id })
            .containsExactly("m-now", "m-boundary").inOrder()

        vm.setCategoryFilter(null)
        vm.setSupplierFilter("sup-1")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(readyMovements(vm).map { it.id }).containsExactly("m-now")
    }

    @Test fun dayRangeChangeRewindowsAndClearKeepsDays() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        vm.setCategoryFilter("cat-1")
        vm.setSupplierFilter("sup-2")
        vm.setDayRange(90)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.movementsCalls.last()).isEqualTo(COMPANY to (NOW - 90 * DAY_MS))
        // cat-1 + sup-2 = item-2 only; its boundary movement is in-window.
        assertThat(readyMovements(vm).map { it.id }).containsExactly("m-boundary")

        vm.clearItemFilters()
        assertThat(vm.uiState.value.filters).isEqualTo(
            AnalyticsFilters(categoryId = null, supplierId = null, days = 90),
        )
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(readyMovements(vm).map { it.id }).containsExactly(
            "m-now", "m-boundary", "m-expired", "m-45d", "m-null",
        ).inOrder()
    }

    @Test fun rapidStockFiltersClearStaleResultsAndKeepTheLatestTab() {
        val vm = newViewModel()
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        vm.setCategoryFilter("cat-1")
        assertThat(vm.uiState.value.items).isEqualTo(AnalyticsSectionState.Loading)
        vm.setCategoryFilter("cat-2")
        vm.selectTab(AnalyticsTab.SUPPLIERS)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(readyItems(vm).map { it.id }).containsExactly("item-3", "item-4").inOrder()
        assertThat(vm.uiState.value.tab).isEqualTo(AnalyticsTab.SUPPLIERS)
    }

    @Test fun pendingItemsKeepCardsLoadingWhileOtherSectionsReady() {
        val fake = FakeAnalyticsRepository()
        val gate = CompletableDeferred<Unit>()
        fake.itemsFactory = { flow { gate.await(); emit(FIXTURE_ITEMS) } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.cards).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(state.items).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(state.categories).isEqualTo(
            AnalyticsSectionState.Ready(FIXTURE_CATEGORIES),
        )
    }

    @Test fun itemsErrorIsSectionErrorAndRefreshRecovers() {
        val fake = FakeAnalyticsRepository()
        fake.itemsFactory = { flow { throw IllegalStateException("items boom") } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        var state = vm.uiState.value
        assertThat(state.items).isEqualTo(AnalyticsSectionState.Error)
        assertThat(state.cards).isEqualTo(AnalyticsSectionState.Error)
        assertThat(state.categories).isEqualTo(
            AnalyticsSectionState.Ready(FIXTURE_CATEGORIES),
        )

        fake.itemsFactory = { flowOf(FIXTURE_ITEMS) }
        vm.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        state = vm.uiState.value
        assertThat(state.items).isEqualTo(AnalyticsSectionState.Ready(FIXTURE_ITEMS))
        assertThat(state.cards).isEqualTo(
            AnalyticsSectionState.Ready(StockSummaryMetrics(168_000, 4, 5_250, 2)),
        )
    }

    @Test fun refreshAlwaysReloadsPurchaseOrdersEvenWhenHealthy() {
        // M19 final-review fix 4: the PO bulk read is one-shot, so a
        // refresh while every section is healthy must still re-read
        // POs (resume path) instead of freezing the Suppliers tab.
        val fake = FakeAnalyticsRepository()
        var poCalls = 0
        fake.purchaseOrdersFactory = {
            poCalls++
            if (poCalls == 1) emptyList() else fixturePurchaseOrders()
        }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(poCalls).isEqualTo(1)
        assertThat(readySupplierMetrics(vm)).isEmpty()
        assertThat(vm.uiState.value.hasError).isFalse()

        vm.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(poCalls).isEqualTo(2)
        assertThat(readySupplierMetrics(vm).map { it.supplierId to it.totalPOs })
            .containsExactly("sup-1" to 1, "sup-2" to 1).inOrder()
        assertThat(readySupplierSpend(vm).map { it.supplierId })
            .containsExactly("sup-1", "sup-2").inOrder()
    }

    @Test fun companySwitchDropsPendingSupplierRefresh() {
        val fake = FakeAnalyticsRepository()
        fake.purchaseOrdersFactory = { fixturePurchaseOrders() }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(readySupplierMetrics(vm)).isNotEmpty()

        val olderRefresh = CompletableDeferred<List<PurchaseOrder>>()
        fake.purchaseOrdersFactory = { olderRefresh.await() }
        vm.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        fake.purchaseOrdersFactory = { emptyList() }
        vm.updateCompany("other-company")
        assertThat(vm.uiState.value.supplierMetrics).isEqualTo(AnalyticsSectionState.Loading)
        olderRefresh.complete(fixturePurchaseOrders())
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(readySupplierMetrics(vm)).isEmpty()
        assertThat(readySupplierSpend(vm)).isEmpty()
        assertThat(readyCostTrend(vm)).isEmpty()
    }

    @Test fun categoriesErrorStaysIndependentOfCards() {
        val fake = FakeAnalyticsRepository()
        fake.categoriesFactory = { flow { throw IllegalStateException("cats boom") } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.categories).isEqualTo(AnalyticsSectionState.Error)
        assertThat(state.cards).isEqualTo(
            AnalyticsSectionState.Ready(StockSummaryMetrics(168_000, 4, 5_250, 2)),
        )
    }

    @Test fun tabSelectionAndRoleLifecycle() {
        val vm = newViewModel()
        vm.selectTab(AnalyticsTab.SUPPLIERS)
        assertThat(vm.uiState.value.tab).isEqualTo(AnalyticsTab.SUPPLIERS)
        vm.selectTab(AnalyticsTab.STOCK)
        assertThat(vm.uiState.value.tab).isEqualTo(AnalyticsTab.STOCK)

        vm.updateRole(Role.INVENTOR)
        assertThat(vm.uiState.value.canViewAnalytics).isTrue()
        vm.updateRole(Role.ADMIN)
        assertThat(vm.uiState.value.canViewAnalytics).isTrue()
    }

    @Test fun companySwitchResetsSectionsAndReloads() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.cards).isInstanceOf(AnalyticsSectionState.Ready::class.java)

        vm.updateCompany("company-2", actorUserId = "user-9")
        // Reset is synchronous: no stale-company numbers while reloading.
        assertThat(vm.uiState.value.cards).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(vm.uiState.value.items).isEqualTo(AnalyticsSectionState.Loading)

        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.itemsCompanies).containsExactly(COMPANY, "company-2").inOrder()
        assertThat(vm.uiState.value.cards).isEqualTo(
            AnalyticsSectionState.Ready(StockSummaryMetrics(168_000, 4, 5_250, 2)),
        )
    }

    // --- Task 7 section derivations (hand-computed over the T6 fixture) ---

    @Test fun stockSectionsDeriveHandComputedValues() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        // cat-1 Audio: item-1+item-2; cat-2 Video: item-3+item-4 (stable desc).
        assertThat(readyByCategory(vm)).containsExactly(
            CategoryCount(categoryId = "cat-1", name = "Audio", count = 2),
            CategoryCount(categoryId = "cat-2", name = "Video", count = 2),
        ).inOrder()
        // IN: item-1 (10>5), item-4 (9>3); LOW: item-2 (0<2<=5); OUT: item-3 (0).
        assertThat(readyStatus(vm)).containsExactly(
            StatusSlice(kind = StockStatus.IN, count = 2),
            StatusSlice(kind = StockStatus.LOW, count = 1),
            StatusSlice(kind = StockStatus.OUT, count = 1),
        ).inOrder()
        // Daily buckets at 30d: m-boundary alone on May 16; m-now + m-null on
        // Jun 15 (all RECEIVED in this fixture).
        assertThat(readyTrends(vm)).containsExactly(
            TrendBucket(
                dayKeyStartMillis = dayStartMillis(LocalDate.of(2026, 5, 16)),
                label = "May 16", received = 1, shipped = 0, adjusted = 0,
            ),
            TrendBucket(
                dayKeyStartMillis = dayStartMillis(LocalDate.of(2026, 6, 15)),
                label = "Jun 15", received = 2, shipped = 0, adjusted = 0,
            ),
        ).inOrder()
        // No SHIPPED movements: every rate 0.0, stable original order.
        val turnover = readyTurnover(vm)
        assertThat(turnover.fastest.map { it.itemId })
            .containsExactly("item-1", "item-2", "item-3", "item-4").inOrder()
        assertThat(turnover.fastest.map { it.turnoverRate }).containsExactly(0.0, 0.0, 0.0, 0.0).inOrder()
        assertThat(turnover.mostReordered.map { it.itemId to it.receivedCount }).containsExactly(
            "item-1" to 1, "item-2" to 1, "item-3" to 0, "item-4" to 0,
        ).inOrder()
    }

    @Test fun movementTrendsUseWeeklyBucketsWhenDays365() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        vm.setDayRange(365)
        dispatcher.scheduler.advanceUntilIdle()

        // Monday-start weeks (Jun 15 2026 is a Monday): m-45d Fri May 1 ->
        // week of Mon Apr 27 (1); m-boundary Sat May 16 + m-expired -> week
        // of Mon May 11 (2); m-now + m-null Mon Jun 15 (2).
        assertThat(readyTrends(vm)).containsExactly(
            TrendBucket(
                dayKeyStartMillis = dayStartMillis(LocalDate.of(2026, 4, 27)),
                label = "Apr 27", received = 1, shipped = 0, adjusted = 0,
            ),
            TrendBucket(
                dayKeyStartMillis = dayStartMillis(LocalDate.of(2026, 5, 11)),
                label = "May 11", received = 2, shipped = 0, adjusted = 0,
            ),
            TrendBucket(
                dayKeyStartMillis = dayStartMillis(LocalDate.of(2026, 6, 15)),
                label = "Jun 15", received = 2, shipped = 0, adjusted = 0,
            ),
        ).inOrder()
    }

    @Test fun turnoverRatesHandComputedWithShippedMovements() {
        val fake = FakeAnalyticsRepository()
        fake.movementsFactory = { _, _ ->
            flowOf(
                listOf(
                    ReorderMovementInput("s1", "item-1", AnalyticsMovementKind.SHIPPED, 10_000, NOW),
                    ReorderMovementInput("s2", "item-2", AnalyticsMovementKind.SHIPPED, 4_000, NOW),
                    ReorderMovementInput("r1", "item-3", AnalyticsMovementKind.RECEIVED, 1_000, NOW),
                    ReorderMovementInput("r2", "item-3", AnalyticsMovementKind.RECEIVED, 1_000, NOW),
                ),
            )
        }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        // item-1: 10000/10000 = 1.0; item-2: 4000/2000 = 2.0; others 0.
        val turnover = readyTurnover(vm)
        assertThat(turnover.fastest.map { it.itemId to it.turnoverRate }).containsExactly(
            "item-2" to 2.0, "item-1" to 1.0, "item-3" to 0.0, "item-4" to 0.0,
        ).inOrder()
        assertThat(turnover.slowest.map { it.itemId })
            .containsExactly("item-3", "item-4", "item-1", "item-2").inOrder()
        assertThat(turnover.mostReordered.map { it.itemId to it.receivedCount }).containsExactly(
            "item-3" to 2, "item-1" to 0, "item-2" to 0, "item-4" to 0,
        ).inOrder()
        assertThat(turnover.fastest.first().outboundMilli).isEqualTo(4_000L)
    }

    @Test fun chartSectionsPendingAndErrorIndependence() {
        val fresh = newViewModel()
        assertThat(fresh.uiState.value.byCategory).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(fresh.uiState.value.statusDistribution).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(fresh.uiState.value.movementTrends).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(fresh.uiState.value.turnover).isEqualTo(AnalyticsSectionState.Loading)

        // Items pending: item-derived sections stay Loading, trends (no item
        // filter active) become Ready from movements alone.
        val fake = FakeAnalyticsRepository()
        val gate = CompletableDeferred<Unit>()
        fake.itemsFactory = { flow { gate.await(); emit(FIXTURE_ITEMS) } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.byCategory).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(vm.uiState.value.statusDistribution).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(vm.uiState.value.turnover).isEqualTo(AnalyticsSectionState.Loading)
        assertThat(readyTrends(vm).map { it.label }).containsExactly("May 16", "Jun 15").inOrder()

        // Categories failing poisons only by-category.
        val fakeCats = FakeAnalyticsRepository()
        fakeCats.categoriesFactory = { flow { throw IllegalStateException("cats boom") } }
        val vmCats = newViewModel(fakeCats)
        vmCats.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vmCats.uiState.value.byCategory).isEqualTo(AnalyticsSectionState.Error)
        assertThat(readyStatus(vmCats)).hasSize(3)

        // Items failing poisons item-derived sections, trends stay Ready.
        val fakeItems = FakeAnalyticsRepository()
        fakeItems.itemsFactory = { flow { throw IllegalStateException("items boom") } }
        val vmItems = newViewModel(fakeItems)
        vmItems.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vmItems.uiState.value.byCategory).isEqualTo(AnalyticsSectionState.Error)
        assertThat(vmItems.uiState.value.statusDistribution).isEqualTo(AnalyticsSectionState.Error)
        assertThat(vmItems.uiState.value.turnover).isEqualTo(AnalyticsSectionState.Error)
        assertThat(vmItems.uiState.value.movementTrends)
            .isEqualTo(AnalyticsSectionState.Ready(readyTrends(vm)))
    }

    @Test fun categoryFilterNarrowsChartSections() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        vm.setCategoryFilter("cat-1")
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(readyByCategory(vm)).containsExactly(
            CategoryCount(categoryId = "cat-1", name = "Audio", count = 2),
        )
        assertThat(readyStatus(vm)).containsExactly(
            StatusSlice(kind = StockStatus.IN, count = 1),
            StatusSlice(kind = StockStatus.LOW, count = 1),
        ).inOrder()
        assertThat(readyTurnover(vm).fastest.map { it.itemId })
            .containsExactly("item-1", "item-2").inOrder()
        // m-null drops with the item filter (web restriction).
        assertThat(readyTrends(vm).map { it.received }).containsExactly(1, 1).inOrder()
    }

    // --- Task 8 suppliers sections + CSV export (hand-computed) ---

    private fun fixturePurchaseOrders(): List<PurchaseOrder> = listOf(
        fixturePo(
            id = "po-1",
            supplierId = "sup-1",
            supplierName = "Alpha Suppliers",
            createdAtMillis = NOW - 10 * DAY_MS,
            receivedAtMillis = NOW - 6 * DAY_MS,
            expectedDeliveryDateIso = null,
            totalCostPaise = 99_999,
            receipts = listOf(
                poReceipt(30_000, NOW - 6 * DAY_MS),
                poReceipt(12_345, NOW - 40 * DAY_MS),
            ),
        ),
        fixturePo(
            id = "po-2",
            supplierId = "sup-2",
            supplierName = "Beta Traders",
            createdAtMillis = NOW - 3 * DAY_MS,
            receivedAtMillis = NOW - 1 * DAY_MS,
            expectedDeliveryDateIso = null,
            totalCostPaise = 20_000,
        ),
    )

    @Test fun supplierSectionsDeriveFromPurchaseOrders() {
        val fake = FakeAnalyticsRepository()
        fake.purchaseOrdersFactory = { fixturePurchaseOrders() }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        val metrics = readySupplierMetrics(vm)
        assertThat(metrics.map { it.supplierId to it.totalPOs }).containsExactly(
            "sup-1" to 1, "sup-2" to 1,
        ).inOrder()
        assertThat(metrics.map { it.avgLeadTimeDays }).containsExactly(4, 2).inOrder()
        assertThat(metrics.map { it.fulfillmentAccuracyPercent }).containsExactly(100, 100).inOrder()

        // sup-1 spend = receipts 30000 + 12345 (its PO total is ignored);
        // sup-2 has no receipts, so its received PO total is the event.
        assertThat(readySupplierSpend(vm)).containsExactly(
            SupplierSpendRow("sup-1", "Alpha Suppliers", 42_345),
            SupplierSpendRow("sup-2", "Beta Traders", 20_000),
        ).inOrder()

        assertThat(readyCostTrend(vm)).containsExactly(
            MonthSpend(monthKey = "2026-05", label = "May 2026", spendPaise = 12_345, cumulativePaise = 12_345),
            MonthSpend(monthKey = "2026-06", label = "Jun 2026", spendPaise = 50_000, cumulativePaise = 62_345),
        ).inOrder()

        // Audio: 1000.00 + 500.00 rupees; Video: 180.00 rupees.
        assertThat(readyCostByCategory(vm)).containsExactly(
            CategoryCost(categoryId = "cat-1", name = "Audio", valuePaise = 150_000),
            CategoryCost(categoryId = "cat-2", name = "Video", valuePaise = 18_000),
        ).inOrder()
    }

    @Test fun stockFiltersDoNotReadPurchaseOrdersButStillUpdateCostByCategory() {
        val fake = FakeAnalyticsRepository()
        val orders = fixturePurchaseOrders()
        var orderReads = 0
        fake.purchaseOrdersFactory = {
            object : AbstractList<PurchaseOrder>() {
                override val size: Int get() = orders.size
                override fun get(index: Int): PurchaseOrder {
                    orderReads++
                    return orders[index]
                }
            }
        }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        val metricsBefore = readySupplierMetrics(vm)
        val spendBefore = readySupplierSpend(vm)
        val trendBefore = readyCostTrend(vm)
        assertThat(orderReads).isGreaterThan(0)
        orderReads = 0

        vm.setCategoryFilter("cat-1")
        vm.setSupplierFilter("sup-2")
        vm.setDayRange(365)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(orderReads).isEqualTo(0)
        assertThat(readySupplierMetrics(vm)).isEqualTo(metricsBefore)
        assertThat(readySupplierSpend(vm)).isEqualTo(spendBefore)
        assertThat(readyCostTrend(vm)).isEqualTo(trendBefore)
        // Cost by Category consumes the filtered item set (cat-1 + sup-2
        // = item-2 only: 2 x Rs.250 = Rs.500).
        assertThat(readyCostByCategory(vm)).containsExactly(
            CategoryCost(categoryId = "cat-1", name = "Audio", valuePaise = 50_000),
        )

        vm.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(orderReads).isGreaterThan(0)
        assertThat(readySupplierMetrics(vm)).isEqualTo(metricsBefore)
    }

    @Test fun exportEmptyStockTabYieldsErrorState() {
        val fake = FakeAnalyticsRepository()
        fake.itemsFactory = { flowOf(emptyList()) }
        fake.movementsFactory = { _, _ -> flowOf(emptyList()) }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        vm.onExportCsv()
        assertThat(vm.uiState.value.export).isEqualTo(
            AnalyticsExportState.Error("No data to export"),
        )
    }

    @Test fun exportStockReadyProducesContentAndFilename() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        vm.onExportCsv()
        val export = vm.uiState.value.export as AnalyticsExportState.Ready
        var launches = 0
        repeat(2) { export.submitOnce { launches++ } }
        assertThat(launches).isEqualTo(1)
        assertThat(export.fileName).isEqualTo("shoppi-analytics-2026-06-15.csv")
        assertThat(buildString { com.shoppi.model.catalog.CsvEngine.write(this, export.rows()) }).contains("Section,Name,SKU,Qty,Cost,Value,Status")
        assertThat(buildString { com.shoppi.model.catalog.CsvEngine.write(this, export.rows()) }).contains("Stock,Alpha Mouse,SKU-item-1,10,100.00,1000.00,active")
        assertThat(buildString { com.shoppi.model.catalog.CsvEngine.write(this, export.rows()) }).contains("Alpha Mouse (SKU-item-1),Received,1,REF-1")
    }

    @Test fun exportSuppliersReadyAndEmptyMetricsError() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        vm.selectTab(AnalyticsTab.SUPPLIERS)
        vm.onExportCsv()
        assertThat(vm.uiState.value.export).isEqualTo(
            AnalyticsExportState.Error("No data to export"),
        )

        fake.purchaseOrdersFactory = { fixturePurchaseOrders() }
        val vm2 = newViewModel(fake)
        vm2.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        vm2.selectTab(AnalyticsTab.SUPPLIERS)
        vm2.onExportCsv()
        val export = vm2.uiState.value.export as AnalyticsExportState.Ready
        assertThat(export.fileName).isEqualTo("shoppi-supplier-report-2026-06-15.csv")
        assertThat(buildString { com.shoppi.model.catalog.CsvEngine.write(this, export.rows()) }).contains("Supplier,Alpha Suppliers,1,4,")
        assertThat(buildString { com.shoppi.model.catalog.CsvEngine.write(this, export.rows()) }).contains("Category Cost,Audio,1500.00")
    }

    @Test fun exportWriteOutcomesDriveSuccessFailureAndCancelStates() {
        val fake = FakeAnalyticsRepository()
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        vm.onExportCsv()
        assertThat(vm.uiState.value.export).isInstanceOf(AnalyticsExportState.Ready::class.java)
        vm.onExportWriteSuccess()
        assertThat(vm.uiState.value.export).isEqualTo(AnalyticsExportState.Exported)
        vm.onExportMessageShown()
        assertThat(vm.uiState.value.export).isEqualTo(AnalyticsExportState.Idle)

        vm.onExportCsv()
        vm.onExportWriteFailure()
        assertThat(vm.uiState.value.export).isEqualTo(
            AnalyticsExportState.Error("Export failed. Please try again."),
        )
        vm.onExportMessageShown()
        assertThat(vm.uiState.value.export).isEqualTo(AnalyticsExportState.Idle)

        vm.onExportCsv()
        vm.onExportCancelled()
        assertThat(vm.uiState.value.export).isEqualTo(AnalyticsExportState.Idle)
    }

    @Test fun averageStockLevelUsesSingleModelRounding() {
        val fake = FakeAnalyticsRepository()
        fake.itemsFactory = { flowOf(listOf(
            item("s1", "One", "cat-1", "sup-1", 1_499, 0, 1_000),
            item("s2", "Two", "cat-1", "sup-1", 1_500, 0, 1_000),
            item("s3", "Three", "cat-1", "sup-1", 1_500, 0, 1_000),
        )) }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()

        val cards = (vm.uiState.value.cards as AnalyticsSectionState.Ready).value
        // Mean 4_499/3 = 1_499.667 milli -> ONE half-up round to 1_500 milli.
        assertThat(cards.avgStockMilli).isEqualTo(1_500L)
        // The display must not round that milli value a second time to whole
        // units (which would turn 1.5 into 2 and diverge from the model).
        assertThat(avgStockDisplay(cards.avgStockMilli)).isEqualTo("1.5")
        assertThat(avgStockDisplay(cards.avgStockMilli))
            .isEqualTo(formatQuantityMilli(cards.avgStockMilli))
    }

    @Test fun exportWhileLoadingDoesNotReportNoData() {
        val fake = FakeAnalyticsRepository()
        val gate = CompletableDeferred<Unit>()
        fake.itemsFactory = { flow { gate.await(); emit(FIXTURE_ITEMS) } }
        fake.movementsFactory = { _, _ -> flow { gate.await(); emit(emptyList()) } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.items).isEqualTo(AnalyticsSectionState.Loading)

        vm.onExportCsv()

        val export = vm.uiState.value.export as AnalyticsExportState.Error
        assertThat(export.message).isEqualTo("Analytics data is still loading.")
    }

    @Test fun supplierExportIncludesCostSection() {
        val fake = FakeAnalyticsRepository()
        fake.purchaseOrdersFactory = { fixturePurchaseOrders() }
        // Categories fail: the per-section cost state is Error, but the
        // supplier CSV still computes its cost section from the items
        // directly (web handleExportSupplier), using Uncategorized names.
        fake.categoriesFactory = { flow { throw IllegalStateException("cats boom") } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        vm.selectTab(AnalyticsTab.SUPPLIERS)
        vm.onExportCsv()

        val export = vm.uiState.value.export as AnalyticsExportState.Ready
        assertThat(buildString { com.shoppi.model.catalog.CsvEngine.write(this, export.rows()) }).contains("Section,Category,Cost")
        // Web falls back to "Uncategorized" when the category name is
        // unavailable, so the section still carries the item cost total.
        assertThat(buildString { com.shoppi.model.catalog.CsvEngine.write(this, export.rows()) }).contains("Category Cost,Uncategorized,1680.00")
    }

    @Test fun exportWhileStockItemsFailedReportsLoadFailureNotNoData() {
        val fake = FakeAnalyticsRepository()
        fake.itemsFactory = { flow { throw IllegalStateException("items boom") } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.items).isEqualTo(AnalyticsSectionState.Error)

        vm.onExportCsv()

        val export = vm.uiState.value.export as AnalyticsExportState.Error
        assertThat(export.message).isEqualTo(EXPORT_LOAD_FAILED_MESSAGE)
        assertThat(export.message).isNotEqualTo("No data to export")
    }

    @Test fun exportWhileStockMovementsFailedReportsLoadFailureNotNoData() {
        val fake = FakeAnalyticsRepository()
        fake.movementsFactory = { _, _ -> flow { throw IllegalStateException("movements boom") } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.movements).isEqualTo(AnalyticsSectionState.Error)

        vm.onExportCsv()

        val export = vm.uiState.value.export as AnalyticsExportState.Error
        assertThat(export.message).isEqualTo(EXPORT_LOAD_FAILED_MESSAGE)
    }

    @Test fun exportWhileSupplierMetricsFailedReportsLoadFailureNotNoData() {
        val fake = FakeAnalyticsRepository()
        fake.purchaseOrdersFactory = { throw IllegalStateException("PO boom") }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        vm.selectTab(AnalyticsTab.SUPPLIERS)
        assertThat(vm.uiState.value.supplierMetrics).isEqualTo(AnalyticsSectionState.Error)

        vm.onExportCsv()

        val export = vm.uiState.value.export as AnalyticsExportState.Error
        assertThat(export.message).isEqualTo(EXPORT_LOAD_FAILED_MESSAGE)
        assertThat(export.message).isNotEqualTo("No data to export")
    }

    @Test fun supplierExportWaitsForItemsWhenCostSectionNotReady() {
        val fake = FakeAnalyticsRepository()
        fake.purchaseOrdersFactory = { fixturePurchaseOrders() }
        val gate = CompletableDeferred<Unit>()
        fake.itemsFactory = { flow { gate.await(); emit(FIXTURE_ITEMS) } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        vm.selectTab(AnalyticsTab.SUPPLIERS)
        assertThat(vm.uiState.value.supplierMetrics)
            .isInstanceOf(AnalyticsSectionState.Ready::class.java)

        // Metrics are ready but the CSV's cost section depends on items: no
        // header-only export while that dependency is still pending.
        vm.onExportCsv()
        assertThat(vm.uiState.value.export)
            .isEqualTo(AnalyticsExportState.Error(EXPORT_LOADING_MESSAGE))

        gate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        vm.onExportCsv()
        val export = vm.uiState.value.export as AnalyticsExportState.Ready
        assertThat(buildString { com.shoppi.model.catalog.CsvEngine.write(this, export.rows()) }).contains("Category Cost,Audio,1500.00")
    }

    @Test fun supplierExportReportsLoadFailureWhenItemsFailedButMetricsReady() {
        val fake = FakeAnalyticsRepository()
        fake.purchaseOrdersFactory = { fixturePurchaseOrders() }
        fake.itemsFactory = { flow { throw IllegalStateException("items boom") } }
        val vm = newViewModel(fake)
        vm.updateCompany(COMPANY)
        dispatcher.scheduler.advanceUntilIdle()
        vm.selectTab(AnalyticsTab.SUPPLIERS)

        vm.onExportCsv()

        val export = vm.uiState.value.export as AnalyticsExportState.Error
        assertThat(export.message).isEqualTo(EXPORT_LOAD_FAILED_MESSAGE)
        assertThat(export.message).isNotEqualTo("No data to export")
    }

    companion object {
        private const val COMPANY = "company-1"
        private const val DAY_MS = 86_400_000L
        private val NOW: Long = LocalDateTime.of(2026, 6, 15, 12, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        private fun item(
            id: String,
            name: String,
            categoryId: String?,
            supplierId: String?,
            stockMilli: Long,
            reorderMilli: Long,
            costPaise: Long,
        ): AnalyticsItemLite = AnalyticsItemLite(
            id = id,
            name = name,
            sku = "SKU-$id",
            status = "active",
            categoryId = categoryId,
            supplierId = supplierId,
            currentStockMilli = stockMilli,
            reorderPointMilli = reorderMilli,
            costPricePaise = costPaise,
        )

        private val FIXTURE_ITEMS = listOf(
            item("item-1", "Alpha Mouse", "cat-1", "sup-1", 10_000, 5_000, 10_000),
            item("item-2", "Beta Keyboard", "cat-1", "sup-2", 2_000, 5_000, 25_000),
            item("item-3", "Gamma Cable", "cat-2", "sup-1", 0, 1_000, 5_000),
            item("item-4", "Delta Stand", "cat-2", "sup-2", 9_000, 3_000, 2_000),
        )

        private fun movement(
            id: String,
            itemId: String,
            createdAtMillis: Long,
            referenceNo: String? = null,
        ): ReorderMovementInput = ReorderMovementInput(
            id = id,
            itemId = itemId,
            kind = AnalyticsMovementKind.RECEIVED,
            quantityMilli = 1_000,
            createdAtMillis = createdAtMillis,
            referenceNo = referenceNo,
        )

        private val FIXTURE_MOVEMENTS = listOf(
            movement("m-now", "item-1", NOW, referenceNo = "REF-1"),
            movement("m-boundary", "item-2", NOW - 30 * DAY_MS),
            movement("m-expired", "item-1", NOW - 30 * DAY_MS - 1),
            movement("m-45d", "item-3", NOW - 45 * DAY_MS),
            movement("m-null", "", NOW),
        )

        private val FIXTURE_CATEGORIES = listOf(
            AnalyticsCategoryRow(id = "cat-1", name = "Audio"),
            AnalyticsCategoryRow(id = "cat-2", name = "Video"),
        )

        private fun supplier(id: String, name: String): SupplierListItem = SupplierListItem(
            partyId = id,
            name = name,
            contactPerson = null,
            email = null,
            phone = null,
            address = null,
            city = null,
            state = null,
            stateCode = null,
            gstin = null,
            paymentTerms = null,
            leadTimeDays = null,
            minOrderQtyMilli = null,
            notes = null,
            isActive = true,
            itemCount = 0,
        )

        private val FIXTURE_SUPPLIERS = listOf(
            supplier("sup-1", "Alpha Suppliers"),
            supplier("sup-2", "Beta Traders"),
        )
    }
}
