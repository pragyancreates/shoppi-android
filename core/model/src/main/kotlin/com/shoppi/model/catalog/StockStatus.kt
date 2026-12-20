package com.shoppi.model.catalog

/**
 * Canonical stock status: the single threshold source for stock
 * classification. Quantities are milli-units; ordering is unit-free.
 *
 * Thresholds port web CatalogTable.tsx stockStatus (:27-32):
 * stock < 0 is negative, stock == 0 is out, stock <= reorder is
 * low (equal to reorder counts as low), otherwise in stock.
 * The dropdown filter (web app.catalog.tsx:286-292) is derived
 * from this status in [StockStatusFilter.matches]; negative stock
 * has no filter bucket and matches only ALL there (recorded web
 * gap, replicated deliberately).
 */
enum class StockStatus { NEGATIVE, OUT, LOW, IN }

/** Classify stock against its reorder point via the canonical thresholds. */
fun stockStatusOf(stockMilli: Long, reorderMilli: Long): StockStatus = when {
    stockMilli < 0 -> StockStatus.NEGATIVE
    stockMilli == 0L -> StockStatus.OUT
    stockMilli <= reorderMilli -> StockStatus.LOW
    else -> StockStatus.IN
}
