package com.shoppi.feature.ledgers.list

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.ledger.LedgerHeaderTotals
import com.shoppi.data.ledger.LedgerListRow
import com.shoppi.model.ledger.LedgerQuery
import com.shoppi.model.ledger.LedgerTypeFilter
import com.shoppi.model.ledger.ledgerMatchesQuery
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * LedgerListViewModel seam tests (M14 Task 4, spec section 5).
 *
 * The fake paging flow records every (companyId, query) the
 * ViewModel publishes and pages a test-local replica of the
 * repository pipeline (ledgerMatchesQuery filter, name-ascending
 * sort from LedgerRepository.ledgerPagingSource); the real pipeline
 * is pinned in :core:data. LedgerRepository is a concrete final
 * class, so — exactly like ReceiptListViewModel — the ViewModel
 * carries a minimal internal provider seam (pagingFlow +
 * headerTotalsFlow lambdas) and tests drive fakes through it.
 * The header-totals fake is a MutableStateFlow the test drives
 * directly to pin Dv4 independence from the list query.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LedgerListViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private data class RecordedQuery(val companyId: String, val query: LedgerQuery)

    private class FakePagingSource(
        private val rows: List<LedgerListRow>,
    ) : PagingSource<Int, LedgerListRow>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, LedgerListRow> {
            val start = (params.key ?: 0).coerceIn(0, rows.size)
            val end = minOf(start + params.loadSize, rows.size)
            return LoadResult.Page(
                data = rows.subList(start, end),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
                nextKey = if (end >= rows.size) null else end,
            )
        }

        override fun getRefreshKey(state: PagingState<Int, LedgerListRow>): Int? =
            state.anchorPosition
    }

    private inner class FakeLedgers(
        initialTotals: LedgerHeaderTotals = LedgerHeaderTotals(
            customerCount = 2,
            totalDebtPaise = 150_000L,
            debtorCount = 1,
        ),
    ) {
        val rows = mutableListOf<LedgerListRow>()
        val queries = mutableListOf<RecordedQuery>()
        val sources = mutableListOf<FakePagingSource>()
        val headerTotals = MutableStateFlow(initialTotals)

        fun newViewModel(companyId: String = "company-1"): LedgerListViewModel =
            LedgerListViewModel(
                companyId = companyId,
                pagingFlow = { cid, query ->
                    queries += RecordedQuery(cid, query)
                    val filtered = rows
                        .filter { row ->
                            ledgerMatchesQuery(
                                query = query,
                                name = row.name,
                                phone = row.phone,
                                salesCount = row.salesCount.toInt(),
                                receiptCount = row.receiptCount.toInt(),
                                totalDebtPaise = row.totalDebtPaise,
                            )
                        }
                        .sortedWith(
                            compareBy<LedgerListRow> { it.name.lowercase(Locale.ROOT) }
                                .thenBy { it.partyId },
                        )
                    val source = FakePagingSource(filtered)
                    sources += source
                    Pager(PagingConfig(pageSize = 25, initialLoadSize = 25)) { source }.flow
                },
                headerTotalsFlow = { headerTotals },
            )
    }

    private fun row(
        id: String,
        name: String,
        phone: String? = null,
        salesCount: Long = 0L,
        salesTotalPaise: Long = 0L,
        receiptCount: Long = 0L,
        receiptTotalPaise: Long = 0L,
        totalDebtPaise: Long = 0L,
    ): LedgerListRow = LedgerListRow(
        partyId = id,
        name = name,
        phone = phone,
        salesCount = salesCount,
        salesTotalPaise = salesTotalPaise,
        receiptCount = receiptCount,
        receiptTotalPaise = receiptTotalPaise,
        totalDebtPaise = totalDebtPaise,
    )

    @Test
    fun pageSizeConstantIsWebPageSize() {
        assertThat(LEDGER_PAGE_SIZE).isEqualTo(25)
    }

    @Test
    fun initialPagingQueryUsesSessionCompanyWithDefaultQuery() {
        val fake = FakeLedgers()
        fake.rows += row("party-1", "Asha Traders")

        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries).isNotEmpty()
        assertThat(fake.queries.first().companyId).isEqualTo("company-1")
        assertThat(fake.queries.first().query).isEqualTo(LedgerQuery())
        assertThat(viewModel.query.value).isEqualTo(LedgerQuery())
    }

    @Test
    fun searchChangePreservesChipAndDebtOnly() {
        val fake = FakeLedgers()
        fake.rows += row("party-1", "Ravi Kumar", totalDebtPaise = 500L)
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onFilterChange(LedgerTypeFilter.BOTH)
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onDebtOnlyChange(true)
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onSearchChange("ravi")
        dispatcher.scheduler.advanceUntilIdle()

        val expected = LedgerQuery(
            search = "ravi",
            filter = LedgerTypeFilter.BOTH,
            debtOnly = true,
        )
        assertThat(viewModel.query.value).isEqualTo(expected)
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().query).isEqualTo(expected)
    }

    @Test
    fun chipChangePreservesSearchAndDebtOnly() {
        val fake = FakeLedgers()
        fake.rows += row("party-1", "Asha Traders", salesCount = 1L, totalDebtPaise = 500L)
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onSearchChange("asha")
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onDebtOnlyChange(true)
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onFilterChange(LedgerTypeFilter.SALES_ONLY)
        dispatcher.scheduler.advanceUntilIdle()

        val expected = LedgerQuery(
            search = "asha",
            filter = LedgerTypeFilter.SALES_ONLY,
            debtOnly = true,
        )
        assertThat(viewModel.query.value).isEqualTo(expected)
        assertThat(fake.queries.last().query).isEqualTo(expected)
    }

    @Test
    fun debtOnlyChangePreservesSearchAndChip() {
        val fake = FakeLedgers()
        fake.rows += row("party-1", "Asha Traders", receiptCount = 1L, totalDebtPaise = 500L)
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onSearchChange("asha")
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onFilterChange(LedgerTypeFilter.RECEIPT_ONLY)
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onDebtOnlyChange(true)
        dispatcher.scheduler.advanceUntilIdle()

        val expected = LedgerQuery(
            search = "asha",
            filter = LedgerTypeFilter.RECEIPT_ONLY,
            debtOnly = true,
        )
        assertThat(viewModel.query.value).isEqualTo(expected)
        assertThat(fake.queries.last().query).isEqualTo(expected)
    }

    @Test
    fun headerTotalsStateFollowsFakeFlowEmissions() {
        val fake = FakeLedgers()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.headerTotals.value).isEqualTo(
            LedgerHeaderTotals(customerCount = 2, totalDebtPaise = 150_000L, debtorCount = 1),
        )

        fake.headerTotals.value = LedgerHeaderTotals(
            customerCount = 3,
            totalDebtPaise = 275_000L,
            debtorCount = 2,
        )
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.headerTotals.value).isEqualTo(
            LedgerHeaderTotals(customerCount = 3, totalDebtPaise = 275_000L, debtorCount = 2),
        )

        // Dv4: header totals are independent of the list query — a
        // search/chip/debt-only change must not move them.
        viewModel.onSearchChange("zzzznope")
        viewModel.onFilterChange(LedgerTypeFilter.BOTH)
        viewModel.onDebtOnlyChange(true)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.headerTotals.value).isEqualTo(
            LedgerHeaderTotals(customerCount = 3, totalDebtPaise = 275_000L, debtorCount = 2),
        )
    }

    @Test
    fun pagingSourceRebuiltOnQueryChange() {
        val fake = FakeLedgers()
        fake.rows += row("party-1", "Asha Traders")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val queriesBefore = fake.queries.size
        val sourcesBefore = fake.sources.size
        val firstSource = fake.sources.last()

        viewModel.onSearchChange("as")
        dispatcher.scheduler.advanceTimeBy(100)
        viewModel.onSearchChange("asha")
        assertThat(viewModel.query.value.search).isEqualTo("asha")
        dispatcher.scheduler.advanceTimeBy(250)
        assertThat(fake.queries).hasSize(queriesBefore)
        dispatcher.scheduler.advanceTimeBy(51)
        assertThat(fake.queries).hasSize(queriesBefore + 1)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries).hasSize(queriesBefore + 1)
        assertThat(fake.sources).hasSize(sourcesBefore + 1)
        assertThat(fake.sources.last()).isNotSameInstanceAs(firstSource)
        assertThat(fake.queries.last().query).isEqualTo(LedgerQuery(search = "asha"))
    }

    @Test
    fun refreshRepublishesSameQuery() {
        val fake = FakeLedgers()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size
        val firstSource = fake.sources.last()

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(before)
        assertThat(fake.sources.last()).isNotSameInstanceAs(firstSource)
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().query).isEqualTo(LedgerQuery())
    }

    @Test
    fun resumeRefreshRebuildsRowsAfterAReceiptWasPostedElsewhere() = runTest(dispatcher) {
        val fake = FakeLedgers()
        fake.rows += row("party-1", "Asha Traders")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val firstSource = fake.sources.last()

        // A receipt committed while the ledger detail was open changes the
        // source of truth; resuming must republish a fresh Pager generation.
        fake.rows.clear()
        fake.rows += row("party-1", "Asha Traders", receiptCount = 3L)
        viewModel.onResume()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.sources.last()).isNotSameInstanceAs(firstSource)
        val page = fake.sources.last().load(
            PagingSource.LoadParams.Refresh(null, 25, false),
        ) as PagingSource.LoadResult.Page
        assertThat(page.data.single().receiptCount).isEqualTo(3L)
    }

    @Test
    fun initialLoadPagesTwentyFiveRowsThenRemainder() = runTest(dispatcher) {
        val fake = FakeLedgers()
        // Insert in reverse name order; the fake repository pipeline
        // sorts name-ascending, so page 1 is Cust01..Cust25.
        for (index in 30 downTo 1) {
            fake.rows += row(
                id = "party-" + index.toString().padStart(2, '0'),
                name = "Cust" + index.toString().padStart(2, '0'),
            )
        }
        fake.newViewModel()
        advanceUntilIdle()

        val firstPage = fake.sources.last().load(
            PagingSource.LoadParams.Refresh(null, 25, false),
        ) as PagingSource.LoadResult.Page
        assertThat(firstPage.data).hasSize(25)
        assertThat(firstPage.data.first().name).isEqualTo("Cust01")
        assertThat(firstPage.data.last().name).isEqualTo("Cust25")
        assertThat(firstPage.nextKey).isEqualTo(25)

        val secondPage = fake.sources.last().load(
            PagingSource.LoadParams.Append(25, 25, false),
        ) as PagingSource.LoadResult.Page
        assertThat(secondPage.data.map { it.name }).containsExactly(
            "Cust26", "Cust27", "Cust28", "Cust29", "Cust30",
        ).inOrder()
        assertThat(secondPage.nextKey).isNull()
    }

    @Test
    fun noMatchQueryPagesAnEmptyResult() = runTest(dispatcher) {
        val fake = FakeLedgers()
        fake.rows += row("party-1", "Asha Traders")
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onSearchChange("zzzznope")
        advanceUntilIdle()

        val page = fake.sources.last().load(
            PagingSource.LoadParams.Refresh(null, 25, false),
        ) as PagingSource.LoadResult.Page
        assertThat(page.data).isEmpty()
    }
}
