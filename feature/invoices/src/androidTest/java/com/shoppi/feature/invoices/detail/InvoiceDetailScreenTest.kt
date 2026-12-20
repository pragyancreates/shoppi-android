package com.shoppi.feature.invoices.detail

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.invoice.DeleteInvoiceResult
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceErrorCode
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.RenumberInvoiceResult
import com.shoppi.data.invoice.StoredInvoiceLine
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Invoice detail screen tests (M11 Task 8, spec section 12.3):
 * snapshot seller/buyer rendering, derived status + balance,
 * stored lines/serials/totals, delete confirm flow gated to
 * DELETE_INVOICE holders, in-sheet delete failure, and the
 * view-customer host callback.
 */
@RunWith(AndroidJUnit4::class)
class InvoiceDetailScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private inner class Harness(
        role: Role = Role.ADMIN,
        detail: InvoiceDetail? = fixtureDetail(),
        partyId: String? = "cust-1",
        locallyOnly: Boolean = false,
        renumberResult: RenumberInvoiceResult = RenumberInvoiceResult.Success("INV/2026-009"),
    ) {
        var deleteResult: DeleteInvoiceResult = DeleteInvoiceResult.Success("INV-2026-001")
        var deleteCalls = 0
        val openedCustomers = mutableListOf<String>()
        val receivedPayments = mutableListOf<String>()
        var deletedCalls = 0
        var backCalls = 0
        var printPreviewCalls = 0
        val renumberCalls = mutableListOf<String>()

        val viewModel: InvoiceDetailViewModel = InvoiceDetailViewModel(
            companyId = "company-1",
            role = role,
            invoiceId = "inv-1",
            loadDetail = { _, _ -> detail },
            deleteInvoice = { _, _, _ ->
                deleteCalls++
                deleteResult
            },
            isLocallyOnlyInvoice = { _, _ -> locallyOnly },
            renumberInvoice = { _, _, _, no ->
                renumberCalls += no
                renumberResult
            },
        )

        init {
            // partyId is baked into the fixture; the param lets the
            // no-customer test override the whole detail instead.
            @Suppress("UNUSED_EXPRESSION") partyId
        }

        fun setContent() {
            composeRule.setContent {
                ShoppiTheme {
                    InvoiceDetailScreen(
                        viewModel = viewModel,
                        onOpenCustomer = { openedCustomers += it },
                        onReceivePayment = { receivedPayments += it },
                        onDeleted = { deletedCalls++ },
                        onBack = { backCalls++ },
                        onPrintPreview = { printPreviewCalls++ },
                    )
                }
            }
        }
    }

    private fun fixtureDetail(partyId: String? = "cust-1") = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-1",
            invoiceNo = "INV-2026-001",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 118000L,
            amountPaidPaise = 59000L,
            balanceDuePaise = 59000L,
            paymentStatus = PaymentStatus.PARTIAL,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
            phone = "9800000001",
            address = "12 MG Road",
            gstin = "19ABCDE1234F1Z5",
            stateName = "West Bengal",
            stateCode = "19",
            placeOfSupplyName = "West Bengal",
            placeOfSupplyCode = "19",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100000L,
        cgstTotalPaise = 9000L,
        sgstTotalPaise = 9000L,
        igstTotalPaise = 0L,
        roundOffPaise = 0L,
        partyId = partyId,
        sellerName = "Test Store",
        sellerGstin = "19ABCDE1234F1Z5",
        sellerAddressLines = listOf("1 Main St", "Kolkata"),
        sellerStateName = "West Bengal",
        lines = listOf(
            StoredInvoiceLine(
                id = "stored-1",
                position = 1,
                itemId = "item-1",
                description = "Samsung Fridge",
                modelNo = "RT28",
                hsnSac = "8418",
                quantityMilli = 2000L,
                unit = "Nos",
                rateInclusivePaise = 59000L,
                gstRatePercent = 18,
                discountBps = 0,
                taxableAmountPaise = 100000L,
                cgstAmountPaise = 9000L,
                sgstAmountPaise = 9000L,
                igstAmountPaise = 0L,
                lineTotalPaise = 118000L,
                serials = listOf("SER1", "SER2"),
                isStockTracked = true,
                serviceNote = null,
            ),
            StoredInvoiceLine(
                id = "stored-2",
                position = 2,
                itemId = null,
                description = "Service",
                modelNo = null,
                hsnSac = "9987",
                quantityMilli = 1000L,
                unit = "Nos",
                rateInclusivePaise = 0L,
                gstRatePercent = 18,
                discountBps = 0,
                taxableAmountPaise = 0L,
                cgstAmountPaise = 0L,
                sgstAmountPaise = 0L,
                igstAmountPaise = 0L,
                lineTotalPaise = 0L,
                serials = emptyList(),
                isStockTracked = false,
                serviceNote = "Installation",
            ),
        ),
    )

    @Test
    fun snapshotSellerBuyerLinesSerialsAndTotalsRender() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        // Seller snapshot block.
        composeRule.onNodeWithTag("sellerBlock").assertIsDisplayed()
        composeRule.onNodeWithText("Test Store").assertIsDisplayed()
        composeRule.onNodeWithText("1 Main St").assertIsDisplayed()
        // Buyer snapshot block.
        composeRule.onNodeWithTag("buyerBlock").assertIsDisplayed()
        composeRule.onNodeWithText("Asha Traders").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("West Bengal").fetchSemanticsNodes().isNotEmpty())
        // Header identity + derived status with icon and text.
        composeRule.onNodeWithText("INV-2026-001").assertIsDisplayed()
        composeRule.onNodeWithText("10-Dec-26").assertIsDisplayed()
        composeRule.onNodeWithText("Cash / UPI").assertIsDisplayed()
        composeRule.onNodeWithText("Partial", substring = true).assertIsDisplayed()
        // Money: paid, balance, grand.
        assertTrue(
            composeRule.onAllNodesWithText(Money(59000L).formatInr(), substring = true)
                .fetchSemanticsNodes().size >= 2,
        )
        // Lines with serials and service note.
        composeRule.onNodeWithTag("lineRow-stored-1").assertExists()
        composeRule.onNodeWithText("Samsung Fridge").assertIsDisplayed()
        composeRule.onNodeWithText("SER1").assertIsDisplayed()
        composeRule.onNodeWithText("SER2").assertIsDisplayed()
        composeRule.onNodeWithText("Installation").assertExists()
        // Stored totals + rate summary.
        assertTrue(
            composeRule.onAllNodesWithText(Money(118000L).formatInr(), substring = true)
                .fetchSemanticsNodes().size >= 2,
        )
        assertTrue(
            composeRule.onAllNodesWithText("18%", substring = true)
                .fetchSemanticsNodes().size >= 2,
        )
    }

    @Test
    fun editNumberHiddenForSyncedInvoice() {
        val harness = Harness(locallyOnly = false)
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editInvoiceNumberButton").assertDoesNotExist()
    }

    @Test
    fun editNumberVisibleForLocallyOnlyInvoiceAndDialogSavesNewNumber() {
        val harness = Harness(locallyOnly = true)
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editInvoiceNumberButton").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editNumberDialog").assertExists()
        composeRule.onNodeWithTag("editNumberField").performTextReplacement("INV/2026-009")
        composeRule.onNodeWithTag("editNumberSaveButton").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("INV/2026-009"), harness.renumberCalls)
        composeRule.onNodeWithTag("editNumberDialog").assertDoesNotExist()
        composeRule.onNodeWithText("INV/2026-009").assertIsDisplayed()
        composeRule.onNodeWithTag("editNumberNotice").assertExists()
    }

    @Test
    fun editNumberErrorKeepsDialogOpenWithMessage() {
        val harness = Harness(
            locallyOnly = true,
            renumberResult = RenumberInvoiceResult.Error(
                com.shoppi.data.invoice.InvoiceErrorCode.DUPLICATE_INVOICE_NO,
                "Invoice number INV/2026-009 is already in use. Choose a different number.",
            ),
        )
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editInvoiceNumberButton").performScrollTo().performClick()
        composeRule.onNodeWithTag("editNumberField").performTextReplacement("INV/2026-009")
        composeRule.onNodeWithTag("editNumberSaveButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editNumberDialog").assertExists()
        composeRule.onNodeWithText("already in use", substring = true).assertExists()
    }

    @Test
    fun viewCustomerShownWhenPartyLinked() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("viewCustomerButton").assertExists()
        composeRule.onNodeWithTag("viewCustomerButton").performClick()
        assertEquals(listOf("cust-1"), harness.openedCustomers)
    }

    @Test
    fun viewCustomerHiddenWhenWalkIn() {
        val harness = Harness(detail = fixtureDetail(partyId = null))
        harness.setContent()
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithTag("viewCustomerButton").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun deleteConfirmCallsOnDeleted() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("deleteInvoiceButton").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("deleteConfirmDialog").assertExists()
                composeRule.onNodeWithText("stock will be restored", substring = true).assertIsDisplayed()

        composeRule.onAllNodesWithText("Delete invoice").onLast().performClick()
        composeRule.waitForIdle()

        assertEquals(1, harness.deleteCalls)
        assertEquals(1, harness.deletedCalls)
    }

    @Test
    fun deleteDismissDoesNotDelete() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("deleteInvoiceButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("Cancel").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        assertEquals(0, harness.deleteCalls)
        assertEquals(0, harness.deletedCalls)
    }

    @Test
    fun deleteFailureRendersInSheetAndStays() {
        val harness = Harness()
        harness.deleteResult = DeleteInvoiceResult.Error(
            InvoiceErrorCode.HAS_HISTORY, "Receipts are applied to this invoice.",
        )
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("deleteInvoiceButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("deleteConfirmDialog").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithText("Delete invoice").onLast().performClick()
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("deleteErrorCard").fetchSemanticsNodes().isNotEmpty()
        }
        // The banner is pinned in the viewport (Task C12 fix round): no
        // performScrollTo — match the new deleteFailureBannerStays... pin.
        composeRule.onNodeWithTag("deleteErrorCard").assertIsDisplayed()
        composeRule.onNodeWithText("Receipts are applied to this invoice.").assertIsDisplayed()
        assertEquals(0, harness.deletedCalls)
    }

    @Test
    fun nonAdminSeesNoDeleteAction() {
        val harness = Harness(role = Role.INVENTOR)
        harness.setContent()
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithTag("deleteInvoiceButton").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun missingInvoiceShowsNotFound() {
        val harness = Harness(detail = null)
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detailNotFound").assertIsDisplayed()
    }

    @Test
    fun printPreviewButtonShownWhenLoadedAndClickFiresCallback() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detailPrintButton").assertIsDisplayed()
        composeRule.onNodeWithText("Print / Share").assertIsDisplayed()
        composeRule.onNodeWithTag("detailPrintButton").performClick()
        assertEquals(1, harness.printPreviewCalls)
    }

    @Test
    fun printPreviewButtonHiddenWhenNotFound() {
        val harness = Harness(detail = null)
        harness.setContent()
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithTag("detailPrintButton").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun backButtonCallsOnBack() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detailBackButton").performClick()
        assertEquals(1, harness.backCalls)
    }

    @Test
    fun receivePaymentShownWhenLinkedAndBalanceDueAndClickPassesPartyId() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("receivePaymentButton").assertExists()
        composeRule.onNodeWithTag("receivePaymentButton").performClick()
        assertEquals(listOf("cust-1"), harness.receivedPayments)
    }

    @Test
    fun receivePaymentHiddenWhenWalkIn() {
        val harness = Harness(detail = fixtureDetail(partyId = null))
        harness.setContent()
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithTag("receivePaymentButton").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun receivePaymentHiddenWhenFullyPaid() {
        val paidDetail = fixtureDetail()
        val paid = paidDetail.copy(
            invoice = paidDetail.invoice.copy(
                amountPaidPaise = 118000L,
                balanceDuePaise = 0L,
                paymentStatus = PaymentStatus.PAID,
            ),
        )
        val harness = Harness(detail = paid)
        harness.setContent()
        composeRule.waitForIdle()

        assertTrue(
            composeRule.onAllNodesWithTag("receivePaymentButton").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun deleteFailureBannerStaysInViewportAfterContentScrolled() {
        // Task C12 (web `toast.error` on failed delete, app.invoices.tsx:196):
        // the error must be perceivable without sighted scrolling. It is a
        // persistent banner OUTSIDE the scrollable detail, so a failure
        // raised after scrolling down to Delete is already in the viewport —
        // no `performScrollTo` needed to observe it.
        val harness = Harness()
        harness.deleteResult = DeleteInvoiceResult.Error(
            InvoiceErrorCode.HAS_HISTORY, "Receipts are applied to this invoice.",
        )
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("deleteInvoiceButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("deleteConfirmDialog").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithText("Delete invoice").onLast().performClick()
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("deleteErrorCard").fetchSemanticsNodes().isNotEmpty()
        }
        // Deliberately no performScrollTo(): the banner is pinned in view.
        composeRule.onNodeWithTag("deleteErrorCard").assertIsDisplayed()
        composeRule.onNodeWithText("Receipts are applied to this invoice.").assertIsDisplayed()
        assertEquals(0, harness.deletedCalls)
    }

    @Test
    fun deleteFailureBannerIsAssertiveLiveRegion() {
        // The same error must be exposed to accessibility as an assertive
        // live region so a screen-reader user hears it without sighted
        // scrolling (web toast is announced via its status role).
        val harness = Harness()
        harness.deleteResult = DeleteInvoiceResult.Error(
            InvoiceErrorCode.HAS_HISTORY, "Receipts are applied to this invoice.",
        )
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("deleteInvoiceButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("deleteConfirmDialog").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithText("Delete invoice").onLast().performClick()
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("deleteErrorCard").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("deleteErrorCard").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.LiveRegion,
                LiveRegionMode.Assertive,
            ),
        )
    }
}
