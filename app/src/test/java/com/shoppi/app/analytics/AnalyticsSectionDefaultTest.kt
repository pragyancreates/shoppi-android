package com.shoppi.app.analytics

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.analytics.AnalyticsScreen
import com.shoppi.feature.analytics.AnalyticsSectionState
import com.shoppi.feature.analytics.AnalyticsUiState
import com.shoppi.model.analytics.StockSummaryMetrics
import com.shoppi.model.analytics.TurnoverRankings
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Fix-round pin (Task 7 review): collapsible section defaults follow
 * the width class until the user toggles (web open ?? !isMobile),
 * then the explicit override wins across later resizes. Rendered at
 * state-driven widths inside a tall Robolectric viewport (the device
 * width is fixed, so the width-change leg lives here).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w1280dp-h1460dp")
class AnalyticsSectionDefaultTest {

    @get:Rule
    val compose = createComposeRule()

    @Test fun movementSectionFollowsWidthUntilToggled() {
        val wide = mutableStateOf(false)
        compose.setContent {
            ShoppiTheme {
                Box(modifier = Modifier.width(if (wide.value) 700.dp else 390.dp)) {
                    AnalyticsScreen(
                        state = fixtureState(),
                        onTabSelected = {},
                        onCategorySelected = {},
                        onSupplierSelected = {},
                        onDayRangeSelected = {},
                        onClearItemFilters = {},
                        onRetry = {},
                    )
                }
            }
        }
        settle()

        // Phone width: collapsed by default, no toggle yet.
        compose.onNodeWithText("No movements in this period").assertDoesNotExist()

        // Resize across 600dp with no toggle: default follows width.
        wide.value = true
        settle()
        compose.onNodeWithText("No movements in this period").assertIsDisplayed()

        // Toggle pins the override closed.
        compose.onNodeWithTag("analytics-section-movement-header").performClick()
        settle()
        compose.onNodeWithText("No movements in this period").assertDoesNotExist()

        // Resizing back across the breakpoint keeps the override.
        wide.value = false
        settle()
        wide.value = true
        settle()
        compose.onNodeWithText("No movements in this period").assertDoesNotExist()
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun fixtureState(): AnalyticsUiState = AnalyticsUiState(
        canViewAnalytics = true,
        cards = AnalyticsSectionState.Ready(
            StockSummaryMetrics(
                totalValuePaise = 0,
                totalSkus = 0,
                avgStockMilli = 0,
                belowReorderCount = 0,
            ),
        ),
        items = AnalyticsSectionState.Ready(emptyList()),
        movements = AnalyticsSectionState.Ready(emptyList()),
        byCategory = AnalyticsSectionState.Ready(emptyList()),
        statusDistribution = AnalyticsSectionState.Ready(emptyList()),
        movementTrends = AnalyticsSectionState.Ready(emptyList()),
        turnover = AnalyticsSectionState.Ready(
            TurnoverRankings(fastest = emptyList(), slowest = emptyList(), mostReordered = emptyList()),
        ),
        categories = AnalyticsSectionState.Ready(emptyList()),
        suppliers = AnalyticsSectionState.Ready(emptyList()),
    )
}