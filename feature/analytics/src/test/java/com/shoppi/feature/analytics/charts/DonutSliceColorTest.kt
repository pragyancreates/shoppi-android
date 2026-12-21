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

    // D8 fix round 1: index 3 is a hue key, not an outlier marker. Only an
    // explicit status flag or a genuinely negative value may dash/minus a slice.
    @Test fun positiveFourthCategorySlice_isNotAnOutlier() {
        val costSlice = DonutSlice(
            label = "Category D",
            value = 120.0,
            percentText = "(25.0%)",
            colorIndex = 3,
        )
        assertThat(isDonutOutlier(costSlice)).isFalse()
    }

    @Test fun negativeStockStatusSlice_isAnOutlier() {
        val stockSlice = DonutSlice(
            label = "Negative Stock",
            value = 4.0,
            percentText = "(10.0%)",
            colorIndex = stockStatusDonutColorIndex(StockStatus.NEGATIVE),
            outlier = true,
        )
        assertThat(stockSlice.colorIndex).isEqualTo(3)
        assertThat(isDonutOutlier(stockSlice)).isTrue()
    }

    @Test fun negativeValue_isAnOutlierAtAnyIndex() {
        val slice = DonutSlice(
            label = "Refund",
            value = -5.0,
            percentText = "(-5.0%)",
            colorIndex = 0,
        )
        assertThat(isDonutOutlier(slice)).isTrue()
    }

    @Test fun positiveUnflaggedSliceAtAnyIndex_isNotAnOutlier() {
        listOf(0, 1, 2, 3, 4).forEach { index ->
            val slice = DonutSlice(
                label = "Slice $index",
                value = 10.0,
                percentText = "(20.0%)",
                colorIndex = index,
            )
            assertThat(isDonutOutlier(slice)).isFalse()
        }
    }
}