package com.shoppi.data.cloud.sync

import androidx.room.Room
import com.shoppi.data.cloud.SyncChange
import com.shoppi.data.analytics.analyticsStock
import com.shoppi.data.dashboard.dashboardStock
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class StockDeltaTest {
    private class Delta(val version: Long) : ChangeLogPullTest.StubGateway() {
        override suspend fun fetchChangeLog(c: String, a: Long, l: Int) =
            (1..500).map {
                SyncChange((version - 1) * 500 + it, "stock_items", "i$it", if (version == 1L) "INSERT" else "UPDATE")
            }.filter { it.seq > a }.take(l)

        override suspend fun fetchRowsByIds(t: String, c: String, ids: List<String>, col: String) =
            ids.map { id ->
                buildJsonObject {
                    put("id", id)
                    put("sku", id)
                    put("name", id)
                    put("category_id", "cat")
                    put("company_id", c)
                    put("row_version", version)
                    put("brand", "brand$version")
                }
            }
    }

    @Test fun metadataDeltaWithBothStockCollectors() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ShoppiDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            db.companyDao().insert(CompanyEntity(
                id = "c", name = "Test", gstin = null, phone = null, email = null,
                addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
                pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
                bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
                onboardingCompletedAt = null, cloudCompanyId = "c", createdAt = 1L,
                updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ))
            db.categoryDao().insert(CategoryEntity("cat", "c", "Category", null, 1, 1, 1, null))
            suspend fun pull(version: Long) {
                val result = ChangeLogPull.pullDelta(
                    Delta(version), db.syncOutboxDao(), ProductionRoomMergeWriter(db) { "c" },
                    db.syncStateDao(), "c", (version - 1) * 500, version,
                )
                assertEquals(500, result.applied)
            }
            pull(1)
            withTimeout(90_000) {
                val items = db.stockItemDao()
                val raw = List(2) { AtomicInteger() }
                val outputs = List(2) { AtomicInteger() }
                val ready = List(2) { CompletableDeferred<Unit>() }
                val updated = List(2) { CompletableDeferred<Unit>() }
                val collector = Thread.currentThread()
                fun count(index: Int) {
                    check(Thread.currentThread() !== collector)
                    if (raw[index].incrementAndGet() > 1) updated[index].complete(Unit)
                }
                suspend fun Flow<Long>.observe(index: Int) {
                    first { stock ->
                        outputs[index].incrementAndGet()
                        ready[index].complete(Unit)
                        stock == 9000L
                    }
                }
                val dashboard = launch {
                    items.observeLiveByCompany("c").onEach { count(0) }.dashboardStock()
                        .map { it.rows.sumOf { row -> row.stockMilli } }.observe(0)
                }
                val analytics = launch {
                    items.analyticsItems("c").onEach { count(1) }.analyticsStock()
                        .map { it.sumOf { row -> row.currentStockMilli } }.observe(1)
                }
                ready.awaitAll()
                pull(2)
                updated.awaitAll()
                val item = requireNotNull(items.getById("i1"))
                assertEquals("brand2", item.brand)
                // A visible change drains both ordered pipelines without a sleep.
                items.update(item.copy(currentStockMilli = 9000))
                joinAll(dashboard, analytics)
                for (i in 0..1) {
                    println("StockDelta collector=${listOf("dashboard", "analytics")[i]} rows=500 raw=${raw[i].get()-2} delivered=${outputs[i].get()-2}")
                    assertEquals(2, outputs[i].get())
                }
            }
        } finally {
            db.close()
        }
    }
}
