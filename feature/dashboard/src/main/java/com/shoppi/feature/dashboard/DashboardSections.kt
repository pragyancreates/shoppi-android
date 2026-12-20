package com.shoppi.feature.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shoppi.data.dashboard.NeedsAttentionData
import com.shoppi.data.dashboard.NeedsAttentionItem
import com.shoppi.data.dashboard.PoPanelCounts
import com.shoppi.data.dashboard.RecentMovement
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.shoppiMinTouchTarget
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSkeleton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.designsystem.theme.ShoppiStockLowTextColor
import com.shoppi.feature.analytics.AnomalyAlertCard
import com.shoppi.feature.analytics.ReorderSuggestionCard
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.analytics.anomalyDismissKey
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.dashboard.StockSummary
import com.shoppi.model.stock.formatQuantityMilli
import com.shoppi.model.stock.movementTypeLabel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val ActivityDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM, yyyy, hh:mm a", Locale.ENGLISH)

/** Greeting header: web getGreeting + name line and its two sublines. */
@Composable
internal fun DashboardGreetingHeader(greeting: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall)) {
        Text(text = greeting, style = MaterialTheme.typography.headlineSmall)
        Text(
            text = "Here is your live inventory status.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "Stock levels, alerts and recent movements",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Web dashboard data-error banner: cached values stay, retry refreshes. */
@Composable
internal fun DashboardErrorBanner(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    ShoppiCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .padding(ShoppiSpacing.large)
                .shoppiPoliteLiveRegion(),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Text(
                text = "Dashboard data couldn't be loaded",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = "Some inventory data failed to load. Showing the last cached values where available \u2014 retry to refresh.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ShoppiButton(text = "Retry", onClick = onRetry)
        }
    }
}

private data class MetricDef(
    val tag: String,
    val label: String,
    val filter: StockStatusFilter?,
    val icon: ImageVector,
)

@Composable
internal fun DashboardMetricCards(
    metrics: DashboardSectionState<StockSummary>,
    compact: Boolean,
    onMetricTap: (StockStatusFilter?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ready = metrics as? DashboardSectionState.Ready
    val summary = ready?.value
    val inStockTrend = when {
        summary == null -> null
        summary.total == 0 -> "No SKUs yet"
        else -> {
            val pct = (summary.inStock.toDouble() / maxOf(summary.total, 1) * 100).roundToInt()
            "$pct% of SKUs in stock"
        }
    }
    val defs = listOf(
        MetricDef("metric-total", "Total SKUs", null, ShoppiIcons.Inventory2),
        MetricDef("metric-in", "In Stock", StockStatusFilter.IN_STOCK, ShoppiIcons.Check),
        MetricDef("metric-low", "Low Stock", StockStatusFilter.LOW, ShoppiIcons.Info),
        MetricDef("metric-out", "Out of Stock", StockStatusFilter.OUT, ShoppiIcons.Error),
    )
    fun valueFor(tag: String): Int? = when (tag) {
        "metric-total" -> summary?.total
        "metric-in" -> summary?.inStock
        "metric-low" -> summary?.lowStock
        else -> summary?.outOfStock
    }
    val rows: List<List<MetricDef>> = if (compact) defs.chunked(2) else listOf(defs)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        rows.forEach { rowDefs ->
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
                rowDefs.forEach { def ->
                    ShoppiCard(
                        modifier = Modifier.weight(1f).testTag(def.tag),
                        onClick = { onMetricTap(def.filter) },
                    ) {
                        Column(
                            modifier = Modifier.padding(ShoppiSpacing.medium),
                            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = def.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(ShoppiSpacing.large),
                                    tint = when (def.tag) {
                                        "metric-in" -> MaterialTheme.colorScheme.primary
                                        "metric-low" -> MaterialTheme.colorScheme.tertiary
                                        "metric-out" -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                                Text(
                                    text = def.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            when (metrics) {
                                is DashboardSectionState.Loading -> ShoppiSkeleton(
                                    modifier = Modifier.size(width = ShoppiSpacing.extraLarge * 2, height = ShoppiSpacing.large),
                                )
                                is DashboardSectionState.Error -> Text(
                                    text = "\u2014",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                is DashboardSectionState.Ready -> Text(
                                    text = valueFor(def.tag).toString(),
                                    style = MaterialTheme.typography.headlineMedium,
                                    modifier = Modifier.testTag(def.tag + "-value"),
                                )
                            }
                            if (def.tag == "metric-in" && inStockTrend != null) {
                                Text(
                                    text = inStockTrend,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DashboardNeedsAttentionSection(
    needs: DashboardSectionState<NeedsAttentionData>,
    poCounts: DashboardSectionState<PoPanelCounts>,
    healthy: Boolean,
    permissions: DashboardPermissions,
    onMetricTap: (StockStatusFilter?) -> Unit,
    onItemTap: (String) -> Unit,
    onCreatePo: (DashboardRestockTarget) -> Unit,
    onLogReceipt: (String) -> Unit,
    onOpenPurchaseOrders: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier) {
        Column(modifier = Modifier.padding(ShoppiSpacing.large)) {
            val needsReady = needs as? DashboardSectionState.Ready
            val poReady = poCounts as? DashboardSectionState.Ready
            val alertCount = if (needsReady != null && poReady != null) {
                needsReady.value.outItems.size + needsReady.value.lowItems.size + poReady.value.overdueCount
            } else {
                0
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Needs Attention",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                when {
                    healthy -> ShoppiBadge(text = "Healthy", tone = ShoppiBadgeTone.Success)
                    needsReady != null && alertCount > 0 -> ShoppiBadge(
                        text = "$alertCount " + if (alertCount == 1) "alert" else "alerts",
                        tone = ShoppiBadgeTone.Warning,
                    )
                }
                if (needsReady != null && !healthy) {
                    ShoppiTextButton(text = "View all stock", onClick = { onMetricTap(null) })
                }
            }
            Spacer(modifier = Modifier.size(ShoppiSpacing.medium))
            when {
                needs is DashboardSectionState.Loading || poCounts is DashboardSectionState.Loading -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                        modifier = Modifier.semantics { contentDescription = "Checking stock\u2026" },
                    ) {
                        repeat(3) {
                            ShoppiSkeleton(modifier = Modifier.fillMaxWidth().height(ShoppiSpacing.extraLarge * 2 - ShoppiSpacing.extraSmall))
                        }
                    }
                }
                needs is DashboardSectionState.Error || poCounts is DashboardSectionState.Error -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        Text(
                            text = "Couldn't check stock right now",
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "We couldn't verify stock levels just now. Retry to check again.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        ShoppiButton(text = "Retry", onClick = onRetry)
                    }
                }
                healthy -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
                            Icon(
                                imageVector = ShoppiIcons.Check,
                                contentDescription = null,
                                modifier = Modifier.padding(ShoppiSpacing.medium).size(ShoppiSpacing.extraLarge),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        Text(
                            text = "All clear \u2014 inventory is healthy",
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "No items are low on stock or overdue for restock.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(modifier = Modifier.size(ShoppiSpacing.medium))
                    ShoppiOutlinedButton(
                        text = "View Full Catalog",
                        onClick = { onMetricTap(null) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                else -> {
                    val data = needsReady!!.value
                    val counts = poReady!!.value
                    if (data.outItems.isNotEmpty()) {
                        NeedsStockGroup(
                            header = "Out of Stock (${data.outItems.size})",
                            items = data.outItems.take(3),
                            hiddenCount = data.outItems.size - minOf(data.outItems.size, 3),
                            isOut = true,
                            permissions = permissions,
                            onMore = { onMetricTap(StockStatusFilter.OUT) },
                            onItemTap = onItemTap,
                            onCreatePo = onCreatePo,
                            onLogReceipt = onLogReceipt,
                        )
                    }
                    if (data.lowItems.isNotEmpty()) {
                        if (data.outItems.isNotEmpty()) Spacer(modifier = Modifier.size(ShoppiSpacing.large))
                        NeedsStockGroup(
                            header = "Low Stock (${data.lowItems.size})",
                            items = data.lowItems.take(4),
                            hiddenCount = data.lowItems.size - minOf(data.lowItems.size, 4),
                            isOut = false,
                            permissions = permissions,
                            onMore = { onMetricTap(StockStatusFilter.LOW) },
                            onItemTap = onItemTap,
                            onCreatePo = onCreatePo,
                            onLogReceipt = onLogReceipt,
                        )
                    }
                    if (counts.pendingCount > 0 || counts.overdueCount > 0) {
                        Spacer(modifier = Modifier.size(ShoppiSpacing.large))
                        PoPanel(counts = counts, onOpenPurchaseOrders = onOpenPurchaseOrders)
                    }
                }
            }
        }
    }
}

@Composable
private fun NeedsStockGroup(
    header: String,
    items: List<NeedsAttentionItem>,
    hiddenCount: Int,
    isOut: Boolean,
    permissions: DashboardPermissions,
    onMore: () -> Unit,
    onItemTap: (String) -> Unit,
    onCreatePo: (DashboardRestockTarget) -> Unit,
    onLogReceipt: (String) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (isOut) ShoppiIcons.Error else ShoppiIcons.Info,
            contentDescription = null,
            modifier = Modifier.size(ShoppiSpacing.large),
            tint = if (isOut) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.tertiary
            },
        )
        Spacer(modifier = Modifier.width(ShoppiSpacing.small))
        Text(
            text = header,
            style = MaterialTheme.typography.labelLarge,
            color = if (isOut) MaterialTheme.colorScheme.error else ShoppiStockLowTextColor(),
            modifier = Modifier.weight(1f),
        )
        if (hiddenCount > 0) {
            ShoppiTextButton(text = "+$hiddenCount more", onClick = onMore)
        }
    }
    Spacer(modifier = Modifier.size(ShoppiSpacing.small))
    Column {
        items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            NeedsAttentionRow(
                item = item,
                isOut = isOut,
                permissions = permissions,
                onItemTap = onItemTap,
                onCreatePo = onCreatePo,
                onLogReceipt = onLogReceipt,
            )
        }
    }
}

@Composable
private fun NeedsAttentionRow(
    item: NeedsAttentionItem,
    isOut: Boolean,
    permissions: DashboardPermissions,
    onItemTap: (String) -> Unit,
    onCreatePo: (DashboardRestockTarget) -> Unit,
    onLogReceipt: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = ShoppiSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f)
                .clickable { onItemTap(item.id) }
                .shoppiMinTouchTarget()
                .testTag("needs-row-" + item.id),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(ShoppiSpacing.small)
                    .background(
                        color = if (isOut) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                        shape = CircleShape,
                    ),
            )
            Spacer(modifier = Modifier.width(ShoppiSpacing.medium))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.sku,
                    style = ShoppiMonoTextStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.width(ShoppiSpacing.small))
            if (isOut) {
                ShoppiBadge(text = "0 in stock", tone = ShoppiBadgeTone.Error)
            } else {
                Text(
                    text = formatQuantityMilli(item.stockMilli) + " left \u00b7 reorder at " +
                        formatQuantityMilli(item.reorderMilli),
                    style = MaterialTheme.typography.labelMedium,
                    color = ShoppiStockLowTextColor(),
                )
            }
        }
        when (restockActionFor(item, permissions)) {
            DashboardRestockAction.CREATE_PO -> {
                Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                ShoppiOutlinedButton(
                    text = "Create PO",
                    onClick = { onCreatePo(createPoTargetFor(item)) },
                    modifier = Modifier.testTag("restock-create-" + item.id),
                )
            }
            DashboardRestockAction.LOG_RECEIPT -> {
                Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                ShoppiOutlinedButton(
                    text = "Log receipt",
                    onClick = { onLogReceipt(item.id) },
                    modifier = Modifier.testTag("restock-log-" + item.id),
                )
            }
            DashboardRestockAction.NONE -> Unit
        }
    }
}

@Composable
private fun PoPanel(counts: PoPanelCounts, onOpenPurchaseOrders: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = ShoppiIcons.Inventory2,
                    contentDescription = null,
                    modifier = Modifier.size(ShoppiSpacing.large),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                Text(
                    text = "PURCHASE ORDERS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                ShoppiTextButton(
                    text = "Manage Orders",
                    onClick = onOpenPurchaseOrders,
                    modifier = Modifier.testTag("po-panel-manage"),
                )
            }
            Spacer(modifier = Modifier.size(ShoppiSpacing.small))
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                if (counts.overdueCount > 0) {
                    Surface(
                        onClick = onOpenPurchaseOrders,
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.testTag("po-chip-overdue"),
                    ) {
                        Text(
                            text = "${counts.overdueCount} Overdue",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = ShoppiSpacing.medium, vertical = ShoppiSpacing.small),
                        )
                    }
                }
                if (counts.pendingCount > 0) {
                    Surface(
                        onClick = onOpenPurchaseOrders,
                        color = MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(ShoppiSpacing.extraSmall / 4, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.testTag("po-chip-pending"),
                    ) {
                        Text(
                            text = "${counts.pendingCount} Pending",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = ShoppiSpacing.medium, vertical = ShoppiSpacing.small),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DashboardRecentActivitySection(
    recent: DashboardSectionState<List<RecentMovement>>,
    onOpenDaybook: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier) {
        Column(modifier = Modifier.padding(ShoppiSpacing.large)) {
            Text(text = "Recent Activity", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.size(ShoppiSpacing.medium))
            when (recent) {
                is DashboardSectionState.Loading -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                        modifier = Modifier.semantics { contentDescription = "Loading recent activity" },
                    ) {
                        repeat(5) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ShoppiSkeleton(modifier = Modifier.size(ShoppiSpacing.extraLarge + ShoppiSpacing.small))
                                Spacer(modifier = Modifier.width(ShoppiSpacing.medium))
                                Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall), modifier = Modifier.weight(1f)) {
                                    ShoppiSkeleton(modifier = Modifier.fillMaxWidth(0.6f).height(ShoppiSpacing.medium))
                                    ShoppiSkeleton(modifier = Modifier.fillMaxWidth(0.35f).height(ShoppiSpacing.medium))
                                }
                            }
                        }
                    }
                }
                is DashboardSectionState.Error -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        Text(
                            text = "Couldn\u2019t load recent activity",
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "Recent stock movements couldn\u2019t be loaded. Please try again later.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        ShoppiButton(text = "Retry", onClick = onRetry)
                    }
                }
                is DashboardSectionState.Ready -> {
                    val movements = recent.value
                    if (movements.isEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                        ) {
                            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.large) {
                                Icon(
                                    imageVector = ShoppiIcons.Book,
                                    contentDescription = null,
                                    modifier = Modifier.padding(ShoppiSpacing.medium).size(ShoppiSpacing.extraLarge),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(text = "No recent activity", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "Stock movements and transactions will appear here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    } else {
                        movements.take(5).forEachIndexed { index, movement ->
                            ActivityRow(movement = movement, modifier = Modifier.testTag("activity-row-$index"))
                        }
                        if (movements.size > 5) {
                            ShoppiTextButton(
                                text = "View all",
                                onClick = onOpenDaybook,
                                modifier = Modifier.testTag("activity-view-all"),
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.size(ShoppiSpacing.medium))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.size(ShoppiSpacing.small))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = ShoppiIcons.MenuBook,
                    contentDescription = null,
                    modifier = Modifier.size(ShoppiSpacing.large),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                Text(
                    text = "Latest stock movements",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                ShoppiTextButton(
                    text = "View Daybook",
                    onClick = onOpenDaybook,
                    modifier = Modifier.testTag("activity-view-daybook"),
                )
            }
        }
    }
}

@Composable
private fun ActivityRow(movement: RecentMovement, modifier: Modifier = Modifier) {
    val label = movementTypeLabel(movement.typeWire)
    val dateLabel = Instant.ofEpochMilli(movement.createdAtMillis)
        .atZone(ZoneId.systemDefault()).format(ActivityDateFormatter)
    val meta = buildString {
        append(label)
        append(" \u2022 ")
        append(dateLabel)
        if (!movement.performedBy.isNullOrBlank()) {
            append(" \u2022 ")
            append(movement.performedBy)
        }
    }
    val signed = if (movement.quantityMilli > 0) "+" + formatQuantityMilli(movement.quantityMilli)
        else formatQuantityMilli(movement.quantityMilli)
    val unit = movement.itemUnit?.trim().orEmpty()
    val qtyText = if (unit.isNotEmpty()) "$signed $unit" else signed
    val qtyColor = when {
        movement.quantityMilli > 0 -> MaterialTheme.colorScheme.primary
        movement.quantityMilli < 0 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(modifier = modifier.fillMaxWidth().padding(vertical = ShoppiSpacing.small), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            color = when (label) {
                "Received" -> MaterialTheme.colorScheme.primaryContainer
                "Shipped" -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            },
            shape = MaterialTheme.shapes.medium,
        ) {
            Icon(
                imageVector = when (label) {
                    "Received" -> ShoppiIcons.Download
                    "Shipped" -> ShoppiIcons.UploadFile
                    else -> ShoppiIcons.Edit
                },
                contentDescription = null,
                modifier = Modifier.padding(ShoppiSpacing.small).size(ShoppiSpacing.large),
                tint = when (label) {
                    "Received" -> MaterialTheme.colorScheme.onPrimaryContainer
                    "Shipped" -> MaterialTheme.colorScheme.onErrorContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        Spacer(modifier = Modifier.width(ShoppiSpacing.medium))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = movement.itemName ?: movement.itemId, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(ShoppiSpacing.small))
        Text(
            text = qtyText,
            style = ShoppiMonoTextStyle,
            color = qtyColor,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DashboardQuickAddSection(
    quickAdd: DashboardSectionState<QuickAddUiData>,
    onQuickAddPreset: (String?) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (quickAdd) {
        is DashboardSectionState.Loading -> {
            Column(
                modifier = modifier.semantics { contentDescription = "Quick add presets" },
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                ShoppiSkeleton(modifier = Modifier.size(width = ShoppiSpacing.extraLarge * 4, height = ShoppiSpacing.large))
                Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                    repeat(4) {
                        ShoppiSkeleton(modifier = Modifier.size(width = ShoppiSpacing.extraLarge * 3, height = ShoppiSpacing.extraLarge))
                    }
                }
            }
        }
        is DashboardSectionState.Error -> {
            ShoppiCard(modifier = modifier) {
                Row(
                    modifier = Modifier.padding(ShoppiSpacing.large),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Couldn\u2019t load presets.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    ShoppiTextButton(text = "Retry", onClick = onRetry)
                }
            }
        }
        is DashboardSectionState.Ready -> {
            val data = quickAdd.value
            if (data.enabledTotal == 0) {
                ShoppiCard(modifier = modifier, selected = false) {
                    Column(
                        modifier = Modifier.padding(ShoppiSpacing.large),
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        Text(text = "Enable presets to add items faster", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Presets prefill the fields, HSN and GST for what you sell.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ShoppiButton(text = "Choose presets", onClick = { onQuickAddPreset(null) })
                    }
                }
            } else {
                Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Quick add",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${data.chips.size} of ${data.enabledTotal} presets",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                        data.chips.forEach { chip ->
                            Surface(
                                onClick = { onQuickAddPreset(chip.key) },
                                color = MaterialTheme.colorScheme.surface,
                                shape = CircleShape,
                                border = BorderStroke(ShoppiSpacing.extraSmall / 4, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.testTag("quickadd-chip-" + chip.key),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = ShoppiSpacing.medium, vertical = ShoppiSpacing.small),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(text = chip.label, style = MaterialTheme.typography.labelLarge)
                                    if (chip.isCustom) {
                                        Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                                        ShoppiBadge(text = "Custom", tone = ShoppiBadgeTone.Info)
                                    }
                                }
                            }
                        }
                        Surface(
                            onClick = { onQuickAddPreset(null) },
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = CircleShape,
                            modifier = Modifier.testTag("quickadd-all-presets"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = ShoppiSpacing.medium, vertical = ShoppiSpacing.small),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = ShoppiIcons.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(ShoppiSpacing.large),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                                Text(
                                    text = "All presets",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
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
 * Shared insight-section header (M19 spec 5.4): web icon chip +
 * title/badge (+subtitle) on the left, the "view all" link on the
 * right. Both dashboard insight sections share this chrome; the
 * cards themselves are the T9 surfaces.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DashboardInsightHeader(
    icon: ImageVector,
    iconContainerColor: androidx.compose.ui.graphics.Color,
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    badgeText: String,
    badgeTone: ShoppiBadgeTone,
    subtitle: String?,
    linkText: String,
    linkTestTag: String,
    onLink: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(color = iconContainerColor, shape = MaterialTheme.shapes.medium),
                contentAlignment = Alignment.Center,
            ) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = iconTint)
            }
            Spacer(modifier = Modifier.width(ShoppiSpacing.small))
            Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                ) {
                    Text(text = title, style = MaterialTheme.typography.titleMedium)
                    ShoppiBadge(text = badgeText, tone = badgeTone)
                }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        ShoppiTextButton(text = linkText, onClick = onLink, modifier = Modifier.testTag(linkTestTag))
    }
}

/**
 * Unusual stock movements (M19 spec 5.4, web
 * `DashboardAnomalySection`): 30-day window, undismissed top 3 with
 * the pre-slice count badge. Hidden entirely while pending, on
 * error, or when no alert is visible.
 */
@Composable
internal fun DashboardAnomalySection(
    section: DashboardSectionState<AnomalySectionData>,
    onDismissAnomaly: (AnomalyAlert) -> Unit,
    onItemTap: (String) -> Unit,
    onOpenInsights: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ready = section as? DashboardSectionState.Ready ?: return
    val data = ready.value
    if (data.top.isEmpty()) return
    Column(
        modifier = modifier.testTag("dashboard-anomaly-section"),
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
    ) {
        DashboardInsightHeader(
            icon = ShoppiIcons.Warning,
            iconContainerColor = MaterialTheme.colorScheme.errorContainer,
            iconTint = MaterialTheme.colorScheme.error,
            title = "Unusual stock movements",
            badgeText = "${data.count} detected",
            badgeTone = ShoppiBadgeTone.Error,
            subtitle = null,
            linkText = "View all unusual movements",
            linkTestTag = "dashboard-anomaly-view-all",
            onLink = onOpenInsights,
        )
        data.top.forEach { (alert, itemName) ->
            key(anomalyDismissKey(alert)) {
                AnomalyAlertCard(
                    alert = alert,
                    itemName = itemName,
                    itemSku = null,
                    onDismiss = { onDismissAnomaly(alert) },
                    onItemTap = { onItemTap(alert.itemId) },
                    modifier = Modifier.testTag("anomaly-card-" + anomalyDismissKey(alert)),
                )
            }
        }
    }
}

/**
 * Suggested Orders & Restock (M19 spec 5.4, web
 * `DashboardReorderSection`): dashboard-visible, undismissed top 6
 * with the pre-slice count badge, in the web 1/2/3-column grid.
 * Hidden entirely while pending, on error, or when empty.
 */
@Composable
internal fun DashboardReorderSection(
    section: DashboardSectionState<ReorderSectionData>,
    onApplyReorder: suspend (ReorderAnalysis) -> Boolean,
    onDismissReorder: (ReorderAnalysis) -> Unit,
    onOpenInsights: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ready = section as? DashboardSectionState.Ready ?: return
    val data = ready.value
    if (data.top.isEmpty()) return
    BoxWithConstraints(modifier = modifier.testTag("dashboard-reorder-section")) {
        val columns = when {
            maxWidth >= 840.dp -> 3
            maxWidth >= 600.dp -> 2
            else -> 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
            DashboardInsightHeader(
                icon = ShoppiIcons.AutoAwesome,
                iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                iconTint = MaterialTheme.colorScheme.primary,
                title = "Suggested Orders & Restock",
                badgeText = data.totalVisible.toString(),
                badgeTone = ShoppiBadgeTone.Neutral,
                subtitle = "Suggested reorder points based on turnover and lead times.",
                linkText = "View all suggestions",
                linkTestTag = "dashboard-reorder-view-all",
                onLink = onOpenInsights,
            )
            data.top.chunked(columns).forEach { rowItems ->
                Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
                    rowItems.forEach { analysis ->
                        key(analysis.itemId) {
                            ReorderSuggestionCard(
                                analysis = analysis,
                                onApply = { onApplyReorder(analysis) },
                                onDismiss = { onDismissReorder(analysis) },
                                modifier = Modifier.weight(1f)
                                    .testTag("reorder-card-" + analysis.itemId),
                            )
                        }
                    }
                    repeat(columns - rowItems.size) {
                        Box(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}