package com.shoppi.feature.analytics

import androidx.compose.ui.draw.drawWithContent

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shoppi.data.analytics.AnalyticsCategoryRow
import com.shoppi.data.party.SupplierListItem
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSkeleton
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiTabRow
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.designsystem.theme.ShoppiStockHealthyTextColor
import com.shoppi.designsystem.theme.ShoppiStockLowTextColor
import com.shoppi.designsystem.theme.ShoppiStockOutTextColor
import com.shoppi.feature.analytics.charts.BarRow
import com.shoppi.feature.analytics.charts.DonutSlice
import com.shoppi.feature.analytics.charts.LineSeries
import com.shoppi.feature.analytics.charts.ShoppiBarChart
import com.shoppi.feature.analytics.charts.ShoppiDonutChart
import com.shoppi.feature.analytics.charts.ShoppiLineChart
import com.shoppi.feature.analytics.charts.stockStatusDonutColorIndex
import com.shoppi.model.Money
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
import com.shoppi.model.stock.formatQuantityMilli
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

// Shell adaptive precedent (DashboardScreen): expanded width >= 840dp
// gets the four-across card row and single-row filters; below it the
// phone arrangement (web grid-cols-2 / wrapped filter rows).
private val ExpandedBreakpoint = 840.dp

// Web useIsMobile replacement (spec 5.2): Movement/turnover sections
// default open at expanded-class width (>= 600dp, the DS medium
// breakpoint precedent in Dialogs.kt), collapsed below it.
private val MediumBreakpoint = 600.dp

/** One dropdown row option; a null [id] is the web "__all__" sentinel. */
private data class AnalyticsFilterOption(
    val id: String?,
    val label: String,
)

/** Model-formatted mean stock: the single round-half-up to milli done by
 * `summarizeStockCards`, with no second rounding to whole units at render. */
internal fun avgStockDisplay(avgStockMilli: Long): String =
    formatQuantityMilli(avgStockMilli)

/**
 * Stateless analytics screen (M19 spec 5.2, T6 slice): header,
 * tab strip, filter row (day preset / category / supplier with the
 * active-count badge + Clear), and — on the Stock tab — the four
 * summary cards (T6), the Stock tab chart/turnover sections (T7,
 * collapsible per web defaults), and the Suppliers tab + Export in T8.
 * Pending cards show skeletons (never fabricated zeros); errors
 * surface the banner with Retry.
 */
@Composable
fun AnalyticsScreen(
    state: AnalyticsUiState,
    onTabSelected: (AnalyticsTab) -> Unit,
    onCategorySelected: (String?) -> Unit,
    onSupplierSelected: (String?) -> Unit,
    onDayRangeSelected: (Int) -> Unit,
    onClearItemFilters: () -> Unit,
    onRetry: () -> Unit,
    onCategoryTap: (String) -> Unit = {},
    onItemTap: (String) -> Unit = {},
    onSupplierTap: (String) -> Unit = {},
    onExportCsv: () -> Unit = {},
    onExportWriteSuccess: () -> Unit = {},
    onExportWriteFailure: () -> Unit = {},
    onExportCancelled: () -> Unit = {},
    onExportMessageShown: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // CSV export (Task 8): SAF CreateDocument("text/csv") write
    // (DaybookListScreen precedent). The VM builds content+filename
    // into Ready; this effect launches the picker, the write runs
    // on IO, and the outcome drives the VM state machine whose
    // one-shot messages surface through the snackbar host below.
    val snackbarHostState = remember { SnackbarHostState() }
    val exportScope = rememberCoroutineScope()
    val exportContext = LocalContext.current
    val currentExport by rememberUpdatedState(state.export)
    val createCsvDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        val ready = currentExport as? AnalyticsExportState.Ready
        if (uri == null || ready == null) {
            onExportCancelled()
        } else {
            exportScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val stream = exportContext.contentResolver.openOutputStream(uri)
                            ?: throw IOException("No output stream for export URI")
                        stream.use { out ->
                            out.write(ready.content.toByteArray(Charsets.UTF_8))
                        }
                    }
                    onExportWriteSuccess()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onExportWriteFailure()
                }
            }
        }
    }
    LaunchedEffect(state.export) {
        when (val export = state.export) {
            is AnalyticsExportState.Ready -> createCsvDocument.launch(export.fileName)
            is AnalyticsExportState.Error -> {
                snackbarHostState.showSnackbar(export.message)
                onExportMessageShown()
            }
            AnalyticsExportState.Exported -> {
                snackbarHostState.showSnackbar("Report exported")
                onExportMessageShown()
            }
            AnalyticsExportState.Idle -> Unit
        }
    }
    val measured = if (BuildConfig.ANALYTICS_PERF_PROBES &&
        state.movements is AnalyticsSectionState.Ready && state.cards is AnalyticsSectionState.Ready
    ) modifier.drawWithContent {
        drawContent()
        RangeProbe.mark("draw", state.filters.days)
    } else modifier
    BoxWithConstraints(modifier = measured.fillMaxSize()) {
        val expanded = maxWidth >= ExpandedBreakpoint
        val wide600 = maxWidth >= MediumBreakpoint
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = if (expanded) ShoppiSpacing.screenHorizontalTablet else ShoppiSpacing.screenHorizontalPhone,
                    vertical = ShoppiSpacing.large,
                ),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = "Analytics", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "Stock, movement & supplier reports",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.canViewAnalytics) {
                    ShoppiOutlinedButton(
                        text = "Export CSV",
                        onClick = onExportCsv,
                        enabled = analyticsExportBlock(state) == null,
                        leadingIcon = ShoppiIcons.Download,
                        modifier = Modifier.testTag("analytics-export-csv"),
                    )
                }
            }
            if (!state.canViewAnalytics) {
                ShoppiEmptyState(
                    title = "Access denied",
                    message = "You don't have permission to view analytics.",
                    icon = ShoppiIcons.Lock,
                    modifier = Modifier.fillMaxWidth(),
                )
                return@Column
            }
            if (state.hasError) {
                AnalyticsErrorBanner(onRetry = onRetry, modifier = Modifier.fillMaxWidth())
            }
            ShoppiTabRow(
                tabs = AnalyticsTab.entries.map { it.label },
                selectedIndex = state.tab.ordinal,
                onSelect = { onTabSelected(AnalyticsTab.entries[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
            AnalyticsFiltersRow(
                state = state,
                expanded = expanded,
                onCategorySelected = onCategorySelected,
                onSupplierSelected = onSupplierSelected,
                onDayRangeSelected = onDayRangeSelected,
                onClearItemFilters = onClearItemFilters,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.tab == AnalyticsTab.SUPPLIERS) {
                AnalyticsSuppliersSection(
                    state = state,
                    expanded = expanded,
                    onSupplierTap = onSupplierTap,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.tab == AnalyticsTab.STOCK) {
                AnalyticsSummaryCards(
                    cards = state.cards,
                    compact = !expanded,
                    modifier = Modifier.fillMaxWidth(),
                )
                AnalyticsStockOverviewSection(
                    state = state,
                    expanded = expanded,
                    onCategoryTap = onCategoryTap,
                    modifier = Modifier.fillMaxWidth(),
                )
                AnalyticsCollapsibleSection(
                    title = "Movement Trends",
                    expandedDefault = wide600,
                    headerTag = "analytics-section-movement-header",
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AnalyticsMovementTrendsBody(
                        trends = state.movementTrends,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                AnalyticsCollapsibleSection(
                    title = "Turnover & Reorder Analysis",
                    expandedDefault = wide600,
                    headerTag = "analytics-section-turnover-header",
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AnalyticsTurnoverBody(
                        turnover = state.turnover,
                        expanded = expanded,
                        onItemTap = onItemTap,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(ShoppiSpacing.large),
        ) { snackbarData ->
            ShoppiSnackbar(text = snackbarData.visuals.message)
        }
    }
}

/** Web alert parity: cached values stay, retry refreshes (dashboard precedent). */
@Composable
private fun AnalyticsErrorBanner(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    ShoppiCard(modifier = modifier) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.large),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Text(
                text = "Analytics data couldn't be loaded",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = "Some analytics data failed to load. Showing the last loaded values where available \u2014 retry to refresh.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ShoppiButton(text = "Retry", onClick = onRetry)
        }
    }
}

@Composable
private fun AnalyticsFiltersRow(
    state: AnalyticsUiState,
    expanded: Boolean,
    onCategorySelected: (String?) -> Unit,
    onSupplierSelected: (String?) -> Unit,
    onDayRangeSelected: (Int) -> Unit,
    onClearItemFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filters = state.filters
    val categories = (state.categories as? AnalyticsSectionState.Ready)?.value
        ?: emptyList<AnalyticsCategoryRow>()
    val suppliers = (state.suppliers as? AnalyticsSectionState.Ready)?.value
        ?: emptyList<SupplierListItem>()
    val categoryOptions = listOf(AnalyticsFilterOption(null, "All Categories")) +
        categories.map { AnalyticsFilterOption(it.id, it.name) }
    val supplierOptions = listOf(AnalyticsFilterOption(null, "All Suppliers")) +
        suppliers.map { AnalyticsFilterOption(it.partyId, it.name) }

    @Composable
    fun dayField(fieldModifier: Modifier) {
        ShoppiDropdownField(
            value = ANALYTICS_DATE_PRESETS.firstOrNull { it.days == filters.days }
                ?: ANALYTICS_DATE_PRESETS.first(),
            onSelect = { onDayRangeSelected(it.days) },
            options = ANALYTICS_DATE_PRESETS,
            optionLabel = { it.label },
            label = "Date range",
            modifier = fieldModifier,
        )
    }

    @Composable
    fun categoryField(fieldModifier: Modifier) {
        ShoppiDropdownField(
            value = categoryOptions.firstOrNull { it.id == filters.categoryId }
                ?: categoryOptions.first(),
            onSelect = { onCategorySelected(it.id) },
            options = categoryOptions,
            optionLabel = { it.label },
            label = "Category",
            modifier = fieldModifier,
        )
    }

    @Composable
    fun supplierField(fieldModifier: Modifier) {
        ShoppiDropdownField(
            value = supplierOptions.firstOrNull { it.id == filters.supplierId }
                ?: supplierOptions.first(),
            onSelect = { onSupplierSelected(it.id) },
            options = supplierOptions,
            optionLabel = { it.label },
            label = "Supplier",
            modifier = fieldModifier,
        )
    }

    @Composable
    fun activeActions() {
        val count = state.activeFilterCount
        if (count > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ShoppiBadge(text = if (count == 1) "1 filter" else "$count filters")
                Spacer(modifier = Modifier.width(ShoppiSpacing.extraSmall))
                Icon(
                    imageVector = ShoppiIcons.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ShoppiTextButton(text = "Clear", onClick = onClearItemFilters)
            }
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        if (expanded) {
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                dayField(Modifier.weight(1f))
                categoryField(Modifier.weight(1f))
                supplierField(Modifier.weight(1f))
                activeActions()
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                dayField(Modifier.weight(1f))
                categoryField(Modifier.weight(1f))
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                supplierField(Modifier.weight(1f))
                activeActions()
            }
        }
    }
}

private data class SummaryCardDef(
    val tag: String,
    val label: String,
    val icon: ImageVector,
)

@Composable
private fun AnalyticsSummaryCards(
    cards: AnalyticsSectionState<StockSummaryMetrics>,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val metrics = (cards as? AnalyticsSectionState.Ready)?.value
    val below = metrics?.belowReorderCount ?: 0
    val defs = listOf(
        SummaryCardDef("analytics-card-total-value", "Total Inventory Value", ShoppiIcons.Payments),
        SummaryCardDef("analytics-card-total-skus", "Total SKUs", ShoppiIcons.Inventory2),
        SummaryCardDef("analytics-card-avg-stock", "Avg Stock Level", ShoppiIcons.Info),
        SummaryCardDef("analytics-card-below-reorder", "Below Reorder Point", ShoppiIcons.Error),
    )
    fun valueFor(tag: String): String? = metrics?.let {
        when (tag) {
            "analytics-card-total-value" -> formatPaiseZeroFraction(it.totalValuePaise)
            "analytics-card-total-skus" -> it.totalSkus.toString()
            "analytics-card-avg-stock" -> avgStockDisplay(it.avgStockMilli)
            else -> it.belowReorderCount.toString()
        }
    }
    @Composable
    fun tintFor(tag: String): Color = when (tag) {
        "analytics-card-below-reorder" ->
            if (below > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        "analytics-card-total-value" -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val rows: List<List<SummaryCardDef>> = if (compact) defs.chunked(2) else listOf(defs)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        rows.forEach { rowDefs ->
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
                rowDefs.forEach { def ->
                    ShoppiCard(modifier = Modifier.weight(1f).testTag(def.tag)) {
                        Column(
                            modifier = Modifier.padding(ShoppiSpacing.medium),
                            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = def.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(ShoppiSpacing.large),
                                    tint = tintFor(def.tag),
                                )
                                Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                                Text(
                                    text = def.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            when (cards) {
                                is AnalyticsSectionState.Loading -> ShoppiSkeleton(
                                    modifier = Modifier.size(
                                        width = ShoppiSpacing.extraLarge * 2,
                                        height = ShoppiSpacing.large,
                                    ),
                                )
                                is AnalyticsSectionState.Error -> Text(
                                    text = "\u2014",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag(def.tag + "-value"),
                                )
                                is AnalyticsSectionState.Ready -> Text(
                                    text = valueFor(def.tag).orEmpty(),
                                    style = MaterialTheme.typography.headlineMedium,
                                    modifier = Modifier.testTag(def.tag + "-value"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * en-IN grouped integer via the shipped Money formatter seam
 * (web donut center `total.toLocaleString("en-IN")`).
 */
internal fun formatGroupedCount(count: Int): String =
    Money(count * 100L).formatInrPlain().removeSuffix(".00")

/** Web StockStatusChart slice labels in fixed IN/LOW/OUT order. */
private fun statusLabel(kind: StockStatus): String = when (kind) {
    StockStatus.IN -> "In Stock"
    StockStatus.LOW -> "Low Stock"
    StockStatus.OUT -> "Out of Stock"
    StockStatus.NEGATIVE -> "Negative"
}

/** Web label percent: share of the slice sum, rounded to whole %. */
private fun percentText(count: Int, sliceSum: Int): String {
    if (sliceSum <= 0) return "0%"
    return "${Math.round(count * 100.0 / sliceSum)}%"
}

/** Per-section LoadOrder: pending skeleton / error dash / ready (T6 card precedent). */
@Composable
private fun AnalyticsSectionPlaceholder(tag: String, modifier: Modifier = Modifier) {
    ShoppiSkeleton(modifier = modifier.height(160.dp).testTag(tag))
}

@Composable
private fun AnalyticsSectionError(modifier: Modifier = Modifier) {
    Text(
        text = "\u2014",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun AnalyticsSectionEmpty(text: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.padding(vertical = ShoppiSpacing.large), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AnalyticsSubsectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/**
 * Web collapsible card (app.analytics.tsx): header row toggles the
 * body; the chevron rotates with state. The section follows
 * [expandedDefault] (Stock Overview always open; movement and
 * turnover open at >= 600dp) until the user toggles, which pins
 * an explicit override (web open ?? default pattern).
 */
@Composable
private fun AnalyticsCollapsibleSection(
    title: String,
    expandedDefault: Boolean,
    headerTag: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var override by remember { mutableStateOf<Boolean?>(null) }
    val open = override ?: expandedDefault
    ShoppiCard(modifier = modifier) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag(headerTag)
                    .clickable { override = !open }
                    // Report expanded state to assistive tech (M21 T3):
                    // the chevron rotation alone is not perceivable.
                    // (No `expanded` semantics property exists in this
                    // Compose version; stateDescription is the carrier.)
                    .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                    .padding(ShoppiSpacing.large),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Icon(
                    imageVector = ShoppiIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer {
                        rotationZ = if (open) 0f else -90f
                    },
                )
            }
            if (open) {
                Box(
                    modifier = Modifier.padding(
                        start = ShoppiSpacing.large,
                        end = ShoppiSpacing.large,
                        bottom = ShoppiSpacing.large,
                    ),
                ) {
                    content()
                }
            }
        }
    }
}

/** Web Stock Overview collapsible: by-category bars + status donut. */
@Composable
private fun AnalyticsStockOverviewSection(
    state: AnalyticsUiState,
    expanded: Boolean,
    onCategoryTap: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnalyticsCollapsibleSection(
        title = "Stock Overview",
        expandedDefault = true,
        headerTag = "analytics-section-stock-header",
        modifier = modifier,
    ) {
        val byCategoryBody: @Composable () -> Unit = {
            AnalyticsByCategoryBody(
                byCategory = state.byCategory,
                onCategoryTap = onCategoryTap,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val statusBody: @Composable () -> Unit = {
            AnalyticsStatusBody(
                status = state.statusDistribution,
                items = state.items,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (expanded) {
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.large)) {
                Box(modifier = Modifier.weight(1f)) { byCategoryBody() }
                Box(modifier = Modifier.weight(1f)) { statusBody() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large)) {
                byCategoryBody()
                statusBody()
            }
        }
    }
}

@Composable
private fun AnalyticsByCategoryBody(
    byCategory: AnalyticsSectionState<List<CategoryCount>>,
    onCategoryTap: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        AnalyticsSubsectionTitle(text = "Items by Category")
        when (byCategory) {
            is AnalyticsSectionState.Loading ->
                AnalyticsSectionPlaceholder(
                    tag = "analytics-chart-by-category-loading",
                    modifier = Modifier.fillMaxWidth(),
                )
            is AnalyticsSectionState.Error -> AnalyticsSectionError()
            is AnalyticsSectionState.Ready -> {
                val rowsData = byCategory.value
                if (rowsData.isEmpty()) {
                    AnalyticsSectionEmpty(
                        text = "No category data available",
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val maxCount = rowsData.maxOf { it.count }.coerceAtLeast(1)
                    ShoppiBarChart(
                        rows = rowsData.map { row ->
                            BarRow(
                                label = row.name,
                                valueText = row.count.toString(),
                                fraction = row.count / maxCount.toFloat(),
                                rawValue = row.count.toDouble(),
                            )
                        },
                        onBarTap = { index -> onCategoryTap(rowsData[index].categoryId) },
                        contentDescription = "Items by Category: " + rowsData.joinToString(", ") { row ->
                            "${row.name} ${row.count}"
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("analytics-chart-by-category"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnalyticsStatusBody(
    status: AnalyticsSectionState<List<StatusSlice>>,
    items: AnalyticsSectionState<List<com.shoppi.model.analytics.AnalyticsItemLite>>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        AnalyticsSubsectionTitle(text = "Stock Status Distribution")
        when (status) {
            is AnalyticsSectionState.Loading ->
                AnalyticsSectionPlaceholder(
                    tag = "analytics-chart-status-loading",
                    modifier = Modifier.fillMaxWidth(),
                )
            is AnalyticsSectionState.Error -> AnalyticsSectionError()
            is AnalyticsSectionState.Ready -> {
                val slicesData = status.value
                val totalItems = (items as? AnalyticsSectionState.Ready)?.value?.size
                    ?: slicesData.sumOf { it.count }
                if (totalItems == 0) {
                    AnalyticsSectionEmpty(
                        text = "No items to display",
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val sliceSum = slicesData.sumOf { it.count }
                    ShoppiDonutChart(
                        slices = slicesData.map { slice ->
                            DonutSlice(
                                label = statusLabel(slice.kind),
                                value = slice.count.toDouble(),
                                percentText = percentText(slice.count, sliceSum),
                                colorIndex = stockStatusDonutColorIndex(slice.kind),
                                outlier = slice.kind == StockStatus.NEGATIVE,
                            )
                        },
                        centerText = formatGroupedCount(totalItems),
                        contentDescription = "Stock Status Distribution: " + slicesData.joinToString(", ") { slice ->
                            "${statusLabel(slice.kind)} ${slice.count}"
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("analytics-chart-stock-status"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnalyticsMovementTrendsBody(
    trends: AnalyticsSectionState<List<TrendBucket>>,
    modifier: Modifier = Modifier,
) {
    when (trends) {
        is AnalyticsSectionState.Loading ->
            AnalyticsSectionPlaceholder(
                tag = "analytics-chart-movement-trends-loading",
                modifier = modifier,
            )
        is AnalyticsSectionState.Error -> AnalyticsSectionError(modifier = modifier)
        is AnalyticsSectionState.Ready -> {
            val buckets = trends.value
            if (buckets.isEmpty()) {
                AnalyticsSectionEmpty(
                    text = "No movements in this period",
                    modifier = modifier,
                )
            } else {
                ShoppiLineChart(
                    series = listOf(
                        LineSeries(
                            label = "Received",
                            points = buckets.map { it.received.toFloat() },
                            dashed = false,
                        ),
                        LineSeries(
                            label = "Shipped",
                            points = buckets.map { it.shipped.toFloat() },
                            dashed = true,
                        ),
                        LineSeries(
                            label = "Adjusted",
                            points = buckets.map { it.adjusted.toFloat() },
                            dashed = false,
                        ),
                    ),
                    xLabels = buckets.map { it.label },
                    contentDescription = "Movement Trends: Received ${buckets.sumOf { it.received }}, " +
                        "Shipped ${buckets.sumOf { it.shipped }}, Adjusted ${buckets.sumOf { it.adjusted }}",
                    modifier = modifier
                        .height(if (buckets.size <= 5) 180.dp else 300.dp)
                        .testTag("analytics-chart-movement-trends"),
                )
            }
        }
    }
}

/** Turnover rate at one decimal (web toFixed(1)), half-up via Formatter. */
private fun formatTurnoverRate(rate: Double): String =
    String.format(java.util.Locale.US, "%.1f", rate)

@Composable
private fun AnalyticsTurnoverBody(
    turnover: AnalyticsSectionState<TurnoverRankings>,
    expanded: Boolean,
    onItemTap: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (turnover) {
        is AnalyticsSectionState.Loading ->
            AnalyticsSectionPlaceholder(
                tag = "analytics-turnover-loading",
                modifier = modifier,
            )
        is AnalyticsSectionState.Error -> AnalyticsSectionError(modifier = modifier)
        is AnalyticsSectionState.Ready -> {
            val rankings = turnover.value
            val lists = listOf(
                TurnoverListDef(
                    key = "fastest",
                    title = "Fastest Moving",
                    entries = rankings.fastest,
                    metric = { entry -> "${formatTurnoverRate(entry.turnoverRate)}\u00d7 turnover" },
                ),
                TurnoverListDef(
                    key = "slowest",
                    title = "Slowest Moving",
                    entries = rankings.slowest,
                    metric = { entry -> "${formatTurnoverRate(entry.turnoverRate)}\u00d7 turnover" },
                ),
                TurnoverListDef(
                    key = "most-reordered",
                    title = "Most Reordered",
                    entries = rankings.mostReordered,
                    metric = { entry -> "${entry.receivedCount} receipts" },
                ),
            )
            if (expanded) {
                Row(
                    modifier = modifier,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                ) {
                    lists.forEach { def ->
                        AnalyticsTurnoverListCard(
                            def = def,
                            onItemTap = onItemTap,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                Column(
                    modifier = modifier,
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                ) {
                    lists.forEach { def ->
                        AnalyticsTurnoverListCard(
                            def = def,
                            onItemTap = onItemTap,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

private data class TurnoverListDef(
    val key: String,
    val title: String,
    val entries: List<TurnoverEntry>,
    val metric: (TurnoverEntry) -> String,
)

@Composable
private fun AnalyticsTurnoverListCard(
    def: TurnoverListDef,
    onItemTap: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier) {
        Column(modifier = Modifier.padding(ShoppiSpacing.large)) {
            Text(
                text = def.title,
                style = MaterialTheme.typography.labelLarge,
            )
            Spacer(modifier = Modifier.height(ShoppiSpacing.small))
            if (def.entries.isEmpty()) {
                Text(
                    text = "No data",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                def.entries.forEachIndexed { index, entry ->
                    if (index > 0) {
                        androidx.compose.material3.HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("analytics-turnover-${def.key}-${entry.itemId}")
                            .clickable { onItemTap(entry.itemId) }
                            .padding(vertical = ShoppiSpacing.small),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        Text(
                            text = "${index + 1}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(20.dp),
                        )
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (entry.sku.isNotBlank()) {
                            Text(
                                text = entry.sku,
                                style = ShoppiMonoTextStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = def.metric(entry),
                            style = ShoppiMonoTextStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
// ---------------------------------------------------------------------------
// Suppliers tab (Task 8, spec 5.2): Supplier Performance score cards,
// Spending by Supplier bars, Cost by Category donut, Cost Trend line.
// Web order and empty copy verbatim; only Cost by Category consumes
// the filtered items (VM-side), the rest ignore filters and days.
// ---------------------------------------------------------------------------

/** Web rateColor buckets (>=90 healthy / >=70 low / else out; null unavailable). */
private fun rateBucket(rate: Int?): String = when {
    rate == null -> "na"
    rate >= 90 -> "healthy"
    rate >= 70 -> "low"
    else -> "out"
}

@Composable
private fun rateColorToken(rate: Int?): Color = when (rateBucket(rate)) {
    // Text-grade theme variants (M21 T3): the graphical stock tokens
    // fail AA as normal text on light surfaces.
    "healthy" -> ShoppiStockHealthyTextColor()
    "low" -> ShoppiStockLowTextColor()
    "out" -> ShoppiStockOutTextColor()
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun AnalyticsSuppliersSection(
    state: AnalyticsUiState,
    expanded: Boolean,
    onSupplierTap: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large)) {
        AnalyticsSupplierPerformanceCard(
            metrics = state.supplierMetrics,
            expanded = expanded,
            modifier = Modifier.fillMaxWidth(),
        )
        val spendBody: @Composable () -> Unit = {
            AnalyticsSupplierSpendBody(
                spend = state.supplierSpend,
                onSupplierTap = onSupplierTap,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val costBody: @Composable () -> Unit = {
            AnalyticsCostByCategoryBody(
                costs = state.costByCategory,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // Web: two plain cards side by side on wide screens.
        if (expanded) {
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.large)) {
                ShoppiCard(modifier = Modifier.weight(1f)) {
                    Box(modifier = Modifier.padding(ShoppiSpacing.large)) { spendBody() }
                }
                ShoppiCard(modifier = Modifier.weight(1f)) {
                    Box(modifier = Modifier.padding(ShoppiSpacing.large)) { costBody() }
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large)) {
                ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.padding(ShoppiSpacing.large)) { spendBody() }
                }
                ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.padding(ShoppiSpacing.large)) { costBody() }
                }
            }
        }
        AnalyticsCostTrendCard(
            trend = state.costTrend,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AnalyticsSupplierPerformanceCard(
    metrics: AnalyticsSectionState<List<SupplierMetric>>,
    expanded: Boolean,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier.testTag("analytics-supplier-performance")) {
        Column(modifier = Modifier.padding(ShoppiSpacing.large)) {
            Text(text = "Supplier Performance", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(ShoppiSpacing.medium))
            when (metrics) {
                is AnalyticsSectionState.Loading ->
                    AnalyticsSectionPlaceholder(
                        tag = "analytics-supplier-metrics-loading",
                        modifier = Modifier.fillMaxWidth(),
                    )
                is AnalyticsSectionState.Error -> AnalyticsSectionError()
                is AnalyticsSectionState.Ready -> {
                    val rows = metrics.value
                    if (rows.isEmpty()) {
                        AnalyticsSectionEmpty(
                            text = "No supplier data",
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        val columns = if (expanded) 2 else 1
                        rows.chunked(columns).forEach { chunk ->
                            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
                                chunk.forEach { metric ->
                                    AnalyticsSupplierScoreCard(
                                        metric = metric,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(columns - chunk.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                            Spacer(modifier = Modifier.height(ShoppiSpacing.medium))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsSupplierScoreCard(metric: SupplierMetric, modifier: Modifier = Modifier) {
    ShoppiCard(modifier = modifier.testTag("analytics-supplier-${metric.supplierId}")) {
        Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
            Text(
                text = metric.supplierName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(ShoppiSpacing.small))
            AnalyticsScoreRow(label = "Total POs", value = metric.totalPOs.toString())
            AnalyticsScoreRow(
                label = "Avg Lead Time",
                value = metric.avgLeadTimeDays?.let { "${it}d" } ?: "\u2014",
            )
            AnalyticsScoreRow(
                label = "On-Time Rate",
                value = metric.onTimeRatePercent?.let { "$it%" } ?: "\u2014",
                valueColor = rateColorToken(metric.onTimeRatePercent),
                tag = "analytics-supplier-${metric.supplierId}-on-time-${rateBucket(metric.onTimeRatePercent)}",
            )
            AnalyticsScoreRow(
                label = "Fulfillment",
                value = metric.fulfillmentAccuracyPercent?.let { "$it%" } ?: "\u2014",
                valueColor = rateColorToken(metric.fulfillmentAccuracyPercent),
                tag = "analytics-supplier-${metric.supplierId}-fulfillment-${rateBucket(metric.fulfillmentAccuracyPercent)}",
            )
        }
    }
}

@Composable
private fun AnalyticsScoreRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    tag: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 32.dp)
            .padding(vertical = ShoppiSpacing.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = ShoppiMonoTextStyle,
            color = valueColor,
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
        )
    }
}

@Composable
private fun AnalyticsSupplierSpendBody(
    spend: AnalyticsSectionState<List<SupplierSpendRow>>,
    onSupplierTap: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        AnalyticsSubsectionTitle(text = "Spending by Supplier")
        when (spend) {
            is AnalyticsSectionState.Loading ->
                AnalyticsSectionPlaceholder(
                    tag = "analytics-supplier-spend-loading",
                    modifier = Modifier.fillMaxWidth(),
                )
            is AnalyticsSectionState.Error -> AnalyticsSectionError()
            is AnalyticsSectionState.Ready -> {
                val rowsData = spend.value
                if (rowsData.isEmpty()) {
                    AnalyticsSectionEmpty(
                        text = "No spending data",
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val maxSpend = rowsData.maxOf { it.spendPaise }.coerceAtLeast(1L)
                    ShoppiBarChart(
                        rows = rowsData.map { row ->
                            BarRow(
                                label = row.supplierName,
                                valueText = formatPaiseZeroFraction(row.spendPaise),
                                fraction = row.spendPaise / maxSpend.toFloat(),
                                rawValue = row.spendPaise.toDouble(),
                            )
                        },
                        onBarTap = { index -> onSupplierTap(rowsData[index].supplierId) },
                        contentDescription = "Spending by Supplier: " + rowsData.joinToString(", ") { row ->
                            "${row.supplierName} ${formatPaiseZeroFraction(row.spendPaise)}"
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("analytics-chart-supplier-spend"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnalyticsCostByCategoryBody(
    costs: AnalyticsSectionState<List<CategoryCost>>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        AnalyticsSubsectionTitle(text = "Cost by Category")
        when (costs) {
            is AnalyticsSectionState.Loading ->
                AnalyticsSectionPlaceholder(
                    tag = "analytics-cost-by-category-loading",
                    modifier = Modifier.fillMaxWidth(),
                )
            is AnalyticsSectionState.Error -> AnalyticsSectionError()
            is AnalyticsSectionState.Ready -> {
                val rowsData = costs.value
                if (rowsData.isEmpty()) {
                    AnalyticsSectionEmpty(
                        text = "No cost data",
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val totalPaise = rowsData.sumOf { it.valuePaise }
                    ShoppiDonutChart(
                        slices = rowsData.mapIndexed { index, cost ->
                            DonutSlice(
                                label = cost.name,
                                value = cost.valuePaise.toDouble(),
                                percentText = "(" + String.format(
                                    Locale.US,
                                    "%.1f%%",
                                    if (totalPaise > 0) cost.valuePaise * 100.0 / totalPaise else 0.0,
                                ) + ")",
                                // Cost slices are category-ranked: position-keyed hue
                                // is correct here (status slices stay kind-keyed).
                                colorIndex = index,
                            )
                        },
                        centerText = formatPaiseZeroFraction(totalPaise),
                        contentDescription = "Cost by Category: " + rowsData.joinToString(", ") { cost ->
                            "${cost.name} ${formatPaiseZeroFraction(cost.valuePaise)}"
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("analytics-chart-cost-by-category"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnalyticsCostTrendCard(
    trend: AnalyticsSectionState<List<MonthSpend>>,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier.testTag("analytics-cost-trend")) {
        Column(modifier = Modifier.padding(ShoppiSpacing.large)) {
            Text(text = "Cost Trend Over Time", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(ShoppiSpacing.medium))
            when (trend) {
                is AnalyticsSectionState.Loading ->
                    AnalyticsSectionPlaceholder(
                        tag = "analytics-cost-trend-loading",
                        modifier = Modifier.fillMaxWidth(),
                    )
                is AnalyticsSectionState.Error -> AnalyticsSectionError()
                is AnalyticsSectionState.Ready -> {
                    val buckets = trend.value
                    if (buckets.isEmpty()) {
                        AnalyticsSectionEmpty(
                            text = "No spending trend",
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        AnalyticsCostTrendBody(
                            buckets = buckets,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsCostTrendBody(buckets: List<MonthSpend>, modifier: Modifier = Modifier) {
    var cumulative by remember { mutableStateOf(false) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
            ShoppiChip(
                label = "Per Period",
                selected = !cumulative,
                onClick = { cumulative = false },
                modifier = Modifier.testTag("analytics-cost-trend-per-period"),
            )
            ShoppiChip(
                label = "Cumulative",
                selected = cumulative,
                onClick = { cumulative = true },
                modifier = Modifier.testTag("analytics-cost-trend-cumulative"),
            )
        }
        ShoppiLineChart(
            series = listOf(
                LineSeries(
                    label = if (cumulative) "Cumulative" else "Spend",
                    points = buckets.map {
                        (if (cumulative) it.cumulativePaise else it.spendPaise) / 100f
                    },
                    dashed = false,
                ),
            ),
            xLabels = buckets.map { it.label },
            contentDescription = "Cost Trend Over Time: " + buckets.joinToString(", ") { bucket ->
                val paise = if (cumulative) bucket.cumulativePaise else bucket.spendPaise
                "${bucket.label} ${formatPaiseZeroFraction(paise)}"
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .testTag("analytics-chart-cost-trend"),
        )
    }
}
