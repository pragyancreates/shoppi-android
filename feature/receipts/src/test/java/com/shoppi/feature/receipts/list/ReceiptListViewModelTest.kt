package com.shoppi.feature.receipts.list

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.receipt.ReceiptListItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * ReceiptListViewModel seam tests (M13 Task 7, spec section 8).
 * The fake paging flow records every (companyId, pattern) the
 * ViewModel publishes and pages a test-local replica of the
 * repository pipeline (pattern substring over receipt number /
 * party name); the real pipeline is pinned in :core:data. The
 * pattern assertions pin the caller-escaped LIKE contract
 * (InvoiceRepository.searchPattern precedent): trim, lowercase,
 * escape backslash/%/_, wrap in %...%.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptListViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private data class RecordedQuery(val companyId: String, val pattern: String?)

    private class FakePagingSource(
        private val rows: List<ReceiptListItem>,
    ) : PagingSource<Int, ReceiptListItem>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, ReceiptListItem> {
            val start = (params.key ?: 0).coerceIn(0, rows.size)
            val end = minOf(start + params.loadSize, rows.size)
            return LoadResult.Page(
                data = rows.subList(start, end),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
                nextKey = if (end >= rows.size) null else end,
            )
        }

        override fun getRefreshKey(state: PagingState<Int, ReceiptListItem>): Int? =
            state.anchorPosition
    }

    private inner class FakeReceipts {
        val rows = mutableListOf<ReceiptListItem>()
        val queries = mutableListOf<RecordedQuery>()
        val sources = mutableListOf<FakePagingSource>()

        fun newViewModel(companyId: String = "company-1"): ReceiptListViewModel =
            ReceiptListViewModel(
                companyId = companyId,
                pagingFlow = { cid, pattern ->
                    queries += RecordedQuery(cid, pattern)
                    val term = pattern?.unescapeLikePattern().orEmpty()
                    val filtered = if (term.isEmpty()) {
                        rows.toList()
                    } else {
                        rows.filter { row ->
                            row.receiptNo.lowercase().contains(term) ||
                                row.partyName.lowercase().contains(term)
                        }
                    }
                    val source = FakePagingSource(filtered)
                    sources += source
                    Pager(PagingConfig(pageSize = 25, initialLoadSize = 25)) { source }.flow
                },
            )
    }

    private fun String.unescapeLikePattern(): String =
        trim('%')
            .replace("\\%", "%")
            .replace("\\_", "_")
            .replace("\\\\", "\\")

    private fun row(id: String, no: String, party: String): ReceiptListItem =
        ReceiptListItem(
            id = id,
            receiptNo = no,
            receiptDateIso = "2026-12-12",
            partyName = party,
            partyPhone = null,
            amountPaise = 91000L,
            paymentMode = "Cash",
        )

    @Test
    fun initialPagingQueryUsesSessionCompanyWithNullPattern() {
        val fake = FakeReceipts()
        fake.rows += row("rcpt-1", "RCPT-2026-001", "Asha Traders")

        fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries).isNotEmpty()
        assertThat(fake.queries.first().companyId).isEqualTo("company-1")
        assertThat(fake.queries.first().pattern).isNull()
    }

    @Test
    fun searchEscapesLikeWildcardsLowercasesAndWrapsPattern() {
        val fake = FakeReceipts()
        fake.rows += row("rcpt-1", "RCPT-2026-001", "Asha Traders")
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onQueryChange("  RCPT%_\\done ")
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.query).isEqualTo("  RCPT%_\\done ")
        assertThat(fake.queries.last().pattern).isEqualTo("%rcpt\\%\\_\\\\done%")
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
    }

    @Test
    fun blankSearchPublishesNullPattern() {
        val fake = FakeReceipts()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onQueryChange("asha")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.queries.last().pattern).isEqualTo("%asha%")

        viewModel.onQueryChange("   ")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.queries.last().pattern).isNull()
    }

    @Test
    fun searchPatternMirrorsInvoicesEscapingExactly() {
        assertThat(receiptSearchPattern("")).isNull()
        assertThat(receiptSearchPattern("   ")).isNull()
        assertThat(receiptSearchPattern("asha")).isEqualTo("%asha%")
        assertThat(receiptSearchPattern("  Ab_C% ")).isEqualTo("%ab\\_c\\%%")
        assertThat(receiptSearchPattern("a\\b")).isEqualTo("%a\\\\b%")
    }

    @Test
    fun pagingDataCarriesRowsInRepositoryOrder() = runTest(dispatcher) {
        val fake = FakeReceipts()
        val first = row("rcpt-2", "RCPT-2026-002", "Asha Traders")
        val second = row("rcpt-1", "RCPT-2026-001", "Biren Store")
        fake.rows += listOf(first, second)
        fake.newViewModel()
        advanceUntilIdle()

        val page = fake.sources.last().load(
            PagingSource.LoadParams.Refresh(null, 25, false),
        ) as PagingSource.LoadResult.Page
        assertThat(page.data).containsExactly(first, second).inOrder()
    }

    @Test
    fun noMatchQueryPagesAnEmptyResult() = runTest(dispatcher) {
        val fake = FakeReceipts()
        fake.rows += row("rcpt-1", "RCPT-2026-001", "Asha Traders")
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onQueryChange("zzzznope")
        advanceUntilIdle()

        val page = fake.sources.last().load(
            PagingSource.LoadParams.Refresh(null, 25, false),
        ) as PagingSource.LoadResult.Page
        assertThat(page.data).isEmpty()
    }

    @Test
    fun returnToResumedListRepublishesQueryAndShowsNewReceipt() {
        val fake = FakeReceipts()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val initialQueries = fake.queries.size

        // First resume coalesces with init (no redundant republish).
        viewModel.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.queries.size).isEqualTo(initialQueries)

        // Navigate away (receive flow), a new receipt is saved, return to list.
        viewModel.onListLeft()
        fake.rows += row("rcpt-new", "RCPT-2026-009", "Asha Traders")
        viewModel.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(initialQueries)
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().pattern).isNull()
        val page = kotlinx.coroutines.runBlocking {
            fake.sources.last().load(
                PagingSource.LoadParams.Refresh(null, 25, false),
            ) as PagingSource.LoadResult.Page
        }
        assertThat(page.data.map { it.id }).contains("rcpt-new")
    }

    @Test
    fun restoredBackStackFirstResumeStillRefreshes() {
        val fake = FakeReceipts()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size

        viewModel.markVisitedForRestoredBackStack()
        viewModel.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(before)
    }

    @Test
    fun refreshRepublishesSameQuery() {
        val fake = FakeReceipts()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(before)
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().pattern).isNull()
    }
}
