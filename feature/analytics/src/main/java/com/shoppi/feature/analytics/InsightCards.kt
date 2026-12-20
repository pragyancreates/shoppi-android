package com.shoppi.feature.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.AnomalySeverity
import com.shoppi.model.analytics.ConfidenceLevel
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.stock.formatQuantityMilli
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Apply-display identity: a card is "Updated" for exactly the
 * `(itemId, suggested point, suggested qty)` it was applied to. A
 * changed suggestion (web lead-time edit / new consumption) gets a new
 * key and therefore a fresh Apply button; undo clears the key explicitly.
 */
internal fun reorderApplyKey(analysis: ReorderAnalysis): String =
    "${analysis.itemId}:${analysis.suggestedReorderPointMilli}:${analysis.suggestedReorderQuantityMilli}"

/** Web `toFixed(1)` units/day rendering of a milli amount. */
internal fun formatUnitsOneDecimal(milli: Long): String =
    String.format(Locale.US, "%.1f", milli / 1000.0)

/** Web `toFixed(1)` rendering of the Double milli display field. */
internal fun formatAvgDailyOneDecimal(avgDailyMilli: Double): String =
    String.format(Locale.US, "%.1f", avgDailyMilli / 1000.0)

/**
 * Reorder suggestion card (web `ReorderSuggestionCard.tsx`, spec
 * 5.3; shared with the dashboard T10 section). Self-contained:
 * callbacks only, no navigation. [onApply] mirrors the web
 * `(analysis) => Promise<boolean>` contract as a suspend call so
 * the confirm dialog can hold open until the write settles — it
 * cannot dismiss while applying, a failed apply closes the dialog
 * (retry via the Apply button) and leaves the card un-applied, and
 * a successful apply dims the card behind the "Updated" chip.
 * When the suggestion is null (unknown lead time) the Apply button
 * is not rendered at all and the verbatim lead-time notice shows.
 */
@Composable
fun ReorderSuggestionCard(
    analysis: ReorderAnalysis,
    onApply: suspend () -> Boolean,
    onDismiss: () -> Unit,
    /** Hoisted applied state (Insights). Null keeps the local state used by the dashboard surface. */
    applied: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    // Keyed by the applied suggestion, not just the item: a re-suggestion
    // resets the local state even when the card is still on screen.
    var locallyApplied by remember(reorderApplyKey(analysis)) { mutableStateOf(false) }
    val isApplied = applied ?: locallyApplied
    var confirmOpen by remember(analysis.itemId) { mutableStateOf(false) }
    var applying by remember(analysis.itemId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val hasSuggestion = analysis.suggestedReorderPointMilli != null &&
        analysis.suggestedReorderQuantityMilli != null
    val days = analysis.daysUntilStockout
    val isCritical = days != null && days < 7
    val isWarning = days != null && days in 7..14

    val stockStatusLabel: String
    val stockStatusTone: ShoppiBadgeTone
    when {
        analysis.currentStockMilli == 0L -> {
            stockStatusLabel = "Out of Stock"
            stockStatusTone = ShoppiBadgeTone.Error
        }
        analysis.currentStockMilli <= analysis.currentReorderPointMilli -> {
            stockStatusLabel = "Low Stock"
            stockStatusTone = ShoppiBadgeTone.Warning
        }
        else -> {
            stockStatusLabel = "In Stock"
            stockStatusTone = ShoppiBadgeTone.Success
        }
    }
    val confidenceLabel = when (analysis.confidence) {
        ConfidenceLevel.HIGH -> "High"
        ConfidenceLevel.MEDIUM -> "Medium"
        ConfidenceLevel.LOW -> "Low"
    }

    ShoppiCard(
        modifier = modifier.graphicsLayer(alpha = if (isApplied) 0.8f else 1f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.large),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                ) {
                    Text(
                        text = analysis.itemName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    ) {
                        if (analysis.sku.isNotBlank()) {
                            Text(
                                text = analysis.sku,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "•",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        ShoppiBadge(text = stockStatusLabel, tone = stockStatusTone)
                        ShoppiBadge(text = confidenceLabel, tone = ShoppiBadgeTone.Neutral)
                    }
                }
                if (days != null) {
                    ShoppiBadge(
                        text = "${days}d left",
                        tone = when {
                            isCritical -> ShoppiBadgeTone.Error
                            isWarning -> ShoppiBadgeTone.Warning
                            else -> ShoppiBadgeTone.Neutral
                        },
                        leadingIcon = when {
                            isCritical -> ShoppiIcons.Warning
                            isWarning -> ShoppiIcons.TrendingDown
                            else -> null
                        },
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.medium,
                    )
                    .padding(ShoppiSpacing.small),
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                InsightMetric(
                    label = "Current",
                    value = formatQuantityMilli(analysis.currentStockMilli),
                    valueColor = if (analysis.currentStockMilli < 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f),
                )
                InsightMetric(
                    label = "Reorder point",
                    value = "${formatQuantityMilli(analysis.currentReorderPointMilli)} → " +
                        (analysis.suggestedReorderPointMilli?.let { formatQuantityMilli(it) }
                            ?: "—"),
                    valueColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                InsightMetric(
                    label = "Suggested reorder",
                    value = analysis.suggestedReorderQuantityMilli?.let {
                        "+${formatQuantityMilli(it)}"
                    } ?: "—",
                    valueColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }

            if (analysis.leadTimeDays == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                ) {
                    Icon(
                        imageVector = ShoppiIcons.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Lead time unknown — add the supplier lead time to get a reorder suggestion.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                Text(
                    text = "Avg daily: ${formatAvgDailyOneDecimal(analysis.avgDailyConsumptionMilli)}/day",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (isApplied) {
                    ShoppiBadge(
                        text = "Updated",
                        tone = ShoppiBadgeTone.Success,
                        leadingIcon = ShoppiIcons.Check,
                    )
                } else {
                    ShoppiOutlinedButton(
                        text = "Dismiss",
                        onClick = onDismiss,
                        leadingIcon = ShoppiIcons.Close,
                    )
                    if (hasSuggestion) {
                        ShoppiButton(
                            text = "Apply",
                            onClick = { confirmOpen = true },
                            leadingIcon = ShoppiIcons.AutoAwesome,
                        )
                    }
                }
            }
        }
    }

    if (confirmOpen) {
        AlertDialog(
            onDismissRequest = {
                // Web dialog stays put while the write is in flight.
                if (!applying) confirmOpen = false
            },
            title = { Text(text = "Apply reorder point for ${analysis.itemName}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                    Text(
                        text = "Update the reorder settings for ${analysis.itemName} to the suggested values.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.medium,
                            )
                            .padding(ShoppiSpacing.medium),
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Reorder point",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${formatQuantityMilli(analysis.currentReorderPointMilli)} → " +
                                    (analysis.suggestedReorderPointMilli?.let {
                                        formatQuantityMilli(it)
                                    } ?: "—"),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Reorder quantity",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${formatQuantityMilli(analysis.currentReorderQuantityMilli)} → " +
                                    (analysis.suggestedReorderQuantityMilli?.let {
                                        formatQuantityMilli(it)
                                    } ?: "—"),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (applying) return@Button
                        scope.launch {
                            applying = true
                            val ok = try {
                                onApply()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                false
                            }
                            if (ok && applied == null) locallyApplied = true
                            applying = false
                            confirmOpen = false
                        }
                    },
                    enabled = !applying,
                ) {
                    Text(text = if (applying) "Applying\u2026" else "Apply reorder point")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmOpen = false },
                    enabled = !applying,
                ) {
                    Text(text = "Cancel")
                }
            },
            shape = MaterialTheme.shapes.large,
        )
    }
}

@Composable
private fun InsightMetric(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
        )
    }
}

private val anomalyDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a", Locale.ENGLISH)

/** Web detector type label: underscores to spaces, each word capitalized. */
internal fun anomalyTypeLabel(alert: AnomalyAlert): String =
    alert.type.wire.replace('_', ' ').split(' ')
        .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }

/**
 * Anomaly alert card (web `AnomalyAlertCard.tsx`, spec 5.3; shared
 * with the dashboard T10 section). Self-contained: [onItemTap]
 * fires from both the item link and the Investigate button;
 * [onDismiss] from the dismiss icon button.
 */
@Composable
fun AnomalyAlertCard(
    alert: AnomalyAlert,
    itemName: String?,
    itemSku: String?,
    onDismiss: () -> Unit,
    onItemTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isCritical = alert.severity == AnomalySeverity.CRITICAL
    ShoppiCard(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.large),
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(
                        color = if (isCritical) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        shape = MaterialTheme.shapes.medium,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isCritical) ShoppiIcons.Warning else ShoppiIcons.Info,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = if (isCritical) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                ) {
                    Text(
                        text = alert.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    ShoppiBadge(
                        text = alert.severity.name,
                        tone = if (isCritical) ShoppiBadgeTone.Error else ShoppiBadgeTone.Warning,
                    )
                }
                Text(
                    text = alert.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!itemName.isNullOrBlank() || !itemSku.isNullOrBlank()) {
                    val linkText = buildString {
                        append(itemName.orEmpty())
                        if (!itemSku.isNullOrBlank()) {
                            if (isNotEmpty()) append(' ')
                            append('(').append(itemSku).append(')')
                        }
                    }
                    Text(
                        text = linkText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable { onItemTap() },
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                ) {
                    val detected = Instant.ofEpochMilli(alert.detectedAtMillis)
                        .atZone(ZoneId.systemDefault())
                    Text(
                        text = detected.format(anomalyDateFormatter),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = anomalyTypeLabel(alert),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShoppiOutlinedButton(
                        text = "Investigate",
                        onClick = onItemTap,
                        leadingIcon = ShoppiIcons.Search,
                    )
                    ShoppiIconButton(
                        icon = ShoppiIcons.Close,
                        contentDescription = "Dismiss alert",
                        onClick = onDismiss,
                    )
                }
            }
        }
    }
}