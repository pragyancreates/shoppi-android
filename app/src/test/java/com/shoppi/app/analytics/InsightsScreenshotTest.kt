package com.shoppi.app.analytics

import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.analytics.InsightsScreen
import com.shoppi.feature.analytics.InsightsUiState
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.AnomalySeverity
import com.shoppi.model.analytics.AnomalyType
import com.shoppi.model.analytics.ConfidenceLevel
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.DemandSeries
import com.shoppi.model.analytics.ForecastSummaryMetrics
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.analytics.demandSeries
import com.shoppi.model.stock.AnalyticsMovementKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Insights Roborazzi baselines (M19 Task 9): the stateless
 * InsightsScreen over a ready fixture state on phone (390dp) and
 * tablet (1280dp true-width), light theme — the brief's minimum
 * set. Baselines live in :app with every other screenshot suite
 * because only :app applies the Roborazzi plugin; the screen and
 * cards are the public feature composables.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class InsightsScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test fun insightsPhoneLight() = capture(darkTheme = false, file = "insights-phone-light.png")

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun insightsTabletLight() = capture(darkTheme = false, file = "insights-tablet-light.png")

    private fun capture(darkTheme: Boolean, file: String) {
        compose.setContent {
            ShoppiTheme(darkTheme = darkTheme) {
                InsightsScreen(
                    state = fixtureState(),
                    onUrgencySelected = {},
                    onConfidenceSelected = {},
                    onSortSelected = {},
                    onShowDismissedChange = {},
                    onAnomalySeveritySelected = {},
                    onAnomalyTypeSelected = {},
                    onForecastItemSelected = {},
                    onApply = { false },
                    onDismissReorder = {},
                    onDismissAnomaly = {},
                    onUndo = {},
                    onMessageShown = {},
                    onItemTap = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("insights-card-atrisk-value", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("insights-card-atrisk-value", useUnmergedTree = true)
            .assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun lite(
        id: String, name: String, sku: String, stockMilli: Long, reorderMilli: Long,
    ) = AnalyticsItemLite(
        id = id, name = name, sku = sku, status = "active", categoryId = null,
        supplierId = "sup-1", currentStockMilli = stockMilli,
        reorderPointMilli = reorderMilli, costPricePaise = 1_000,
    )

    private fun fixtureState(): InsightsUiState {
        val alpha = lite("item-a", "Alpha Mouse", "A-1", 7_000, 0)
        val bravo = lite("item-b", "Bravo Cable", "B-1", 6_000, 40_000)
        val echo = lite("item-e", "Echo Lamp", "E-1", 5_000, 10_000)
        val hotel = lite("item-f", "Hotel Fan", "H-1", 0, 0).copy(status = "archived")
        val demand: DemandSeries = demandSeries(
            item = alpha,
            movements = listOf(
                ReorderMovementInput(
                    id = "a-ship", itemId = "item-a",
                    kind = AnalyticsMovementKind.SHIPPED,
                    quantityMilli = -90_000, createdAtMillis = NOW - 10 * DAY_MS,
                ),
                ReorderMovementInput(
                    id = "a-rec", itemId = "item-a",
                    kind = AnalyticsMovementKind.RECEIVED,
                    quantityMilli = 50_000, createdAtMillis = NOW - 20 * DAY_MS,
                ),
            ),
            nowMillis = NOW,
        )
        val alphaAnalysis = ReorderAnalysis(
            itemId = "item-a", itemName = "Alpha Mouse", sku = "A-1",
            currentStockMilli = 7_000, currentReorderPointMilli = 0,
            currentReorderQuantityMilli = 0,
            suggestedReorderPointMilli = 44_440, suggestedReorderQuantityMilli = 37_000,
            avgDailyConsumptionMilli = 1_000.0, daysUntilStockout = 7,
            confidence = ConfidenceLevel.HIGH, leadTimeDays = 7,
        )
        val echoAnalysis = ReorderAnalysis(
            itemId = "item-e", itemName = "Echo Lamp", sku = "E-1",
            currentStockMilli = 5_000, currentReorderPointMilli = 10_000,
            currentReorderQuantityMilli = 0,
            suggestedReorderPointMilli = null, suggestedReorderQuantityMilli = null,
            avgDailyConsumptionMilli = 1_000.0, daysUntilStockout = 5,
            confidence = ConfidenceLevel.LOW, leadTimeDays = null,
        )
        val spike = AnomalyAlert(
            movementId = "f-ship", itemId = "item-f",
            type = AnomalyType.QUANTITY_SPIKE, severity = AnomalySeverity.CRITICAL,
            title = "Quantity spike: 20 units",
            description = "This movement of 20 units is 20.0\u00D7 the average of 1 units for this item.",
            detectedAtMillis = NOW - 5 * DAY_MS,
        )
        return InsightsUiState(
            canViewAnalytics = true,
            isLoading = false,
            forecastSummary = ForecastSummaryMetrics(5, 9, 149_000, 3),
            analyses = listOf(alphaAnalysis, echoAnalysis),
            anomalies = listOf(spike),
            allAnomalies = listOf(spike),
            activeItems = listOf(alpha, bravo, echo),
            itemsById = listOf(alpha, bravo, echo, hotel).associateBy { it.id },
            selectedForecastItemId = "item-a",
            demandSeries = demand,
        )
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        val NOW: Long = LocalDateTime.of(2026, 12, 14, 12, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

}