package com.shoppi.feature.catalog

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.StockStatusFilter
import org.junit.Test

/**
 * PCL-0022 / spec 5.8 pins through the catalog JVM fake pipeline
 * (mirrors CatalogRepository's filter stage): an untracked
 * zero-stock service appears under ALL but not under OUT; a
 * tracked zero-stock item still appears under OUT.
 */
class CatalogFilterPipelineTest {

    private val untrackedService = testItem(
        id = "svc-1", name = "Untracked Service", stockMilli = 0L, reorderMilli = 1000L,
    ).copy(isStockTracked = false)

    private fun namesUnder(status: StockStatusFilter): List<String> =
        fakePipeline(
            items = testItems + untrackedService,
            search = "",
            filters = CatalogFilters(stockStatus = status),
            sort = CatalogSort(),
        ).map { it.name }

    @Test
    fun untrackedZeroStockAppearsUnderAllButNotOut() {
        assertThat(namesUnder(StockStatusFilter.ALL)).contains("Untracked Service")
        assertThat(namesUnder(StockStatusFilter.OUT)).doesNotContain("Untracked Service")
        // Tracked zero-stock item (Sony Speaker S9) is unaffected.
        assertThat(namesUnder(StockStatusFilter.OUT)).contains("Sony Speaker S9")
    }

    @Test
    fun untrackedZeroStockAppearsUnderNoBucket() {
        assertThat(namesUnder(StockStatusFilter.IN_STOCK)).doesNotContain("Untracked Service")
        assertThat(namesUnder(StockStatusFilter.LOW)).doesNotContain("Untracked Service")
    }
}
