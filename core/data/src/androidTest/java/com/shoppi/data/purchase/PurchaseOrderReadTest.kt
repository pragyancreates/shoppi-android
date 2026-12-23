package com.shoppi.data.purchase

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrderFilters
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.purchaseOrderMatchesFilters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * M16 Task 5: purchase-order repository reads (paged list, filtered-set
 * stats, detail assembly, supplier rider input) over direct DAO-insert
 * fixtures. Harness mirrors PurchaseOrderWriteTest (encrypted DB
 * provider, fake clock, real outbox writer) and DaybookRepositoryTest's
 * direct load() paging harness. The SQL list/stats are pinned against
 * the pure model mirror [purchaseOrderMatchesFilters] plus hand-derived
 * stats over the same filtered fixtures.
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrderReadTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_po_read_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_po_read_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        db = runBlocking { dbProvider.database() }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        try {
            runBlocking { keyManager.clearForTests() }
        } catch (_: Exception) {
        }
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) {
            dataStoreFile.delete()
        }
    }

    @Test
    fun refreshAfterPageDropReconstructsOrderedPurchaseOrders(): Unit = runBlocking {
        seedCompanies()
        val ids = (123 downTo 1).map { "po-${it.toString().padStart(3, '0')}" }
        for (id in ids.reversed()) {
            db.purchaseOrderDao().insert(purchaseOrder(id = id, poNumber = "PO/$id"))
        }
        val repo = repository()
        val source = repo.pagingSource(SEED_ID, PurchaseOrderFilters())
        suspend fun key(start: Int, initial: Int): Int? {
            val config = PagingConfig(pageSize = 20, initialLoadSize = initial, enablePlaceholders = false)
            return source.getRefreshKey(PagingState(listOf(loadPage(source, start, 20)), 7, config, 0))
        }
        assertThat(key(0, 20)).isEqualTo(0)
        assertThat(key(60, 20)).isEqualTo(60)
        val refresh = key(60, 60)
        assertThat(refresh).isEqualTo(40)
        val middle = loadPage(source, refresh, 60)
        assertThat(middle.data.map { it.id }).containsExactlyElementsIn(ids.subList(40, 100)).inOrder()
        val rows = middle.data.toMutableList()
        var page = middle
        repeat(3) {
            val end = requireNotNull(page.prevKey)
            page = source.load(PagingSource.LoadParams.Prepend(end, 17, false))
                as PagingSource.LoadResult.Page<Int, PurchaseOrderListItem>
            assertThat(page.data).hasSize(minOf(end, 17))
            assertThat(page.nextKey).isEqualTo(end)
            rows.addAll(0, page.data)
        }
        assertThat(page.prevKey).isNull()
        page = middle
        repeat(2) {
            page = source.load(PagingSource.LoadParams.Append(requireNotNull(page.nextKey), 13, false))
                as PagingSource.LoadResult.Page<Int, PurchaseOrderListItem>
            rows.addAll(page.data)
        }
        assertThat(page.nextKey).isNull()
        assertThat(rows.map { it.id }).containsExactlyElementsIn(ids).inOrder()

        db.openHelper.writableDatabase.execSQL("DELETE FROM purchase_orders WHERE id > 'po-037'")
        val tail = loadPage(source, 60, 20)
        assertThat(tail.data.map { it.id }).containsExactlyElementsIn(ids.takeLast(20)).inOrder()
        assertThat(tail.prevKey).isEqualTo(17)
        assertThat(tail.nextKey).isNull()
        val reversed = PurchaseOrderFilters(dateFromIso = "2026-01-11", dateToIso = "2026-01-10")
        val empty = loadPage(repo.pagingSource(SEED_ID, reversed), 60, 20)
        assertThat(empty.data).isEmpty()
        assertThat(empty.prevKey).isNull()
        assertThat(empty.nextKey).isNull()
    }

    @Test
    fun boundedSupplierHistoryKeepsOlderReceipts(): Unit = runBlocking {
        seedCompanies()
        for (i in 1..140) {
            db.purchaseOrderDao().insert(purchaseOrder(
                id = "po-$i", poNumber = "PO/$i", createdAt = i.toLong(),
                status = if (i <= 130) "received" else "submitted",
            ))
        }
        val preview = repository().supplierPreview(SEED_ID, "supplier-1", 10)
        assertThat(preview.total).isEqualTo(140)
        assertThat(preview.history.map { it.id }).isEqualTo((140 downTo 131).map { "po-$it" })
        assertThat(preview.performance?.receivedOrderCount).isEqualTo(130)
    }

    @Test
    fun pagingSourcePagesTwentyWithExtraRowNextKey(): Unit = runBlocking {
        seedCompanies()
        val base = LocalDate.of(2026, 1, 10).atStartOfDay(ZoneId.systemDefault())
            .toInstant().toEpochMilli()
        for (i in 1..21) {
            val suffix = i.toString().padStart(3, '0')
            db.purchaseOrderDao().insert(
                purchaseOrder(
                    id = "po-$suffix",
                    poNumber = "PO/$i",
                    status = if (i == 3) "received" else "submitted",
                    expectedDeliveryDate = if (i == 21) "2026-02-01" else null,
                    totalCostPaise = i * 100L,
                    createdAt = base + i * 60_000L,
                ),
            )
        }
        // po-005: 2 active + 1 soft-removed line -> itemCount 2.
        db.purchaseOrderItemDao().insertAll(
            listOf(
                poItem(id = "p5-active-1", purchaseOrderId = "po-005"),
                poItem(id = "p5-active-2", purchaseOrderId = "po-005"),
                poItem(id = "p5-removed", purchaseOrderId = "po-005", removedAt = 9L),
            ),
        )
        val repository = repository()
        val source = repository.pagingSource(SEED_ID, PurchaseOrderFilters())

        // created_at DESC: page 1 is po-021 .. po-002, nextKey resolves
        // via the extra row; prevKey null on the first page.
        val firstPage = loadPage(source, key = null, loadSize = 20)
        assertThat(firstPage.data).hasSize(PURCHASE_ORDER_PAGE_SIZE)
        assertThat(firstPage.data.map { it.id }.first()).isEqualTo("po-021")
        assertThat(firstPage.data.map { it.id }.last()).isEqualTo("po-002")
        assertThat(firstPage.prevKey).isNull()
        assertThat(firstPage.nextKey).isEqualTo(20)

        val secondPage = loadPage(source, key = 20, loadSize = 20)
        assertThat(secondPage.data.map { it.id }).containsExactly("po-001").inOrder()
        assertThat(secondPage.prevKey).isEqualTo(20)
        assertThat(secondPage.nextKey).isNull()

        val smallLoad = loadPage(source, key = null, loadSize = 5)
        assertThat(smallLoad.data).hasSize(5)
        assertThat(smallLoad.nextKey).isEqualTo(5)

        // Chained loads cover every row exactly once, newest first.
        val chained = loadAll(repository.pagingSource(SEED_ID, PurchaseOrderFilters()))
        assertThat(chained).hasSize(21)
        assertThat(chained.map { it.id }.distinct()).hasSize(21)
        assertThat(chained.map { it.id }.first()).isEqualTo("po-021")
        assertThat(chained.map { it.id }.last()).isEqualTo("po-001")

        // Row mapping pins: enum status, ISO expected date, counts.
        val byId = chained.associateBy { it.id }
        assertThat(byId.getValue("po-021").status).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(byId.getValue("po-021").expectedDeliveryDateIso).isEqualTo("2026-02-01")
        assertThat(byId.getValue("po-021").poNumber).isEqualTo("PO/21")
        assertThat(byId.getValue("po-021").supplierId).isEqualTo("supplier-1")
        assertThat(byId.getValue("po-021").supplierName).isEqualTo("Acme Supplies")
        assertThat(byId.getValue("po-021").totalCostPaise).isEqualTo(2_100L)
        assertThat(byId.getValue("po-021").createdAtMillis).isEqualTo(base + 21 * 60_000L)
        assertThat(byId.getValue("po-003").status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(byId.getValue("po-003").expectedDeliveryDateIso).isNull()
        assertThat(byId.getValue("po-005").itemCount).isEqualTo(2)
        assertThat(byId.getValue("po-021").itemCount).isEqualTo(0)
    }

    @Test
    fun sqlListAndStatsAgreeWithPureMirrorOnSeededFixtures(): Unit = runBlocking {
        seedCompanies()

        // Fixed seeded fixture set (live company-1 rows only drive the
        // pure expected side; the tombstone and other-company decoys
        // prove SQL excludes them). Times are local wall-clock so the
        // systemDefault-day semantics of both sides align in any zone.
        val fixtures = listOf(
            fixture("f-01", PurchaseOrderStatus.SUBMITTED, "supplier-1", "2026-01-09T08:00", 100L),
            fixture("f-02", PurchaseOrderStatus.SUBMITTED, "supplier-2", "2026-01-10T00:00", 200L),
            fixture("f-03", PurchaseOrderStatus.RECEIVED, "supplier-1", "2026-01-10T23:59", 300L),
            fixture("f-04", PurchaseOrderStatus.CANCELLED, "supplier-2", "2026-01-11T12:00", 400L),
            fixture("f-05", PurchaseOrderStatus.SUBMITTED, "supplier-1", "2026-01-11T23:59:59", 500L),
            fixture("f-06", PurchaseOrderStatus.RECEIVED, "supplier-2", "2026-01-12T00:00", 600L),
            fixture("f-07", PurchaseOrderStatus.SUBMITTED, "supplier-1", "2026-01-12T00:00", 700L),
        )
        for (f in fixtures) {
            db.purchaseOrderDao().insert(
                purchaseOrder(
                    id = f.id,
                    poNumber = "PO/" + f.id,
                    supplierId = f.supplierId,
                    status = f.status.wireValue,
                    totalCostPaise = f.totalCostPaise,
                    createdAt = f.createdAtMillis,
                ),
            )
        }
        db.purchaseOrderDao().insert(
            purchaseOrder(
                id = "f-tomb", poNumber = "PO/tomb", supplierId = "supplier-1",
                status = "submitted", totalCostPaise = 9_999L,
                createdAt = at("2026-01-10T10:00"), deletedAt = 99L,
            ),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(
                id = "f-other", companyId = OTHER_ID, poNumber = "PO/other",
                supplierId = "supplier-1", status = "submitted", totalCostPaise = 8_888L,
                createdAt = at("2026-01-10T10:00"),
            ),
        )

        val repository = repository()
        val combos = listOf(
            PurchaseOrderFilters(),
            PurchaseOrderFilters(statuses = setOf(PurchaseOrderStatus.SUBMITTED)),
            PurchaseOrderFilters(
                statuses = setOf(PurchaseOrderStatus.RECEIVED, PurchaseOrderStatus.CANCELLED),
            ),
            PurchaseOrderFilters(supplierId = "supplier-1"),
            PurchaseOrderFilters(dateFromIso = "2026-01-10", dateToIso = "2026-01-11"),
            PurchaseOrderFilters(dateFromIso = "2026-01-11"),
            PurchaseOrderFilters(dateToIso = "2026-01-09"),
            PurchaseOrderFilters(
                statuses = setOf(PurchaseOrderStatus.SUBMITTED, PurchaseOrderStatus.RECEIVED),
                supplierId = "supplier-1",
                dateFromIso = "2026-01-10",
                dateToIso = "2026-01-11",
            ),
            PurchaseOrderFilters(dateFromIso = "2026-01-12", dateToIso = "2026-01-10"),
        )
        for (filters in combos) {
            val expected = fixtures
                .filter {
                    purchaseOrderMatchesFilters(
                        createdAtMillis = it.createdAtMillis,
                        status = it.status,
                        supplierId = it.supplierId,
                        filters = filters,
                    )
                }
                .sortedWith(
                    compareByDescending<Fixture> { it.createdAtMillis }.thenByDescending { it.id },
                )

            val actual = loadAll(repository.pagingSource(SEED_ID, filters))
            assertThat(actual.map { it.id })
                .containsExactlyElementsIn(expected.map { it.id }).inOrder()

            // Stats over the same filtered set (spec Dv9), hand-derived
            // from the pure-filtered fixtures.
            val stats = repository.orderStats(SEED_ID, filters)
            assertThat(stats.totalCount).isEqualTo(expected.size)
            assertThat(stats.submittedCount).isEqualTo(
                expected.count { it.status == PurchaseOrderStatus.SUBMITTED },
            )
            assertThat(stats.submittedTotalPaise).isEqualTo(
                expected.filter { it.status == PurchaseOrderStatus.SUBMITTED }
                    .sumOf { it.totalCostPaise },
            )
            assertThat(stats.receivedCount).isEqualTo(
                expected.count { it.status == PurchaseOrderStatus.RECEIVED },
            )
            assertThat(stats.receivedTotalPaise).isEqualTo(
                expected.filter { it.status == PurchaseOrderStatus.RECEIVED }
                    .sumOf { it.totalCostPaise },
            )
            assertThat(stats.cancelledCount).isEqualTo(
                expected.count { it.status == PurchaseOrderStatus.CANCELLED },
            )
        }

        // Empty-company stats zero out (COALESCE, no null leak).
        val emptyStats = repository.orderStats(OTHER_ID, PurchaseOrderFilters())
            .let { otherStats ->
                // company-2 holds only the f-other decoy.
                assertThat(otherStats.totalCount).isEqualTo(1)
                assertThat(otherStats.submittedTotalPaise).isEqualTo(8_888L)
                repository.orderStats("company-empty", PurchaseOrderFilters())
            }
        assertThat(emptyStats).isEqualTo(
            PurchaseOrderStats(
                totalCount = 0, submittedCount = 0, submittedTotalPaise = 0L,
                receivedCount = 0, receivedTotalPaise = 0L, cancelledCount = 0,
            ),
        )
    }

    @Test
    fun unparseableDateBoundTreatedAsNull(): Unit = runBlocking {
        seedCompanies()
        db.purchaseOrderDao().insert(
            purchaseOrder(id = "u-1", poNumber = "PO/1", createdAt = at("2026-01-10T10:00")),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(id = "u-2", poNumber = "PO/2", createdAt = at("2026-01-20T10:00")),
        )
        val repository = repository()
        val filters = PurchaseOrderFilters(
            dateFromIso = "not-a-date",
            dateToIso = "2026-99-99",
        )
        // Brief pin: bounds the picker cannot produce are ignored
        // (LocalDate.parse fails -> null), unlike the pure string
        // mirror which is only golden-tested on valid ISO bounds.
        assertThat(loadAll(repository.pagingSource(SEED_ID, filters)).map { it.id })
            .containsExactly("u-2", "u-1").inOrder()
        assertThat(repository.orderStats(SEED_ID, filters).totalCount).isEqualTo(2)
    }

    @Test
    fun orderDetailAssemblesLinesReceiptsAndVoucherJoin(): Unit = runBlocking {
        seedCompanies()
        db.voucherDao().insert(voucher(id = "voucher-1", voucherNumber = "PO/1-R1"))
        db.voucherDao().insert(voucher(id = "voucher-2", voucherNumber = "PO/1-R2"))
        db.purchaseOrderDao().insert(
            purchaseOrder(
                id = "po-1",
                poNumber = "PO/1",
                status = "received",
                expectedDeliveryDate = "2026-02-15",
                notes = "rush order",
                totalCostPaise = 5_000L,
                receivedAt = 4_242L,
                createdAt = at("2026-01-05T09:00"),
            ).copy(updatedAt = at("2026-01-20T09:00")),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(
                id = "po-tomb", poNumber = "PO/9", createdAt = at("2026-01-06T09:00"),
                deletedAt = 99L,
            ),
        )

        // Insertion order is zeta, alpha (soft-removed), mid: detail
        // keeps rowid order over active lines only.
        db.purchaseOrderItemDao().insertAll(
            listOf(
                poItem(
                    id = "line-zeta", purchaseOrderId = "po-1", itemName = "Widget Zeta",
                    quantityOrderedMilli = 10_000L, quantityReceivedMilli = 4_000L,
                    unitCostPaise = 100L, lineTotalPaise = 1_000L,
                ),
                poItem(id = "line-alpha", purchaseOrderId = "po-1", itemName = "Widget Alpha", removedAt = 5L),
                poItem(
                    id = "line-mid", purchaseOrderId = "po-1", itemName = "Widget Mid",
                    quantityOrderedMilli = 2_000L, quantityReceivedMilli = 2_000L,
                    unitCostPaise = 200L, lineTotalPaise = 400L,
                ),
            ),
        )

        // Receipt 2 inserted before receipt 1: detail orders by
        // receipt_number DESC, not insertion order.
        db.purchaseOrderReceiptDao().insert(
            poReceipt(
                id = "receipt-2", purchaseOrderId = "po-1", receiptNumber = 2,
                voucherId = "voucher-2", totalAmountPaise = 2_000L, notes = "second",
                createdAt = at("2026-01-20T09:00"),
            ),
        )
        db.purchaseOrderReceiptDao().insert(
            poReceipt(
                id = "receipt-1", purchaseOrderId = "po-1", receiptNumber = 1,
                voucherId = "voucher-1", totalAmountPaise = 1_000L,
                createdAt = at("2026-01-10T09:00"),
            ),
        )
        db.purchaseOrderReceiptItemDao().insertAll(
            listOf(
                poReceiptItem(id = "rline-zeta", receiptId = "receipt-1", purchaseOrderItemId = "line-zeta", quantityMilli = 1_000L, unitCostPaise = 100L, lineTotalPaise = 100L),
                poReceiptItem(id = "rline-alpha", receiptId = "receipt-1", purchaseOrderItemId = "line-alpha", quantityMilli = 500L, unitCostPaise = 100L, lineTotalPaise = 50L),
            ),
        )
        db.purchaseOrderReceiptItemDao().insertAll(
            listOf(
                poReceiptItem(id = "rline-mid", receiptId = "receipt-2", purchaseOrderItemId = "line-mid", quantityMilli = 2_000L, unitCostPaise = 200L, lineTotalPaise = 400L),
            ),
        )

        // Hard-deleting voucher-1 SET NULLs receipt-1.voucher_id; the
        // joined voucher number must read null for that receipt.
        db.voucherDao().deleteById(SEED_ID, "voucher-1")

        val repository = repository()
        val detail = repository.orderDetail(SEED_ID, "po-1")
        assertThat(detail).isNotNull()
        detail!!

        // Header mapping.
        assertThat(detail.id).isEqualTo("po-1")
        assertThat(detail.poNumber).isEqualTo("PO/1")
        assertThat(detail.supplierId).isEqualTo("supplier-1")
        assertThat(detail.supplierName).isEqualTo("Acme Supplies")
        assertThat(detail.status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(detail.expectedDeliveryDateIso).isEqualTo("2026-02-15")
        assertThat(detail.notes).isEqualTo("rush order")
        assertThat(detail.totalCostPaise).isEqualTo(5_000L)
        assertThat(detail.createdAtMillis).isEqualTo(at("2026-01-05T09:00"))
        assertThat(detail.updatedAtMillis).isEqualTo(at("2026-01-20T09:00"))
        assertThat(detail.receivedAtMillis).isEqualTo(4_242L)
        assertThat(detail.cancelledAtMillis).isNull()

        // Active lines only, rowid order; soft-removed line absent.
        assertThat(detail.items.map { it.id }).containsExactly("line-zeta", "line-mid").inOrder()
        val zeta = detail.items.first()
        assertThat(zeta.purchaseOrderId).isEqualTo("po-1")
        assertThat(zeta.itemId).isEqualTo("item-1")
        assertThat(zeta.itemName).isEqualTo("Widget Zeta")
        assertThat(zeta.sku).isEqualTo("SKU-1")
        assertThat(zeta.modelNo).isNull()
        assertThat(zeta.quantityOrderedMilli).isEqualTo(10_000L)
        assertThat(zeta.quantityReceivedMilli).isEqualTo(4_000L)
        assertThat(zeta.unitCostPaise).isEqualTo(100L)
        assertThat(zeta.lineTotalPaise).isEqualTo(1_000L)

        // Receipts newest first; voucher join live-only.
        assertThat(detail.receipts.map { it.id }).containsExactly("receipt-2", "receipt-1").inOrder()
        val receipt2 = detail.receipts.first()
        assertThat(receipt2.receiptNumber).isEqualTo(2)
        assertThat(receipt2.voucherId).isEqualTo("voucher-2")
        assertThat(receipt2.voucherNo).isEqualTo("PO/1-R2")
        assertThat(receipt2.totalAmountPaise).isEqualTo(2_000L)
        assertThat(receipt2.notes).isEqualTo("second")
        assertThat(receipt2.createdAtMillis).isEqualTo(at("2026-01-20T09:00"))
        assertThat(receipt2.lines.map { it.id }).containsExactly("rline-mid").inOrder()
        assertThat(receipt2.lines.single().purchaseOrderItemId).isEqualTo("line-mid")
        assertThat(receipt2.lines.single().quantityMilli).isEqualTo(2_000L)
        assertThat(receipt2.lines.single().unitCostPaise).isEqualTo(200L)
        assertThat(receipt2.lines.single().lineTotalPaise).isEqualTo(400L)

        val receipt1 = detail.receipts[1]
        assertThat(receipt1.receiptNumber).isEqualTo(1)
        assertThat(receipt1.voucherId).isNull()
        assertThat(receipt1.voucherNo).isNull()
        assertThat(receipt1.totalAmountPaise).isEqualTo(1_000L)
        assertThat(receipt1.notes).isNull()
        assertThat(receipt1.lines.map { it.id })
            .containsExactly("rline-zeta", "rline-alpha").inOrder()

        // Missing / tombstoned / other-company headers read null.
        assertThat(repository.orderDetail(SEED_ID, "missing")).isNull()
        assertThat(repository.orderDetail(SEED_ID, "po-tomb")).isNull()
        assertThat(repository.orderDetail(OTHER_ID, "po-1")).isNull()
    }

    @Test
    fun supplierPurchaseOrdersReturnsHeadersWithActiveLinesOnly(): Unit = runBlocking {
        seedCompanies()
        db.purchaseOrderDao().insert(
            purchaseOrder(
                id = "po-a", poNumber = "PO/1", supplierId = "supplier-1",
                status = "received", totalCostPaise = 1_000L, receivedAt = 777L,
                createdAt = at("2026-01-09T09:00"),
            ),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(
                id = "po-b", poNumber = "PO/2", supplierId = "supplier-1",
                totalCostPaise = 2_000L, createdAt = at("2026-01-11T09:00"),
            ),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(
                id = "po-other-supplier", poNumber = "PO/3", supplierId = "supplier-2",
                createdAt = at("2026-01-12T09:00"),
            ),
        )
        db.purchaseOrderItemDao().insertAll(
            listOf(
                poItem(id = "a-active", purchaseOrderId = "po-a"),
                poItem(id = "a-removed", purchaseOrderId = "po-a", removedAt = 3L),
                poItem(id = "b-active-1", purchaseOrderId = "po-b"),
                poItem(id = "b-active-2", purchaseOrderId = "po-b"),
            ),
        )
        // A receipt exists on po-b; the rider surface pins receipts
        // empty (performance/history need headers + lines only).
        db.voucherDao().insert(voucher(id = "voucher-b", voucherNumber = "PO/2-R1"))
        db.purchaseOrderReceiptDao().insert(
            poReceipt(
                id = "receipt-b", purchaseOrderId = "po-b", receiptNumber = 1,
                voucherId = "voucher-b", createdAt = at("2026-01-11T10:00"),
            ),
        )

        val repository = repository()
        val orders = repository.supplierPurchaseOrders(SEED_ID, "supplier-1")

        // Created desc, other supplier excluded.
        assertThat(orders.map { it.id }).containsExactly("po-b", "po-a").inOrder()
        val newer = orders.first()
        assertThat(newer.poNumber).isEqualTo("PO/2")
        assertThat(newer.status).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(newer.items.map { it.id }).containsExactly("b-active-1", "b-active-2").inOrder()
        assertThat(newer.receipts).isEmpty()
        val older = orders[1]
        assertThat(older.status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(older.receivedAtMillis).isEqualTo(777L)
        assertThat(older.items.map { it.id }).containsExactly("a-active").inOrder()
        assertThat(older.receipts).isEmpty()

        assertThat(repository.supplierPurchaseOrders(SEED_ID, "supplier-nobody")).isEmpty()
        assertThat(repository.supplierPurchaseOrders(OTHER_ID, "supplier-1")).isEmpty()
    }

    // ---------- harness ----------

    private fun repository(): PurchaseOrderRepository = PurchaseOrderRepository(
        transactionRunner = TransactionRunner(dbProvider),
        purchaseOrderDao = db.purchaseOrderDao(),
        purchaseOrderItemDao = db.purchaseOrderItemDao(),
        purchaseOrderReceiptDao = db.purchaseOrderReceiptDao(),
        purchaseOrderReceiptItemDao = db.purchaseOrderReceiptItemDao(),
        partyDao = db.partyDao(),
        stockItemDao = db.stockItemDao(),
        stockMovementDao = db.stockMovementDao(),
        voucherDao = db.voucherDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
        permissionAllows = RolePermissions::allows,
    )

    private suspend fun loadPage(
        source: PagingSource<Int, PurchaseOrderListItem>,
        key: Int?,
        loadSize: Int,
    ): PagingSource.LoadResult.Page<Int, PurchaseOrderListItem> {
        val result = source.load(
            PagingSource.LoadParams.Refresh(key = key, loadSize = loadSize, placeholdersEnabled = false),
        )
        assertThat(result).isInstanceOf(PagingSource.LoadResult.Page::class.java)
        @Suppress("UNCHECKED_CAST")
        return result as PagingSource.LoadResult.Page<Int, PurchaseOrderListItem>
    }

    private suspend fun loadAll(
        source: PagingSource<Int, PurchaseOrderListItem>,
    ): List<PurchaseOrderListItem> {
        val all = mutableListOf<PurchaseOrderListItem>()
        var key: Int? = null
        var guard = 0
        while (true) {
            val page = loadPage(source, key = key, loadSize = PURCHASE_ORDER_PAGE_SIZE)
            all += page.data
            key = page.nextKey ?: break
            guard += 1
            assertThat(guard).isLessThan(100)
        }
        return all
    }

    private fun at(dateTime: String): Long =
        LocalDateTime.parse(dateTime).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun fixture(
        id: String,
        status: PurchaseOrderStatus,
        supplierId: String,
        dateTime: String,
        totalCostPaise: Long,
    ): Fixture = Fixture(
        id = id,
        status = status,
        supplierId = supplierId,
        createdAtMillis = at(dateTime),
        totalCostPaise = totalCostPaise,
    )

    private data class Fixture(
        val id: String,
        val status: PurchaseOrderStatus,
        val supplierId: String,
        val createdAtMillis: Long,
        val totalCostPaise: Long,
    )

    private suspend fun seedCompanies() {
        db.companyDao().insert(company(id = SEED_ID))
        db.companyDao().insert(company(id = OTHER_ID))
    }

    private fun purchaseOrder(
        id: String,
        companyId: String = SEED_ID,
        poNumber: String = "PO/1",
        supplierId: String = "supplier-1",
        supplierName: String = "Acme Supplies",
        status: String = "submitted",
        expectedDeliveryDate: String? = null,
        notes: String? = null,
        totalCostPaise: Long = 1_000L,
        receivedAt: Long? = null,
        cancelledAt: Long? = null,
        createdAt: Long = 1L,
        deletedAt: Long? = null,
    ): PurchaseOrderEntity = PurchaseOrderEntity(
        id = id,
        companyId = companyId,
        poNumber = poNumber,
        idempotencyKey = null,
        supplierId = supplierId,
        supplierName = supplierName,
        status = status,
        expectedDeliveryDate = expectedDeliveryDate,
        notes = notes,
        totalCostPaise = totalCostPaise,
        receivedAt = receivedAt,
        cancelledAt = cancelledAt,
        createdAt = createdAt,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun poItem(
        id: String,
        purchaseOrderId: String,
        itemId: String? = "item-1",
        itemName: String = "Widget",
        sku: String? = "SKU-1",
        modelNo: String? = null,
        quantityOrderedMilli: Long = 10_000L,
        quantityReceivedMilli: Long = 0L,
        unitCostPaise: Long = 100L,
        lineTotalPaise: Long = 1_000L,
        removedAt: Long? = null,
        deletedAt: Long? = null,
    ): PurchaseOrderItemEntity = PurchaseOrderItemEntity(
        id = id,
        companyId = SEED_ID,
        purchaseOrderId = purchaseOrderId,
        itemId = itemId,
        itemName = itemName,
        sku = sku,
        modelNo = modelNo,
        quantityOrderedMilli = quantityOrderedMilli,
        quantityReceivedMilli = quantityReceivedMilli,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
        removedAt = removedAt,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun poReceipt(
        id: String,
        purchaseOrderId: String,
        receiptNumber: Int = 1,
        voucherId: String? = null,
        totalAmountPaise: Long = 1_000L,
        notes: String? = null,
        createdAt: Long = 1L,
    ): PurchaseOrderReceiptEntity = PurchaseOrderReceiptEntity(
        id = id,
        companyId = SEED_ID,
        purchaseOrderId = purchaseOrderId,
        receiptNumber = receiptNumber,
        voucherId = voucherId,
        idempotencyKey = "idem-$id",
        totalAmountPaise = totalAmountPaise,
        notes = notes,
        createdAt = createdAt,
        updatedAt = createdAt,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun poReceiptItem(
        id: String,
        receiptId: String,
        purchaseOrderItemId: String,
        quantityMilli: Long = 1_000L,
        unitCostPaise: Long = 100L,
        lineTotalPaise: Long = 100L,
    ): PurchaseOrderReceiptItemEntity = PurchaseOrderReceiptItemEntity(
        id = id,
        companyId = SEED_ID,
        receiptId = receiptId,
        purchaseOrderItemId = purchaseOrderItemId,
        quantityMilli = quantityMilli,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun voucher(
        id: String,
        voucherNumber: String,
        companyId: String = SEED_ID,
    ): VoucherEntity = VoucherEntity(
        id = id,
        companyId = companyId,
        voucherNumber = voucherNumber,
        voucherType = "Purchase",
        voucherDate = "2026-01-10",
        partyId = null,
        partyName = "Acme Supplies",
        totalAmountPaise = 1_000L,
        narration = "Purchase receipt against purchase order",
        stateName = null,
        paymentMode = null,
        source = "app",
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun company(id: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Acme Traders",
        gstin = null,
        phone = null,
        email = null,
        addressLine1 = null,
        addressLine2 = null,
        city = null,
        state = null,
        stateCode = null,
        pincode = null,
        invoicePrefix = "A/",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = "electronics",
        onboardingCompletedAt = null,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SEED_ID = "seed-company"
        const val OTHER_ID = "other-company"
    }
}
