package com.shoppi.data.dashboard

import com.shoppi.database.entity.StockItemEntity
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class DashboardStockTest {
    @Test fun oneCollectionSuppliesSummaryAndOrderedTrackedAttentionLists() = runBlocking {
        val item = StockItemEntity(
            id = "a", companyId = "shop", sku = "A", barcode = null, barcodeKey = null, name = "A",
            brand = null, modelNo = null, categoryId = "cat", sourceName = "manual", hsnSac = null,
            gstRateBp = 1800L, unit = "pcs", currentStockMilli = 0L, reorderPointMilli = 1000L,
            costPricePaise = 10000L, sellingPricePaise = 15000L, supplierId = null, status = "active",
            isStockTracked = true, attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
            needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 3L, deletedAt = null,
        )
        var subscriptions = 0
        val collector = Thread.currentThread()
        val stock = flow {
            assertNotSame(collector, Thread.currentThread())
            subscriptions++
            emit(listOf(item, item.copy(id = "b", isStockTracked = false),
                item.copy(id = "c", currentStockMilli = 1000), item.copy(id = "d")))
        }.dashboardStock().single()
        assertEquals(1, subscriptions)
        assertEquals(4, stock.rows.size)
        assertEquals(listOf("a", "d"), stock.attention.outItems.map { it.id })
        assertEquals(listOf("c"), stock.attention.lowItems.map { it.id })
    }
}
