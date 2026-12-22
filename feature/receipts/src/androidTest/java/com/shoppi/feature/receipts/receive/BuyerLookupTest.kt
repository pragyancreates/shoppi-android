package com.shoppi.feature.receipts.receive

import android.os.SystemClock.elapsedRealtime
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test

class BuyerLookupTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun paymentSearchAtScale() {
        val rows = List(2000) {
            CustomerDebtSummary(
                "$it", if (it == 1999) "Zebra Traders" else "Customer $it",
                null, null, null, null, null, null, null,
                0, 0, 0, 0, 0, null, null, true,
            )
        }
        val vm = ReceivePaymentViewModel(
            companyId = "company", role = Role.ADMIN,
            createReceipt = { _, _, _ -> error("Unexpected submission") },
            observeCustomers = { flowOf(rows) },
            customerById = { _, _ -> null },
            observeOutstanding = { _, _ -> error("Unexpected selection") },
        )
        compose.setContent {
            ShoppiTheme {
                ReceivePaymentScreen(
                    vm.uiState.collectAsState().value, vm::onSearchChange, vm::onCustomerSelected,
                    vm::onCustomerCleared, {}, {}, {}, {}, {}, {}, {},
                )
            }
        }
        compose.onNodeWithTag("receiveCustomerRow-0").assertIsDisplayed()
        val field = compose.onNodeWithTag("receiveCustomerField")
        val start = elapsedRealtime()
        field.performTextReplacement("Zebra")
        field.assertTextContains("Zebra")
        val echo = elapsedRealtime() - start
        compose.waitUntil(15000) {
            compose.onAllNodesWithTag("receiveCustomerRow-1999").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("receiveCustomerRow-1999").assertIsDisplayed()
        android.util.Log.i("BuyerTiming", "Payment echo=$echo result=${elapsedRealtime() - start} ms")
    }
}
