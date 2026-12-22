package com.shoppi.data.catalog

import androidx.paging.PagingSource
import androidx.paging.PagingConfig
import androidx.paging.PagingState
import com.shoppi.database.entity.StockItemEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogGenerationTest {
    private val item = StockItemEntity(
            id = "a", companyId = "shop", sku = "A", barcode = null, barcodeKey = null, name = "A",
            brand = null, modelNo = null, categoryId = "cat", sourceName = "manual", hsnSac = null,
            gstRateBp = 1800L, unit = "pcs", currentStockMilli = 0L, reorderPointMilli = 1000L,
            costPricePaise = 10000L, sellingPricePaise = 15000L, supplierId = null, status = "active",
            isStockTracked = true, attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
            needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 3L, deletedAt = null,
        )

    @Test fun refreshUsesAbsoluteAnchorAfterLeadingPagesDrop() = runBlocking {
        val rows = List(173) { item.copy(id = it.toString()) }
        val source = CatalogGeneration {
            CatalogSnapshot(rows, CatalogCounts(rows.size, 0, rows.size), emptySet())
        }.pagingSource()
        val config = PagingConfig(pageSize = 20, initialLoadSize = 60, enablePlaceholders = false)
        for (offset in listOf(0, 100)) {
            val page = source.load(PagingSource.LoadParams.Refresh(offset, 20, false)) as PagingSource.LoadResult.Page
            val state = PagingState(listOf(page), 7, config, 0)
            assertEquals(if (offset == 0) 0 else 80, source.getRefreshKey(state))
        }
    }

    @Test fun refreshThenVariableLoadsRebuildTheOrderedReferenceEvenAfterShrink() = runBlocking {
        val rows = List(173) { item.copy(id = it.toString()) }
        fun sourceFor(items: List<StockItemEntity>) = CatalogGeneration {
            CatalogSnapshot(items, CatalogCounts(items.size, 0, items.size), emptySet())
        }.pagingSource()
        val old = sourceFor(rows)
        val retained = old.load(PagingSource.LoadParams.Refresh(93, 47, false)) as PagingSource.LoadResult.Page
        val state = PagingState(listOf(retained), 31, PagingConfig(20, initialLoadSize = 20), 0)
        val key = old.getRefreshKey(state)
        assertEquals(120, key)
        for (reference in listOf(rows, rows.reversed(), rows.take(37), rows.take(0))) {
            val source = sourceFor(reference)
            val refresh = source.load(PagingSource.LoadParams.Refresh(key, 20, false)) as PagingSource.LoadResult.Page
            assertEquals(minOf(20, reference.size), refresh.data.size)
            val result = refresh.data.toMutableList()
            var page = refresh
            while (page.prevKey != null) {
                page = source.load(PagingSource.LoadParams.Prepend(page.prevKey!!, 31, false)) as PagingSource.LoadResult.Page
                assertTrue(page.data.isNotEmpty())
                result.addAll(0, page.data)
                assertTrue(result.size <= reference.size)
            }
            page = refresh
            while (page.nextKey != null) {
                page = source.load(PagingSource.LoadParams.Append(page.nextKey!!, 13, false)) as PagingSource.LoadResult.Page
                assertTrue(page.data.isNotEmpty())
                result.addAll(page.data)
                assertTrue(result.size <= reference.size)
            }
            assertEquals(reference.map { it.id }, result.map { it.id })
        }
    }

    @Test fun twentyPagesAndConcurrentCountsShareOneBuildAndOwnOnlyTheirSlices() = runBlocking {
        val rows = MutableList(2000) { item.copy(id = it.toString()) }
        var builds = 0
        val generation = CatalogGeneration {
            builds++
            CatalogSnapshot(rows, CatalogCounts(rows.size, 1, rows.size), setOf("399"))
        }
        val counts = async { generation.counts() }
        val source = generation.pagingSource()
        var params: PagingSource.LoadParams<Int> = PagingSource.LoadParams.Refresh(null, 20, false)
        val pages = List(20) {
            val page = source.load(params) as PagingSource.LoadResult.Page
            params = PagingSource.LoadParams.Append(page.nextKey!!, 20, false)
            page.data
        }
        assertEquals(2000, counts.await().totalItemCount)
        assertTrue(generation.needsDetailsFor("399"))
        assertTrue(!generation.needsDetailsFor("398"))
        assertEquals(1, builds)
        // A retained subList would break on structural modification of its backing list.
        rows.clear()
        assertTrue(pages.all { it is ArrayList && it.size == 20 })
        assertEquals(List(400) { it.toString() }, pages.flatten().map { it.id })
    }
}
