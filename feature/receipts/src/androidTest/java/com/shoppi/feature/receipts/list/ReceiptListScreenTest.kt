package com.shoppi.feature.receipts.list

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
import com.shoppi.data.receipt.ReceiptListItem
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.Money
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Receipt list screen tests (M13 Task 7, spec section 8). The fake
 * paging flow pages a test-local replica of the repository
 * pipeline (InvoiceListScreenTest precedent): pattern substring
 * over receipt number / party name, rows in repository order
 * (newest first). Rendering runs through the real
 * ReceiptListViewModel so search wiring is exercised end to end.
 */
@RunWith(AndroidJUnit4::class)
class ReceiptListScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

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

    private fun row(
        id: String,
        no: String,
        party: String,
        amountPaise: Long,
        mode: String,
        dateIso: String,
    ): ReceiptListItem = ReceiptListItem(
        id = id,
        receiptNo = no,
        receiptDateIso = dateIso,
        partyName = party,
        partyPhone = null,
        amountPaise = amountPaise,
        paymentMode = mode,
    )

    private val newestRow = row("rcpt-2", "RCPT-2026-002", "Asha Traders", 91000L, "Cash", "2026-12-12")
    private val olderRow = row("rcpt-1", "RCPT-2026-001", "Biren Store", 50000L, "UPI", "2026-12-11")

    private inner class Harness(rows: List<ReceiptListItem>) {
        val opened = mutableListOf<String>()
        var receiveCalls = 0

        val viewModel: ReceiptListViewModel = ReceiptListViewModel(
            companyId = "company-1",
            pagingFlow = { _, pattern ->
                val term = pattern?.unescapeLikePattern().orEmpty()
                val filtered = if (term.isEmpty()) {
                    rows
                } else {
                    rows.filter { r ->
                        r.receiptNo.lowercase().contains(term) ||
                            r.partyName.lowercase().contains(term)
                    }
                }
                Pager(PagingConfig(pageSize = 25, initialLoadSize = 25)) {
                    FakePagingSource(filtered)
                }.flow
            },
        )

        fun setContent() {
            composeRule.setContent {
                ShoppiTheme {
                    val state by viewModel.uiState.collectAsStateWithLifecycle()
                    val pagingItems = viewModel.items.collectAsLazyPagingItems()
                    ReceiptListScreen(
                        state = state,
                        pagingItems = pagingItems,
                        onOpenReceipt = { opened += it },
                        onReceivePayment = { receiveCalls++ },
                        onQueryChange = viewModel::onQueryChange,
                    )
                }
            }
        }
    }

    private fun String.unescapeLikePattern(): String =
        trim('%')
            .replace("\\%", "%")
            .replace("\\_", "_")
            .replace("\\\\", "\\")

    @Test
    fun rowsRenderInOrderWithNumberPartyDateAmountAndMode() {
        val harness = Harness(listOf(newestRow, olderRow))
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptRow-rcpt-2").assertIsDisplayed()
        composeRule.onNodeWithTag("receiptRow-rcpt-1").assertIsDisplayed()
        composeRule.onNodeWithText("RCPT-2026-002").assertIsDisplayed()
        composeRule.onNodeWithText("Asha Traders").assertIsDisplayed()
        composeRule.onNodeWithText("12-Dec-26").assertIsDisplayed()
        composeRule.onNodeWithText(Money(91000L).formatInr()).assertIsDisplayed()
        composeRule.onNodeWithText("Cash").assertIsDisplayed()
        composeRule.onNodeWithText("11-Dec-26").assertIsDisplayed()
        composeRule.onNodeWithText("UPI").assertIsDisplayed()
    }

    @Test
    fun returningToResumedListShowsNewlyCreatedReceiptWithoutRestart() {
        val rows = mutableListOf(newestRow)
        val harness = Harness(rows)
        harness.setContent()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("receiptRow-rcpt-2").assertIsDisplayed()

        // Simulate receive flow saving a receipt while the list is off-screen,
        // then returning to the list (onListLeft + resume lifecycle).
        rows.add(0, olderRow)
        harness.viewModel.onListLeft()
        harness.viewModel.onListResumed()
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("receiptRow-rcpt-1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("receiptRow-rcpt-1").assertIsDisplayed()
    }

    @Test
    fun rowTapOpensReceipt() {
        val harness = Harness(listOf(newestRow, olderRow))
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptRow-rcpt-1").performClick()

        assertEquals(listOf("rcpt-1"), harness.opened)
    }

    @Test
    fun emptyStateWhenNoReceiptsExist() {
        val harness = Harness(emptyList())
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No receipts yet").assertIsDisplayed()
        composeRule.onNodeWithTag("receiptEmptyState").assertIsDisplayed()
    }

    @Test
    fun noMatchStateWhenSearchHasNoMatches() {
        val harness = Harness(listOf(newestRow))
        harness.viewModel.onQueryChange("zzzznope")
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No receipts found matching your search.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("receiptEmptyState").assertIsDisplayed()
        composeRule.onAllNodesWithTag("receiptRow-rcpt-2").assertCountEquals(0)
    }

    @Test
    fun searchFiltersRowsByPartyName() {
        val harness = Harness(listOf(newestRow, olderRow))
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptSearchField").performClick()
        harness.viewModel.onQueryChange("biren")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptRow-rcpt-1").assertIsDisplayed()
        composeRule.onAllNodesWithTag("receiptRow-rcpt-2").assertCountEquals(0)
    }

    @Test
    fun receivePaymentButtonFiresCallback() {
        val harness = Harness(listOf(newestRow))
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receivePaymentButton").assertIsDisplayed()
        composeRule.onNodeWithTag("receivePaymentButton").performClick()

        assertEquals(1, harness.receiveCalls)
    }

    @Test
    fun emptyStateCarriesReceiveActionAlongsideHeaderAction() {
        val harness = Harness(emptyList())
        harness.setContent()
        composeRule.waitForIdle()

        // Header action plus the empty-state action, both labelled
        // Receive payment; the header one (tagged) fires the callback.
        composeRule.onAllNodesWithText("Receive payment").assertCountEquals(2)
        composeRule.onNodeWithTag("receivePaymentButton").performClick()
        assertEquals(1, harness.receiveCalls)
    }
}
