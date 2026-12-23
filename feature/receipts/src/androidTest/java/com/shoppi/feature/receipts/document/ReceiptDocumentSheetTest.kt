package com.shoppi.feature.receipts.document

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import com.shoppi.designsystem.components.DocumentPreviewTestTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ReceiptDocumentSheet device tests (M13 Task 9, spec section 9):
 * the planned A5 sheet renders the multi-page allocation fixture
 * (34 allocations -> 2 pages per the Task 8 plan: 20 rows on page 1,
 * 14 on page 2 with the signature block), page indicators and the
 * footer disclaimer on every page.
 */
@RunWith(AndroidJUnit4::class)
class ReceiptDocumentSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun baselineDocument(allocations: List<ReceiptAllocationRow>) = ReceiptDocument(
        companyName = "Test Store",
        companyAddressRows = listOf("1 Main St"),
        companyGstin = "18ABCDE1234F1Z5",
        companyPhone = null,
        companyEmail = null,
        customerName = "Asha Traders",
        customerPhone = "9800000001",
        receiptNo = "RCPT/20261213/001",
        dateLabel = "13-Dec-26",
        amountPaise = allocations.sumOf { it.amountPaise },
        amountInWords = "INR Three Hundred Forty Only",
        paymentMode = "Cash",
        note = null,
        allocations = allocations,
        appliedTotalPaise = allocations.sumOf { it.amountPaise },
    )

    private fun allocations(count: Int): List<ReceiptAllocationRow> =
        (1..count).map {
            ReceiptAllocationRow("INV/2026/${it.toString().padStart(3, '0')}", 1_000L)
        }

    private fun setSheet(document: ReceiptDocument, plan: ReceiptPlan) {
        composeRule.setContent {
            ShoppiTheme {
                Column(
                    modifier = androidx.compose.ui.Modifier
                        .fillMaxSize(),
                ) {
                    ReceiptDocumentSheet(document = document, plan = plan)
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun singlePageRendersTitleAmountWordsAndAllocations() {
        val document = baselineDocument(
            allocations = listOf(
                ReceiptAllocationRow("Opening balance", 50_000L),
                ReceiptAllocationRow("INV/2026/001", 50_000L),
            ),
        )
        val plan = ReceiptLayoutPlan.calculate(document)
        assertTrue(plan.pages.size == 1)
        setSheet(document, plan)

        composeRule.onNodeWithTag("receiptDocumentPage-1").assertExists()
        composeRule.onNodeWithText("RECEIPT").assertExists()
        composeRule.onNodeWithText("Test Store").assertIsDisplayed()
        composeRule.onNodeWithText("Asha Traders").assertIsDisplayed()
        composeRule.onNodeWithText("Opening balance").assertIsDisplayed()
        composeRule.onNodeWithText("Total applied to dues").assertIsDisplayed()
        composeRule.onNodeWithText(RECEIPT_FOOTER_TEXT).assertIsDisplayed()
        composeRule.onNodeWithText("Page 1 of 1").assertIsDisplayed()
    }

    @Test
    fun multiPageFixtureRendersSecondPageWithLateAllocationsAndSignature() {
        val document = baselineDocument(allocations = allocations(34))
        val plan = ReceiptLayoutPlan.calculate(document)
        assertTrue(plan.pages.size == 2)
        setSheet(document, plan)

        composeRule.onNodeWithTag("receiptDocumentPage-1").assertExists()
        composeRule.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(1)
        composeRule.onNodeWithTag("receiptDocumentPage-2")
            .performScrollTo()
            .assertIsDisplayed()

        // First allocation of page 2 and the last allocation overall.
        composeRule.onNodeWithText("INV/2026/021")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("INV/2026/034")
            .performScrollTo()
            .assertIsDisplayed()

        // Page indicator + footer disclaimer on the second page.
        composeRule.onNodeWithText("Page 2 of 2")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Total applied to dues")
            .performScrollTo()
            .assertIsDisplayed()

        for (index in 0..1) {
            composeRule.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(index)
            composeRule.onNode(
                hasText(RECEIPT_FOOTER_TEXT) and hasAnyAncestor(hasTestTag("receiptDocumentPage-${index + 1}")),
            ).assertExists()
        }
    }

    /**
     * Fix round 1 (Important 1): a long allocation label (~300pt at
     * 8pt, wider than the pinned 239.53pt label column) must break
     * onto a second line in the preview at the SAME nominal width
     * as the PDF renderer (`ALLOCATION_LABEL_WIDTH_PT`), not at the
     * wider weighted width. Pinned by bounds ratios: label width /
     * page width = 239.53/419.53 ≈ 0.571, and label height/width
     * ≈ 20.8/239.53 ≈ 0.087 for exactly two 8pt lines. The next
     * row and the signature block must start below the expanded
     * row (never-discard in the sheet's natural stacking).
     */
    @Test
    fun longAllocationLabelWrapsAtPinnedWidthInsideExpandedRow() {
        val longLabel =
            "INV/2026/001 Extended Customer Reference Alpha Bravo Charlie Delta Echo Foxtrot Golf"
        val document = baselineDocument(
            allocations = listOf(
                ReceiptAllocationRow(longLabel, 50_000L),
                ReceiptAllocationRow("INV/2026/002", 50_000L),
            ),
        )
        val plan = ReceiptLayoutPlan.calculate(document)
        assertTrue(plan.pages.size == 1)
        setSheet(document, plan)

        val page = composeRule.onNodeWithTag("receiptDocumentPage-1")
            .fetchSemanticsNode().boundsInRoot
        val label = composeRule.onNodeWithText(longLabel)
            .fetchSemanticsNode().boundsInRoot

        val widthRatio = label.width / page.width
        assertTrue(
            "label width ratio $widthRatio (expected ~0.571 pinned 239.53/419.53)",
            widthRatio in 0.53f..0.62f,
        )
        val heightRatio = label.height / label.width
        assertTrue(
            "label height/width ratio $heightRatio (expected ~0.087 for two lines)",
            heightRatio in 0.065f..0.12f,
        )

        // Next allocation row starts at/below the expanded row's
        // second line (its bottom), and the signature block starts
        // at/below the next row.
        val nextRowBounds = composeRule.onNodeWithText("INV/2026/002")
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "next row top ${nextRowBounds.top} < long label bottom ${label.bottom}",
            nextRowBounds.top >= label.bottom - 1f,
        )
        val signatureBounds = composeRule.onNodeWithText("Total applied to dues")
            .performScrollTo()
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "signature top ${signatureBounds.top} < next row bottom ${nextRowBounds.bottom}",
            signatureBounds.top >= nextRowBounds.bottom - 1f,
        )
    }
}
