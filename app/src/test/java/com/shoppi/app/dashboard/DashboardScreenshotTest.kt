package com.shoppi.app.dashboard

import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performScrollToKey
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.data.dashboard.NeedsAttentionData
import com.shoppi.data.dashboard.NeedsAttentionItem
import com.shoppi.data.dashboard.PoPanelCounts
import com.shoppi.data.dashboard.RecentMovement
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.dashboard.DashboardPermissions
import com.shoppi.feature.dashboard.DashboardScreen
import com.shoppi.feature.dashboard.DashboardSectionState
import com.shoppi.feature.dashboard.DashboardUiState
import com.shoppi.feature.dashboard.QuickAddChipUi
import com.shoppi.feature.dashboard.QuickAddUiData
import com.shoppi.model.dashboard.StockSummary
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Dashboard Roborazzi baselines (M18 Task 4): the stateless
 * DashboardScreen over a ready fixture state on phone and tablet
 * (1280dp true-width Robolectric per the catalog precedent), light
 * plus a dark phone spot-check. Baselines live in :app with every
 * other screenshot suite because only :app applies the Roborazzi
 * plugin; the screen itself is the public feature composable.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class DashboardScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun offscreenSectionsAreLazyAndReturnAtTheSavedTabPosition() {
        val visible = mutableStateOf(true)
        val source = MutableStateFlow(fixtureState())
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            if (visible.value) holder.SaveableStateProvider("dashboard") {
                ShoppiTheme {
                    DashboardScreen(
                        state = source,
                        onMetricTap = {}, onItemTap = {}, onCreatePo = {}, onLogReceipt = {},
                        onOpenPurchaseOrders = {}, onOpenDaybook = {}, onQuickAddPreset = {},
                        onRetry = {}, modifier = Modifier.height(240.dp),
                    )
                }
            }
        }
        val activity = compose.onNodeWithTag("activity-row-0")
        activity.assertDoesNotExist()
        compose.onNodeWithTag("dashboard-list").performScrollToKey("activity")
        activity.assertIsDisplayed()
        val y = activity.fetchSemanticsNode().positionInRoot.y
        compose.runOnIdle { visible.value = false }
        activity.assertDoesNotExist()
        compose.runOnIdle { visible.value = true }
        activity.assertIsDisplayed()
        org.junit.Assert.assertEquals(y, activity.fetchSemanticsNode().positionInRoot.y, 1f)
    }

    @Test fun dashboardPhoneLight() = capture(darkTheme = false, file = "dashboard-phone-light.png")

    @Test fun dashboardPhoneDark() = capture(darkTheme = true, file = "dashboard-phone-dark.png")

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun dashboardTabletLight() = capture(darkTheme = false, file = "dashboard-tablet-light.png")

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun dashboardTabletDark() = capture(darkTheme = true, file = "dashboard-tablet-dark.png")

    private fun capture(darkTheme: Boolean, file: String) {
        compose.setContent {
            ShoppiTheme(darkTheme = darkTheme) {
                DashboardScreen(
                    state = remember { MutableStateFlow(fixtureState()) },
                    onMetricTap = {},
                    onItemTap = {},
                    onCreatePo = {},
                    onLogReceipt = {},
                    onOpenPurchaseOrders = {},
                    onOpenDaybook = {},
                    onQuickAddPreset = {},
                    onRetry = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("metric-total-value", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("metric-total-value", useUnmergedTree = true).assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun fixtureState(): DashboardUiState = DashboardUiState(
        greeting = "Good afternoon, Aarav.",
        permissions = DashboardPermissions(canCreateItem = true, canCreatePo = true, canLogReceipt = true),
        metrics = DashboardSectionState.Ready(
            StockSummary(total = 12, inStock = 7, lowStock = 3, outOfStock = 2),
        ),
        needsAttention = DashboardSectionState.Ready(
            NeedsAttentionData(
                outItems = listOf(
                    NeedsAttentionItem(
                        id = "item-out-1", name = "Ceiling Fan", sku = "FAN-1200",
                        stockMilli = 0, reorderMilli = 10_000, supplierId = "supplier-1",
                    ),
                    NeedsAttentionItem(
                        id = "item-out-2", name = "LED Bulb 9W", sku = "BULB-9W",
                        stockMilli = 0, reorderMilli = 50_000, supplierId = null,
                    ),
                ),
                lowItems = listOf(
                    NeedsAttentionItem(
                        id = "item-low-1", name = "Copper Wire 1.5mm", sku = "WIRE-15",
                        stockMilli = 5_000, reorderMilli = 10_000, supplierId = null,
                    ),
                    NeedsAttentionItem(
                        id = "item-low-2", name = "Switch Plate", sku = "SW-01",
                        stockMilli = 2_000, reorderMilli = 10_000, supplierId = "supplier-1",
                    ),
                ),
            ),
        ),
        poCounts = DashboardSectionState.Ready(PoPanelCounts(pendingCount = 2, overdueCount = 1)),
        recentActivity = DashboardSectionState.Ready(
            listOf(
                RecentMovement(
                    itemId = "item-1", itemName = "Ceiling Fan", itemUnit = "Nos", typeWire = "purchase",
                    quantityMilli = 20_000, performedBy = null, createdAtMillis = 1_767_000_000_000L,
                ),
                RecentMovement(
                    itemId = "item-2", itemName = "LED Bulb 9W", itemUnit = "Nos", typeWire = "sale",
                    quantityMilli = -3_000, performedBy = null, createdAtMillis = 1_766_900_000_000L,
                ),
                RecentMovement(
                    itemId = "item-3", itemName = "Copper Wire 1.5mm", itemUnit = "Mtr", typeWire = "adjustment",
                    quantityMilli = 1_500, performedBy = null, createdAtMillis = 1_766_800_000_000L,
                ),
            ),
        ),
        quickAdd = DashboardSectionState.Ready(
            QuickAddUiData(
                chips = listOf(
                    QuickAddChipUi(key = "television", label = "Television", isCustom = false),
                    QuickAddChipUi(key = "custom_fan", label = "My Fans", isCustom = true),
                    QuickAddChipUi(key = "radio", label = "Radio", isCustom = false),
                ),
                enabledTotal = 5,
            ),
        ),
    )
}
