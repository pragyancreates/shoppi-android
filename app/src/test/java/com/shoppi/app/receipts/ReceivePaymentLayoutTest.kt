package com.shoppi.app.receipts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.receipt.ReceiptResult
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.receipts.receive.ReceivePaymentScreen
import com.shoppi.feature.receipts.receive.ReceivePaymentUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w1280dp-h800dp")
class ReceivePaymentLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun wideFormIsCenteredAndKeepsEnteredAmountWhenPaneShrinks() {
        val paneWidth = mutableStateOf(900.dp)
        val state = mutableStateOf(ReceivePaymentUiState(dateIso = "2026-12-19", amountText = "189.50"))
        compose.setContent {
            ShoppiTheme {
                Box(Modifier.width(paneWidth.value)) {
                    ReceivePaymentScreen(
                        state = state.value,
                        onSearchChange = {},
                        onCustomerSelected = {},
                        onCustomerCleared = {},
                        onDateChange = {},
                        onModeChange = {},
                        onAmountChange = { state.value = state.value.copy(amountText = it) },
                        onNoteChange = {},
                        onSubmit = {},
                        onPrintReceipt = {},
                        onDone = {},
                    )
                }
            }
        }

        val amount = compose.onNodeWithTag("receiveAmountField")
        val wideBounds = amount.getUnclippedBoundsInRoot()
        assertThat((wideBounds.right - wideBounds.left).value).isWithin(1f).of(528f)
        assertThat(wideBounds.left.value).isWithin(1f).of(186f)
        amount.performTextReplacement("725.25")

        for (width in listOf(1280, 840, 839, 600, 599)) {
            compose.runOnIdle { paneWidth.value = width.dp }
            val bounds = amount.getUnclippedBoundsInRoot()
            assertThat((bounds.right - bounds.left).value).isWithin(1f).of(528f)
            assertThat(bounds.left.value).isWithin(1f).of((width - 528) / 2f)
            amount.assertTextContains("725.25")
        }

        compose.runOnIdle { paneWidth.value = 328.dp }
        val narrowBounds = amount.getUnclippedBoundsInRoot()
        assertThat((narrowBounds.right - narrowBounds.left).value).isWithin(1f).of(296f)
        assertThat(narrowBounds.left.value).isWithin(1f).of(16f)
        amount.assertTextContains("725.25")
    }

    @Test
    fun oneInlineFailureRegionThenSavedPanelKeepsPrintAndDoneCallbacks() {
        val state = mutableStateOf(ReceivePaymentUiState(errorMessage = "Unable to save receipt"))
        val result = ReceiptResult(
            receiptId = "saved-id",
            receiptNo = "RCPT/123",
            receiptDateIso = "2026-12-19",
            amountPaise = 18950L,
            paymentMode = "Cash",
            note = null,
            allocations = emptyList(),
            totalDebtAfterPaise = 0L,
            duplicate = false,
        )
        var printedId: String? = null
        var doneCount = 0
        compose.setContent {
            ShoppiTheme {
                ReceivePaymentScreen(
                    state = state.value,
                    onSearchChange = {},
                    onCustomerSelected = {},
                    onCustomerCleared = {},
                    onDateChange = {},
                    onModeChange = {},
                    onAmountChange = {},
                    onNoteChange = {},
                    onSubmit = {},
                    onPrintReceipt = { printedId = it },
                    onDone = { doneCount++ },
                )
            }
        }

        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.onNodeWithTag("receiveErrorText").assert(polite)
        compose.onAllNodes(polite, useUnmergedTree = true).assertCountEquals(1)

        compose.runOnIdle { state.value = ReceivePaymentUiState(savedResult = result) }
        compose.onNodeWithTag("receiveErrorText").assertDoesNotExist()
        val savedBounds = compose.onNodeWithTag("savedReceiptPanel").getUnclippedBoundsInRoot()
        assertThat((savedBounds.right - savedBounds.left).value).isAtMost(560f)
        compose.onNodeWithTag("savedPrintButton").performScrollTo().performClick()
        compose.onNodeWithTag("savedDoneButton").performScrollTo().performClick()
        compose.runOnIdle {
            assertThat(printedId).isEqualTo(result.receiptId)
            assertThat(doneCount).isEqualTo(1)
        }
    }
}
