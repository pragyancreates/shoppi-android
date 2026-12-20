package com.shoppi.feature.parties.suppliers

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import java.math.BigDecimal

/**
 * Supplier-surface stock badge variant (spec section 3 / B4),
 * mirroring SupplierDetailSections.tsx: currentStock <= 0 renders
 * out-of-stock, <= reorder low-stock, otherwise in-stock. This
 * differs from canonical stockStatusOf (CatalogTable.tsx) only by
 * collapsing negative stock into OUT; the canonical function is
 * untouched (the purchase-order half of the variant is M16's).
 * Quantities are milli-units.
 */
enum class SupplierStockBadgeKind(val label: String) {
    OUT("Out of Stock"),
    LOW("Low Stock"),
    HEALTHY("In Stock"),
}

fun supplierStockBadge(currentMilli: Long, reorderMilli: Long): SupplierStockBadgeKind = when {
    currentMilli <= 0L -> SupplierStockBadgeKind.OUT
    currentMilli <= reorderMilli -> SupplierStockBadgeKind.LOW
    else -> SupplierStockBadgeKind.HEALTHY
}

/** Stock quantity text for linked-item rows (web prints the raw number): milli trimmed, negatives kept. */
fun formatSupplierStockQuantity(milli: Long): String =
    BigDecimal.valueOf(milli).movePointLeft(3).stripTrailingZeros().toPlainString()

@Composable
fun SupplierStockBadge(
    currentMilli: Long,
    reorderMilli: Long,
    modifier: Modifier = Modifier,
) {
    val kind = supplierStockBadge(currentMilli, reorderMilli)
    val tone = when (kind) {
        SupplierStockBadgeKind.OUT -> ShoppiBadgeTone.Error
        SupplierStockBadgeKind.LOW -> ShoppiBadgeTone.Warning
        SupplierStockBadgeKind.HEALTHY -> ShoppiBadgeTone.Success
    }
    ShoppiBadge(text = kind.label, tone = tone, modifier = modifier)
}

/** Directory/detail status pill (web SuppliersTable.tsx Active/Inactive span). */
@Composable
fun SupplierActiveBadge(isActive: Boolean, modifier: Modifier = Modifier) {
    ShoppiBadge(
        text = if (isActive) "Active" else "Inactive",
        tone = if (isActive) ShoppiBadgeTone.Success else ShoppiBadgeTone.Neutral,
        modifier = modifier,
    )
}