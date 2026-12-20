package com.shoppi.feature.ledgers.detail

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.ledger.LedgerDetail
import com.shoppi.data.ledger.LedgerHistoryRow
import com.shoppi.data.ledger.LedgerOpenInvoice
import com.shoppi.data.ledger.LedgerReceiptHistoryRow
import com.shoppi.data.ledger.LedgerSaleHistoryRow
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.model.auth.Role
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
 * LedgerDetailViewModel seam tests (M14 Task 5, spec section 6).
 *
 * LedgerRepository is a concrete final class, so — exactly like
 * LedgerListViewModel (Task 4) and ReceiptDetailViewModel — the
 * ViewModel carries minimal internal provider seams (a detail
 * loader plus a history paging-flow provider) and tests drive
 * fakes through them. The fake history flow records every
 * (companyId, partyId) it is built for and pages a test-local
 * row list; the real merge/order is pinned in :core:data.
 *
 * Action flags are role-derived at init (CustomersViewModel
 * precedent): BILLING gates Receive payment (both roles today),
 * EDIT_OPENING_DEBT gates Edit opening debt (admin only).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LedgerDetailViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private class FakePagingSource(
        private val rows: List<LedgerHistoryRow>,
    ) : PagingSource<Int, LedgerHistoryRow>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, LedgerHistoryRow> {
            val start = (params.key ?: 0).coerceIn(0, rows.size)
            val end = minOf(start + params.loadSize, rows.size)
            return LoadResult.Page(
                data = rows.subList(start, end),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
                nextKey = if (end >= rows.size) null else end,
            )
        }

        override fun getRefreshKey(state: PagingState<Int, LedgerHistoryRow>): Int? =
            state.anchorPosition
    }

    private inner class FakeLedgers {
        val details = mutableMapOf<String, LedgerDetail?>()
        val historyRowsByParty = mutableMapOf<String, List<LedgerHistoryRow>>()
        val historyQueries = mutableListOf<Pair<String, String>>()
        val historySources = mutableListOf<FakePagingSource>()
        var loadException: Throwable? = null
        val loadCalls = mutableListOf<Pair<String, String>>()

        fun newViewModel(role: Role = Role.ADMIN): LedgerDetailViewModel =
            LedgerDetailViewModel(
                companyId = "company-1",
                role = role,
                loadDetail = { cid, partyId ->
                    loadCalls += cid to partyId
                    loadException?.let { throw it }
                    details[partyId]
                },
                historyFlow = { cid, partyId ->
                    historyQueries += cid to partyId
                    val source = FakePagingSource(historyRowsByParty[partyId].orEmpty())
                    historySources += source
                    Pager(PagingConfig(pageSize = 25, initialLoadSize = 25)) { source }.flow
                },
            )
    }

    private fun summary(
        partyId: String = "party-1",
        name: String = "Asha Traders",
    ): CustomerDebtSummary = CustomerDebtSummary(
        partyId = partyId,
        name = name,
        phone = "9800000001",
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        openingBalancePaise = 100_000L,
        openingPaidPaise = 40_000L,
        openingDuePaise = 60_000L,
        invoiceDebtPaise = 90_000L,
        totalDebtPaise = 150_000L,
        openingBalanceDate = "2026-04-01",
        openingBalanceNote = "Opening from notebook",
        isActive = true,
    )

    private fun detail(partyId: String = "party-1"): LedgerDetail = LedgerDetail(
        summary = summary(partyId),
        openInvoices = listOf(
            LedgerOpenInvoice(
                invoiceId = "inv-1",
                invoiceNo = "INV-2026-001",
                dateIso = "2026-12-01",
                grandTotalPaise = 100_000L,
                paidPaise = 10_000L,
                duePaise = 90_000L,
            ),
        ),
    )

    private fun saleRow(id: String = "inv-1"): LedgerSaleHistoryRow = LedgerSaleHistoryRow(
        id = id,
        dateIso = "2026-12-01",
        invoiceNo = "INV-2026-001",
        grandTotalPaise = 100_000L,
        paymentStatus = PaymentStatus.PARTIAL,
        duePaise = 90_000L,
        imported = false,
    )

    private fun receiptRow(id: String = "rcpt-1"): LedgerReceiptHistoryRow = LedgerReceiptHistoryRow(
        id = id,
        dateIso = "2026-12-05",
        receiptNo = "RCPT-2026-001",
        amountPaise = 10_000L,
        paymentMode = "Cash",
        note = null,
        allocations = emptyList(),
    )

    @Test
    fun initialStateIsLoadingBeforeLoad() {
        val fake = FakeLedgers()
        val viewModel = fake.newViewModel()
        assertThat(viewModel.uiState.value).isEqualTo(LedgerDetailUiState.Loading)
    }

    @Test
    fun loadSuccessExposesLoadedSummaryOpenInvoicesAndBuildsHistoryForParty() = runTest(dispatcher) {
        val fake = FakeLedgers()
        fake.details["party-1"] = detail()
        fake.historyRowsByParty["party-1"] = listOf(receiptRow(), saleRow())
        val viewModel = fake.newViewModel()

        viewModel.load("party-1")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(LedgerDetailUiState.Loaded::class.java)
        val loaded = state as LedgerDetailUiState.Loaded
        assertThat(loaded.partyId).isEqualTo("party-1")
        assertThat(loaded.summary).isEqualTo(summary())
        assertThat(loaded.openInvoices).containsExactly(
            LedgerOpenInvoice("inv-1", "INV-2026-001", "2026-12-01", 100_000L, 10_000L, 90_000L),
        )
        assertThat(fake.loadCalls).containsExactly("company-1" to "party-1")

        // The history pager is built for the loaded party (newest
        // row first as the repository orders it) once the load lands.
        assertThat(fake.historyQueries).containsExactly("company-1" to "party-1")
        val page = fake.historySources.last().load(
            PagingSource.LoadParams.Refresh(null, 25, false),
        ) as PagingSource.LoadResult.Page
        assertThat(page.data.map { it.id }).containsExactly("rcpt-1", "inv-1").inOrder()
    }

    @Test
    fun missingPartyIsNotFoundState() = runTest(dispatcher) {
        val fake = FakeLedgers()
        fake.details["party-1"] = null
        val viewModel = fake.newViewModel()

        viewModel.load("party-1")
        advanceUntilIdle()

        assertThat(viewModel.uiState.value).isEqualTo(LedgerDetailUiState.NotFound)
        // No history pager is built for a party that did not load.
        assertThat(fake.historyQueries).isEmpty()
    }

    @Test
    fun loadFailureIsErrorStateAndRetryReloadsToLoaded() = runTest(dispatcher) {
        val fake = FakeLedgers()
        fake.loadException = RuntimeException("storage gone")
        val viewModel = fake.newViewModel()

        viewModel.load("party-1")
        advanceUntilIdle()

        val failed = viewModel.uiState.value
        assertThat(failed).isInstanceOf(LedgerDetailUiState.Error::class.java)
        assertThat((failed as LedgerDetailUiState.Error).message)
            .isEqualTo("Could not load this ledger. Please try again.")

        fake.loadException = null
        fake.details["party-1"] = detail()
        viewModel.retry()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(LedgerDetailUiState.Loaded::class.java)
        assertThat((state as LedgerDetailUiState.Loaded).partyId).isEqualTo("party-1")
        assertThat(fake.loadCalls).containsExactly(
            "company-1" to "party-1",
            "company-1" to "party-1",
        ).inOrder()
    }

    @Test
    fun inventorCanReceivePaymentButCannotEditOpeningDebt() = runTest(dispatcher) {
        val fake = FakeLedgers()
        fake.details["party-1"] = detail()
        val viewModel = fake.newViewModel(Role.INVENTOR)

        viewModel.load("party-1")
        advanceUntilIdle()

        val loaded = viewModel.uiState.value as LedgerDetailUiState.Loaded
        assertThat(loaded.canReceivePayment).isTrue()
        assertThat(loaded.canEditOpeningDebt).isFalse()
    }

    @Test
    fun adminCanReceivePaymentAndEditOpeningDebt() = runTest(dispatcher) {
        val fake = FakeLedgers()
        fake.details["party-1"] = detail()
        val viewModel = fake.newViewModel(Role.ADMIN)

        viewModel.load("party-1")
        advanceUntilIdle()

        val loaded = viewModel.uiState.value as LedgerDetailUiState.Loaded
        assertThat(loaded.canReceivePayment).isTrue()
        assertThat(loaded.canEditOpeningDebt).isTrue()
    }

    @Test
    fun historyPagingIsRebuiltWhenLoadCalledWithSecondParty() = runTest(dispatcher) {
        val fake = FakeLedgers()
        fake.details["party-1"] = detail("party-1")
        fake.details["party-2"] = LedgerDetail(
            summary = summary(partyId = "party-2", name = "Ravi Kumar"),
            openInvoices = emptyList(),
        )
        fake.historyRowsByParty["party-1"] = listOf(saleRow("inv-1"))
        fake.historyRowsByParty["party-2"] = listOf(receiptRow("rcpt-2"))
        val viewModel = fake.newViewModel()

        viewModel.load("party-1")
        advanceUntilIdle()
        val firstSource = fake.historySources.last()

        viewModel.load("party-2")
        advanceUntilIdle()

        val loaded = viewModel.uiState.value as LedgerDetailUiState.Loaded
        assertThat(loaded.partyId).isEqualTo("party-2")
        assertThat(loaded.summary.name).isEqualTo("Ravi Kumar")
        assertThat(fake.historyQueries.last()).isEqualTo("company-1" to "party-2")
        assertThat(fake.historySources.size).isGreaterThan(1)
        assertThat(fake.historySources.last()).isNotSameInstanceAs(firstSource)
        val page = fake.historySources.last().load(
            PagingSource.LoadParams.Refresh(null, 25, false),
        ) as PagingSource.LoadResult.Page
        assertThat(page.data.map { it.id }).containsExactly("rcpt-2")
    }
}
