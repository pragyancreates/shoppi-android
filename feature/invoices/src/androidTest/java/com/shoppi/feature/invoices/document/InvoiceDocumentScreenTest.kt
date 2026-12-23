package com.shoppi.feature.invoices.document

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import com.shoppi.designsystem.components.DocumentPreviewTestTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.StoredInvoiceLine
import com.shoppi.designsystem.theme.ShoppiTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Invoice document preview screen tests (M12 Task 6, spec
 * sections 7/9): the planned sheet renders grand total, amount
 * in words and invoice number; Print/Share/Save are enabled once
 * loaded and invoke their callbacks with the document + plan;
 * loading / not-found / load-error states carry their tags.
 * Harness mirrors InvoiceDetailScreenTest (seam ViewModel inside
 * ShoppiTheme).
 */
@RunWith(AndroidJUnit4::class)
class InvoiceDocumentScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private inner class Harness(
        loadDetail: suspend (String, String) -> InvoiceDetail?,
    ) {
        val printed = mutableListOf<Pair<InvoiceDocument, InvoiceLayoutPlan>>()
        val shared = mutableListOf<Pair<InvoiceDocument, InvoiceLayoutPlan>>()
        val saved = mutableListOf<Pair<InvoiceDocument, InvoiceLayoutPlan>>()
        var backCalls = 0

        val viewModel: InvoiceDocumentViewModel = InvoiceDocumentViewModel(
            companyId = "company-1",
            invoiceId = "inv-1",
            loadDetail = loadDetail,
        )

        fun setContent() {
            composeRule.setContent {
                ShoppiTheme {
                    InvoiceDocumentScreen(
                        viewModel = viewModel,
                        onBack = { backCalls++ },
                        onPrint = { doc, plan -> printed += doc to plan },
                        onShare = { doc, plan -> shared += doc to plan },
                        onSave = { doc, plan -> saved += doc to plan },
                    )
                }
            }
        }

        fun awaitPage(pageTag: String = "documentPage-1") {
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithTag(pageTag).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
        }
    }

    private fun multiPageDetail() = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-30",
            invoiceNo = "INV-2026-030",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 118000L * 30,
            amountPaidPaise = 0L,
            balanceDuePaise = 118000L * 30,
            paymentStatus = PaymentStatus.UNPAID,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
            phone = "",
            address = "",
            gstin = "",
            stateName = "West Bengal",
            stateCode = "19",
            placeOfSupplyName = "West Bengal",
            placeOfSupplyCode = "19",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100000L * 30,
        cgstTotalPaise = 9000L * 30,
        sgstTotalPaise = 9000L * 30,
        igstTotalPaise = 0L,
        roundOffPaise = 0L,
        partyId = "cust-1",
        sellerName = "Test Store",
        sellerGstin = "19ABCDE1234F1Z5",
        sellerAddressLines = listOf("1 Main St", "Kolkata"),
        sellerStateName = "West Bengal",
        lines = (1..30).map { n ->
            StoredInvoiceLine(
                id = "line-$n",
                position = n,
                itemId = "item-$n",
                description = "Synthetic line item " + n.toString().padStart(2, '0'),
                modelNo = null,
                hsnSac = null,
                quantityMilli = 1000L,
                unit = "Nos",
                rateInclusivePaise = 11800L,
                gstRatePercent = 18,
                discountBps = 0,
                taxableAmountPaise = 100000L,
                cgstAmountPaise = 9000L,
                sgstAmountPaise = 9000L,
                igstAmountPaise = 0L,
                lineTotalPaise = 118000L,
                serials = emptyList(),
                isStockTracked = false,
                serviceNote = null,
            )
        },
    )

    private fun fixtureDetail() = InvoiceDetail(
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
        partyId = "cust-1",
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
        ),
    )

    @Test
    fun fixtureRendersGrandTotalWordsInvoiceNoAndActionsInvokeCallbacks() {
        val harness = Harness(loadDetail = { _, _ -> fixtureDetail() })
        harness.setContent()
        harness.awaitPage()

        composeRule.onNodeWithTag("documentPage-1").assertExists()
        // Top-bar title carries the invoice number.
        composeRule.onNodeWithText("Tax Invoice - INV-2026-001").assertIsDisplayed()

        // Grand total (spec shorthand check kept to the amount text).
        composeRule.onNodeWithTag("documentGrandTotal")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("\u20B9 1,180")

        // Amount in words, exact single Text node.
        composeRule.onNodeWithTag("documentWords")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(
                "Amount Chargeable (in words): INR One Thousand One Hundred Eighty Only",
            )

        // Invoice number also prints on the sheet meta block.
        assertTrue(
            composeRule.onAllNodesWithText("INV-2026-001", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        composeRule.onNodeWithText("TAX INVOICE").assertExists()

        // Actions enabled once loaded; Print click invokes once.
        composeRule.onNodeWithTag("documentPrintButton").assertIsEnabled()
        composeRule.onNodeWithTag("documentShareButton").assertIsEnabled()
        composeRule.onNodeWithTag("documentSaveButton").assertIsEnabled()

        composeRule.onNodeWithTag("documentPrintButton").performClick()
        assertEquals(1, harness.printed.size)
        assertEquals("INV-2026-001", harness.printed[0].first.invoiceNo)
        assertTrue(harness.printed[0].second.pages.isNotEmpty())

        composeRule.onNodeWithTag("documentShareButton").performClick()
        assertEquals(1, harness.shared.size)
        assertEquals("INV-2026-001", harness.shared[0].first.invoiceNo)
        assertTrue(harness.shared[0].second.pages.isNotEmpty())

        composeRule.onNodeWithTag("documentSaveButton").performClick()
        assertEquals(1, harness.saved.size)
        assertEquals("INV-2026-001", harness.saved[0].first.invoiceNo)
        assertTrue(harness.saved[0].second.pages.isNotEmpty())

        composeRule.onNodeWithTag("documentBackButton").performClick()
        assertEquals(1, harness.backCalls)
    }

    @Test
    fun loadingStateShowsTagAndDisablesActions() {
        val gate = CompletableDeferred<InvoiceDetail?>()
        val harness = Harness(loadDetail = { _, _ -> gate.await() })
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("documentLoading").assertIsDisplayed()
        composeRule.onNodeWithTag("documentPrintButton").assertIsNotEnabled()
        composeRule.onNodeWithTag("documentShareButton").assertIsNotEnabled()
        composeRule.onNodeWithTag("documentSaveButton").assertIsNotEnabled()
    }

    @Test
    fun missingInvoiceShowsNotFound() {
        val harness = Harness(loadDetail = { _, _ -> null })
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("documentNotFound").assertIsDisplayed()
    }

    @Test
    fun multiPageFixtureRendersSecondPageAndGrandTotal() {
        val harness = Harness(loadDetail = { _, _ -> multiPageDetail() })
        harness.setContent()
        harness.awaitPage("documentPage-1")
        composeRule.onNodeWithTag("documentPage-1").assertExists()
        composeRule.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(1)
        composeRule.onNodeWithTag("documentPage-2")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("documentGrandTotal")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("₹ 35,400")
    }

    @Test
    fun loadFailureShowsErrorState() {
        val harness = Harness(loadDetail = { _, _ -> throw IllegalStateException("db gone") })
        harness.setContent()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("documentLoadError").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("documentLoadError").assertIsDisplayed()
    }
}
