package com.shoppi.data.analytics

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.model.analytics.ReorderItemInput
import com.shoppi.model.analytics.analyzeAllItems
import com.shoppi.model.purchase.computeSupplierMetrics
import com.shoppi.model.purchase.purchaseSpendEvents
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.catalog.ItemRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.stock.AnalyticsMovementKind
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetAttributeCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * M19 Task 5: AnalyticsRepository over the encrypted test harness
 * (ItemRepositoryTest precedent): archived-inclusive item read,
 * movement window boundary + row mapping, category/supplier
 * delegation, purchase orders with receipts, and the reorder-point
 * apply/undo round-trip through the real ItemRepository write path.
 */
@RunWith(AndroidJUnit4::class)
class AnalyticsRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_analytics_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_analytics_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        db = runBlocking { dbProvider.database() }
        runBlocking {
            db.companyDao().insert(company(id = COMPANY))
            db.companyDao().insert(company(id = OTHER_ID))
        }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
        try { runBlocking { keyManager.clearForTests() } } catch (_: Exception) {}
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete(); File(dbPath + "-journal").delete(); File(dbPath + "-wal").delete(); File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) dataStoreFile.delete()
    }

    @Test
    fun observeAllItemsIncludesArchivedExcludesTombstoneAndOtherCompanyInNameOrder() = runBlocking {
        seedCategory(id = "cat-1", name = "Widgets")
        for (item in listOf(
                stockItem(id = "item-beta", name = "Beta", sku = "SKU-BETA", status = "active", supplierId = "sup-1"),
                stockItem(id = "item-alpha", name = "Alpha", sku = "SKU-ALPHA", status = "archived"),
                stockItem(id = "item-gamma", name = "Gamma", sku = "SKU-GAMMA", status = "active", deletedAt = 9L),
                stockItem(id = "item-other", companyId = OTHER_ID, name = "Aardvark", sku = "SKU-OTHER", status = "active"),
        )) {
            db.stockItemDao().insert(item)
        }

        val items = analyticsRepository().observeAllItems(COMPANY).first()

        // Archived included (Dv6), tombstone and other-company excluded, name order.
        assertThat(items.map { it.name }).containsExactly("Alpha", "Beta").inOrder()
        val alpha = items.first()
        assertThat(alpha.id).isEqualTo("item-alpha")
        assertThat(alpha.sku).isEqualTo("SKU-ALPHA")
        assertThat(alpha.status).isEqualTo("archived")
        assertThat(alpha.categoryId).isEqualTo("cat-1")
        assertThat(alpha.supplierId).isNull()
        assertThat(alpha.currentStockMilli).isEqualTo(5_000L)
        assertThat(alpha.reorderPointMilli).isEqualTo(2_000L)
        assertThat(alpha.costPricePaise).isEqualTo(100_000L)
        val beta = items[1]
        assertThat(beta.status).isEqualTo("active")
        assertThat(beta.supplierId).isEqualTo("sup-1")
    }

    @Test
    fun observeCategoriesAndSuppliersDelegateLiveRows() = runBlocking {
        seedCategory(id = "cat-beta", name = "Beta Parts")
        seedCategory(id = "cat-alpha", name = "Alpha Parts")
        seedCategory(id = "cat-tomb", name = "Tomb Parts", deletedAt = 9L)
        for (partyRow in listOf(
                party(id = "sup-1", name = "Acme Supplies", type = "supplier", leadTimeDays = 7),
                party(id = "cust-1", name = "Buyer One", type = "customer"),
                party(id = "sup-tomb", name = "Gone Supplies", type = "supplier", deletedAt = 9L),
        )) {
            db.partyDao().insert(partyRow)
        }
        db.stockItemDao().insert(
            stockItem(id = "item-linked", name = "Linked", sku = "SKU-LINKED", categoryId = "cat-alpha", supplierId = "sup-1"),
        )

        val repository = analyticsRepository()
        val categories = repository.observeCategories(COMPANY).first()
        assertThat(categories)
            .containsExactly(
                AnalyticsCategoryRow(id = "cat-alpha", name = "Alpha Parts"),
                AnalyticsCategoryRow(id = "cat-beta", name = "Beta Parts"),
            )
            .inOrder()

        val suppliers = repository.observeSuppliers(COMPANY).first()
        assertThat(suppliers.map { it.partyId }).containsExactly("sup-1")
        assertThat(suppliers.single().name).isEqualTo("Acme Supplies")
        assertThat(suppliers.single().leadTimeDays).isEqualTo(7)
        assertThat(suppliers.single().itemCount).isEqualTo(1)
    }

    @Test
    fun movementsSinceBoundaryAndMappingAndAllMovementsAscending() = runBlocking {
        seedCategory(id = "cat-1", name = "Widgets")
        db.stockItemDao().insert(
            stockItem(id = "item-1", name = "Widget", sku = "SKU-1"),
        )
        val since = 1_700_000_000_000L
        for (movementRow in listOf(
                movement(id = "m-sale", itemId = "item-1", type = "sale", qty = -1_500L, createdAt = since + 30L),
                movement(id = "m-before", itemId = "item-1", type = "sale", qty = -2_000L, createdAt = since - 1L),
                movement(id = "m-boundary", itemId = "item-1", type = "purchase", qty = 3_000L, createdAt = since),
                movement(id = "m-null-item", itemId = null, type = "adjustment", qty = -500L, createdAt = since + 10L),
                movement(id = "m-unknown", itemId = "item-1", type = "weird_type", qty = 700L, createdAt = since + 20L),
                movement(id = "m-tomb", itemId = "item-1", type = "sale", qty = -9_000L, createdAt = since + 40L, deletedAt = 9L),
                movement(id = "m-other", companyId = OTHER_ID, itemId = null, type = "sale", qty = -1L, createdAt = since + 50L),
        )) {
            db.stockMovementDao().insert(movementRow)
        }

        val repository = analyticsRepository()

        // Inclusive lower bound, ascending; kinds map via shipped grouping.
        val windowed = repository.observeMovementsSince(COMPANY, since).first()
        assertThat(windowed.map { it.id })
            .containsExactly("m-boundary", "m-null-item", "m-unknown", "m-sale")
            .inOrder()
        val boundary = windowed.first()
        assertThat(boundary.itemId).isEqualTo("item-1")
        assertThat(boundary.kind).isEqualTo(AnalyticsMovementKind.RECEIVED)
        assertThat(boundary.quantityMilli).isEqualTo(3_000L)
        assertThat(boundary.createdAtMillis).isEqualTo(since)
        assertThat(windowed[1].itemId).isEqualTo("")
        assertThat(windowed[1].kind).isEqualTo(AnalyticsMovementKind.ADJUSTED)
        assertThat(windowed[1].quantityMilli).isEqualTo(-500L)
        assertThat(windowed[2].kind).isEqualTo(AnalyticsMovementKind.ADJUSTED)
        assertThat(windowed[3].kind).isEqualTo(AnalyticsMovementKind.SHIPPED)
        assertThat(windowed[3].quantityMilli).isEqualTo(-1_500L)

        // Full history ascending includes the pre-window row, still excludes tombstone/other.
        val all = repository.allMovements(COMPANY)
        val window = repository.observeInsightWindow(COMPANY, since).first()
        assertThat(window.movements).isEqualTo(windowed)
        assertThat(window.earlierByItem).isEqualTo(mapOf("item-1" to since - 1))
        val item = ReorderItemInput("item-1", "Widget", "SKU-1", "active", 1000, 500, null)
        val now = since + 90L * 86_400_000
        val bounded = item.copy(oldestBeforeWindowMillis = window.earlierByItem[item.id])
        assertThat(analyzeAllItems(listOf(bounded), window.movements, emptyMap(), now))
            .isEqualTo(analyzeAllItems(listOf(item), all, emptyMap(), now))
        val expired = repository.observeInsightWindow(COMPANY, since + 100).first()
        assertThat(expired.movements).isEmpty()
        assertThat(expired.earlierByItem).isEqualTo(window.earlierByItem)
        assertThat(analyzeAllItems(listOf(bounded), expired.movements, emptyMap(), now + 100))
            .isEqualTo(analyzeAllItems(listOf(item), all, emptyMap(), now + 100))
        assertThat(all.map { it.id })
            .containsExactly("m-before", "m-boundary", "m-null-item", "m-unknown", "m-sale")
            .inOrder()
    }

    @Test
    fun batchStatementCountsAndReceiptSpend() = runBlocking {
        val count = AtomicInteger()
        val callback = object : RoomDatabase.QueryCallback {
            override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
                if (!sqlQuery.trimStart().startsWith("SELECT", ignoreCase = true)) return
                val table = sqlQuery.substringAfter("FROM ").trimStart().takeWhile { !it.isWhitespace() }
                android.util.Log.i("PF06", "select from $table")
                // Room asynchronously checks invalidations after the fixture transaction.
                if (!sqlQuery.contains("room_table_modification_log", ignoreCase = true)) count.incrementAndGet()
            }
        }
        val store = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .setQueryCallback(callback, Executor { it.run() }).build()
        try {
            val repo = DefaultAnalyticsRepository(store, partyRepository(), itemRepository(), clock)
            store.companyDao().insert(company(id = COMPANY))
            var seeded = 0
            for (size in listOf(1, 50, 500, 901)) {
                store.withTransaction {
                    for (i in seeded + 1..size) {
                        val po = purchaseOrder(
                            "p$i", "PO/$i", if (i == 1) "submitted" else "received", createdAt = i.toLong(),
                        )
                        store.purchaseOrderDao().insert(po)
                        val line = PurchaseOrderItemEntity(
                            id = "l$i", companyId = COMPANY, purchaseOrderId = po.id, itemId = null,
                            itemName = "Widget", sku = null, modelNo = null, quantityOrderedMilli = 2000,
                            quantityReceivedMilli = if (i == 1) 1000 else 2000, unitCostPaise = 500,
                            lineTotalPaise = 1000, removedAt = null, createdAt = 1, updatedAt = 1,
                            rowVersion = 1, deletedAt = null,
                        )
                        store.purchaseOrderItemDao().insertAll(listOf(line, line.copy(id = "x$i", removedAt = 2)))
                        val receipt = poReceipt("r$i", po.id, totalAmountPaise = if (i == 1) 500 else 1000)
                        store.purchaseOrderReceiptDao().insert(receipt)
                        store.purchaseOrderReceiptItemDao().insertAll(listOf(poReceiptItem("rl$i", receipt.id, line.id)))
                        if (i == 1) {
                            store.purchaseOrderReceiptDao().insert(poReceipt("reversed", po.id, 2).copy(deletedAt = 3))
                        } else if (i == 2) {
                            store.purchaseOrderReceiptDao().insert(poReceipt("second", po.id, 2, 250))
                        }
                    }
                }
                seeded = size
                count.set(0)
                val orders = repo.purchaseOrdersWithReceipts(COMPANY)
                val statements = count.get()
                android.util.Log.i("PF06", "orders=$size selects=$statements")
                // At 901 orders, the first 900 include p2 and its extra receipt:
                // one header read, two item + receipt batches, three line batches.
                assertThat(statements).isEqualTo(if (size <= 900) 4 else 8)
                assertThat(orders).hasSize(size)
                for (order in orders) {
                    val suffix = order.id.drop(1)
                    assertThat(order.items.single().id).isEqualTo("l$suffix")
                    if (suffix == "2") {
                        assertThat(order.receipts.map { it.id }).containsExactly("second", "r2").inOrder()
                        assertThat(order.receipts.first().lines).isEmpty()
                    } else assertThat(order.receipts).hasSize(1)
                    assertThat(order.receipts.last().lines.single().id).isEqualTo("rl$suffix")
                }
                val sql = store.openHelper.readableDatabase.query(
                    "SELECT SUM(total_amount_paise) FROM purchase_order_receipts WHERE deleted_at IS NULL",
                ).use { it.moveToFirst(); it.getLong(0) }
                assertThat(sql).isEqualTo(size * 1000L - 500 + (if (size > 1) 250 else 0))
                assertThat(purchaseSpendEvents(orders).sumOf { it.amountPaise }).isEqualTo(sql)
                val suppliers = listOf("supplier-1" to "Acme Supplies")
                if (size > 1) assertThat(computeSupplierMetrics(suppliers, orders).single().fulfillmentAccuracyPercent)
                    .isEqualTo(100)
            }
        } finally {
            store.close()
        }
    }

    @Test
    fun purchaseOrdersWithReceiptsReturnsReceiptsNewestFirst() = runBlocking {
        for (po in listOf(
                purchaseOrder(
                    id = "po-sub", poNumber = "PO/1", status = "submitted",
                    totalCostPaise = 1_000L, createdAt = at("2026-01-10T09:00"),
                ),
                purchaseOrder(
                    id = "po-rec", poNumber = "PO/2", status = "received",
                    totalCostPaise = 2_000L, receivedAt = at("2026-01-20T09:00"),
                    createdAt = at("2026-01-12T09:00"),
                ),
        )) {
            db.purchaseOrderDao().insert(po)
        }
        db.purchaseOrderReceiptDao().insert(
            poReceipt(
                id = "receipt-1", purchaseOrderId = "po-rec", receiptNumber = 1,
                totalAmountPaise = 2_000L, createdAt = at("2026-01-20T09:00"),
            ),
        )
        db.purchaseOrderReceiptItemDao().insertAll(
            listOf(poReceiptItem(
                id = "rline-1", receiptId = "receipt-1", purchaseOrderItemId = "line-1",
                quantityMilli = 2_000L, unitCostPaise = 100L, lineTotalPaise = 2_000L,
            )),
        )

        val orders = analyticsRepository().purchaseOrdersWithReceipts(COMPANY)

        assertThat(orders.map { it.id }).containsExactly("po-rec", "po-sub").inOrder()
        val received = orders.first()
        assertThat(received.receipts).hasSize(1)
        assertThat(received.receipts.single().totalAmountPaise).isEqualTo(2_000L)
        assertThat(received.receipts.single().lines.single().quantityMilli).isEqualTo(2_000L)
        assertThat(received.receipts.single().lines.single().lineTotalPaise).isEqualTo(2_000L)
        assertThat(orders[1].receipts).isEmpty()
    }

    @Test
    fun applyReorderPointUpdatesReturnsPreviousAndUndoRestores() = runBlocking {
        seedCategory(id = "cat-1", name = "Widgets")
        db.stockItemDao().insert(
            stockItem(
                id = "item-apply", name = "Apply Me", sku = "SKU-APPLY",
                currentStockMilli = 9_000L, reorderPointMilli = 2_000L,
            ),
        )

        val repository = analyticsRepository()
        val applied = repository.applyReorderPoint(COMPANY, Role.ADMIN, "item-apply", 7_500L)
        assertThat(applied).isEqualTo(ReorderApplyResult.Applied(previousPointMilli = 2_000L))

        var stored = db.stockItemDao().getById("item-apply")!!
        assertThat(stored.reorderPointMilli).isEqualTo(7_500L)
        assertThat(stored.currentStockMilli).isEqualTo(9_000L)
        assertThat(stored.name).isEqualTo("Apply Me")

        // Undo = second apply of the previous point (Dv5).
        val undone = repository.applyReorderPoint(
            COMPANY, Role.ADMIN, "item-apply",
            (applied as ReorderApplyResult.Applied).previousPointMilli,
        )
        assertThat(undone).isEqualTo(ReorderApplyResult.Applied(previousPointMilli = 7_500L))
        stored = db.stockItemDao().getById("item-apply")!!
        assertThat(stored.reorderPointMilli).isEqualTo(2_000L)
    }

    @Test
    fun applyReorderPointWithoutEditItemFailsWithShippedMessageAndWritesNothing() = runBlocking {
        seedCategory(id = "cat-1", name = "Widgets")
        db.stockItemDao().insert(
            stockItem(id = "item-denied", name = "No Edit", sku = "SKU-DENIED", reorderPointMilli = 2_000L),
        )
        val deniedItemRepository = itemRepository(
            permissionAllows = { _, permission -> permission != Permission.EDIT_ITEM },
        )
        val repository = analyticsRepository(itemRepository = deniedItemRepository)

        val result = repository.applyReorderPoint(COMPANY, Role.ADMIN, "item-denied", 7_500L)

        assertThat(result).isEqualTo(
            ReorderApplyResult.Failed(message = "You do not have permission to edit items."),
        )
        assertThat(db.stockItemDao().getById("item-denied")!!.reorderPointMilli).isEqualTo(2_000L)
    }

    @Test
    fun applyReorderPointMissingOrOtherCompanyItemFails() = runBlocking {
        seedCategory(id = "cat-1", name = "Widgets")
        db.stockItemDao().insert(
            stockItem(id = "item-here", name = "Here", sku = "SKU-HERE", reorderPointMilli = 2_000L),
        )
        val repository = analyticsRepository()

        assertThat(repository.applyReorderPoint(COMPANY, Role.ADMIN, "missing", 100L))
            .isEqualTo(ReorderApplyResult.Failed(message = "Item not found for this company."))
        assertThat(repository.applyReorderPoint(OTHER_ID, Role.ADMIN, "item-here", 100L))
            .isEqualTo(ReorderApplyResult.Failed(message = "Item not found for this company."))
        assertThat(db.stockItemDao().getById("item-here")!!.reorderPointMilli).isEqualTo(2_000L)
    }

    // ---------- harness ----------

    private fun analyticsRepository(
        itemRepository: ItemRepository = itemRepository(),
    ): DefaultAnalyticsRepository = DefaultAnalyticsRepository(
        database = db,
        partyRepository = partyRepository(),
        itemRepository = itemRepository,
        clock = clock,
    )

    private fun itemRepository(
        permissionAllows: (Role, Permission) -> Boolean = { role, perm ->
            com.shoppi.data.user.RolePermissions.allows(role, perm)
        },
    ): ItemRepository {
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)
        return ItemRepository(
            transactionRunner = TransactionRunner(dbProvider),
            itemDao = db.stockItemDao(),
            movementDao = db.stockMovementDao(),
            categoryDao = db.categoryDao(),
            companyDao = db.companyDao(),
            customPresetDao = db.companyCustomPresetDao(),
            presetResolver = PresetResolver(emptyList()),
            categorySeeder = CategorySeeder(clock, outboxWriter),
            reorderDefaultsRepository = ReorderDefaultsRepository(db.appSettingDao(), clock),
            outboxWriter = outboxWriter,
            clock = clock,
            permissionAllows = permissionAllows,
        )
    }

    private fun partyRepository(): PartyRepository = PartyRepository(
        transactionRunner = TransactionRunner(dbProvider),
        partyDao = db.partyDao(),
        stockItemDao = db.stockItemDao(),
        invoiceDao = db.invoiceDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
        softDelete = SoftDelete(clock),
        permissionAllows = { role, perm -> com.shoppi.data.user.RolePermissions.allows(role, perm) },
    )

    private suspend fun seedCategory(id: String, name: String, deletedAt: Long? = null) {
        db.categoryDao().insert(
            CategoryEntity(
                id = id, companyId = COMPANY, name = name, slug = name.lowercase(),
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
            ),
        )
    }

    private fun at(dateTime: String): Long =
        LocalDateTime.parse(dateTime).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun company(id: String): CompanyEntity = CompanyEntity(
        id = id, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null,
        stateCode = null, pincode = null, invoicePrefix = "SEED",
        bankName = null, bankAccountHolder = null, bankAccountNumber = null,
        bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun stockItem(
        id: String,
        companyId: String = COMPANY,
        name: String = "Widget",
        sku: String = "SKU-1",
        categoryId: String = "cat-1",
        status: String = "active",
        supplierId: String? = null,
        currentStockMilli: Long = 5_000L,
        reorderPointMilli: Long = 2_000L,
        deletedAt: Long? = null,
    ): StockItemEntity = StockItemEntity(
        id = id, companyId = companyId, sku = sku, barcode = null, barcodeKey = null,
        name = name, brand = null, modelNo = null, categoryId = categoryId,
        sourceName = name, hsnSac = null, gstRateBp = 1800L, unit = "Nos",
        currentStockMilli = currentStockMilli, reorderPointMilli = reorderPointMilli,
        costPricePaise = 100_000L, sellingPricePaise = 0L, supplierId = supplierId,
        status = status, isStockTracked = true,
        attributesJson = PresetAttributeCodec.encode(emptyMap()),
        presetKey = null, modelNoNotApplicable = false, needsReview = false,
        tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun movement(
        id: String,
        companyId: String = COMPANY,
        itemId: String?,
        type: String,
        qty: Long,
        createdAt: Long,
        deletedAt: Long? = null,
    ): StockMovementEntity = StockMovementEntity(
        id = id, companyId = companyId, itemId = itemId, movementType = type,
        quantityDeltaMilli = qty, referenceType = null, referenceId = null,
        referenceNo = null, notes = null, performedBy = null,
        createdAt = createdAt, updatedAt = createdAt, rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun party(
        id: String,
        name: String,
        type: String,
        leadTimeDays: Int? = null,
        deletedAt: Long? = null,
    ): PartyEntity = PartyEntity(
        id = id, companyId = COMPANY, name = name,
        nameKey = name.lowercase(), partyType = type, parentGroup = "Sundry Creditors",
        balanceType = "Cr", phone = null, phoneNormalized = null, email = null, address = null, city = null,
        state = null, stateCode = null, gstin = null, openingBalancePaise = 0L,
        openingBalanceDate = null, openingBalanceNote = null, currentBalancePaise = 0L,
        contactPerson = null, notes = null, leadTimeDays = leadTimeDays,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun purchaseOrder(
        id: String,
        poNumber: String = "PO/1",
        status: String = "submitted",
        totalCostPaise: Long = 1_000L,
        receivedAt: Long? = null,
        createdAt: Long = 1L,
    ): PurchaseOrderEntity = PurchaseOrderEntity(
        id = id, companyId = COMPANY, poNumber = poNumber, idempotencyKey = null,
        supplierId = "supplier-1", supplierName = "Acme Supplies", status = status,
        expectedDeliveryDate = null, notes = null, totalCostPaise = totalCostPaise,
        receivedAt = receivedAt, cancelledAt = null, createdAt = createdAt,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun poReceipt(
        id: String,
        purchaseOrderId: String,
        receiptNumber: Int = 1,
        totalAmountPaise: Long = 1_000L,
        createdAt: Long = 1L,
    ): PurchaseOrderReceiptEntity = PurchaseOrderReceiptEntity(
        id = id, companyId = COMPANY, purchaseOrderId = purchaseOrderId,
        receiptNumber = receiptNumber, voucherId = null, idempotencyKey = "idem-" + id,
        totalAmountPaise = totalAmountPaise, notes = null, createdAt = createdAt,
        updatedAt = createdAt, rowVersion = 1L, deletedAt = null,
    )

    private fun poReceiptItem(
        id: String,
        receiptId: String,
        purchaseOrderItemId: String,
        quantityMilli: Long = 1_000L,
        unitCostPaise: Long = 100L,
        lineTotalPaise: Long = 100L,
    ): PurchaseOrderReceiptItemEntity = PurchaseOrderReceiptItemEntity(
        id = id, companyId = COMPANY, receiptId = receiptId,
        purchaseOrderItemId = purchaseOrderItemId, quantityMilli = quantityMilli,
        unitCostPaise = unitCostPaise, lineTotalPaise = lineTotalPaise,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "seed-company"
        const val OTHER_ID = "other-company"
    }
}
