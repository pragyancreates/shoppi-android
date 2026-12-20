package com.shoppi.feature.purchaseorders.list

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.purchase.PurchaseOrderListItem
import com.shoppi.data.purchase.PurchaseOrderStats
import com.shoppi.model.purchase.PurchaseOrderFilters
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.purchaseOrderMatchesFilters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * PurchaseOrdersListViewModel seam tests (M16 Task 6, spec Dv9/Dv10).
 *
 * PurchaseOrderRepository is a concrete final class, so — exactly
 * like DaybookListViewModel — the ViewModel carries minimal
 * internal provider seams (pagingFlow + statsLoader lambdas) and
 * tests drive fakes through them; production delegates them to
 * the repository and the real SQL pipeline is pinned in
 * `:core:data` (PurchaseOrderReadTest). The fake stats computation
 * mirrors the repository aggregate over the pure model predicate
 * (`purchaseOrderMatchesFilters`), and the fake paging source
 * orders created-DESC / id-DESC like the DAO query.
 *
 * Pins: stats start null + loading and land as a value; a filter
 * change recreates paging and recomputes stats over the filtered
 * set; a slow stale stats result completing after a newer one is
 * dropped (generation guard); refresh republishes the same
 * filters; a stats failure surfaces as `error` without crashing
 * and the next change recovers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurchaseOrdersListViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private data class RecordedCall(
        val companyId: String,
        val filters: PurchaseOrderFilters,
    )

    private class FakePagingSource(
        private val rows: List<PurchaseOrderListItem>,
    ) : PagingSource<Int, PurchaseOrderListItem>() {
        override suspend fun load(
            params: LoadParams<Int>,
        ): LoadResult<Int, PurchaseOrderListItem> {
            val start = (params.key ?: 0).coerceIn(0, rows.size)
            val end = minOf(start + params.loadSize, rows.size)
            return LoadResult.Page(
                data = rows.subList(start, end),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
                nextKey = if (end >= rows.size) null else end,
            )
        }

        override fun getRefreshKey(
            state: PagingState<Int, PurchaseOrderListItem>,
        ): Int? = state.anchorPosition
    }

    private inner class FakePurchaseOrders {
        val rows = mutableListOf<PurchaseOrderListItem>()
        val pagingCalls = mutableListOf<RecordedCall>()
        val statsCalls = mutableListOf<RecordedCall>()

        /** When set, the NEXT stats load suspends until completed. */
        var statsGate: CompletableDeferred<Unit>? = null

        /** When true, the next stats load throws instead of returning. */
        var statsFailsNext: Boolean = false

        fun computeStats(filters: PurchaseOrderFilters): PurchaseOrderStats {
            val filtered = rows.filter {
                purchaseOrderMatchesFilters(
                    createdAtMillis = it.createdAtMillis,
                    status = it.status,
                    supplierId = it.supplierId,
                    filters = filters,
                )
            }
            return PurchaseOrderStats(
                totalCount = filtered.size,
                submittedCount = filtered.count {
                    it.status == PurchaseOrderStatus.SUBMITTED
                },
                submittedTotalPaise = filtered
                    .filter { it.status == PurchaseOrderStatus.SUBMITTED }
                    .sumOf { it.totalCostPaise },
                receivedCount = filtered.count {
                    it.status == PurchaseOrderStatus.RECEIVED
                },
                receivedTotalPaise = filtered
                    .filter { it.status == PurchaseOrderStatus.RECEIVED }
                    .sumOf { it.totalCostPaise },
                cancelledCount = filtered.count {
                    it.status == PurchaseOrderStatus.CANCELLED
                },
            )
        }

        fun newViewModel(
            companyId: String = "company-1",
        ): PurchaseOrdersListViewModel = PurchaseOrdersListViewModel(
            companyId = companyId,
            pagingFlow = { cid, filters ->
                pagingCalls += RecordedCall(cid, filters)
                val filtered = rows
                    .filter {
                        purchaseOrderMatchesFilters(
                            createdAtMillis = it.createdAtMillis,
                            status = it.status,
                            supplierId = it.supplierId,
                            filters = filters,
                        )
                    }
                    .sortedWith(
                        compareByDescending<PurchaseOrderListItem> {
                            it.createdAtMillis
                        }.thenByDescending { it.id },
                    )
                Pager(PagingConfig(pageSize = 20, initialLoadSize = 20)) {
                    FakePagingSource(filtered)
                }.flow
            },
            statsLoader = { cid, filters ->
                statsCalls += RecordedCall(cid, filters)
                statsGate?.let { gate ->
                    statsGate = null
                    gate.await()
                }
                if (statsFailsNext) {
                    statsFailsNext = false
                    throw IllegalStateException("stats boom")
                }
                computeStats(filters)
            },
        )
    }

    private fun row(
        id: String,
        status: PurchaseOrderStatus = PurchaseOrderStatus.SUBMITTED,
        supplierId: String = "supplier-1",
        totalCostPaise: Long = 10_000L,
        createdAtMillis: Long = millis(2026, 1, 15),
    ): PurchaseOrderListItem = PurchaseOrderListItem(
        id = id,
        poNumber = "PO/$id",
        supplierId = supplierId,
        supplierName = "Supplier $supplierId",
        status = status,
        expectedDeliveryDateIso = null,
        totalCostPaise = totalCostPaise,
        itemCount = 1,
        createdAtMillis = createdAtMillis,
    )

    private fun seededFake(): FakePurchaseOrders = FakePurchaseOrders().apply {
        rows += row(
            id = "1",
            status = PurchaseOrderStatus.SUBMITTED,
            totalCostPaise = 118_000L,
            createdAtMillis = millis(2026, 1, 15),
        )
        rows += row(
            id = "2",
            status = PurchaseOrderStatus.RECEIVED,
            totalCostPaise = 50_000L,
            createdAtMillis = millis(2026, 1, 14),
        )
        rows += row(
            id = "3",
            status = PurchaseOrderStatus.CANCELLED,
            supplierId = "supplier-2",
            totalCostPaise = 7_500L,
            createdAtMillis = millis(2026, 1, 13),
        )
    }

    @Test
    fun statsStartNullLoadingThenLandAsValue() {
        val fake = seededFake()
        val viewModel = fake.newViewModel()

        // The initial stats load is queued on the test dispatcher:
        // state must read null + loading until it lands (the pills
        // row shows `—` while loading, web POSummaryStats parity).
        assertThat(viewModel.uiState.value.stats).isNull()
        assertThat(viewModel.uiState.value.statsLoading).isTrue()
        assertThat(viewModel.uiState.value.filters).isEqualTo(PurchaseOrderFilters())
        assertThat(viewModel.uiState.value.error).isNull()

        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.statsLoading).isFalse()
        assertThat(viewModel.uiState.value.stats).isEqualTo(
            PurchaseOrderStats(
                totalCount = 3,
                submittedCount = 1,
                submittedTotalPaise = 118_000L,
                receivedCount = 1,
                receivedTotalPaise = 50_000L,
                cancelledCount = 1,
            ),
        )
        assertThat(fake.statsCalls).hasSize(1)
        assertThat(fake.statsCalls.single().companyId).isEqualTo("company-1")
        assertThat(fake.statsCalls.single().filters).isEqualTo(PurchaseOrderFilters())
        assertThat(fake.pagingCalls).isNotEmpty()
        assertThat(fake.pagingCalls.first().companyId).isEqualTo("company-1")
        assertThat(fake.pagingCalls.first().filters).isEqualTo(PurchaseOrderFilters())
    }

    @Test
    fun filterChangeRecreatesPagingAndRecomputesStats() {
        val fake = seededFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val pagingBefore = fake.pagingCalls.size
        val statsBefore = fake.statsCalls.size

        val submittedOnly = PurchaseOrderFilters(
            statuses = setOf(PurchaseOrderStatus.SUBMITTED),
        )
        viewModel.onFiltersChanged(submittedOnly)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.filters).isEqualTo(submittedOnly)
        assertThat(viewModel.uiState.value.statsLoading).isFalse()
        assertThat(viewModel.uiState.value.stats).isEqualTo(
            PurchaseOrderStats(
                totalCount = 1,
                submittedCount = 1,
                submittedTotalPaise = 118_000L,
                receivedCount = 0,
                receivedTotalPaise = 0L,
                cancelledCount = 0,
            ),
        )
        assertThat(fake.pagingCalls.size).isGreaterThan(pagingBefore)
        assertThat(fake.pagingCalls.last().filters).isEqualTo(submittedOnly)
        assertThat(fake.pagingCalls.last().companyId).isEqualTo("company-1")
        assertThat(fake.statsCalls.size).isGreaterThan(statsBefore)
        assertThat(fake.statsCalls.last().filters).isEqualTo(submittedOnly)
    }

    @Test
    fun supplierFilterNarrowsStatsAndCountsActiveFilters() {
        val fake = seededFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.activeFilterCount(viewModel.uiState.value)).isEqualTo(0)

        val supplierOnly = PurchaseOrderFilters(supplierId = "supplier-2")
        viewModel.onFiltersChanged(supplierOnly)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.stats?.totalCount).isEqualTo(1)
        assertThat(viewModel.uiState.value.stats?.cancelledCount).isEqualTo(1)
        assertThat(viewModel.activeFilterCount(viewModel.uiState.value)).isEqualTo(1)

        // Status set counts once however many statuses it holds;
        // supplier + each date bound add one each (model fn).
        val allKinds = PurchaseOrderFilters(
            statuses = setOf(
                PurchaseOrderStatus.SUBMITTED,
                PurchaseOrderStatus.RECEIVED,
            ),
            supplierId = "supplier-1",
            dateFromIso = "2026-01-01",
            dateToIso = "2026-01-31",
        )
        assertThat(
            viewModel.activeFilterCount(
                PurchaseOrdersListUiState(filters = allKinds),
            ),
        ).isEqualTo(4)
    }

    @Test
    fun staleStatsResultIsDroppedWhenNewerCompletesFirst() {
        val fake = seededFake()
        val gate = CompletableDeferred<Unit>()
        fake.statsGate = gate
        val viewModel = fake.newViewModel()
        // Initial load is suspended on the gate; do not advance to
        // completion — advanceUntilIdle stops at the suspension.
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.stats).isNull()
        assertThat(viewModel.uiState.value.statsLoading).isTrue()

        val submittedOnly = PurchaseOrderFilters(
            statuses = setOf(PurchaseOrderStatus.SUBMITTED),
        )
        viewModel.onFiltersChanged(submittedOnly)
        dispatcher.scheduler.advanceUntilIdle()

        // The newer load (no gate) has landed.
        val newerStats = PurchaseOrderStats(
            totalCount = 1,
            submittedCount = 1,
            submittedTotalPaise = 118_000L,
            receivedCount = 0,
            receivedTotalPaise = 0L,
            cancelledCount = 0,
        )
        assertThat(viewModel.uiState.value.stats).isEqualTo(newerStats)
        assertThat(viewModel.uiState.value.statsLoading).isFalse()

        // The slow first load now completes — its result must be
        // dropped by the generation guard, never overwriting the
        // newer stats or flipping the loading flag.
        gate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.stats).isEqualTo(newerStats)
        assertThat(viewModel.uiState.value.statsLoading).isFalse()
        assertThat(viewModel.uiState.value.filters).isEqualTo(submittedOnly)
    }

    @Test
    fun refreshRepublishesSameFiltersAndRecomputesStats() {
        val fake = seededFake()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val pagingBefore = fake.pagingCalls.size
        val statsBefore = fake.statsCalls.size

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.filters).isEqualTo(PurchaseOrderFilters())
        assertThat(viewModel.uiState.value.stats?.totalCount).isEqualTo(3)
        assertThat(fake.pagingCalls.size).isGreaterThan(pagingBefore)
        assertThat(fake.pagingCalls.last().filters).isEqualTo(PurchaseOrderFilters())
        assertThat(fake.statsCalls.size).isGreaterThan(statsBefore)
        assertThat(fake.statsCalls.last().filters).isEqualTo(PurchaseOrderFilters())
    }

    @Test
    fun statsFailureSetsErrorAndNextChangeRecovers() {
        val fake = seededFake()
        fake.statsFailsNext = true
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        // Failure is contained per load: the fixed friendly copy
        // surfaces (never the raw exception text, and never a
        // silent null-message no-error state), stats stay null,
        // loading clears, and the list state itself survives.
        assertThat(viewModel.uiState.value.stats).isNull()
        assertThat(viewModel.uiState.value.statsLoading).isFalse()
        assertThat(viewModel.uiState.value.error)
            .isEqualTo("Couldn't load purchase order summary.")

        viewModel.onFiltersChanged(
            PurchaseOrderFilters(
                statuses = setOf(PurchaseOrderStatus.RECEIVED),
            ),
        )
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.error).isNull()
        assertThat(viewModel.uiState.value.statsLoading).isFalse()
        assertThat(viewModel.uiState.value.stats?.receivedCount).isEqualTo(1)
        assertThat(viewModel.uiState.value.stats?.totalCount).isEqualTo(1)
    }

    private fun millis(year: Int, month: Int, day: Int): Long =
        LocalDateTime.of(year, month, day, 12, 0)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
}
