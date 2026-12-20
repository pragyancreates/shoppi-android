package com.shoppi.model.dashboard

/** One tracked-quantity row for [summarizeStock]. Quantities are milli-units. */
data class StockSummaryRow(
    val stockMilli: Long,
    val reorderMilli: Long,
    val isStockTracked: Boolean,
)

data class StockSummary(
    val total: Int,
    val inStock: Int,
    val lowStock: Int,
    val outOfStock: Int,
)

/**
 * Port of web `summarizeStock` (src/lib/inventory-selectors.ts):
 * tracked-only; in = stock > reorder; low = 0 < stock <= reorder;
 * out = stock == 0. Negative tracked stock counts in total only (§5.8 note).
 */
fun summarizeStock(rows: List<StockSummaryRow>): StockSummary {
    val tracked = rows.filter { it.isStockTracked }
    return StockSummary(
        total = tracked.size,
        inStock = tracked.count { it.stockMilli > it.reorderMilli },
        lowStock = tracked.count { it.stockMilli > 0 && it.stockMilli <= it.reorderMilli },
        outOfStock = tracked.count { it.stockMilli == 0L },
    )
}
