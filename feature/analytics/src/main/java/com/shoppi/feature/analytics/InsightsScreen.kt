package com.shoppi.feature.analytics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSkeleton
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.analytics.charts.LineSeries
import com.shoppi.feature.analytics.charts.ShoppiLineChart
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.stock.formatQuantityMilli

// Width precedents (AnalyticsScreen): expanded >= 840dp gets the
// four-across summary; the suggestion grid follows web sm/lg analog
// (1 col phone, 2 from 600dp, 3 from 1024dp).
private val ExpandedBreakpoint = 840.dp
private val TwoColumnBreakpoint = 600.dp
private val ThreeColumnBreakpoint = 1024.dp
private val FilterFieldWidth = 180.dp

/** One forecast-summary metric cell (label, value, icon, test tag). */
private data class SummaryCell(
    val label: String,
    val value: String,
    val icon: ImageVector,
    val tag: String,
)

/**
 * Stateless insights screen (M19 spec 5.3, web app.ai-insights.tsx):
 * header (sparkle + "AI insights" + Beta), four forecast-summary
 * cards over ALL analyses, reorder filters + visible count, the
 * demand-forecast chart (actual vs projected series on one day
 * axis, Reorder Point reference line), the suggestion-card grid,
 * then Anomaly Detection (count badge, summary line, filters,
 * cards). One shared Show Dismissed switch governs both lists.
 * Apply/dismiss/undo messages surface via the snackbar host with
 * the Undo action while [InsightsUiState.pendingUndo] is live.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InsightsScreen(
    state: InsightsUiState,
    onUrgencySelected: (UrgencyFilter) -> Unit,
    onConfidenceSelected: (ConfidenceFilter) -> Unit,
    onSortSelected: (InsightsSort) -> Unit,
    onShowDismissedChange: (Boolean) -> Unit,
    onAnomalySeveritySelected: (AnomalySeverityFilter) -> Unit,
    onAnomalyTypeSelected: (AnomalyTypeFilter) -> Unit,
    onForecastItemSelected: (String) -> Unit,
    onApply: suspend (ReorderAnalysis) -> Boolean,
    onDismissReorder: (ReorderAnalysis) -> Unit,
    onDismissAnomaly: (AnomalyAlert) -> Unit,
    onUndo: () -> Unit,
    onMessageShown: () -> Unit,
    onItemTap: (String) -> Unit = {},
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = message.text,
            actionLabel = if (message.hasUndo) "Undo" else null,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            onUndo()
        } else {
            onMessageShown()
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenWidth = maxWidth
        val expanded = screenWidth >= ExpandedBreakpoint
        val columns = when {
            screenWidth >= ThreeColumnBreakpoint -> 3
            screenWidth >= TwoColumnBreakpoint -> 2
            else -> 1
        }
        // Keep the larger space between sections and the medium space between result rows.
        val sectionInset = ShoppiSpacing.large - ShoppiSpacing.medium
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize().testTag("insights-scroll"),
            contentPadding = PaddingValues(
                horizontal = if (expanded) {
                    ShoppiSpacing.screenHorizontalTablet
                } else {
                    ShoppiSpacing.screenHorizontalPhone
                },
                vertical = ShoppiSpacing.large,
            ),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            fullWidthItem("title", 0.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                ) {
                    Icon(
                        imageVector = ShoppiIcons.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(ShoppiSpacing.extraLarge),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(text = "AI insights", style = MaterialTheme.typography.headlineSmall)
                    ShoppiBadge(text = "Beta", tone = ShoppiBadgeTone.Neutral)
                }
            }

            if (!state.canViewAnalytics) {
                fullWidthItem("access-denied", sectionInset) {
                    ShoppiEmptyState(
                        title = "Access denied",
                        message = "You don't have permission to view this page.",
                        icon = ShoppiIcons.Lock,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                if (state.hasError) {
                    fullWidthItem("error", sectionInset) {
                        InsightsErrorBanner(onRetry = onRetry, modifier = Modifier.fillMaxWidth())
                    }
                }
                fullWidthItem("forecast-summary", sectionInset) {
                    InsightsForecastSummary(state = state, expanded = expanded)
                }
                fullWidthItem("reorder-filters", sectionInset) {
                    InsightsReorderFilters(
                        state = state,
                        onUrgencySelected = onUrgencySelected,
                        onConfidenceSelected = onConfidenceSelected,
                        onSortSelected = onSortSelected,
                        onShowDismissedChange = onShowDismissedChange,
                    )
                }
                if (state.isLoading || state.activeItems.isNotEmpty()) {
                    fullWidthItem("demand-forecast", sectionInset) {
                        InsightsDemandForecast(
                            state = state,
                            expanded = expanded,
                            onForecastItemSelected = onForecastItemSelected,
                        )
                    }
                }
                when {
                    state.isLoading -> {
                        items(count = 2 * columns, key = { "reorder-loading-$it" }) { index ->
                            ShoppiSkeleton(
                                modifier = Modifier
                                    .padding(top = if (index < columns) sectionInset else 0.dp)
                                    .fillMaxWidth()
                                    .height(170.dp),
                            )
                        }
                    }
                    state.analyses.isEmpty() -> {
                        fullWidthItem("reorder-empty", sectionInset) {
                            InsightsEmptyBox(message = "No suggested orders match the current filters.")
                        }
                    }
                    else -> {
                        itemsIndexed(
                            items = state.analyses,
                            key = { _, analysis -> "reorder-${analysis.itemId}" },
                            contentType = { _, _ -> "reorder" },
                        ) { index, analysis ->
                            ReorderSuggestionCard(
                                analysis = analysis,
                                applied = reorderApplyKey(analysis) in state.appliedReorderKeys,
                                onApply = { onApply(analysis) },
                                onDismiss = { onDismissReorder(analysis) },
                                modifier = Modifier.padding(top = if (index < columns) sectionInset else 0.dp),
                            )
                        }
                    }
                }

                fullWidthItem("anomaly-controls", sectionInset) {
                    InsightsAnomalyControls(state, onAnomalySeveritySelected, onAnomalyTypeSelected)
                }
                when {
                    state.isLoading -> repeat(3) { index ->
                        fullWidthItem("anomaly-loading-$index", 0.dp) {
                            ShoppiSkeleton(modifier = Modifier.fillMaxWidth().height(110.dp))
                        }
                    }
                    state.anomalies.isEmpty() -> {
                        fullWidthItem("anomaly-empty", 0.dp) {
                            InsightsEmptyBox(message = "No anomalies match the current filters.")
                        }
                    }
                    else -> items(
                        items = state.anomalies,
                        key = { alert -> "anomaly-${alert.type.wire}-${alert.movementId}" },
                        contentType = { "anomaly" },
                        span = { GridItemSpan(maxLineSpan) },
                    ) { alert ->
                        val item = state.itemsById[alert.itemId]
                        AnomalyAlertCard(
                            alert = alert,
                            itemName = item?.name,
                            itemSku = item?.sku,
                            onDismiss = { onDismissAnomaly(alert) },
                            onItemTap = { onItemTap(alert.itemId) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(ShoppiSpacing.large),
        ) { snackbarData ->
            ShoppiSnackbar(
                text = snackbarData.visuals.message,
                actionLabel = snackbarData.visuals.actionLabel,
                onAction = { snackbarData.performAction() },
            )
        }
    }
}

/** Web alert parity: cached values stay, retry refreshes (dashboard precedent). */
@Composable
private fun InsightsErrorBanner(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    ShoppiCard(modifier = modifier) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.large),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Text(
                text = "Insights data couldn't be loaded",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = "Some insights data failed to load. Showing the last loaded values where available.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ShoppiOutlinedButton(text = "Retry", onClick = onRetry)
        }
    }
}

/** Centered empty-state box (web Package-icon placeholder copy). */
@Composable
private fun InsightsEmptyBox(message: String, modifier: Modifier = Modifier) {
    ShoppiCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.extraLarge),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Icon(
                imageVector = ShoppiIcons.Inventory2,
                contentDescription = null,
                modifier = Modifier.size(ShoppiSpacing.extraLarge),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Four forecast-summary metrics over ALL analyses (web ForecastSummary). */
@Composable
private fun InsightsForecastSummary(state: InsightsUiState, expanded: Boolean) {
    val summary = state.forecastSummary
    val cells = listOf(
        SummaryCell(
            label = "Items At Risk",
            value = summary?.atRiskCount?.toString() ?: "—",
            icon = ShoppiIcons.Warning,
            tag = "insights-card-atrisk-value",
        ),
        SummaryCell(
            label = "Avg Days of Supply",
            value = summary?.let { "${it.avgDaysOfSupply}d" } ?: "—",
            icon = ShoppiIcons.Schedule,
            tag = "insights-card-avg-supply-value",
        ),
        SummaryCell(
            label = "Suggested Reorder Units",
            value = summary?.let { formatQuantityMilli(it.suggestedReorderUnitsMilli) } ?: "—",
            icon = ShoppiIcons.Inventory2,
            tag = "insights-card-units-value",
        ),
        SummaryCell(
            label = "Items Needing Attention",
            value = summary?.needsAttentionCount?.toString() ?: "—",
            icon = ShoppiIcons.Settings,
            tag = "insights-card-attention-value",
        ),
    )
    val columns = if (expanded) 4 else 2
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        cells.chunked(columns).forEach { rowCells ->
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
                rowCells.forEach { cell ->
                    ShoppiCard(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.padding(ShoppiSpacing.large),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                        ) {
                            Icon(
                                imageVector = cell.icon,
                                contentDescription = null,
                                modifier = Modifier.size(ShoppiSpacing.extraLarge),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column {
                                Text(
                                    text = cell.value,
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.testTag(cell.tag),
                                )
                                Text(
                                    text = cell.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                repeat(columns - rowCells.size) { Box(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InsightsReorderFilters(
    state: InsightsUiState,
    onUrgencySelected: (UrgencyFilter) -> Unit,
    onConfidenceSelected: (ConfidenceFilter) -> Unit,
    onSortSelected: (InsightsSort) -> Unit,
    onShowDismissedChange: (Boolean) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ShoppiDropdownField(
            value = state.urgencyFilter,
            onSelect = onUrgencySelected,
            options = UrgencyFilter.entries,
            optionLabel = { it.label },
            label = "Urgency",
            modifier = Modifier
                .width(FilterFieldWidth)
                .testTag("insights-filter-urgency"),
        )
        ShoppiDropdownField(
            value = state.confidenceFilter,
            onSelect = onConfidenceSelected,
            options = ConfidenceFilter.entries,
            optionLabel = { it.label },
            label = "Confidence",
            modifier = Modifier
                .width(FilterFieldWidth)
                .testTag("insights-filter-confidence"),
        )
        ShoppiDropdownField(
            value = state.sortBy,
            onSelect = onSortSelected,
            options = InsightsSort.entries,
            optionLabel = { it.label },
            label = "Sort by",
            modifier = Modifier
                .width(FilterFieldWidth)
                .testTag("insights-filter-sort"),
        )
        val countText = when {
            state.isLoading -> "— orders"
            state.analyses.size == 1 -> "1 order"
            else -> "${state.analyses.size} orders"
        }
        Text(
            text = countText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .testTag("insights-orders-count"),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier
                .defaultMinSize(minHeight = ShoppiSpacing.extraLarge * 2)
                .clickable { onShowDismissedChange(!state.showDismissed) },
        ) {
            Switch(
                checked = state.showDismissed,
                onCheckedChange = onShowDismissedChange,
                modifier = Modifier.testTag("insights-show-dismissed-switch"),
            )
            Text(
                text = "Show Dismissed",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * Demand-forecast card (web DemandForecastChart): active-item
 * picker (default first active), projected-stockout badge when
 * the burn reaches zero within 90 days, average-consumption
 * label, and the actual-vs-projected line chart with the current
 * reorder point as its reference line. Hidden entirely when no
 * active item exists (web `return null`), skeleton while pending.
 */
@Composable
private fun InsightsDemandForecast(
    state: InsightsUiState,
    expanded: Boolean,
    onForecastItemSelected: (String) -> Unit,
) {
    if (state.activeItems.isEmpty()) {
        if (state.isLoading) {
            ShoppiSkeleton(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .testTag("insights-demand-skeleton"),
            )
        }
        return
    }
    val selectedItem = state.activeItems.firstOrNull {
        it.id == state.selectedForecastItemId
    } ?: state.activeItems.first()
    val demand = state.demandSeries

    ShoppiCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("insights-demand-card"),
    ) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.large),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Demand Forecast",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                ShoppiDropdownField(
                    value = selectedItem,
                    onSelect = { onForecastItemSelected(it.id) },
                    options = state.activeItems,
                    optionLabel = { it.name },
                    label = "Select item",
                    modifier = Modifier
                        .width(220.dp)
                        .testTag("insights-demand-picker"),
                )
            }

            val stockoutDay = demand?.stockoutDay
            if (stockoutDay != null && stockoutDay <= 90) {
                ShoppiBadge(
                    text = "Projected stockout in $stockoutDay days",
                    tone = ShoppiBadgeTone.Error,
                )
            }
            if (demand != null) {
                Text(
                    text = "Avg consumption: ${formatAvgDailyOneDecimal(demand.avgDailyMilli)} units/day",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Data-derived summary (M21 T3 quality pass): include the
                // projected stockout the badge above already derives.
                val stockoutSuffix = stockoutDay?.takeIf { it <= 90 }
                    ?.let { ", projected stockout in $it days" } ?: ""
                val reorderPoint = selectedItem.reorderPointMilli / 1000f
                val reorderPointLabel = "Reorder Point: ${formatQuantityMilli(selectedItem.reorderPointMilli)}"
                val chartLabel = "Demand Forecast \u2014 ${selectedItem.name} \u2014 " +
                    "Avg consumption: ${formatAvgDailyOneDecimal(demand.avgDailyMilli)} units/day" +
                    stockoutSuffix + ", $reorderPointLabel"
                ShoppiLineChart(
                    series = listOf(
                        LineSeries(
                            label = "Actual",
                            points = demand.points.map { point ->
                                point.actualMilli?.let { it / 1000f }
                            },
                            dashed = false,
                        ),
                        LineSeries(
                            label = "Projected",
                            points = demand.points.map { point ->
                                point.projectedMilli?.let { it / 1000f }
                            },
                            dashed = true,
                        ),
                    ),
                    xLabels = demand.points.map { it.dayOffset.toString() },
                    contentDescription = chartLabel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (expanded) 280.dp else 220.dp),
                    referenceLineY = reorderPoint,
                    referenceLineLabel = reorderPointLabel,
                )
            }
        }
    }
}

private fun LazyGridScope.fullWidthItem(
    key: String,
    topInset: Dp,
    content: @Composable () -> Unit,
) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) {
        Box(Modifier.fillMaxWidth().padding(top = topInset)) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InsightsAnomalyControls(
    state: InsightsUiState,
    onAnomalySeveritySelected: (AnomalySeverityFilter) -> Unit,
    onAnomalyTypeSelected: (AnomalyTypeFilter) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Icon(
                imageVector = ShoppiIcons.Warning,
                contentDescription = null,
                modifier = Modifier.size(ShoppiSpacing.extraLarge),
                tint = MaterialTheme.colorScheme.error,
            )
            Text(
                text = "Anomaly Detection",
                style = MaterialTheme.typography.titleLarge,
            )
            ShoppiBadge(
                text = state.allAnomalies.size.toString(),
                tone = ShoppiBadgeTone.Error,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
        ) {
            Text(
                text = if (state.isLoading) "Total: —" else "Total: ${state.allAnomalies.size}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val criticalCount = state.allAnomalies.count {
                it.severity == com.shoppi.model.analytics.AnomalySeverity.CRITICAL
            }
            Text(
                text = if (state.isLoading) "Critical: —" else "Critical: $criticalCount",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            mostAffectedLabel(state)?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.fillMaxWidth(),
        ) {
            ShoppiDropdownField(
                value = state.anomalySeverityFilter,
                onSelect = onAnomalySeveritySelected,
                options = AnomalySeverityFilter.entries,
                optionLabel = { it.label },
                label = "Severity",
                modifier = Modifier
                    .width(FilterFieldWidth)
                    .testTag("insights-anomaly-filter-severity"),
            )
            ShoppiDropdownField(
                value = state.anomalyTypeFilter,
                onSelect = onAnomalyTypeSelected,
                options = AnomalyTypeFilter.entries,
                optionLabel = { it.label },
                label = "Type",
                modifier = Modifier
                    .width(FilterFieldWidth)
                    .testTag("insights-anomaly-filter-type"),
            )
        }
    }
}

/** Web summary line: most-affected item by alert count (first maximal wins). */
private fun mostAffectedLabel(state: InsightsUiState): String? {
    if (state.allAnomalies.isEmpty()) return null
    val counts = linkedMapOf<String, Int>()
    state.allAnomalies.forEach { alert ->
        counts[alert.itemId] = (counts[alert.itemId] ?: 0) + 1
    }
    val top = counts.entries.maxByOrNull { it.value } ?: return null
    val topItem = state.itemsById[top.key] ?: return null
    return "Most affected: ${topItem.name} (${top.value})"
}
