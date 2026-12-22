package com.shoppi.feature.invoices.list

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.database.entity.InvoiceDraftEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * InvoiceListViewModel seam tests (M11 Task 6). The fake paging flow
 * records every (companyId, query, status) the ViewModel publishes
 * and pages a test-local replica of the repository list pipeline
 * (company-scoped search over number/buyer, derived-status filter);
 * the real pipeline is pinned against InvoiceRepository in
 * :core:data InvoiceDeleteAndReadsTest. CustomersViewModelTest
 * precedent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InvoiceListViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private data class RecordedQuery(
        val companyId: String,
        val query: String,
        val status: PaymentStatus?,
    )

    private class FakePagingSource(
        private val rows: List<InvoiceListRow>,
    ) : PagingSource<Int, InvoiceListRow>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, InvoiceListRow> {
            val start = (params.key ?: 0).coerceIn(0, rows.size)
            val end = minOf(start + params.loadSize, rows.size)
            return LoadResult.Page(
                data = rows.subList(start, end),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
                nextKey = if (end >= rows.size) null else end,
            )
        }

        override fun getRefreshKey(state: PagingState<Int, InvoiceListRow>): Int? =
            state.anchorPosition
    }

    private inner class FakeInvoices {
        val rows = mutableListOf<InvoiceListRow>()
        val queries = mutableListOf<RecordedQuery>()
        val initialSizes = mutableListOf<Int>()
        val draftFlow = MutableStateFlow<InvoiceDraftEntity?>(null)
        var deleteDraftCalls = 0
        var writes = 0L

        fun newViewModel(companyId: String = "company-1"): InvoiceListViewModel =
            InvoiceListViewModel(
                companyId = companyId,
                listRevision = { com.shoppi.database.InvoiceRevision(it, writes) },
                pagingFlow = { cid, query, status, size ->
                    initialSizes += size
                    queries += RecordedQuery(cid, query, status)
                    val q = query.trim().lowercase()
                    val filtered = rows.filter { row ->
                        (q.isEmpty() ||
                            row.invoiceNo.lowercase().contains(q) ||
                            row.buyerName.lowercase().contains(q)) &&
                            (status == null || row.paymentStatus == status)
                    }
                    Pager(PagingConfig(pageSize = 25, initialLoadSize = size)) {
                        FakePagingSource(filtered)
                    }.flow
                },
                observeDraft = { draftFlow },
                deleteDraft = { _ ->
                    deleteDraftCalls++
                    draftFlow.value = null
                },
            )
    }

    private fun row(
        id: String,
        no: String,
        buyer: String,
        status: PaymentStatus,
    ): InvoiceListRow {
        val grand = 1180_00L
        val paid = when (status) {
            PaymentStatus.PAID -> grand
            PaymentStatus.PARTIAL -> grand / 2
            PaymentStatus.UNPAID -> 0L
        }
        return InvoiceListRow(
            id = id,
            invoiceNo = no,
            invoiceDateIso = "2026-12-10",
            buyerName = buyer,
            grandTotalPaise = grand,
            amountPaidPaise = paid,
            balanceDuePaise = grand - paid,
            paymentStatus = status,
        )
    }

    private fun draft(): InvoiceDraftEntity = InvoiceDraftEntity(
        id = "draft-1",
        companyId = "company-1",
        payloadJson = "{}",
        idempotencyKey = "key-1",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
    )

    @Test
    fun typingEchoesImmediatelyAndOnlySettledTextStartsPaging() {
        val fake = FakeInvoices()
        val vm = fake.newViewModel()
        val clock = dispatcher.scheduler
        clock.runCurrent()
        vm.onQueryChange("4")
        assertThat(vm.uiState.value.query).isEqualTo("4")
        clock.advanceTimeBy(150)
        vm.onQueryChange("42")
        assertThat(vm.uiState.value.query).isEqualTo("42")
        clock.advanceTimeBy(299)
        clock.runCurrent()
        assertThat(fake.queries.map { it.query }).containsExactly("")
        clock.advanceTimeBy(1)
        clock.runCurrent()
        assertThat(fake.queries.map { it.query }).containsExactly("", "42").inOrder()
    }

    @Test
    fun newerSearchCancelsSlowPagerBeforeItCanReplaceResults() {
        val events = mutableListOf<String>()
        val vm = InvoiceListViewModel(
            companyId = "company-1",
            pagingFlow = { _, query, _, _ ->
                flow {
                    if (query == "4") {
                        try {
                            delay(1_000)
                        } finally {
                            events += "old stopped"
                        }
                    }
                    emit(PagingData.from(listOf(row(query, query, "Buyer", PaymentStatus.PAID))))
                    events += "published $query"
                }
            },
            observeDraft = { MutableStateFlow(null) },
            deleteDraft = {},
        )
        val clock = dispatcher.scheduler
        clock.runCurrent()
        events.clear()
        vm.onQueryChange("4")
        clock.advanceTimeBy(301)
        vm.onQueryChange("42")
        clock.advanceTimeBy(301)
        val current = vm.items.value
        clock.advanceUntilIdle()
        assertThat(events).containsExactly("old stopped", "published 42").inOrder()
        assertThat(vm.items.value).isSameInstanceAs(current)
    }

    @Test
    fun latePageCannotReplaceNewerRowsOrChangeTheirOrder() = runTest(dispatcher) {
        val completed = mutableListOf<String>()
        val vm = InvoiceListViewModel(
            companyId = "company-1",
            pagingFlow = { _, query, _, _ ->
                Pager<Int, InvoiceListRow>(PagingConfig(pageSize = 25)) {
                    object : PagingSource<Int, InvoiceListRow>() {
                        override fun getRefreshKey(state: PagingState<Int, InvoiceListRow>): Int? = null

                        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, InvoiceListRow> {
                            // Simulate a read that finishes even after its caller cancels.
                            return withContext(NonCancellable) {
                                if (query == "4") delay(1_000)
                                completed += query
                                val rows = listOf("B", "A").map {
                                    row("$query$it", "$query$it", "Buyer", PaymentStatus.PAID)
                                }
                                LoadResult.Page<Int, InvoiceListRow>(rows, prevKey = null, nextKey = null)
                            }
                        }
                    }
                }.flow
            },
            observeDraft = { MutableStateFlow(null) },
            deleteDraft = {},
        )
        val presenter = object : PagingDataPresenter<InvoiceListRow>(dispatcher) {
            override suspend fun presentPagingDataEvent(event: PagingDataEvent<InvoiceListRow>) = Unit
        }
        backgroundScope.launch { vm.items.collectLatest { presenter.collectFrom(it) } }
        testScheduler.advanceTimeBy(1)
        vm.onQueryChange("4")
        testScheduler.advanceTimeBy(301)
        vm.onQueryChange("42")
        testScheduler.advanceTimeBy(301)
        assertThat(presenter.snapshot().items.map { it.id }).containsExactly("42B", "42A").inOrder()
        testScheduler.advanceTimeBy(1_000)
        assertThat(completed).containsExactly("", "42", "4").inOrder()
        assertThat(presenter.snapshot().items.map { it.id }).containsExactly("42B", "42A").inOrder()
    }

    @Test
    fun returnPresentsSavedPaidAndDeletedRowsWithoutManualRefresh() = runTest(dispatcher) {
        val fake = FakeInvoices()
        val vm = fake.newViewModel()
        val presenter = object : PagingDataPresenter<InvoiceListRow>(dispatcher) {
            override suspend fun presentPagingDataEvent(event: PagingDataEvent<InvoiceListRow>) = Unit
        }
        backgroundScope.launch { vm.items.collectLatest { presenter.collectFrom(it) } }
        vm.onListResumed()
        testScheduler.advanceTimeBy(1)
        fun returnAfter(write: () -> Unit): List<InvoiceListRow> {
            vm.onListLeft()
            write()
            fake.writes++
            vm.onListResumed()
            testScheduler.advanceTimeBy(1)
            return presenter.snapshot().items
        }
        val saved = row("new", "INV-1", "Buyer", PaymentStatus.UNPAID)
        assertThat(returnAfter { fake.rows += saved }).containsExactly(saved)
        val paid = row("new", "INV-1", "Buyer", PaymentStatus.PAID)
        assertThat(returnAfter { fake.rows[0] = paid }).containsExactly(paid)
        assertThat(returnAfter { fake.rows.clear() }).isEmpty()
        assertThat(fake.queries).hasSize(4)
    }

    @Test
    fun unchangedDetailReturnKeepsTheExistingPager() {
        val fake = FakeInvoices()
        val vm = fake.newViewModel()
        vm.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()
        vm.onStatusChange(null)
        vm.onDetailOpened(50)
        vm.onListLeft()
        vm.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.initialSizes).containsExactly(25)
    }

    @Test
    fun detailReturnRestoresLoadedRangeOnceAndSearchStartsSmall() {
        val fake = FakeInvoices()
        val vm = fake.newViewModel()
        vm.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()
        vm.onDetailOpened(50)
        fake.writes++
        vm.onListLeft()
        vm.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()
        vm.onQueryChange("42")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.initialSizes).containsExactly(25, 50, 25).inOrder()
    }

    @Test
    fun initialPagingQueryUsesSessionCompanyWithBlankQueryAndNoStatus() {
        val fake = FakeInvoices()
        fake.rows += row("inv-1", "INV-2026-001", "Asha Traders", PaymentStatus.PAID)

        fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries).isNotEmpty()
        assertThat(fake.queries.first().companyId).isEqualTo("company-1")
        assertThat(fake.queries.first().query).isEmpty()
        assertThat(fake.queries.first().status).isNull()
    }

    @Test
    fun searchChangeRepublishesPagingQuery() {
        val fake = FakeInvoices()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onQueryChange("asha")
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.query).isEqualTo("asha")
        assertThat(fake.queries.last().query).isEqualTo("asha")
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().status).isNull()
    }

    @Test
    fun statusChangeRepublishesPagingQuery() {
        val fake = FakeInvoices()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onStatusChange(PaymentStatus.UNPAID)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.status).isEqualTo(PaymentStatus.UNPAID)
        assertThat(fake.queries.last().status).isEqualTo(PaymentStatus.UNPAID)

        viewModel.onStatusChange(null)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.status).isNull()
        assertThat(fake.queries.last().status).isNull()
    }

    @Test
    fun draftBannerPresenceFollowsObservedDraft() {
        val fake = FakeInvoices()
        fake.draftFlow.value = draft()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.hasDraft).isTrue()
    }

    @Test
    fun noDraftMeansNoBanner() {
        val fake = FakeInvoices()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.hasDraft).isFalse()
    }

    @Test
    fun discardDraftDeletesAndClearsBanner() {
        val fake = FakeInvoices()
        fake.draftFlow.value = draft()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.hasDraft).isTrue()

        viewModel.discardDraft()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.deleteDraftCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.hasDraft).isFalse()
    }

    @Test
    fun refreshRepublishesSameQuery() {
        val fake = FakeInvoices()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(before)
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().query).isEmpty()
    }

    @Test
    fun firstListResumeCoalescesWithInitialLoad() {
        val fake = FakeInvoices()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size

        viewModel.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isEqualTo(before)
    }

    @Test
    fun returnToListAfterLeaveRepublishesQuery() {
        val fake = FakeInvoices()
        fake.rows += row("inv-1", "INV-2026-001", "Asha Traders", PaymentStatus.PAID)
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size

        // Saved row lands while the list is off-screen, then the
        // list is returned to (same VM lifetime, no relaunch).
        fake.rows += row("inv-2", "INV-2026-002", "Bina Stores", PaymentStatus.UNPAID)
        fake.writes++
        viewModel.onListLeft()
        viewModel.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(before)
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().query).isEmpty()
    }

    @Test
    fun restoredAtNonListDestinationRefreshesOnFirstResume() {
        // Process-restoration contract: a fresh VM in a new process
        // publishes its snapshot at init, then the user mutates while
        // the restored editor/detail is on top (list never composed).
        // The host seeds visited from the restored back stack, so the
        // first real pop-back resume republishes instead of being
        // swallowed by first-resume coalescing.
        val fake = FakeInvoices()
        fake.rows += row("inv-1", "INV-2026-001", "Asha Traders", PaymentStatus.PAID)
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size

        fake.rows += row("inv-2", "INV-2026-002", "Bina Stores", PaymentStatus.UNPAID)
        fake.writes++
        viewModel.markVisitedForRestoredBackStack()
        viewModel.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(before)
        assertThat(fake.queries.last().companyId).isEqualTo("company-1")
        assertThat(fake.queries.last().query).isEmpty()
        assertThat(fake.queries.last().status).isNull()
    }

    @Test
    fun leaveBeforeFirstResumeStillRefreshesOnResume() {
        val fake = FakeInvoices()
        val viewModel = fake.newViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = fake.queries.size

        viewModel.onListLeft()
        fake.writes++
        viewModel.onListResumed()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.queries.size).isGreaterThan(before)
    }
}
