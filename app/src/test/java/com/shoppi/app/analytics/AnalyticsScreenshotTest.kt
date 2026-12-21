package com.shoppi.app.analytics

import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.data.analytics.AnalyticsCategoryRow
import com.shoppi.data.party.SupplierListItem
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.analytics.AnalyticsScreen
import com.shoppi.feature.analytics.AnalyticsSectionState
import com.shoppi.feature.analytics.AnalyticsUiState
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.CategoryCount
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.analytics.StatusSlice
import com.shoppi.model.analytics.StockSummaryMetrics
import com.shoppi.model.analytics.TrendBucket
import com.shoppi.model.analytics.TurnoverEntry
import com.shoppi.model.analytics.TurnoverRankings
import com.shoppi.model.catalog.StockStatus
import com.shoppi.model.stock.AnalyticsMovementKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Analytics Roborazzi baselines (M19 Task 7): the stateless
 * AnalyticsScreen over a ready fixture state on phone and tablet
 * (1280dp true-width Robolectric per the dashboard precedent),
 * light plus a dark phone spot-check. Baselines live in :app with
 * every other screenshot suite because only :app applies the
 * Roborazzi plugin. Phone width collapses the movement/turnover
 * sections (< 600dp); tablet width opens them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class AnalyticsScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test fun analyticsPhoneLight() = capture(darkTheme = false, file = "analytics-phone-light.png")

    @Test fun analyticsPhoneDark() = capture(darkTheme = true, file = "analytics-phone-dark.png")

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun analyticsTabletLight() = capture(darkTheme = false, file = "analytics-tablet-light.png")

    /** With In Stock absent, Low/Out keep their status keys in the green palette. */
    @Test
    fun analyticsDonutLowOutPhoneLight() = capture(
        darkTheme = false,
        file = "analytics-donut-low-out-phone-light.png",
        state = fixtureState(withoutInStock = true),
    )

    @Test
    fun analyticsDonutNegativePhoneLight() = capture(
        darkTheme = false,
        file = "analytics-donut-negative-phone-light.png",
        state = fixtureState(includeNegative = true),
        assertNegativeLegend = true,
    )

    @Test
    fun analyticsDonutNegativePhoneDark() = capture(
        darkTheme = true,
        file = "analytics-donut-negative-phone-dark.png",
        state = fixtureState(includeNegative = true),
        assertNegativeLegend = true,
    )

    private fun capture(
        darkTheme: Boolean,
        file: String,
        state: AnalyticsUiState = fixtureState(),
        assertNegativeLegend: Boolean = false,
    ) {
        compose.setContent {
            ShoppiTheme(darkTheme = darkTheme) {
                AnalyticsScreen(
                    state = state,
                    onTabSelected = {},
                    onCategorySelected = {},
                    onSupplierSelected = {},
                    onDayRangeSelected = {},
                    onClearItemFilters = {},
                    onRetry = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("analytics-card-total-value-value", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("analytics-card-total-value-value", useUnmergedTree = true)
            .assertIsDisplayed()
        if (assertNegativeLegend) {
            compose.onNodeWithText("− Negative", substring = true)
                .performScrollTo()
                .assertIsDisplayed()
            // Scroll past the minimum visible position so the last legend row
            // has comfortable space below it in the review capture.
            compose.onNodeWithTag("analytics-chart-stock-status")
                .performTouchInput { swipeUp() }
            compose.onNodeWithText("− Negative", substring = true).assertIsDisplayed()
        }
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun lite(
        id: String,
        name: String,
        sku: String,
        categoryId: String?,
        stockMilli: Long,
        reorderMilli: Long,
    ): AnalyticsItemLite = AnalyticsItemLite(
        id = id,
        name = name,
        sku = sku,
        status = "active",
        categoryId = categoryId,
        supplierId = "sup-1",
        currentStockMilli = stockMilli,
        reorderPointMilli = reorderMilli,
        costPricePaise = 25_000,
    )

    private fun entry(id: String, name: String, sku: String, rate: Double, receipts: Int) =
        TurnoverEntry(
            itemId = id,
            name = name,
            sku = sku,
            turnoverRate = rate,
            receivedCount = receipts,
            outboundMilli = 12_000,
        )

    private fun fixtureState(
        withoutInStock: Boolean = false,
        includeNegative: Boolean = false,
    ): AnalyticsUiState {
        val items = listOf(
            lite("item-1", "Ceiling Fan", "FAN-1200", "cat-1", 10_000, 5_000),
            lite("item-2", "LED Bulb 9W", "BULB-9W", "cat-1", 2_000, 5_000),
            lite("item-3", "Copper Wire 1.5mm", "WIRE-15", "cat-2", 0, 1_000),
            lite("item-4", "Switch Plate", "SW-01", "cat-2", 9_000, 3_000),
        )
        val fan = entry("item-1", "Ceiling Fan", "FAN-1200", 2.4, 5)
        val bulb = entry("item-2", "LED Bulb 9W", "BULB-9W", 0.8, 2)
        val wire = entry("item-3", "Copper Wire 1.5mm", "WIRE-15", 0.0, 3)
        val plate = entry("item-4", "Switch Plate", "SW-01", 0.3, 1)
        return AnalyticsUiState(
            canViewAnalytics = true,
            cards = AnalyticsSectionState.Ready(
                StockSummaryMetrics(
                    totalValuePaise = 525_000,
                    totalSkus = 4,
                    avgStockMilli = 5_250,
                    belowReorderCount = 2,
                ),
            ),
            items = AnalyticsSectionState.Ready(items),
            movements = AnalyticsSectionState.Ready(
                listOf(
                    ReorderMovementInput("m1", "item-1", AnalyticsMovementKind.RECEIVED, 20_000, 1_767_000_000_000L),
                    ReorderMovementInput("m2", "item-1", AnalyticsMovementKind.SHIPPED, -8_000, 1_767_100_000_000L),
                ),
            ),
            byCategory = AnalyticsSectionState.Ready(
                listOf(
                    CategoryCount(categoryId = "cat-1", name = "Audio", count = 2),
                    CategoryCount(categoryId = "cat-2", name = "Video", count = 2),
                ),
            ),
            statusDistribution = AnalyticsSectionState.Ready(
                if (includeNegative) {
                    listOf(
                        StatusSlice(kind = StockStatus.IN, count = 2),
                        StatusSlice(kind = StockStatus.LOW, count = 1),
                        StatusSlice(kind = StockStatus.OUT, count = 1),
                        StatusSlice(kind = StockStatus.NEGATIVE, count = 1),
                    )
                } else if (withoutInStock) {
                    listOf(
                        StatusSlice(kind = StockStatus.LOW, count = 1),
                        StatusSlice(kind = StockStatus.OUT, count = 3),
                    )
                } else {
                    listOf(
                        StatusSlice(kind = StockStatus.IN, count = 2),
                        StatusSlice(kind = StockStatus.LOW, count = 1),
                        StatusSlice(kind = StockStatus.OUT, count = 1),
                    )
                },
            ),
            movementTrends = AnalyticsSectionState.Ready(
                listOf(
                    TrendBucket(0L, "Jun 10", received = 2, shipped = 1, adjusted = 0),
                    TrendBucket(1L, "Jun 11", received = 0, shipped = 3, adjusted = 1),
                    TrendBucket(2L, "Jun 12", received = 4, shipped = 2, adjusted = 0),
                    TrendBucket(3L, "Jun 13", received = 1, shipped = 5, adjusted = 2),
                    TrendBucket(4L, "Jun 14", received = 3, shipped = 2, adjusted = 0),
                    TrendBucket(5L, "Jun 15", received = 2, shipped = 4, adjusted = 1),
                ),
            ),
            turnover = AnalyticsSectionState.Ready(
                TurnoverRankings(
                    fastest = listOf(fan, bulb, plate),
                    slowest = listOf(wire, plate, bulb),
                    mostReordered = listOf(fan, wire, bulb),
                ),
            ),
            categories = AnalyticsSectionState.Ready(
                listOf(
                    AnalyticsCategoryRow(id = "cat-1", name = "Audio"),
                    AnalyticsCategoryRow(id = "cat-2", name = "Video"),
                ),
            ),
            suppliers = AnalyticsSectionState.Ready(
                listOf(
                    SupplierListItem(
                        partyId = "sup-1",
                        name = "Alpha Suppliers",
                        contactPerson = null,
                        email = null,
                        phone = null,
                        address = null,
                        city = null,
                        state = null,
                        stateCode = null,
                        gstin = null,
                        paymentTerms = null,
                        leadTimeDays = null,
                        minOrderQtyMilli = null,
                        notes = null,
                        isActive = true,
                        itemCount = 4,
                    ),
                ),
            ),
        )
    }
}
