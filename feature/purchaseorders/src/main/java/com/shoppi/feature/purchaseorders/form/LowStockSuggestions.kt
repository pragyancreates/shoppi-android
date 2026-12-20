package com.shoppi.feature.purchaseorders.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Quantity

/**
 * Low-stock suggestions block (M16 Task 8, spec Dv10; web
 * `LowStockSuggestions.tsx` content): the selected supplier's
 * visible items at or below reorder, `Stock: X / Reorder: Y`
 * per row, an "In PO" marker once the item is on a line, and
 * Add at the VM's suggested quantity (add-or-increment via the
 * parent). Renders nothing when there are no suggestions (the
 * VM keeps the list empty with no supplier selected, and in
 * edit mode).
 */
@Composable
fun LowStockSuggestions(
    suggestions: List<LowStockSuggestion>,
    onAdd: (LowStockSuggestion) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (suggestions.isEmpty()) return
    ShoppiCard(modifier = modifier.testTag("purchaseOrderLowStockBlock")) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Text(
                text = "Low-stock items from this supplier",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            suggestions.forEach { suggestion ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("purchaseOrderLowStockRow-" + suggestion.itemId),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = suggestion.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = " " + suggestion.sku,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (suggestion.inPurchaseOrder) {
                                Text(
                                    text = "  In PO",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag(
                                        "purchaseOrderLowStockInPo-" + suggestion.itemId,
                                    ),
                                )
                            }
                        }
                        Text(
                            text = "Stock: " +
                                Quantity(suggestion.stockMilli).formatTrimmed() +
                                " / Reorder: " +
                                Quantity(suggestion.reorderMilli).formatTrimmed(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(
                                "purchaseOrderLowStockStock-" + suggestion.itemId,
                            ),
                        )
                    }
                    ShoppiButton(
                        text = "Add",
                        onClick = { onAdd(suggestion) },
                        leadingIcon = ShoppiIcons.Add,
                        modifier = Modifier.testTag(
                            "purchaseOrderLowStockAdd-" + suggestion.itemId,
                        ),
                    )
                }
            }
        }
    }
}
