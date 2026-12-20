package com.shoppi.feature.catalog.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.designsystem.theme.ShoppiStockHealthy
import com.shoppi.designsystem.theme.ShoppiStockHealthyTextColor
import com.shoppi.designsystem.theme.ShoppiStockOut
import com.shoppi.designsystem.theme.ShoppiStockOutTextColor
import com.shoppi.model.Quantity
import com.shoppi.model.stock.movementTypeLabel as coreMovementTypeLabel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Movement type label (web MovementTimeline.tsx LABEL_MAP: Received /
 * Shipped / Adjusted, default Adjusted). Android ledger types map as:
 * opening|adjustment -> Adjusted, sale -> Shipped,
 * purchase|return|invoice_reversal -> Received. Only opening and
 * adjustment rows exist in M8; the rest are pinned for M11/M16.
 */
internal fun movementTypeLabel(movementType: String): String =
    coreMovementTypeLabel(movementType)

/** Signed delta text: "+5" / "-2" / "0" (web timeline convention). */
internal fun formatSignedQuantityText(deltaMilli: Long): String {
    val raw = formatQuantityTrimmed(deltaMilli)
    return if (deltaMilli > 0) "+" + raw else raw
}

/** Quantity(milli) with trailing zeros trimmed (web raw number). */
internal fun formatQuantityTrimmed(milli: Long): String {
    val formatted = Quantity(milli).format(3)
    return formatted.trimEnd('0').trimEnd('.')
}

/** One ledger row with the stock balance immediately after it. */
internal data class MovementWithBalance(
    val movement: StockMovementEntity,
    val balanceAfterMilli: Long,
)

/**
 * Balance-after per row, folded over the FULL list. Input is DAO
 * order (created_at DESC, rowid DESC); the fold runs ascending
 * (reversed), so same-millisecond ties resolve to insertion order,
 * and the result keeps the input DESC order. Sign-agnostic: balances
 * may go negative.
 */
internal fun withRunningBalances(
    movementsDesc: List<StockMovementEntity>,
): List<MovementWithBalance> {
    var runningMilli = 0L
    return movementsDesc.reversed()
        .map { movement ->
            runningMilli += movement.quantityDeltaMilli
            MovementWithBalance(movement = movement, balanceAfterMilli = runningMilli)
        }
        .reversed()
}

/** Web timeline date: dd-MMM-yyyy (MovementTimeline.tsx format). */
internal fun formatMovementDate(epochMilli: Long): String {
    val format = SimpleDateFormat("dd-MMM-yyyy", Locale.ENGLISH)
    format.timeZone = TimeZone.getDefault()
    return format.format(Date(epochMilli))
}

/**
 * Ledger history for one item (Plan 07 recorded deviation 4): rows
 * come from stock_movements by item_id DESC, newest first. There is
 * deliberately NO synthesized opening entry and NO voucher-narration
 * parsing (the web heuristic in ItemDetailSheet.tsx); Android opening
 * rows are real ledger rows written with the item. Running balances
 * fold over the FULL list, then at most 25 rows render (web
 * MovementTimeline maxEntries default).
 */
@Composable
internal fun MovementTimeline(
    movements: List<StockMovementEntity>,
    modifier: Modifier = Modifier,
) {
    val visible = remember(movements) { withRunningBalances(movements) }.take(25)
    if (visible.isEmpty()) {
        ShoppiEmptyState(
            title = "No movement history for this item",
            message = "No sales or purchase transactions have been recorded for this item in the imported timeline.",
            icon = ShoppiIcons.Inventory2,
            modifier = modifier.testTag("movementEmptyState"),
        )
        return
    }
    Column(
        modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .testTag("movementTimeline"),
    ) {
        visible.forEachIndexed { index, withBalance ->
            MovementRow(
                movement = withBalance.movement,
                balanceAfterMilli = withBalance.balanceAfterMilli,
            )
            if (index < visible.lastIndex) {
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun MovementRow(movement: StockMovementEntity, balanceAfterMilli: Long) {
    val positive = movement.quantityDeltaMilli > 0
    val typeColor = when (movementTypeLabel(movement.movementType)) {
        "Received" -> ShoppiStockHealthy
        "Shipped" -> ShoppiStockOut
        else -> MaterialTheme.colorScheme.primary
    }
    // Text-grade variants (M21 T3): graphical tokens fail AA as text.
    val deltaColor = if (positive) ShoppiStockHealthyTextColor() else ShoppiStockOutTextColor()
    Row(
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("movementRow-" + movement.id)
            .padding(vertical = ShoppiSpacing.medium),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(ShoppiSpacing.extraLarge)
                .background(color = typeColor.copy(alpha = 0.12f), shape = CircleShape),
        ) {
            Icon(
                imageVector = ShoppiIcons.ReceiptLong,
                contentDescription = null,
                tint = typeColor,
                modifier = Modifier.size(ShoppiSpacing.large),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = movementTypeLabel(movement.movementType),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = formatSignedQuantityText(movement.quantityDeltaMilli),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = deltaColor,
                )
            }
            Text(
                text = "Balance: " + formatQuantityTrimmed(balanceAfterMilli),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("movementBalance-" + movement.id),
            )
            val performedBy = movement.performedBy?.takeIf { it.isNotBlank() }
            val reference = movement.referenceNo?.takeIf { it.isNotBlank() }
            if (performedBy != null || reference != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                    performedBy?.let { performer ->
                        Text(text = performer, style = MaterialTheme.typography.bodySmall)
                    }
                    reference?.let { ref ->
                        Text(
                            text = ref,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            movement.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                Text(
                    text = notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = formatMovementDate(movement.createdAt),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
