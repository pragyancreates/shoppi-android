package com.shoppi.feature.invoices.list

import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.database.entity.InvoiceDraftEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.Money
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Invoice list screen tests (M11 Task 6, spec section 12.1). The
 * fake paging flow pages a test-local replica of the repository
 * pipeline (CustomersScreenTest precedent); rendering runs through
 * the real InvoiceListViewModel so search/status/draft wiring is
 * exercised end to end.
 */
@RunWith(AndroidJUnit4::class)
class InvoiceListScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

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

    private fun row(
        id: String,
        no: String,
        buyer: String,
        status: PaymentStatus,
        dateIso: String = "2026-12-10",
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
            invoiceDateIso = dateIso,
            buyerName = buyer,
            grandTotalPaise = grand,
            amountPaidPaise = paid,
            balanceDuePaise = grand - paid,
            paymentStatus = status,
        )
    }

    private val paidRow = row("inv-1", "INV-2026-001", "Asha Traders", PaymentStatus.PAID)
    private val partialRow = row("inv-2", "INV-2026-002", "Biren Store", PaymentStatus.PARTIAL, "2026-12-11")
    private val unpaidRow = row("inv-3", "INV-2026-003", "Cash Customer", PaymentStatus.UNPAID, "2026-12-12")

    private inner class Harness(
        rows: List<InvoiceListRow>,
        withDraft: Boolean = false,
    ) {
        val draftFlow = MutableStateFlow<InvoiceDraftEntity?>(null)
        var deleteDraftCalls = 0
        val opened = mutableListOf<String>()
        val newInvoiceResumes = mutableListOf<Boolean>()

        val viewModel: InvoiceListViewModel

        init {
            if (withDraft) {
                draftFlow.value = InvoiceDraftEntity(
                    id = "draft-1",
                    companyId = "company-1",
                    payloadJson = "{}",
                    idempotencyKey = "key-1",
                    createdAt = 1L,
                    updatedAt = 1L,
                    rowVersion = 1L,
                )
            }
            viewModel = InvoiceListViewModel(
                companyId = "company-1",
                pagingFlow = { _, query, status, _ ->
                    val q = query.trim().lowercase()
                    val filtered = rows.filter { r ->
                        (q.isEmpty() ||
                            r.invoiceNo.lowercase().contains(q) ||
                            r.buyerName.lowercase().contains(q)) &&
                            (status == null || r.paymentStatus == status)
                    }
                    Pager(PagingConfig(pageSize = 25, initialLoadSize = 25)) {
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

        fun setContent() {
            composeRule.setContent {
                ShoppiTheme {
                    val state by viewModel.uiState.collectAsStateWithLifecycle()
                    val pagingItems = viewModel.items.collectAsLazyPagingItems()
                    InvoiceListScreen(
                        state = state,
                        pagingItems = pagingItems,
                        onOpenInvoice = { opened += it },
                        onNewInvoice = { newInvoiceResumes += it },
                        onDiscardDraft = { viewModel.discardDraft() },
                        onQueryChange = viewModel::onQueryChange,
                        onStatusChange = viewModel::onStatusChange,
                    )
                }
            }
        }
    }

    @Test
    fun rowsRenderNumberDateBuyerTotalAndStatusPillText() {
        val harness = Harness(listOf(paidRow, partialRow))
        harness.setContent()

        composeRule.onNodeWithTag("invoiceRow-inv-1").assertIsDisplayed()
        composeRule.onNodeWithText("INV-2026-001").assertIsDisplayed()
        composeRule.onNodeWithText("Asha Traders").assertIsDisplayed()
        composeRule.onNodeWithText("10-Dec-26").assertIsDisplayed()
        // Both fixture rows carry the same grand total.
        val totals = composeRule.onAllNodesWithText(Money(1180_00L).formatInr())
        totals.assertCountEquals(2)
        totals[0].assertIsDisplayed()
        // Status pill text plus the matching filter chip, per status.
        composeRule.onAllNodesWithText("Paid").assertCountEquals(2)
        composeRule.onAllNodesWithText("Partial").assertCountEquals(2)
        composeRule.onNodeWithText("Biren Store").assertIsDisplayed()
    }

    @Test
    fun rowTapOpensInvoice() {
        val harness = Harness(listOf(paidRow, partialRow))
        harness.setContent()

        composeRule.onNodeWithTag("invoiceRow-inv-2").performClick()

        assertEquals(listOf("inv-2"), harness.opened)
    }

    @Test
    fun emptyStateWhenNoInvoicesExist() {
        val harness = Harness(emptyList())
        harness.setContent()

        composeRule.onNodeWithText("No invoices yet").assertIsDisplayed()
        composeRule.onNodeWithTag("invoiceEmptyState").assertIsDisplayed()
    }

    @Test
    fun noMatchStateWhenSearchHasNoMatches() {
        val harness = Harness(listOf(paidRow))
        harness.viewModel.onQueryChange("zzzznope")
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No invoices found matching your search.").assertIsDisplayed()
        composeRule.onNodeWithTag("invoiceEmptyState").assertIsDisplayed()
        composeRule.onAllNodesWithTag("invoiceRow-inv-1").fetchSemanticsNodes().isEmpty()
            .let { assertTrue(it) }
    }

    @Test
    fun newInvoiceTapReportsFreshInvoice() {
        val harness = Harness(listOf(paidRow))
        harness.setContent()

        composeRule.onNodeWithTag("newInvoiceButton").performClick()

        assertEquals(listOf(false), harness.newInvoiceResumes)
    }

    @Test
    fun draftBannerContinueReportsResume() {
        val harness = Harness(listOf(paidRow), withDraft = true)
        harness.setContent()

        composeRule.onNodeWithTag("draftBanner").assertIsDisplayed()
        composeRule.onNodeWithTag("draftContinueButton").performClick()

        assertEquals(listOf(true), harness.newInvoiceResumes)
    }

    @Test
    fun draftBannerDiscardDeletesDraftAndHidesBanner() {
        val harness = Harness(listOf(paidRow), withDraft = true)
        harness.setContent()

        composeRule.onNodeWithTag("draftDiscardButton").performClick()
        composeRule.waitForIdle()

        assertEquals(1, harness.deleteDraftCalls)
        assertTrue(
            composeRule.onAllNodesWithTag("draftBanner").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun statusChipFiltersRows() {
        val harness = Harness(listOf(paidRow, unpaidRow))
        harness.setContent()

        composeRule.onNodeWithTag("invoiceRow-inv-1").assertIsDisplayed()
        composeRule.onNodeWithTag("statusChipUnpaid").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("invoiceRow-inv-3").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithTag("invoiceRow-inv-1").fetchSemanticsNodes().isEmpty(),
        )
    }
}
