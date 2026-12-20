package com.shoppi.feature.analytics

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.AnomalySeverity
import com.shoppi.model.analytics.AnomalyType
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.ConfidenceLevel
import com.shoppi.model.analytics.DemandSeries
import com.shoppi.model.analytics.ForecastSummaryMetrics
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.analytics.demandSeries
import com.shoppi.model.stock.AnalyticsMovementKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * InsightsScreen stateless pins (M19 Task 9): header/Beta, summary
 * metrics from fixture state, demand badge + avg-consumption copy,
 * null-lead card (notice verbatim, no Apply button), the apply
 * confirm dialog (success -> "Updated" chip, failure -> retryable
 * Apply), dismissal/item-tap emissions, urgency dropdown, the
 * shared Show Dismissed switch, empty copies, pending dashes and
 * the permission-denied state.
 */
@RunWith(AndroidJUnit4::class)
class InsightsScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val urgencyTaps = mutableListOf<UrgencyFilter>()
    private val showDismissedTaps = mutableListOf<Boolean>()
    private val forecastTaps = mutableListOf<String>()
    private val itemTaps = mutableListOf<String>()
    private val dismissedReorders = mutableListOf<ReorderAnalysis>()
    private var dismissedAnomalies = 0
    private var applyCalls = 0
    private var applyResult = true

    private fun lite(
        id: String, name: String, sku: String, stockMilli: Long, reorderMilli: Long,
    ) = AnalyticsItemLite(
        id = id, name = name, sku = sku, status = "active", categoryId = null,
        supplierId = "sup-1", currentStockMilli = stockMilli,
        reorderPointMilli = reorderMilli, costPricePaise = 1_000,
    )

    private val alphaLite = lite("item-a", "Alpha", "A-1", 7_000, 0)
    private val bravoLite = lite("item-b", "Bravo", "B-1", 6_000, 40_000)
    private val echoLite = lite("item-e", "Echo", "E-1", 5_000, 10_000)
    private val hotelLite = lite("item-f", "Hotel", "H-1", 0, 0).copy(status = "archived")

    private val alphaAnalysis = ReorderAnalysis(
        itemId = "item-a", itemName = "Alpha", sku = "A-1",
        currentStockMilli = 7_000, currentReorderPointMilli = 0,
        currentReorderQuantityMilli = 0,
        suggestedReorderPointMilli = 44_440, suggestedReorderQuantityMilli = 37_000,
        avgDailyConsumptionMilli = 1_000.0, daysUntilStockout = 7,
        confidence = ConfidenceLevel.HIGH, leadTimeDays = 7,
    )

    private val echoAnalysis = ReorderAnalysis(
        itemId = "item-e", itemName = "Echo", sku = "E-1",
        currentStockMilli = 5_000, currentReorderPointMilli = 10_000,
        currentReorderQuantityMilli = 0,
        suggestedReorderPointMilli = null, suggestedReorderQuantityMilli = null,
        avgDailyConsumptionMilli = 1_000.0, daysUntilStockout = 5,
        confidence = ConfidenceLevel.LOW, leadTimeDays = null,
    )

    private val spikeAlert = AnomalyAlert(
        movementId = "f-ship", itemId = "item-f",
        type = AnomalyType.QUANTITY_SPIKE, severity = AnomalySeverity.CRITICAL,
        title = "Quantity spike: 20 units",
        description = "This movement of 20 units is 20.0\u00D7 the average of 1 units for this item.",
        detectedAtMillis = NOW - 5 * DAY_MS,
    )

    private val freqAlert = AnomalyAlert(
        movementId = "d-adj-4", itemId = "item-b",
        type = AnomalyType.FREQUENT_ADJUSTMENTS, severity = AnomalySeverity.WARNING,
        title = "4 adjustments in 7 days",
        description = "This item has been adjusted 4 times in the last 7 days, which may indicate counting issues or process problems.",
        detectedAtMillis = NOW - 3 * DAY_MS,
    )

    private fun demandForAlpha(): DemandSeries = demandSeries(
        item = alphaLite,
        movements = listOf(
            ReorderMovementInput(
                id = "a-ship", itemId = "item-a",
                kind = AnalyticsMovementKind.SHIPPED,
                quantityMilli = -90_000, createdAtMillis = NOW - 10 * DAY_MS,
            ),
        ),
        nowMillis = NOW,
    )

    private fun fixtureState(
        analyses: List<ReorderAnalysis> = listOf(alphaAnalysis, echoAnalysis),
        anomalies: List<AnomalyAlert> = listOf(spikeAlert, freqAlert),
        allAnomalies: List<AnomalyAlert> = anomalies,
        forecastSummary: ForecastSummaryMetrics? =
            ForecastSummaryMetrics(5, 9, 149_000, 3),
        isLoading: Boolean = false,
        canViewAnalytics: Boolean = true,
        demand: DemandSeries? = demandForAlpha(),
    ): InsightsUiState = InsightsUiState(
        canViewAnalytics = canViewAnalytics,
        isLoading = isLoading,
        forecastSummary = forecastSummary,
        analyses = analyses,
        anomalies = anomalies,
        allAnomalies = allAnomalies,
        activeItems = listOf(alphaLite, bravoLite, echoLite),
        itemsById = listOf(alphaLite, bravoLite, echoLite, hotelLite).associateBy { it.id },
        selectedForecastItemId = "item-a",
        demandSeries = demand,
    )

    private fun setScreen(state: InsightsUiState) {
        composeRule.setContent {
            ShoppiTheme {
                InsightsScreen(
                    state = state,
                    onUrgencySelected = { urgencyTaps += it },
                    onConfidenceSelected = {},
                    onSortSelected = {},
                    onShowDismissedChange = { showDismissedTaps += it },
                    onAnomalySeveritySelected = {},
                    onAnomalyTypeSelected = {},
                    onForecastItemSelected = { forecastTaps += it },
                    onApply = { applyCalls++; applyResult },
                    onDismissReorder = { dismissedReorders += it },
                    onDismissAnomaly = { dismissedAnomalies++ },
                    onUndo = {},
                    onMessageShown = {},
                    onItemTap = { itemTaps += it },
                )
            }
        }
    }

    private fun scrollToText(text: String): SemanticsNodeInteraction {
        composeRule.onNodeWithTag("insights-scroll").performScrollToNode(hasText(text))
        return composeRule.onNodeWithText(text)
    }

    @Test fun headerSummaryAndDemandCopyRender() {
        setScreen(fixtureState())

        composeRule.onNodeWithText("AI insights").assertIsDisplayed()
        composeRule.onNodeWithText("Beta").assertIsDisplayed()
        composeRule.onNodeWithTag("insights-card-atrisk-value").assertTextEquals("5")
        composeRule.onNodeWithTag("insights-card-avg-supply-value").assertTextEquals("9d")
        composeRule.onNodeWithTag("insights-card-units-value").assertTextEquals("149")
        composeRule.onNodeWithTag("insights-card-attention-value").assertTextEquals("3")
        scrollToText("2 orders").assertIsDisplayed()
        composeRule.onNodeWithTag("insights-orders-count").assertTextEquals("2 orders")

        // Demand forecast: stockout badge + avg label + chart aria label.
        scrollToText("Projected stockout in 7 days").assertIsDisplayed()
        composeRule.onNodeWithText("Avg consumption: 1.0 units/day").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            // M21 T3: chart summary now also carries the projected
            // stockout derived above (badge copy fixture: 7 days).
            "Demand Forecast \u2014 Alpha \u2014 Avg consumption: 1.0 units/day, projected stockout in 7 days",
        ).assertExists()
        composeRule.onNodeWithTag("insights-demand-picker").assertExists()

        // Alpha suggestion card metrics + urgency pill.
        scrollToText("7d left").assertIsDisplayed()
        composeRule.onNodeWithText("0 \u2192 44.44").assertExists()
        composeRule.onNodeWithText("+37").assertExists()
        assertTrue(composeRule.onAllNodesWithText("Avg daily: 1.0/day").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun nullLeadCardShowsNoticeAndNoApplyButton() {
        setScreen(fixtureState(analyses = listOf(echoAnalysis)))

        scrollToText(
            "Lead time unknown \u2014 add the supplier lead time to get a reorder suggestion.",
        ).assertIsDisplayed()
        composeRule.onAllNodesWithText("Apply").assertCountEquals(0)
        scrollToText("Dismiss").assertIsDisplayed()
    }

    @Test fun applyDialogSuccessReplacesButtonsWithUpdatedChip() {
        applyResult = true
        setScreen(fixtureState(analyses = listOf(alphaAnalysis), anomalies = emptyList()))

        scrollToText("Apply").performClick()
        composeRule.onNodeWithText("Apply reorder point for Alpha?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Update the reorder settings for Alpha to the suggested values.",
        ).assertIsDisplayed()
        composeRule.onNodeWithText("0 \u2192 37").assertIsDisplayed()

        composeRule.onNodeWithText("Apply reorder point").performClick()
        composeRule.waitForIdle()
        assertEquals(1, applyCalls)
        composeRule.onNodeWithText("Updated").assertIsDisplayed()
        composeRule.onAllNodesWithText("Apply").assertCountEquals(0)
    }

    @Test fun applyDialogFailureLeavesRetryableApply() {
        applyResult = false
        setScreen(fixtureState(analyses = listOf(alphaAnalysis), anomalies = emptyList()))

        scrollToText("Apply").performClick()
        composeRule.onNodeWithText("Apply reorder point").performClick()
        composeRule.waitForIdle()

        assertEquals(1, applyCalls)
        composeRule.onNodeWithText("Apply reorder point for Alpha?").assertDoesNotExist()
        composeRule.onNodeWithText("Updated").assertDoesNotExist()
        composeRule.onNodeWithText("Apply").assertIsDisplayed()
    }

    @Test fun dismissAndAnomalyTapsEmit() {
        setScreen(fixtureState(analyses = listOf(alphaAnalysis), anomalies = listOf(spikeAlert)))

        scrollToText("Dismiss").performClick()
        assertEquals(listOf(alphaAnalysis), dismissedReorders)

        scrollToText("Total: 1").assertIsDisplayed()
        composeRule.onNodeWithText("Most affected: Hotel (1)").assertIsDisplayed()
        scrollToText("Hotel (H-1)").performClick()
        composeRule.onNodeWithText("Quantity spike: 20 units").assertIsDisplayed()
        composeRule.onNodeWithText("CRITICAL").assertIsDisplayed()

        scrollToText("Investigate").performClick()
        composeRule.onNodeWithTag("insights-scroll").performScrollToNode(hasContentDescription("Dismiss alert"))
        composeRule.onNodeWithContentDescription("Dismiss alert").performClick()
        assertEquals(listOf("item-f", "item-f"), itemTaps)
        assertEquals(1, dismissedAnomalies)
        assertTrue(composeRule.onAllNodesWithText("Quantity Spike").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun emptySuggestionsCopyMatchesWeb() {
        setScreen(fixtureState(analyses = emptyList()))
        scrollToText("No suggested orders match the current filters.").assertIsDisplayed()
    }

    @Test fun emptyAnomaliesCopyAndSummary() {
        setScreen(fixtureState(anomalies = emptyList(), allAnomalies = emptyList()))
        scrollToText("Total: 0").assertIsDisplayed()
        composeRule.onNodeWithText("Critical: 0").assertIsDisplayed()
        scrollToText("No anomalies match the current filters.").assertIsDisplayed()
    }

    @Test fun urgencyDropdownEmitsSelection() {
        setScreen(fixtureState())
        scrollToText("All Urgency").performClick()
        composeRule.onNodeWithText("Critical (<7d)").performClick()
        assertEquals(listOf(UrgencyFilter.CRITICAL), urgencyTaps)
    }

    @Test fun showDismissedSwitchEmits() {
        setScreen(fixtureState())
        scrollToText("Show Dismissed").assertIsDisplayed()
        composeRule.onNodeWithTag("insights-show-dismissed-switch").performClick()
        assertEquals(listOf(true), showDismissedTaps)
    }

    @Test fun pendingSummaryShowsDashesNotZeros() {
        setScreen(fixtureState(forecastSummary = null, isLoading = true))
        composeRule.onNodeWithTag("insights-card-atrisk-value").assertTextEquals("\u2014")
        composeRule.onNodeWithTag("insights-card-units-value").assertTextEquals("\u2014")
    }

    @Test fun deniedStateReplacesData() {
        setScreen(fixtureState(canViewAnalytics = false))
        composeRule.onNodeWithText("You don't have permission to view this page.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("insights-card-atrisk-value").assertDoesNotExist()
    }

    @Test fun largeReorderListKeepsFarCardsOutOfCompositionUntilScrolledToThem() {
        val analyses = (1..2_000).map { ordinal ->
            alphaAnalysis.copy(itemId = "sku-$ordinal", itemName = "Suggestion $ordinal")
        }
        setScreen(fixtureState(analyses = analyses, anomalies = emptyList()))

        scrollToText("2000 orders").assertIsDisplayed()
        composeRule.onNodeWithText("Suggestion 2000").assertDoesNotExist()

        val scroll = composeRule.onNodeWithTag("insights-scroll")
        scroll.performScrollToKey("reorder-sku-1")
        composeRule.onNodeWithText("Suggestion 1").assertIsDisplayed()
        scroll.performScrollToKey("reorder-sku-2000")
        composeRule.onNodeWithText("Suggestion 2000").assertIsDisplayed()
        composeRule.onNodeWithText("Suggestion 1").assertDoesNotExist()
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        val NOW: Long = LocalDateTime.of(2026, 12, 14, 12, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
}
