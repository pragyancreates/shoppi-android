package com.shoppi.feature.receipts.document

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptDetailAllocation
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.receipt.DebtKind
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Receipt document preview screen tests (M13 Task 9, spec
 * sections 9/11): top-bar title `Receipt - {receiptNo}`, planned
 * sheet visible, Print/Share/Save enabled once loaded and invoking
 * their callbacks with document + plan; loading / not-found /
 * load-error states carry their tags. Harness mirrors
 * InvoiceDocumentScreenTest (seam ViewModel inside ShoppiTheme).
 */
@RunWith(AndroidJUnit4::class)
class ReceiptDocumentScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private inner class Harness(
        loadDetail: suspend (String, String) -> ReceiptDetail?,
    ) {
        val printed = mutableListOf<Pair<ReceiptDocument, ReceiptPlan>>()
        val shared = mutableListOf<Pair<ReceiptDocument, ReceiptPlan>>()
        val saved = mutableListOf<Pair<ReceiptDocument, ReceiptPlan>>()
        var backCalls = 0

        val viewModel: ReceiptDocumentViewModel = ReceiptDocumentViewModel(
            companyId = "company-1",
            receiptId = "rcpt-1",
            loadDetail = loadDetail,
            loadCompany = { _ ->
                ReceiptCompanyInfo(
                    name = "Test Store",
                    addressLines = listOf("1 Main St"),
                    gstin = "18ABCDE1234F1Z5",
                    phone = null,
                    email = null,
                )
            },
        )

        fun setContent() {
            composeRule.setContent {
                ShoppiTheme {
                    ReceiptDocumentScreen(
                        viewModel = viewModel,
                        onBack = { backCalls++ },
                        onPrint = { doc, plan -> printed += doc to plan },
                        onShare = { doc, plan -> shared += doc to plan },
                        onSave = { doc, plan -> saved += doc to plan },
                    )
                }
            }
        }

        fun awaitPage(pageTag: String = "receiptDocumentPage-1") {
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithTag(pageTag).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
        }
    }

    private fun fixtureDetail() = ReceiptDetail(
        id = "rcpt-1",
        receiptNo = "RCPT/20261213/001",
        receiptDateIso = "2026-12-13",
        partyId = "cust-1",
        partyName = "Asha Traders",
        partyPhone = "9800000001",
        amountPaise = 100_000L,
        paymentMode = "Cash",
        note = null,
        allocations = listOf(
            ReceiptDetailAllocation(DebtKind.OPENING, null, null, 50_000L),
            ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", "INV/2026/001", 50_000L),
        ),
    )

    @Test
    fun fixtureRendersSheetTitleAndActionsInvokeCallbacks() {
        val harness = Harness(loadDetail = { _, _ -> fixtureDetail() })
        harness.setContent()
        harness.awaitPage()

        composeRule.onNodeWithTag("receiptDocumentPage-1").assertExists()
        composeRule.onNodeWithText("Receipt - RCPT/20261213/001").assertIsDisplayed()
        composeRule.onNodeWithText("RECEIPT").assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("receiptDocumentAmount")
                .fetchSemanticsNodes().isNotEmpty(),
        )

        composeRule.onNodeWithTag("receiptDocumentPrintButton").assertIsEnabled()
        composeRule.onNodeWithTag("receiptDocumentShareButton").assertIsEnabled()
        composeRule.onNodeWithTag("receiptDocumentSaveButton").assertIsEnabled()

        composeRule.onNodeWithTag("receiptDocumentPrintButton").performClick()
        assertEquals(1, harness.printed.size)
        assertEquals("RCPT/20261213/001", harness.printed[0].first.receiptNo)
        assertTrue(harness.printed[0].second.pages.isNotEmpty())

        composeRule.onNodeWithTag("receiptDocumentShareButton").performClick()
        assertEquals(1, harness.shared.size)
        assertEquals("RCPT/20261213/001", harness.shared[0].first.receiptNo)

        composeRule.onNodeWithTag("receiptDocumentSaveButton").performClick()
        assertEquals(1, harness.saved.size)
        assertEquals("RCPT/20261213/001", harness.saved[0].first.receiptNo)

        composeRule.onNodeWithTag("receiptDocumentBackButton").performClick()
        assertEquals(1, harness.backCalls)
    }

    @Test
    fun loadingStateShowsTagAndDisablesActions() {
        val gate = CompletableDeferred<ReceiptDetail?>()
        val harness = Harness(loadDetail = { _, _ -> gate.await() })
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptDocumentLoading").assertIsDisplayed()
        composeRule.onNodeWithTag("receiptDocumentPrintButton").assertIsNotEnabled()
        composeRule.onNodeWithTag("receiptDocumentShareButton").assertIsNotEnabled()
        composeRule.onNodeWithTag("receiptDocumentSaveButton").assertIsNotEnabled()
    }

    @Test
    fun missingReceiptShowsNotFound() {
        val harness = Harness(loadDetail = { _, _ -> null })
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptDocumentNotFound").assertIsDisplayed()
    }

    @Test
    fun loadFailureShowsErrorState() {
        val harness = Harness(loadDetail = { _, _ -> throw IllegalStateException("db gone") })
        harness.setContent()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("receiptDocumentLoadError").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptDocumentLoadError").assertIsDisplayed()
    }
}
