package com.shoppi.feature.receipts.detail

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptDetailAllocation
import com.shoppi.data.receipt.ReceiptErrorCode
import com.shoppi.data.receipt.RestoredInvoice
import com.shoppi.data.receipt.ReverseReceiptResult
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import com.shoppi.model.receipt.DebtKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Receipt detail screen tests (M13 Task 7, spec section 8):
 * snapshot customer, amount box, mode/note rows, allocation rows
 * (opening label + invoice-number label + total applied footer),
 * invoice allocation tap-through, print callback, and the admin
 * reverse confirm flow (success outcome via onReversed, failure
 * in-sheet). Inventor sees no Reverse action.
 */
@RunWith(AndroidJUnit4::class)
class ReceiptDetailScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private inner class Harness(
        role: Role = Role.ADMIN,
        detail: ReceiptDetail? = fixtureDetail(),
    ) {
        var reverseResult: ReverseReceiptResult = ReverseReceiptResult.Success(
            listOf(RestoredInvoice("inv-1", "INV-2026-001", 51000L)),
        )
        val reverseCalls = mutableListOf<String>()
        val printedIds = mutableListOf<String>()
        val openedInvoices = mutableListOf<String>()
        val reversedMessages = mutableListOf<String>()
        var backCalls = 0

        val viewModel: ReceiptDetailViewModel = ReceiptDetailViewModel(
            companyId = "company-1",
            role = role,
            receiptId = "rcpt-1",
            loadDetail = { _, _ -> detail },
            reverseReceipt = { _, _, receiptId ->
                reverseCalls += receiptId
                reverseResult
            },
        )

        fun setContent() {
            composeRule.setContent {
                ShoppiTheme {
                    ReceiptDetailScreen(
                        viewModel = viewModel,
                        onPrintReceipt = { printedIds += it },
                        onOpenInvoice = { openedInvoices += it },
                        onReversed = { reversedMessages += it },
                        onBack = { backCalls++ },
                    )
                }
            }
        }
    }

    private fun fixtureDetail(
        note: String? = "Paid at counter",
        mode: String = "Cash",
    ): ReceiptDetail = ReceiptDetail(
        id = "rcpt-1",
        receiptNo = "RCPT-2026-001",
        receiptDateIso = "2026-12-13",
        partyId = "cust-1",
        partyName = "Asha Traders",
        partyPhone = "9800000001",
        amountPaise = 91000L,
        paymentMode = mode,
        note = note,
        allocations = listOf(
            ReceiptDetailAllocation(DebtKind.OPENING, null, null, 40000L),
            ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", "INV-2026-001", 51000L),
        ),
    )

    @Test
    fun snapshotCustomerAmountAllocationsAndTotalRender() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptCustomerBlock").assertIsDisplayed()
        composeRule.onNodeWithText("Asha Traders").assertIsDisplayed()
        composeRule.onNodeWithText("9800000001").assertIsDisplayed()
        composeRule.onNodeWithText("RCPT-2026-001").assertIsDisplayed()
        composeRule.onNodeWithText("13-Dec-26").assertIsDisplayed()
        // Amount box + total-applied footer both render the receipt
        // amount here (allocations sum to the amount).
        composeRule.onAllNodesWithText(Money(91000L).formatInr(), substring = true)
            .assertCountEquals(2)
        composeRule.onNodeWithText("Cash").assertIsDisplayed()
        composeRule.onNodeWithText("Paid at counter").assertIsDisplayed()
        // Allocation rows: opening label, invoice label, amounts.
        composeRule.onNodeWithTag("receiptAllocRow-0").assertIsDisplayed()
        composeRule.onNodeWithText("Opening balance").assertIsDisplayed()
        composeRule.onNodeWithText("INV-2026-001").assertIsDisplayed()
        composeRule.onNodeWithText(Money(40000L).formatInr()).assertIsDisplayed()
        composeRule.onNodeWithText(Money(51000L).formatInr()).assertIsDisplayed()
        // Footer: total applied equals the receipt amount here.
        composeRule.onNodeWithTag("receiptTotalApplied").assertIsDisplayed()
    }

    @Test
    fun noteRowHiddenWhenNoteAbsent() {
        val harness = Harness(detail = fixtureDetail(note = null))
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Paid at counter").fetchSemanticsNodes().let {
            assertTrue(it.isEmpty())
        }
    }

    @Test
    fun invoiceAllocationTapOpensInvoice() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptAllocRow-1").performClick()

        assertEquals(listOf("inv-1"), harness.openedInvoices)
    }

    @Test
    fun printButtonFiresHostCallbackWithReceiptId() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptPrintButton").assertIsDisplayed()
        composeRule.onNodeWithTag("receiptPrintButton").performClick()

        assertEquals(listOf("rcpt-1"), harness.printedIds)
    }

    @Test
    fun adminReverseConfirmSuccessReportsRestoredSummary() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reverseReceiptButton").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reverseConfirmDialog").assertExists()

        composeRule.onAllNodesWithText("Reverse receipt").onLast().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.reversedMessages.isNotEmpty()
        }

        assertEquals(listOf("rcpt-1"), harness.reverseCalls)
        assertEquals(1, harness.reversedMessages.size)
        assertTrue(harness.reversedMessages.single().contains("INV-2026-001"))
        assertTrue(harness.reversedMessages.single().contains(Money(51000L).formatInr()))
    }

    @Test
    fun reverseFailureRendersInSheetAndStays() {
        val harness = Harness()
        harness.reverseResult = ReverseReceiptResult.Error(
            ReceiptErrorCode.NOT_FOUND,
            "Receipt not found for this company.",
        )
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reverseReceiptButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("Reverse receipt").fetchSemanticsNodes().size > 1
        }
        composeRule.onAllNodesWithText("Reverse receipt").onLast().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("receiptReverseError").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("receiptReverseError").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Receipt not found for this company.").assertIsDisplayed()
        assertTrue(harness.reversedMessages.isEmpty())
    }

    @Test
    fun inventorSeesNoReverseAction() {
        val harness = Harness(role = Role.INVENTOR)
        harness.setContent()
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithTag("reverseReceiptButton").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun missingReceiptShowsNotFound() {
        val harness = Harness(detail = null)
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptDetailNotFound").assertIsDisplayed()
    }

    @Test
    fun backButtonCallsOnBack() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receiptBackButton").performClick()
        assertEquals(1, harness.backCalls)
    }
}
