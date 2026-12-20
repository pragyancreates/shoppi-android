package com.shoppi.model.dashboard

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Port of web `summarizeStock` (src/lib/inventory-selectors.ts):
 * tracked-only; in = stock > reorder; low = 0 < stock <= reorder;
 * out = stock == 0; negative tracked stock counts in total only.
 */
class StockSummaryTest {

    private fun row(stockMilli: Long, reorderMilli: Long, tracked: Boolean = true) =
        StockSummaryRow(stockMilli = stockMilli, reorderMilli = reorderMilli, isStockTracked = tracked)

    @Test fun emptyListIsAllZero() {
        assertThat(summarizeStock(emptyList()))
            .isEqualTo(StockSummary(total = 0, inStock = 0, lowStock = 0, outOfStock = 0))
    }

    @Test fun boundaryTableSingleRows() {
        // (stock == reorder) -> low.
        assertThat(summarizeStock(listOf(row(2_000, 2_000))))
            .isEqualTo(StockSummary(1, 0, 1, 0))
        // (stock == 0) -> out.
        assertThat(summarizeStock(listOf(row(0, 2_000))))
            .isEqualTo(StockSummary(1, 0, 0, 1))
        assertThat(summarizeStock(listOf(row(0, 0))))
            .isEqualTo(StockSummary(1, 0, 0, 1))
        // (stock == reorder + 1) -> in.
        assertThat(summarizeStock(listOf(row(2_001, 2_000))))
            .isEqualTo(StockSummary(1, 1, 0, 0))
        // (1, 0) -> in.
        assertThat(summarizeStock(listOf(row(1, 0))))
            .isEqualTo(StockSummary(1, 1, 0, 0))
        // (1, 2000) -> low.
        assertThat(summarizeStock(listOf(row(1, 2_000))))
            .isEqualTo(StockSummary(1, 0, 1, 0))
        // Negative tracked -> total only, no bucket.
        assertThat(summarizeStock(listOf(row(-1, 2_000))))
            .isEqualTo(StockSummary(1, 0, 0, 0))
        assertThat(summarizeStock(listOf(row(-5_000, 0))))
            .isEqualTo(StockSummary(1, 0, 0, 0))
        // Untracked excluded from total and every bucket.
        assertThat(summarizeStock(listOf(row(10_000, 0, tracked = false))))
            .isEqualTo(StockSummary(0, 0, 0, 0))
        assertThat(summarizeStock(listOf(row(0, 0, tracked = false))))
            .isEqualTo(StockSummary(0, 0, 0, 0))
        assertThat(summarizeStock(listOf(row(-100, 0, tracked = false))))
            .isEqualTo(StockSummary(0, 0, 0, 0))
    }

    @Test fun combinedFixtureCounts() {
        val rows = listOf(
            row(5_000, 2_000), // in
            row(2_001, 2_000), // in
            row(1, 0), // in
            row(2_000, 2_000), // low (equal)
            row(1, 2_000), // low
            row(0, 2_000), // out
            row(0, 0), // out
            row(-1, 2_000), // total only
            row(-5_000, 0), // total only
            row(10_000, 0, tracked = false), // excluded
            row(0, 0, tracked = false), // excluded
            row(-100, 0, tracked = false), // excluded
        )
        assertThat(summarizeStock(rows))
            .isEqualTo(StockSummary(total = 9, inStock = 3, lowStock = 2, outOfStock = 2))
    }
}
