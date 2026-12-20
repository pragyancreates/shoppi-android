package com.shoppi.model.catalog

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Canonical [stockStatusOf] boundary table and its agreement with the
 * delegated [stockBadge] / [StockStatusFilter.matches].
 *
 * Web sources (Shoppi v-1.01, read-only):
 * src/components/catalog/CatalogTable.tsx:27-32 (stockStatus badge)
 * and src/routes/app.catalog.tsx:286-292 / :286-288 (status filter;
 * negative stock matches only ALL — recorded web gap, replicated).
 */
class StockStatusTest {

    private data class Row(
        val stockMilli: Long,
        val reorderMilli: Long,
        val expectedStatus: StockStatus,
        val expectedBadge: StockBadge,
        val filterAll: Boolean,
        val filterInStock: Boolean,
        val filterLow: Boolean,
        val filterOut: Boolean,
    )

    private val rows = listOf(
        // (-1, 2000) NEGATIVE — filter only ALL (web gap).
        Row(-1, 2_000, StockStatus.NEGATIVE, StockBadge.NEGATIVE, true, false, false, false),
        // (0, 2000) OUT.
        Row(0, 2_000, StockStatus.OUT, StockBadge.OUT, true, false, false, true),
        // (1, 2000) LOW.
        Row(1, 2_000, StockStatus.LOW, StockBadge.LOW, true, false, true, false),
        // (2000, 2000) LOW — equal to reorder is low.
        Row(2_000, 2_000, StockStatus.LOW, StockBadge.LOW, true, false, true, false),
        // (2001, 2000) IN.
        Row(2_001, 2_000, StockStatus.IN, StockBadge.IN, true, true, false, false),
        // (0, 0) OUT.
        Row(0, 0, StockStatus.OUT, StockBadge.OUT, true, false, false, true),
        // (1, 0) IN.
        Row(1, 0, StockStatus.IN, StockBadge.IN, true, true, false, false),
        // (-5000, 0) NEGATIVE — filter only ALL.
        Row(-5_000, 0, StockStatus.NEGATIVE, StockBadge.NEGATIVE, true, false, false, false),
    )

    @Test fun boundaryTableStatusBadgeAndFilterAgree() {
        for (row in rows) {
            assertThat(stockStatusOf(row.stockMilli, row.reorderMilli))
                .isEqualTo(row.expectedStatus)
            assertThat(stockBadge(row.stockMilli, row.reorderMilli))
                .isEqualTo(row.expectedBadge)
            assertThat(StockStatusFilter.ALL.matches(row.stockMilli, row.reorderMilli))
                .isEqualTo(row.filterAll)
            assertThat(StockStatusFilter.IN_STOCK.matches(row.stockMilli, row.reorderMilli))
                .isEqualTo(row.filterInStock)
            assertThat(StockStatusFilter.LOW.matches(row.stockMilli, row.reorderMilli))
                .isEqualTo(row.filterLow)
            assertThat(StockStatusFilter.OUT.matches(row.stockMilli, row.reorderMilli))
                .isEqualTo(row.filterOut)
        }
    }

    @Test fun agreementPropertyOverGrid() {
        val stocks = listOf(-1L, 0L, 1L, 1_999L, 2_000L, 2_001L)
        val reorders = listOf(0L, 2_000L)
        for (stock in stocks) {
            for (reorder in reorders) {
                val status = stockStatusOf(stock, reorder)
                val expectedBadge = when (status) {
                    StockStatus.NEGATIVE -> StockBadge.NEGATIVE
                    StockStatus.OUT -> StockBadge.OUT
                    StockStatus.LOW -> StockBadge.LOW
                    StockStatus.IN -> StockBadge.IN
                }
                assertThat(stockBadge(stock, reorder)).isEqualTo(expectedBadge)
                assertThat(StockStatusFilter.ALL.matches(stock, reorder)).isTrue()
                assertThat(StockStatusFilter.IN_STOCK.matches(stock, reorder))
                    .isEqualTo(status == StockStatus.IN)
                assertThat(StockStatusFilter.LOW.matches(stock, reorder))
                    .isEqualTo(status == StockStatus.LOW)
                assertThat(StockStatusFilter.OUT.matches(stock, reorder))
                    .isEqualTo(status == StockStatus.OUT)
            }
        }
    }

    // PCL-0022 / spec 5.8 (web app.catalog.tsx status branches):
    // untracked items are excluded from every stock bucket and
    // match only ALL, whatever their stock/reorder numbers.

    @Test fun untrackedZeroStockMatchesOnlyAll() {
        assertThat(StockStatusFilter.ALL.matches(0, 2_000, isStockTracked = false)).isTrue()
        assertThat(StockStatusFilter.IN_STOCK.matches(0, 2_000, isStockTracked = false)).isFalse()
        assertThat(StockStatusFilter.LOW.matches(0, 2_000, isStockTracked = false)).isFalse()
        assertThat(StockStatusFilter.OUT.matches(0, 2_000, isStockTracked = false)).isFalse()
    }

    @Test fun untrackedLowStockMatchesOnlyAll() {
        for (stock in listOf(1L, 2_000L)) {
            assertThat(StockStatusFilter.ALL.matches(stock, 2_000, isStockTracked = false)).isTrue()
            assertThat(StockStatusFilter.IN_STOCK.matches(stock, 2_000, isStockTracked = false)).isFalse()
            assertThat(StockStatusFilter.LOW.matches(stock, 2_000, isStockTracked = false)).isFalse()
            assertThat(StockStatusFilter.OUT.matches(stock, 2_000, isStockTracked = false)).isFalse()
        }
    }

    @Test fun untrackedMatchesOnlyAllAcrossGrid() {
        // In-stock and negative untracked items likewise match only ALL.
        for (stock in listOf(-1L, 0L, 1L, 2_001L)) {
            assertThat(StockStatusFilter.ALL.matches(stock, 2_000, isStockTracked = false)).isTrue()
            assertThat(StockStatusFilter.IN_STOCK.matches(stock, 2_000, isStockTracked = false)).isFalse()
            assertThat(StockStatusFilter.LOW.matches(stock, 2_000, isStockTracked = false)).isFalse()
            assertThat(StockStatusFilter.OUT.matches(stock, 2_000, isStockTracked = false)).isFalse()
        }
    }

    @Test fun trackedExplicitFlagMatchesBoundaryTable() {
        // Tracked behavior is unchanged when the flag is passed explicitly.
        for (row in rows) {
            assertThat(
                StockStatusFilter.ALL.matches(row.stockMilli, row.reorderMilli, isStockTracked = true),
            ).isEqualTo(row.filterAll)
            assertThat(
                StockStatusFilter.IN_STOCK.matches(row.stockMilli, row.reorderMilli, isStockTracked = true),
            ).isEqualTo(row.filterInStock)
            assertThat(
                StockStatusFilter.LOW.matches(row.stockMilli, row.reorderMilli, isStockTracked = true),
            ).isEqualTo(row.filterLow)
            assertThat(
                StockStatusFilter.OUT.matches(row.stockMilli, row.reorderMilli, isStockTracked = true),
            ).isEqualTo(row.filterOut)
        }
    }
}
