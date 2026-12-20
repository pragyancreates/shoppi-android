package com.shoppi.feature.analytics.charts

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.catalog.StockStatus
import org.junit.Test

/**
 * Fix-round pin (Task 7 review): donut hues key by stock status
 * (web STATUS_LABELS.indexOf), never by position in the filtered
 * slice list — with In Stock absent, Low/Out keep indices 1/2.
 */
class DonutSliceColorTest {

    @Test fun statusColorIndexIsStableByKind() {
        assertThat(stockStatusDonutColorIndex(StockStatus.IN)).isEqualTo(0)
        assertThat(stockStatusDonutColorIndex(StockStatus.LOW)).isEqualTo(1)
        assertThat(stockStatusDonutColorIndex(StockStatus.OUT)).isEqualTo(2)
    }

    @Test fun filteredSlicesKeepStatusKeyedIndices() {
        // Screen mapping over a distribution with no In Stock slice:
        // colorIndex follows kind, not list position.
        val kinds = listOf(StockStatus.LOW, StockStatus.OUT)
        val slices = kinds.map { kind ->
            DonutSlice(
                label = kind.name,
                value = 1.0,
                percentText = "50%",
                colorIndex = stockStatusDonutColorIndex(kind),
            )
        }
        assertThat(slices.map { it.colorIndex }).containsExactly(1, 2).inOrder()
    }
}