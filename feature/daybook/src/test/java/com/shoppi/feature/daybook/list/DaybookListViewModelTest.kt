package com.shoppi.feature.daybook.list

import androidx.lifecycle.SavedStateHandle
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.daybook.DaybookHeader
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookPreset
import com.shoppi.model.daybook.DaybookQuery
import com.shoppi.model.daybook.DaybookTypeFilter
import com.shoppi.model.daybook.daybookMatchesQuery
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

/**
 * DaybookListViewModel seam tests (M15 Task 7, spec Dv5-Dv7).
 *
 * The fake paging flow records every (companyId, query) the
 * ViewModel publishes and pages a test-local replica of the
 * repository pipeline (daybookMatchesQuery filter, voucher_date
 * DESC / id DESC order from DaybookRepository); the real pipeline
 * is pinned in :core:data. DaybookRepository is a concrete final
 * class, so — exactly like LedgerListViewModel — the ViewModel
 * carries minimal internal provider seams (pagingFlow +
 * headerFlow + allFiltered lambdas) and tests drive fakes through
 * them. `today` is pinned to 2026-01-15 via the injected provider.
 *
 * Search pin (spec Dv5 deliberate deviation): the ViewModel stores
 * the raw search text; the model `trimmedSearch` trims for
 * matching, so `"  acme "` still matches `Acme`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DaybookListViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val today: LocalDate = LocalDate.of(2026, 1, 15)

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private data class RecordedQuery(val companyId: String, val query: DaybookQuery)

    private class FakePagingSource(
        private val rows: List<DaybookEntry>,
    ) : PagingSource<Int, DaybookEntry>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, DaybookEntry> {
            val start = (params.key ?: 0).coerceIn(0, rows.size)
            val end = minOf(start + params.loadSize, rows.size)
            return LoadResult.Page(
                data = rows.subList(start, end),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
                nextKey = if (end >= rows.size) null else end,
            )
        }

        override fun getRefreshKey(state: PagingState<Int, DaybookEntry>): Int? =
            state.anchorPosition
    }

    private inner class FakeDaybook(
        initialHeader: DaybookHeader = DaybookHeader(
            debitPaise = 118_000L,
            creditPaise = 50_000L,
            filteredCount = 2,
            rangeCount = 2,
        ),
    ) {
        val rows = mutableListOf<DaybookEntry>()
        val queries = mutableListOf<RecordedQuery>()
        val sources = mutableListOf<FakePagingSource>()
        val header = MutableStateFlow(initialHeader)
        val allFilteredCalls = mutableListOf<RecordedQuery>()
        var headerFailsForBoom: Boolean = false

        fun newViewModel(
            companyId: String = "company-1",
            savedStateHandle: SavedStateHandle = SavedStateHandle(),
        ): DaybookListViewModel =
            DaybookListViewModel(
                companyId = companyId,
                savedStateHandle = savedStateHandle,
                pagingFlow = { cid, query ->
                    queries += RecordedQuery(cid, query)
                    val filtered = rows
                        .filter { daybookMatchesQuery(it, query) }
                        .sortedWith(
                            compareByDescending<DaybookEntry> { it.dateIso }
                                .thenByDescending { it.id },
                        )
                    val source = FakePagingSource(filtered)
                    sources += source
                    Pager(PagingConfig(pageSize = 50, initialLoadSize = 50)) { source }.flow
                },
                headerFlow = { _, query ->
                    if (headerFailsForBoom && query.search.contains("boom")) {
                        flow { throw IllegalStateException("header boom") }
                    } else {
                        header
                    }
                },
                allFiltered = { cid, query ->
                    allFilteredCalls += RecordedQuery(cid, query)
                    rows.filter { daybookMatchesQuery(it, query) }
                },
                todayProvider = { today },
            )
    }

    private fun entry(
        id: String,
        voucherType: String = "Sales",
        voucherNumber: String = "INV/2026/001",
        dateIso: String = "2026-01-15",
        partyName: String = "Acme Traders",
        particulars: String = "Tax Invoice sale",
        totalAmountPaise: Long = 118_000L,
        invoiceId: String? = "inv-1",
        receiptId: String? = null,
    ): DaybookEntry = DaybookEntry(
        id = id,
        companyId = "company-1",
        dateIso = dateIso,
        voucherType = voucherType,
        voucherNumber = voucherNumber,
        partyName = partyName,
        particulars = particulars,
        totalAmountPaise = totalAmountPaise,
        storedPaymentMode = null,
        source = "app",
        tallyGuid = null,
        invoiceId = invoiceId,
        receiptId = receiptId,
    )

    @Test
    fun pageSizeConstantIsWebPageSize() {
        assertThat(DAYBOOK_PAGE_SIZE).isEqualTo(50)
    }

    @Test
    fun defaultQueryIsTodayTodayAllBlank() {
        val fake = FakeDaybook()
        fake.rows += entry("v-1")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        val expected = DaybookQuery(
            fromIso = "2026-01-15",
            toIso = "2026-01-15",
            type = DaybookTypeFilter.ALL,
            search = "",
        )
        assertThat(viewModel.query.value).isEqualTo(expected)
        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.TODAY)
        assertThat(viewModel.reversedRange.value).isFalse()
        assertThat(fake.queries).isNotEmpty()
        assertThat(fake.queries.first().companyId).isEqualTo("company-1")
        assertThat(fake.queries.first().query).isEqualTo(expected)
    }

    @Test
    fun presetMonthResolvesMonthStartToToday() {
        val fake = FakeDaybook()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onPresetChange(DaybookPreset.MONTH)
        dispatcher.scheduler.advanceUntilIdle()

        val expected = DaybookQuery(fromIso = "2026-01-01", toIso = "2026-01-15")
        assertThat(viewModel.query.value).isEqualTo(expected)
        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.MONTH)
        assertThat(fake.queries.last().query).isEqualTo(expected)
    }

    @Test
    fun presetAllClearsBoundsAndCustomKeepsExistingBounds() {
        val fake = FakeDaybook()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onPresetChange(DaybookPreset.ALL)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.query.value).isEqualTo(DaybookQuery())
        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.ALL)

        viewModel.onCustomRangeChange("2026-01-05", "2026-01-10")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.CUSTOM)

        // CUSTOM via onPresetChange keeps the current custom bounds.
        viewModel.onPresetChange(DaybookPreset.CUSTOM)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.query.value.fromIso).isEqualTo("2026-01-05")
        assertThat(viewModel.query.value.toIso).isEqualTo("2026-01-10")
        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.CUSTOM)
    }

    @Test
    fun customReversedRangeSetsReversedRange() {
        val fake = FakeDaybook()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onCustomRangeChange("2026-12-31", "2026-01-01")
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.CUSTOM)
        assertThat(viewModel.query.value.fromIso).isEqualTo("2026-12-31")
        assertThat(viewModel.query.value.toIso).isEqualTo("2026-01-01")
        assertThat(viewModel.reversedRange.value).isTrue()

        viewModel.onCustomRangeChange("2026-01-01", "2026-12-31")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.reversedRange.value).isFalse()
    }

    @Test
    fun searchStoresRawTextAndModelTrimsForMatching() {
        val fake = FakeDaybook()
        fake.rows += entry("v-1", partyName = "Acme Traders")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onSearchChange("  a")
        dispatcher.scheduler.advanceTimeBy(100)
        viewModel.onSearchChange("  acme ")
        assertThat(viewModel.query.value.search).isEqualTo("  acme ")
        dispatcher.scheduler.advanceTimeBy(250)
        assertThat(fake.queries).hasSize(1)
        dispatcher.scheduler.advanceTimeBy(51)
        assertThat(fake.queries).hasSize(2)
        dispatcher.scheduler.advanceUntilIdle()

        // Raw storage (Dv5 deviation): the query keeps the spaces,
        // trimmedSearch is what matching uses.
        assertThat(viewModel.query.value.search).isEqualTo("  acme ")
        assertThat(viewModel.query.value.trimmedSearch).isEqualTo("acme")
        assertThat(fake.queries.last().query.search).isEqualTo("  acme ")
    }

    @Test
    fun typeChangePreservesPresetCustomRangeAndSearch() {
        val fake = FakeDaybook()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onCustomRangeChange("2026-01-05", "2026-01-10")
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onSearchChange("acme")
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onTypeChange(DaybookTypeFilter.SALES)
        dispatcher.scheduler.advanceUntilIdle()

        val expected = DaybookQuery(
            fromIso = "2026-01-05",
            toIso = "2026-01-10",
            type = DaybookTypeFilter.SALES,
            search = "acme",
        )
        assertThat(viewModel.query.value).isEqualTo(expected)
        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.CUSTOM)
        assertThat(fake.queries.last().query).isEqualTo(expected)
    }

    @Test
    fun headerStaysNullUntilFirstEmission() {
        val fake = FakeDaybook()
        val viewModel = DaybookListViewModel(
            companyId = "company-1",
            pagingFlow = { _, _ -> flowOf(androidx.paging.PagingData.empty()) },
            headerFlow = { _, _ -> emptyFlow() },
            allFiltered = { _, _ -> emptyList() },
            todayProvider = { today },
        )
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.header.value).isNull()
    }

    @Test
    fun headerFollowsEmissionsForCurrentQuery() {
        val fake = FakeDaybook()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.header.value).isEqualTo(
            DaybookHeader(debitPaise = 118_000L, creditPaise = 50_000L, filteredCount = 2, rangeCount = 2),
        )

        fake.header.value = DaybookHeader(
            debitPaise = 200_000L,
            creditPaise = 0L,
            filteredCount = 1,
            rangeCount = 2,
        )
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.header.value?.debitPaise).isEqualTo(200_000L)
        assertThat(viewModel.header.value?.filteredCount).isEqualTo(1)
    }

    @Test
    fun headerFailureBecomesNullNeverCrashesAndRecoversOnNextQuery() {
        val fake = FakeDaybook()
        fake.headerFailsForBoom = true
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.header.value).isNotNull()

        viewModel.onSearchChange("boom")
        dispatcher.scheduler.advanceUntilIdle()
        // Failure is contained: header drops to null, list keeps working.
        assertThat(viewModel.header.value).isNull()
        assertThat(viewModel.query.value.search).isEqualTo("boom")

        viewModel.onSearchChange("acme")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.header.value).isNotNull()
        assertThat(fake.queries.last().query.search).isEqualTo("acme")
    }

    @Test
    fun pagingFlowReceivesExactlyOneQueryPerChange() {
        val fake = FakeDaybook()
        fake.rows += entry("v-1")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.queries).hasSize(1)

        viewModel.onSearchChange("a")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.queries).hasSize(2)
        assertThat(fake.queries[1].query.search).isEqualTo("a")

        viewModel.onTypeChange(DaybookTypeFilter.RECEIPT)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.queries).hasSize(3)
        assertThat(fake.queries[2].query.type).isEqualTo(DaybookTypeFilter.RECEIPT)
        assertThat(fake.queries[2].query.search).isEqualTo("a")
    }

    @Test
    fun refreshRepublishesSameQuery() {
        val fake = FakeDaybook()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(before)
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().query).isEqualTo(viewModel.query.value)
    }

    @Test
    fun queryGenerationAdvancesOnRefreshAndEqualValueRepublish() {
        // Fix round 2 pin: the public generation signal advances
        // on EVERY publish — refresh() with an unchanged query,
        // value-changing edits, and equal-value republications
        // (re-applying the same search text) alike. The screen
        // keys its scroll reset on (query, generation), so the
        // signal must never stay flat across a publish. The initial
        // publish in init() deliberately does NOT advance the
        // generation: it is a restore, not a query change, so a
        // fresh composition (rotation/process death) must not reset
        // the list scroll. Generation starts at 0.
        val fake = FakeDaybook()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.queryGeneration.value).isEqualTo(0)

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.queryGeneration.value).isEqualTo(1)

        viewModel.onSearchChange("acme")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.queryGeneration.value).isEqualTo(2)

        // Equal-value republication: same search text again must
        // still advance the signal (the query StateFlow conflates).
        viewModel.onSearchChange("acme")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.queryGeneration.value).isEqualTo(3)
        assertThat(viewModel.query.value.search).isEqualTo("acme")
    }

    @Test
    fun processDeathRestoresDaybookRange() {
        // SavedStateHandle is the process-death holder: a replacement
        // VM must come back with the EXACT preset/from/to/type/search
        // and the same generation (so the screen does not mistake the
        // restore for a query change and reset scroll).
        val handle = SavedStateHandle(
            mapOf(
                "daybookPreset" to "CUSTOM",
                "daybookFromIso" to "2025-12-01",
                "daybookToIso" to "2025-12-31",
                "daybookType" to "SALES",
                "daybookSearch" to "acme",
                "daybookGeneration" to 4,
            ),
        )
        val fake = FakeDaybook()
        fake.rows += entry("v-1")
        val viewModel = fake.newViewModel(savedStateHandle = handle)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.CUSTOM)
        assertThat(viewModel.query.value).isEqualTo(
            DaybookQuery(
                fromIso = "2025-12-01",
                toIso = "2025-12-31",
                type = DaybookTypeFilter.SALES,
                search = "acme",
            ),
        )
        assertThat(viewModel.queryGeneration.value).isEqualTo(4)
        // The initial publish in init() re-observes the restored query
        // without bumping the screen-visible generation.
        assertThat(fake.queries).hasSize(1)
        assertThat(fake.queries.single().query).isEqualTo(viewModel.query.value)

        // Subsequent edits persist into the handle so a later death
        // restores the newest query, not the seeded one.
        viewModel.onSearchChange("beta")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(handle.get<String>("daybookSearch")).isEqualTo("beta")
        assertThat(handle.get<Int>("daybookGeneration")).isEqualTo(5)
        assertThat(viewModel.queryGeneration.value).isEqualTo(5)
    }

    @Test
    fun headerClearedOnQueryChange() {
        // A new query must NOT keep showing the previous query's
        // totals: the header flow emits null as its first value, then
        // the real header when it arrives.
        val freshHeader = DaybookHeader(
            debitPaise = 7_000L,
            creditPaise = 3_000L,
            filteredCount = 1,
            rangeCount = 1,
        )
        val viewModel = DaybookListViewModel(
            companyId = "company-1",
            pagingFlow = { _, _ -> flowOf(androidx.paging.PagingData.empty()) },
            headerFlow = { _, query ->
                if (query.search == "pending") {
                    emptyFlow()
                } else {
                    flowOf(freshHeader)
                }
            },
            allFiltered = { _, _ -> emptyList() },
            todayProvider = { today },
        )
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.header.value).isEqualTo(freshHeader)

        viewModel.onSearchChange("pending")
        dispatcher.scheduler.advanceUntilIdle()
        // Stale totals cleared; no previous-query values leak through.
        assertThat(viewModel.header.value).isNull()

        viewModel.onSearchChange("done")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.header.value).isEqualTo(freshHeader)
    }

    @Test
    fun allFilteredEntriesForwardsCurrentQuery() = runTest(dispatcher) {
        val fake = FakeDaybook()
        val sales = entry("v-sales", voucherType = "Sales")
        val receipt = entry(
            id = "v-receipt",
            voucherType = "Receipt",
            voucherNumber = "RCPT/1",
            receiptId = "rcpt-1",
            invoiceId = null,
        )
        fake.rows += listOf(sales, receipt)
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onTypeChange(DaybookTypeFilter.SALES)
        advanceUntilIdle()

        val result = viewModel.allFilteredEntries()
        assertThat(result).containsExactly(sales)
        assertThat(fake.allFilteredCalls).hasSize(1)
        assertThat(fake.allFilteredCalls.last().companyId).isEqualTo("company-1")
        assertThat(fake.allFilteredCalls.last().query).isEqualTo(viewModel.query.value)
        assertThat(fake.allFilteredCalls.last().query.type).isEqualTo(DaybookTypeFilter.SALES)
    }

    @Test
    fun blankBoundStringsAreNormalizedToOpenIntervalAndClearIndividually() {
        // Task C12 (web `setManualRange`, app.daybook.tsx:124-127): a cleared
        // date input writes `value || null` — an open (unbounded) side, NOT an
        // empty ISO literal. From and To are cleared independently; the other
        // bound keeps its value. The VM must normalize a blank string from any
        // caller to null so the C10 empty-wire encoding, the CSV "All" sentinel
        // and the model/DAO inclusive matching all agree (no off-by-one).
        val fake = FakeDaybook()
        fake.rows += listOf(
            entry("v-early", dateIso = "2025-12-31"),
            entry("v-in", dateIso = "2026-01-07"),
            entry("v-late", dateIso = "2026-02-01"),
        )
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        // Clear From only: To stays, From becomes an unbounded start.
        viewModel.onCustomRangeChange("", "2026-01-10")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.query.value.fromIso).isNull()
        assertThat(viewModel.query.value.toIso).isEqualTo("2026-01-10")
        assertThat(viewModel.preset.value).isEqualTo(DaybookPreset.CUSTOM)
        assertThat(viewModel.reversedRange.value).isFalse()
        assertThat(fake.queries.last().query.fromIso).isNull()
        assertThat(daybookMatchesQuery(fake.rows[0], viewModel.query.value)).isTrue()
        assertThat(daybookMatchesQuery(fake.rows[2], viewModel.query.value)).isFalse()

        // Clear To only: From stays, To becomes an unbounded end.
        viewModel.onCustomRangeChange("2026-01-05", "")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.query.value.fromIso).isEqualTo("2026-01-05")
        assertThat(viewModel.query.value.toIso).isNull()
        assertThat(viewModel.reversedRange.value).isFalse()
        assertThat(daybookMatchesQuery(fake.rows[0], viewModel.query.value)).isFalse()
        assertThat(daybookMatchesQuery(fake.rows[2], viewModel.query.value)).isTrue()

        // Clear both: fully open interval, matching every voucher date.
        viewModel.onCustomRangeChange("", "")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.query.value.fromIso).isNull()
        assertThat(viewModel.query.value.toIso).isNull()
        assertThat(fake.rows.all { daybookMatchesQuery(it, viewModel.query.value) }).isTrue()
    }

    @Test
    fun blankBoundsPersistAsEmptyWireAndRestoreAsOpenInterval() {
        // C10 restore encoding: a null bound is persisted as "" (Bundle-safe)
        // and restored back to null. A blank From is an unbounded start, a
        // blank To an unbounded end; a bound present on only one side is
        // never a reversed range.
        val handle = SavedStateHandle()
        val fake = FakeDaybook()
        val viewModel = fake.newViewModel(savedStateHandle = handle)
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onCustomRangeChange(null, "2026-01-10")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(handle.get<String>("daybookFromIso")).isEqualTo("")
        assertThat(handle.get<String>("daybookToIso")).isEqualTo("2026-01-10")

        val restored = fake.newViewModel(savedStateHandle = handle)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(restored.query.value.fromIso).isNull()
        assertThat(restored.query.value.toIso).isEqualTo("2026-01-10")
        assertThat(restored.reversedRange.value).isFalse()
        assertThat(daybookMatchesQuery(
            entry("v-before", dateIso = "2025-12-31"),
            restored.query.value,
        )).isTrue()
    }

    @Test
    fun customBoundsAreInclusiveAtBothBoundaries() {
        // Web `daybook-range.ts` and VoucherDao both use inclusive date-only
        // bounds (>= from, <= to). There is no instant-level half-open
        // conversion here, so a voucher ON either boundary must match — no
        // off-by-one at the edges.
        val atFrom = entry("v-from", dateIso = "2026-01-05")
        val atTo = entry("v-to", dateIso = "2026-01-10")
        val before = entry("v-before", dateIso = "2026-01-04")
        val after = entry("v-after", dateIso = "2026-01-11")
        val query = DaybookQuery(fromIso = "2026-01-05", toIso = "2026-01-10")

        assertThat(daybookMatchesQuery(atFrom, query)).isTrue()
        assertThat(daybookMatchesQuery(atTo, query)).isTrue()
        assertThat(daybookMatchesQuery(before, query)).isFalse()
        assertThat(daybookMatchesQuery(after, query)).isFalse()
    }
}
