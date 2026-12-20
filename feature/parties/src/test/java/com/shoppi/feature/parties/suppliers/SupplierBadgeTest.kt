package com.shoppi.feature.parties.suppliers

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Supplier-surface stock badge boundaries (spec section 3 / B4,
 * web SupplierDetailSections.tsx): the supplier variant collapses
 * negative stock into OUT, unlike canonical stockStatusOf
 * (CatalogTable.tsx: < 0 NEGATIVE, == 0 OUT, <= reorder LOW).
 */
class SupplierBadgeTest {

    @Test
    fun negativeStockCollapsesToOut() {
        assertThat(supplierStockBadge(currentMilli = -1L, reorderMilli = 5_000L))
            .isEqualTo(SupplierStockBadgeKind.OUT)
        assertThat(supplierStockBadge(currentMilli = -1_500L, reorderMilli = 0L))
            .isEqualTo(SupplierStockBadgeKind.OUT)
    }

    @Test
    fun zeroStockIsOut() {
        assertThat(supplierStockBadge(currentMilli = 0L, reorderMilli = 5_000L))
            .isEqualTo(SupplierStockBadgeKind.OUT)
        assertThat(supplierStockBadge(currentMilli = 0L, reorderMilli = 0L))
            .isEqualTo(SupplierStockBadgeKind.OUT)
    }

    @Test
    fun atReorderPointIsLow() {
        assertThat(supplierStockBadge(currentMilli = 5_000L, reorderMilli = 5_000L))
            .isEqualTo(SupplierStockBadgeKind.LOW)
        assertThat(supplierStockBadge(currentMilli = 1L, reorderMilli = 5_000L))
            .isEqualTo(SupplierStockBadgeKind.LOW)
    }

    @Test
    fun aboveReorderPointIsHealthy() {
        assertThat(supplierStockBadge(currentMilli = 5_001L, reorderMilli = 5_000L))
            .isEqualTo(SupplierStockBadgeKind.HEALTHY)
    }

    @Test
    fun labelsMatchWebStatusBadgeLabels() {
        assertThat(SupplierStockBadgeKind.OUT.label).isEqualTo("Out of Stock")
        assertThat(SupplierStockBadgeKind.LOW.label).isEqualTo("Low Stock")
        assertThat(SupplierStockBadgeKind.HEALTHY.label).isEqualTo("In Stock")
    }

    @Test
    fun stockQuantityFormattingTrimsMilliAndKeepsNegatives() {
        assertThat(formatSupplierStockQuantity(-1_500L)).isEqualTo("-1.5")
        assertThat(formatSupplierStockQuantity(-1L)).isEqualTo("-0.001")
        assertThat(formatSupplierStockQuantity(0L)).isEqualTo("0")
        assertThat(formatSupplierStockQuantity(2_500L)).isEqualTo("2.5")
        assertThat(formatSupplierStockQuantity(12_000L)).isEqualTo("12")
    }
}