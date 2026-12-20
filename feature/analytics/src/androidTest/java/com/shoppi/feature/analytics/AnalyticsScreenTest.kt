package com.shoppi.feature.analytics

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.analytics.AnalyticsCategoryRow
import com.shoppi.data.party.SupplierListItem
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.CategoryCost
import com.shoppi.model.analytics.CategoryCount
import com.shoppi.model.analytics.MonthSpend
import com.shoppi.model.analytics.StatusSlice
import com.shoppi.model.analytics.StockSummaryMetrics
import com.shoppi.model.analytics.TrendBucket
import com.shoppi.model.analytics.TurnoverEntry
import com.shoppi.model.analytics.TurnoverRankings
import com.shoppi.model.catalog.StockStatus
import com.shoppi.model.purchase.SupplierMetric
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AnalyticsScreen stateless pins (M19 Task 6): summary-card values
 * from fixture state, filter row render + clear, pending/error
 * honesty, tab callbacks, permission-denied state.
 */
@RunWith(AndroidJUnit4::class)
class AnalyticsScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val tabTaps = mutableListOf<AnalyticsTab>()
    private val categoryTaps = mutableListOf<String?>()
    private val supplierTaps = mutableListOf<String?>()
    private val dayTaps = mutableListOf<Int>()
    private var clearTaps = 0
    private var retryTaps = 0
    private val categoryBarTaps = mutableListOf<String>()
    private val turnoverItemTaps = mutableListOf<String>()
    private val supplierBarTaps = mutableListOf<String>()
    private var exportTaps = 0

    private fun fixtureState(
        tab: AnalyticsTab = AnalyticsTab.STOCK,
        filters: AnalyticsFilters = AnalyticsFilters(),
        cards: AnalyticsSectionState<StockSummaryMetrics> =
            AnalyticsSectionState.Ready(FIXTURE_METRICS),
        items: AnalyticsSectionState<List<AnalyticsItemLite>> =
            AnalyticsSectionState.Ready(FIXTURE_ITEMS),
        byCategory: AnalyticsSectionState<List<CategoryCount>> =
            AnalyticsSectionState.Ready(FIXTURE_BY_CATEGORY),
        statusDistribution: AnalyticsSectionState<List<StatusSlice>> =
            AnalyticsSectionState.Ready(FIXTURE_STATUS),
        movementTrends: AnalyticsSectionState<List<TrendBucket>> =
            AnalyticsSectionState.Ready(FIXTURE_TRENDS),
        turnover: AnalyticsSectionState<TurnoverRankings> =
            AnalyticsSectionState.Ready(FIXTURE_TURNOVER),
        supplierMetrics: AnalyticsSectionState<List<SupplierMetric>> =
            AnalyticsSectionState.Ready(emptyList()),
        supplierSpend: AnalyticsSectionState<List<SupplierSpendRow>> =
            AnalyticsSectionState.Ready(emptyList()),
        costByCategory: AnalyticsSectionState<List<CategoryCost>> =
            AnalyticsSectionState.Ready(emptyList()),
        costTrend: AnalyticsSectionState<List<MonthSpend>> =
            AnalyticsSectionState.Ready(emptyList()),
        canViewAnalytics: Boolean = true,
    ): AnalyticsUiState = AnalyticsUiState(
        tab = tab,
        filters = filters,
        canViewAnalytics = canViewAnalytics,
        cards = cards,
        items = items,
        byCategory = byCategory,
        statusDistribution = statusDistribution,
        movementTrends = movementTrends,
        turnover = turnover,
        categories = AnalyticsSectionState.Ready(FIXTURE_CATEGORIES),
        suppliers = AnalyticsSectionState.Ready(FIXTURE_SUPPLIERS),
        supplierMetrics = supplierMetrics,
        supplierSpend = supplierSpend,
        costByCategory = costByCategory,
        costTrend = costTrend,
    )

    private fun setScreen(state: AnalyticsUiState) {
        composeRule.setContent {
            ShoppiTheme {
                AnalyticsScreen(
                    state = state,
                    onTabSelected = { tabTaps += it },
                    onCategorySelected = { categoryTaps += it },
                    onSupplierSelected = { supplierTaps += it },
                    onDayRangeSelected = { dayTaps += it },
                    onClearItemFilters = { clearTaps++ },
                    onRetry = { retryTaps++ },
                    onCategoryTap = { categoryBarTaps += it },
                    onItemTap = { turnoverItemTaps += it },
                    onSupplierTap = { supplierBarTaps += it },
                    onExportCsv = { exportTaps++ },
                )
            }
        }
    }

    @Test fun headerTabsAndSummaryCardsRenderFixtureValues() {
        setScreen(fixtureState())

        composeRule.onNodeWithText("Analytics").assertIsDisplayed()
        composeRule.onNodeWithText("Stock, movement & supplier reports").assertIsDisplayed()
        composeRule.onAllNodesWithText("Stock Overview")[0].assertIsDisplayed()
        composeRule.onAllNodesWithText("Stock Overview").assertCountEquals(2)
        composeRule.onNodeWithText("Suppliers").assertIsDisplayed()
        composeRule.onNodeWithText("Total Inventory Value").assertIsDisplayed()
        composeRule.onNodeWithText("Total SKUs").assertIsDisplayed()
        composeRule.onNodeWithText("Avg Stock Level").assertIsDisplayed()
        composeRule.onNodeWithText("Below Reorder Point").assertIsDisplayed()

        // Rs.1,680 in 0-fraction shipped formatting; avg 5.25u -> 5.
        composeRule.onNodeWithTag("analytics-card-total-value-value")
            .assertTextEquals("₹1,680")
        composeRule.onNodeWithTag("analytics-card-total-skus-value")
            .assertTextEquals("4")
        composeRule.onNodeWithTag("analytics-card-avg-stock-value")
            .assertTextEquals("5")
        composeRule.onNodeWithTag("analytics-card-below-reorder-value")
            .assertTextEquals("2")
    }

    @Test fun pendingCardsShowNoFabricatedZeros() {
        setScreen(
            fixtureState(
                cards = AnalyticsSectionState.Loading,
                items = AnalyticsSectionState.Loading,
            ),
        )

        composeRule.onNodeWithTag("analytics-card-total-value-value").assertDoesNotExist()
        composeRule.onNodeWithText("₹1,680").assertDoesNotExist()
        composeRule.onNodeWithText("₹0").assertDoesNotExist()
    }

    @Test fun activeFiltersBadgeAndClearEmits() {
        setScreen(
            fixtureState(
                filters = AnalyticsFilters(
                    categoryId = "cat-1",
                    supplierId = "sup-1",
                    days = 90,
                ),
            ),
        )

        composeRule.onNodeWithText("Last 90 days").assertIsDisplayed()
        composeRule.onAllNodesWithText("Audio").assertCountEquals(2)
        composeRule.onNodeWithText("Alpha Suppliers").assertIsDisplayed()
        composeRule.onNodeWithText("2 filters").assertIsDisplayed()

        composeRule.onNodeWithText("Clear").performClick()
        assertEquals(1, clearTaps)
    }

    @Test fun singlesFilterBadgeWording() {
        setScreen(
            fixtureState(
                filters = AnalyticsFilters(categoryId = "cat-2", days = 30),
            ),
        )
        composeRule.onNodeWithText("1 filter").assertIsDisplayed()
        composeRule.onNodeWithText("All Suppliers").assertIsDisplayed()
        composeRule.onAllNodesWithText("Video").assertCountEquals(2)
    }

    @Test fun errorBannerRetryEmits() {
        setScreen(
            fixtureState(
                cards = AnalyticsSectionState.Error,
                items = AnalyticsSectionState.Error,
            ),
        )

        composeRule.onNodeWithText("Analytics data couldn't be loaded").assertIsDisplayed()
        composeRule.onNodeWithTag("analytics-card-total-value-value")
            .assertTextEquals("—")
        composeRule.onNodeWithText("Retry").performClick()
        assertEquals(1, retryTaps)
    }

    @Test fun tabTapEmitsSelection() {
        setScreen(fixtureState())
        composeRule.onNodeWithText("Suppliers").performClick()
        assertEquals(listOf(AnalyticsTab.SUPPLIERS), tabTaps)
    }

    @Test fun deniedStateReplacesData() {
        setScreen(fixtureState(canViewAnalytics = false))

        composeRule.onNodeWithText("Access denied").assertIsDisplayed()
        composeRule.onNodeWithTag("analytics-card-total-value-value").assertDoesNotExist()
    }

    @Test fun emptySectionCopyMatchesWebPerSection() {
        setScreen(
            fixtureState(
                items = AnalyticsSectionState.Ready(emptyList()),
                byCategory = AnalyticsSectionState.Ready(emptyList()),
                statusDistribution = AnalyticsSectionState.Ready(emptyList()),
                movementTrends = AnalyticsSectionState.Ready(emptyList()),
                turnover = AnalyticsSectionState.Ready(
                    TurnoverRankings(fastest = emptyList(), slowest = emptyList(), mostReordered = emptyList()),
                ),
            ),
        )

        composeRule.onNodeWithText("No category data available").assertIsDisplayed()
        composeRule.onNodeWithText("No items to display").assertIsDisplayed()
        // Movement section starts collapsed at phone width (< 600dp).
        composeRule.onNodeWithText("No movements in this period").assertDoesNotExist()
        composeRule.onNodeWithTag("analytics-section-movement-header").performClick()
        composeRule.onNodeWithText("No movements in this period").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("analytics-section-turnover-header").performScrollTo().performClick()
        composeRule.onAllNodesWithText("No data").assertCountEquals(3)
    }

    @Test fun collapsibleSectionHeaderReportsExpandedState() {
        setScreen(fixtureState())

        // M21 T3: header must report expanded state to assistive tech,
        // not just rotate its chevron. Movement defaults collapsed at
        // phone width (< 600dp) and opens on tap.
        fun expandedOf(tag: String): String? = composeRule.onNodeWithTag(tag)
            .fetchSemanticsNode()?.config?.let { it[SemanticsProperties.StateDescription] }

        assertEquals("Collapsed", expandedOf("analytics-section-movement-header"))
        composeRule.onNodeWithTag("analytics-section-movement-header")
            .performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Expanded", expandedOf("analytics-section-movement-header"))
    }

    @Test fun categoryBarTapEmitsCategoryId() {
        setScreen(
            fixtureState(
                byCategory = AnalyticsSectionState.Ready(
                    listOf(
                        CategoryCount(categoryId = "cat-1", name = "Audio", count = 2),
                        CategoryCount(categoryId = "cat-2", name = "Video", count = 1),
                    ),
                ),
            ),
        )

        composeRule.onNodeWithContentDescription("Items by Category: Audio 2, Video 1")
            .assertExists()
        composeRule.onNodeWithTag("shoppi-bar-row-0").performClick()
        assertEquals(listOf("cat-1"), categoryBarTaps)
        composeRule.onNodeWithTag("shoppi-bar-row-1").performClick()
        assertEquals(listOf("cat-1", "cat-2"), categoryBarTaps)
    }

    @Test fun longCategoryLabelTruncatesLikeWebTickFormatter() {
        setScreen(
            fixtureState(
                byCategory = AnalyticsSectionState.Ready(
                    listOf(
                        CategoryCount(
                            categoryId = "cat-9",
                            name = "Extraordinary Gadgets Department",
                            count = 3,
                        ),
                    ),
                ),
            ),
        )

        // Web tickFormatter: length > 18 -> first 17 chars + ellipsis.
        composeRule.onNodeWithText("Extraordinary Gad\u2026").assertIsDisplayed()
        composeRule.onNodeWithText("Extraordinary Gadgets Department").assertDoesNotExist()
    }

    @Test fun turnoverRowTapEmitsItemIdWithFormattedMetrics() {
        setScreen(fixtureState())

        composeRule.onNodeWithTag("analytics-section-turnover-header").performScrollTo().performClick()
        composeRule.onAllNodesWithText("2.0\u00d7 turnover")[0].performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("3 receipts").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("analytics-turnover-fastest-item-2").performScrollTo().performClick()
        assertEquals(listOf("item-2"), turnoverItemTaps)
    }

    @Test fun donutAndTrendsSemanticsCarryHeadlineSummaries() {
        setScreen(
            fixtureState(
                items = AnalyticsSectionState.Ready(
                    listOf(lite("item-1"), lite("item-2"), lite("item-3"), lite("item-4")),
                ),
            ),
        )

        composeRule.onNodeWithContentDescription(
            "Stock Status Distribution: In Stock 2, Low Stock 1, Out of Stock 1",
        ).assertExists()
        composeRule.onNodeWithTag("analytics-section-movement-header").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription(
            "Movement Trends: Received 4, Shipped 2, Adjusted 1",
        ).assertExists()
        composeRule.onNodeWithText("Received").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Shipped").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Adjusted").performScrollTo().assertIsDisplayed()
    }

    // --- Task 8 Suppliers tab + export ---

    private fun suppliersFixtureState(): AnalyticsUiState = fixtureState(
        tab = AnalyticsTab.SUPPLIERS,
        supplierMetrics = AnalyticsSectionState.Ready(
            listOf(
                SupplierMetric(
                    supplierId = "sup-1",
                    supplierName = "Alpha Suppliers",
                    totalPOs = 3,
                    avgLeadTimeDays = 4,
                    onTimeRatePercent = 95,
                    fulfillmentAccuracyPercent = 80,
                ),
                SupplierMetric(
                    supplierId = "sup-2",
                    supplierName = "Beta Traders",
                    totalPOs = 1,
                    avgLeadTimeDays = null,
                    onTimeRatePercent = null,
                    fulfillmentAccuracyPercent = 50,
                ),
            ),
        ),
        supplierSpend = AnalyticsSectionState.Ready(
            listOf(
                SupplierSpendRow("sup-1", "Alpha Suppliers", 42_345),
                SupplierSpendRow("sup-2", "Beta Traders", 20_000),
            ),
        ),
        costByCategory = AnalyticsSectionState.Ready(
            listOf(
                CategoryCost(categoryId = "cat-1", name = "Audio", valuePaise = 150_000),
                CategoryCost(categoryId = "cat-2", name = "Video", valuePaise = 50_000),
            ),
        ),
        costTrend = AnalyticsSectionState.Ready(
            listOf(
                MonthSpend("2026-05", "May 2026", 12_345, 12_345),
                MonthSpend("2026-06", "Jun 2026", 50_000, 62_345),
            ),
        ),
    )

    @Test fun supplierScoreCardsRenderRatesNullDashAndColourBuckets() {
        setScreen(suppliersFixtureState())

        composeRule.onNodeWithText("Supplier Performance").assertIsDisplayed()
        // Score-card title + spend-bar label both carry the name.
        composeRule.onAllNodesWithText("Alpha Suppliers")[0].assertIsDisplayed()
        composeRule.onAllNodesWithText("Total POs")[0].assertIsDisplayed()
        composeRule.onNodeWithText("4d").assertIsDisplayed()
        composeRule.onNodeWithText("95%").assertIsDisplayed()
        composeRule.onNodeWithText("80%").assertIsDisplayed()
        // Null lead + null on-time rate render the unavailable dash.
        composeRule.onAllNodesWithText("Beta Traders")[0].assertIsDisplayed()
        composeRule.onAllNodesWithText("\u2014").assertCountEquals(2)
        composeRule.onNodeWithText("50%").assertIsDisplayed()

        // Colour buckets: >=90 healthy, >=70 low, below out, null na.
        composeRule.onNodeWithTag("analytics-supplier-sup-1-on-time-healthy").assertExists()
        composeRule.onNodeWithTag("analytics-supplier-sup-1-fulfillment-low").assertExists()
        composeRule.onNodeWithTag("analytics-supplier-sup-2-on-time-na").assertExists()
        composeRule.onNodeWithTag("analytics-supplier-sup-2-fulfillment-out").assertExists()
    }

    @Test fun supplierSpendBarTapEmitsSupplierId() {
        setScreen(suppliersFixtureState())
        composeRule.onNodeWithTag("analytics-chart-supplier-spend").assertExists()
        composeRule.onNodeWithTag("shoppi-bar-row-0").performScrollTo().performClick()
        assertEquals(listOf("sup-1"), supplierBarTaps)
        composeRule.onNodeWithTag("shoppi-bar-row-1").performScrollTo().performClick()
        assertEquals(listOf("sup-1", "sup-2"), supplierBarTaps)
    }

    @Test fun costDonutLegendPercentagesRender() {
        setScreen(suppliersFixtureState())
        composeRule.onNodeWithTag("analytics-chart-cost-by-category").assertExists()
        composeRule.onNodeWithText("Audio (75.0%)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Video (25.0%)").performScrollTo().assertIsDisplayed()
    }

    @Test fun costTrendToggleDefaultsPerPeriodAndSwitchesToCumulative() {
        setScreen(suppliersFixtureState())
        composeRule.onNodeWithTag("analytics-cost-trend-per-period").assertIsSelected()
        composeRule.onNodeWithTag("analytics-cost-trend-cumulative").assertIsNotSelected()
        composeRule.onNodeWithTag("analytics-chart-cost-trend").assertExists()

        composeRule.onNodeWithTag("analytics-cost-trend-cumulative").performScrollTo().performClick()
        composeRule.onNodeWithTag("analytics-cost-trend-cumulative").assertIsSelected()
        composeRule.onNodeWithTag("analytics-cost-trend-per-period").assertIsNotSelected()
    }

    @Test fun suppliersEmptyStatesMatchWebCopy() {
        setScreen(fixtureState(tab = AnalyticsTab.SUPPLIERS))
        composeRule.onNodeWithText("No supplier data").assertIsDisplayed()
        composeRule.onNodeWithText("No spending data").assertIsDisplayed()
        composeRule.onNodeWithText("No cost data").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("No spending trend").performScrollTo().assertIsDisplayed()
    }

    @Test fun exportButtonEmitsExportTap() {
        setScreen(fixtureState())
        composeRule.onNodeWithTag("analytics-export-csv").performClick()
        assertEquals(1, exportTaps)
    }

    companion object {
        private val FIXTURE_METRICS = StockSummaryMetrics(
            totalValuePaise = 168_000,
            totalSkus = 4,
            avgStockMilli = 5_250,
            belowReorderCount = 2,
        )

        private fun lite(id: String): AnalyticsItemLite = AnalyticsItemLite(
            id = id,
            name = "Item $id",
            sku = "SKU-$id",
            status = "active",
            categoryId = "cat-1",
            supplierId = "sup-1",
            currentStockMilli = 1_000,
            reorderPointMilli = 0,
            costPricePaise = 1_000,
        )

        private val FIXTURE_ITEMS = listOf(lite("item-1"), lite("item-2"))

        private val FIXTURE_BY_CATEGORY = listOf(
            CategoryCount(categoryId = "cat-1", name = "Audio", count = 2),
            CategoryCount(categoryId = "cat-2", name = "Video", count = 1),
        )

        private val FIXTURE_STATUS = listOf(
            StatusSlice(kind = StockStatus.IN, count = 2),
            StatusSlice(kind = StockStatus.LOW, count = 1),
            StatusSlice(kind = StockStatus.OUT, count = 1),
        )

        private val FIXTURE_TRENDS = listOf(
            TrendBucket(dayKeyStartMillis = 0L, label = "Jun 8", received = 1, shipped = 2, adjusted = 0),
            TrendBucket(dayKeyStartMillis = 1L, label = "Jun 15", received = 3, shipped = 0, adjusted = 1),
        )

        private fun turnoverEntry(id: String, rate: Double, receipts: Int) = TurnoverEntry(
            itemId = id,
            name = "Item $id",
            sku = "SKU-$id",
            turnoverRate = rate,
            receivedCount = receipts,
            outboundMilli = 4_000,
        )

        private val FIXTURE_TURNOVER = TurnoverRankings(
            fastest = listOf(turnoverEntry("item-2", 2.0, 3), turnoverEntry("item-1", 1.0, 1),),
            slowest = listOf(turnoverEntry("item-1", 1.0, 1), turnoverEntry("item-2", 2.0, 3),),
            mostReordered = listOf(turnoverEntry("item-2", 2.0, 3), turnoverEntry("item-1", 1.0, 1),),
        )

        private val FIXTURE_CATEGORIES = listOf(
            AnalyticsCategoryRow(id = "cat-1", name = "Audio"),
            AnalyticsCategoryRow(id = "cat-2", name = "Video"),
        )

        private fun supplier(id: String, name: String): SupplierListItem = SupplierListItem(
            partyId = id,
            name = name,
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
            itemCount = 0,
        )

        private val FIXTURE_SUPPLIERS = listOf(
            supplier("sup-1", "Alpha Suppliers"),
            supplier("sup-2", "Beta Traders"),
        )
    }
}

