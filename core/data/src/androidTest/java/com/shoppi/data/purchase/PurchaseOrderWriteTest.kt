package com.shoppi.data.purchase

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * M16 Task 3: purchase-order create/edit/cancel transactions
 * (mig 00046 mirror). Harness mirrors InvoiceRepositoryTest /
 * VoucherWriteTest (encrypted DB provider, fake clock, real
 * outbox writer against the fixture DB).
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrderWriteTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_po_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_po_test_" + suffix + ".db"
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
    fun createHappyPathRepeatedItemTwoRowsRoundedTotalsSnapshotsNumberingAndOutbox(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()

        val result = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN,
            createInput(
                lines = listOf(
                    // 1500 x 10001 / 1000 = 15001.5 -> HALF_UP 15002 (.5p case)
                    lineInput(itemId = "item-1", qtyMilli = 1_500L, costPaise = 10_001L),
                    // Same item again: separate row, never aggregated (mig 00046).
                    lineInput(itemId = "item-1", qtyMilli = 2_000L, costPaise = 5_000L),
                ),
            ),
        )

        assertThat(result).isInstanceOf(PurchaseOrderResult.Created::class.java)
        val created = result as PurchaseOrderResult.Created
        assertThat(created.poNumber).isEqualTo("PO/1")
        assertThat(created.totalCostPaise).isEqualTo(25_002L)
        assertThat(created.duplicate).isFalse()

        val stored = db.purchaseOrderDao().getById(SEED_ID, created.poId)
        assertThat(stored).isNotNull()
        assertThat(stored!!.poNumber).isEqualTo("PO/1")
        assertThat(stored.supplierId).isEqualTo("supplier-1")
        assertThat(stored.supplierName).isEqualTo("Acme Supplies")
        assertThat(stored.status).isEqualTo("submitted")
        assertThat(stored.expectedDeliveryDate).isEqualTo("2026-02-01")
        assertThat(stored.notes).isEqualTo("rush")
        assertThat(stored.totalCostPaise).isEqualTo(25_002L)
        assertThat(stored.receivedAt).isNull()
        assertThat(stored.cancelledAt).isNull()
        assertThat(stored.createdAt).isEqualTo(NOW)
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(stored.rowVersion).isEqualTo(1L)

        val lines = db.purchaseOrderItemDao().listByPo(SEED_ID, created.poId, activeOnly = false)
        assertThat(lines).hasSize(2)
        assertThat(lines[0].itemId).isEqualTo("item-1")
        assertThat(lines[0].itemName).isEqualTo("Widget")
        assertThat(lines[0].sku).isEqualTo("SKU-1")
        assertThat(lines[0].modelNo).isEqualTo("W-100")
        assertThat(lines[0].quantityOrderedMilli).isEqualTo(1_500L)
        assertThat(lines[0].quantityReceivedMilli).isEqualTo(0L)
        assertThat(lines[0].unitCostPaise).isEqualTo(10_001L)
        assertThat(lines[0].lineTotalPaise).isEqualTo(15_002L)
        assertThat(lines[0].removedAt).isNull()
        assertThat(lines[0].rowVersion).isEqualTo(1L)
        assertThat(lines[1].quantityOrderedMilli).isEqualTo(2_000L)
        assertThat(lines[1].lineTotalPaise).isEqualTo(10_000L)

        // Snapshot freeze: renaming the item afterwards must not leak in.
        val item = db.stockItemDao().getById("item-1")!!
        db.stockItemDao().update(item.copy(name = "Renamed Widget", sku = "SKU-NEW"))
        val frozen = db.purchaseOrderItemDao().listByPo(SEED_ID, created.poId, activeOnly = true)
        assertThat(frozen[0].itemName).isEqualTo("Widget")
        assertThat(frozen[0].sku).isEqualTo("SKU-1")

        val pending = db.syncOutboxDao().pending(limit = 50)
        val headerRows = pending.filter { it.entityType == "purchase_order" }
        assertThat(headerRows).hasSize(1)
        assertThat(headerRows.single().entityId).isEqualTo(created.poId)
        assertThat(headerRows.single().opType).isEqualTo("UPSERT")
        assertThat(headerRows.single().baseRowVersion).isNull()
        val headerPayload = JSONObject(headerRows.single().payloadJson)
        assertThat(headerPayload.getString("po_number")).isEqualTo("PO/1")
        assertThat(headerPayload.getString("supplier_id")).isEqualTo("supplier-1")
        assertThat(headerPayload.getString("supplier_name")).isEqualTo("Acme Supplies")
        assertThat(headerPayload.getString("status")).isEqualTo("submitted")
        assertThat(headerPayload.getLong("total_cost_paise")).isEqualTo(25_002L)
        assertThat(headerPayload.getString("expected_delivery_date")).isEqualTo("2026-02-01")
        assertThat(headerPayload.getString("notes")).isEqualTo("rush")
        assertThat(headerPayload.getLong("created_at")).isEqualTo(NOW)
        assertThat(headerPayload.getLong("row_version")).isEqualTo(1L)
        assertThat(headerPayload.isNull("received_at")).isTrue()
        assertThat(headerPayload.isNull("cancelled_at")).isTrue()
        assertThat(headerPayload.isNull("idempotency_key")).isFalse()

        val lineRows = pending.filter { it.entityType == "purchase_order_item" }
        assertThat(lineRows).hasSize(2)
        assertThat(lineRows.all { it.opType == "UPSERT" && it.baseRowVersion == null }).isTrue()
        val linePayloads = lineRows.map { JSONObject(it.payloadJson) }
        val firstLinePayload = linePayloads.first { it.getLong("quantity_ordered_milli") == 1_500L }
        assertThat(firstLinePayload.getString("purchase_order_id")).isEqualTo(created.poId)
        assertThat(firstLinePayload.getString("item_id")).isEqualTo("item-1")
        assertThat(firstLinePayload.getString("item_name")).isEqualTo("Widget")
        assertThat(firstLinePayload.getLong("unit_cost_paise")).isEqualTo(10_001L)
        assertThat(firstLinePayload.getLong("line_total_paise")).isEqualTo(15_002L)
        assertThat(firstLinePayload.getLong("quantity_received_milli")).isEqualTo(0L)
        assertThat(firstLinePayload.isNull("removed_at")).isTrue()

        // Numbering continues in-company and restarts per company.
        val second = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN,
            createInput(key = "key-2", lines = listOf(lineInput())),
        )
        assertThat((second as PurchaseOrderResult.Created).poNumber).isEqualTo("PO/2")

        seedCompanyAndCatalog(companyId = OTHER_ID, supplierId = "supplier-other", itemId = "item-other")
        val otherCompany = repository.createPurchaseOrder(
            OTHER_ID, Role.ADMIN,
            createInput(
                supplierId = "supplier-other",
                lines = listOf(lineInput(itemId = "item-other")),
            ),
        )
        assertThat((otherCompany as PurchaseOrderResult.Created).poNumber).isEqualTo("PO/1")
    }

    @Test
    fun createReplayWithInvalidRetryPayloadReturnsDuplicateWithoutWrites(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val first = repository.createPurchaseOrder(SEED_ID, Role.ADMIN, createInput(lines = listOf(lineInput())))
        assertThat(first).isInstanceOf(PurchaseOrderResult.Created::class.java)
        val created = first as PurchaseOrderResult.Created
        val outboxBefore = db.syncOutboxDao().pending(limit = 50).size

        // Supplier deactivated after the original create; retry carries an
        // invalid payload (deactivated + missing item) but must replay.
        val supplier = db.partyDao().getByIdIncludingTombstoned("supplier-1")!!
        db.partyDao().update(supplier.copy(isActive = false))
        val retry = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN,
            createInput(
                lines = listOf(lineInput(itemId = "missing-item", qtyMilli = 0L, costPaise = -5L)),
            ),
        )

        assertThat(retry).isInstanceOf(PurchaseOrderResult.Created::class.java)
        val replayed = retry as PurchaseOrderResult.Created
        assertThat(replayed.duplicate).isTrue()
        assertThat(replayed.poId).isEqualTo(created.poId)
        assertThat(replayed.poNumber).isEqualTo(created.poNumber)
        assertThat(replayed.totalCostPaise).isEqualTo(created.totalCostPaise)
        assertThat(countRows("purchase_orders")).isEqualTo(1)
        assertThat(countRows("purchase_order_items")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore)
    }

    @Test
    fun createSupplierValidationMatrixWritesNothing(): Unit = runBlocking {
        seedCompanyAndCatalog()
        // Cross-company supplier lives in another tenant.
        db.companyDao().insert(seedCompany(OTHER_ID))
        seedParty(
            id = "supplier-foreign", companyId = OTHER_ID, name = "Foreign Supplies",
            partyType = "supplier",
        )
        seedParty(id = "customer-1", companyId = SEED_ID, name = "Customer One", partyType = "customer")
        seedParty(id = "supplier-inactive", companyId = SEED_ID, name = "Inactive Co", isActive = false)
        seedParty(id = "supplier-tomb", companyId = SEED_ID, name = "Gone Co", deletedAt = NOW)
        val repository = repository()

        val cases = listOf(
            "" to "Supplier is required.",
            "no-such-supplier" to "Supplier not found.",
            "customer-1" to "Supplier not found.",
            "supplier-inactive" to "Supplier not found.",
            "supplier-tomb" to "Supplier not found.",
            "supplier-foreign" to "Supplier not found.",
        )
        for ((supplierId, message) in cases) {
            val result = repository.createPurchaseOrder(
                SEED_ID, Role.ADMIN,
                createInput(supplierId = supplierId, lines = listOf(lineInput())),
            )
            val kind = if (supplierId.isEmpty()) {
                PurchaseFailure.VALIDATION
            } else {
                PurchaseFailure.SUPPLIER_NOT_FOUND
            }
            assertFailure(result, kind, message)
        }
        assertThat(countRows("purchase_orders")).isEqualTo(0)
        assertThat(countRows("purchase_order_items")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun createLineAndDateValidationMatrixWritesNothing(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()

        fun attempt(
            expected: String? = "2026-02-01",
            lines: List<PurchaseOrderLineInput> = listOf(lineInput()),
        ): PurchaseOrderResult = runBlocking {
            repository.createPurchaseOrder(
                SEED_ID, Role.ADMIN,
                createInput(expected = expected, lines = lines),
            )
        }

        assertFailure(
            attempt(lines = emptyList()),
            PurchaseFailure.VALIDATION, "At least one purchase order item is required.",
        )
        assertFailure(
            attempt(lines = listOf(lineInput(itemId = ""))),
            PurchaseFailure.VALIDATION, "Purchase order item is required.",
        )
        assertFailure(
            attempt(lines = listOf(lineInput(qtyMilli = 0L))),
            PurchaseFailure.VALIDATION, "Quantity ordered must be greater than 0.",
        )
        assertFailure(
            attempt(lines = listOf(lineInput(costPaise = -1L))),
            PurchaseFailure.VALIDATION, "Unit cost must not be negative.",
        )
        assertFailure(
            attempt(lines = List(2) { lineInput(qtyMilli = 1000L, costPaise = 500_000_000_000_000L) }),
            PurchaseFailure.VALIDATION, "Purchase order exceeds the permitted amount.",
        )
        assertFailure(
            attempt(lines = listOf(lineInput(itemId = "missing-item"))),
            PurchaseFailure.ITEM_NOT_FOUND, "Purchase order item not found.",
        )
        assertFailure(
            attempt(expected = "2026-13-40"),
            PurchaseFailure.VALIDATION, "Expected delivery date is invalid.",
        )
        assertFailure(
            attempt(expected = "01/02/2026"),
            PurchaseFailure.VALIDATION, "Expected delivery date is invalid.",
        )

        assertThat(countRows("purchase_orders")).isEqualTo(0)
        assertThat(countRows("purchase_order_items")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun permissionDeniedForAllWritesWritesNothing(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = repository.createPurchaseOrder(SEED_ID, Role.ADMIN, createInput(lines = listOf(lineInput())))
        assertThat(created).isInstanceOf(PurchaseOrderResult.Created::class.java)
        val poId = (created as PurchaseOrderResult.Created).poId
        val lineId = db.purchaseOrderItemDao().listByPo(SEED_ID, poId, activeOnly = true).single().id
        val outboxBefore = db.syncOutboxDao().pending(limit = 50).size

        val denied = repository(permissionAllows = { _, _ -> false })
        assertFailure(
            denied.createPurchaseOrder(SEED_ID, Role.INVENTOR, createInput(lines = listOf(lineInput()))),
            PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
        )
        assertFailure(
            denied.updatePurchaseOrder(
                SEED_ID, Role.INVENTOR,
                PurchaseOrderUpdateInput(
                    poId = poId,
                    order = PurchaseOrderHeaderInput("supplier-1", null, null),
                    lines = listOf(PurchaseOrderLineInput(lineId, "item-1", 1_000L, 100L)),
                ),
            ),
            PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
        )
        assertFailure(
            denied.cancelPurchaseOrder(SEED_ID, Role.INVENTOR, poId),
            PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
        )
        assertThat(countRows("purchase_orders")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore)
        assertThat(db.purchaseOrderDao().getById(SEED_ID, poId)!!.status).isEqualTo("submitted")
        assertThat(db.purchaseOrderDao().getById(SEED_ID, poId)!!.rowVersion).isEqualTo(1L)
    }

    @Test
    fun missingCompanyIsNotFound(): Unit = runBlocking {
        val repository = repository()
        val result = repository.createPurchaseOrder(
            "no-such-company", Role.ADMIN,
            createInput(lines = listOf(lineInput())),
        )
        assertFailure(result, PurchaseFailure.NOT_FOUND, "Company not found.")
    }

    @Test
    fun editUpdatesInPlaceInsertsWithSuppliedIdSoftRemovesAndRecomputesHeader(): Unit = runBlocking {
        seedCompanyAndCatalog()
        seedParty(id = "supplier-2", companyId = SEED_ID, name = "Beta Traders")
        val repository = repository()
        val created = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN,
            createInput(
                lines = listOf(
                    lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L),
                    lineInput(itemId = "item-2", qtyMilli = 2_000L, costPaise = 2_000L),
                ),
            ),
        ) as PurchaseOrderResult.Created
        val poId = created.poId
        val storedLines = db.purchaseOrderItemDao().listByPo(SEED_ID, poId, activeOnly = true)
        val line1 = storedLines[0]
        val line2 = storedLines[1]

        // Item renamed before edit: the in-place update re-snapshots it.
        db.stockItemDao().update(db.stockItemDao().getById("item-1")!!.copy(name = "Widget Pro"))
        clock.now = LATER

        val result = repository.updatePurchaseOrder(
            SEED_ID, Role.ADMIN,
            PurchaseOrderUpdateInput(
                poId = poId,
                order = PurchaseOrderHeaderInput(
                    supplierId = "supplier-2",
                    expectedDeliveryDateIso = "2026-03-15",
                    notes = "  revised  ",
                ),
                lines = listOf(
                    // Persisted line updated in place: qty 3 x 1000 = 3000.
                    PurchaseOrderLineInput(line1.id, "item-1", 3_000L, 1_000L),
                    // New line carrying a client id (local-first Dv4): 1 x 500 = 500.
                    PurchaseOrderLineInput("new-line-1", "item-2", 1_000L, 500L),
                    // line2 omitted -> soft-removed.
                ),
            ),
        )

        assertThat(result).isInstanceOf(PurchaseOrderResult.Updated::class.java)
        val updated = result as PurchaseOrderResult.Updated
        assertThat(updated.poId).isEqualTo(poId)
        assertThat(updated.poNumber).isEqualTo("PO/1")
        assertThat(updated.totalCostPaise).isEqualTo(3_500L)

        val header = db.purchaseOrderDao().getById(SEED_ID, poId)!!
        assertThat(header.supplierId).isEqualTo("supplier-2")
        assertThat(header.supplierName).isEqualTo("Beta Traders")
        assertThat(header.expectedDeliveryDate).isEqualTo("2026-03-15")
        assertThat(header.notes).isEqualTo("revised")
        assertThat(header.totalCostPaise).isEqualTo(3_500L)
        assertThat(header.updatedAt).isEqualTo(LATER)
        assertThat(header.rowVersion).isEqualTo(2L)
        assertThat(header.createdAt).isEqualTo(NOW)

        val updatedLine1 = db.purchaseOrderItemDao().getById(SEED_ID, line1.id)!!
        assertThat(updatedLine1.quantityOrderedMilli).isEqualTo(3_000L)
        assertThat(updatedLine1.lineTotalPaise).isEqualTo(3_000L)
        assertThat(updatedLine1.itemName).isEqualTo("Widget Pro")
        assertThat(updatedLine1.updatedAt).isEqualTo(LATER)
        assertThat(updatedLine1.rowVersion).isEqualTo(2L)
        assertThat(updatedLine1.removedAt).isNull()

        val inserted = db.purchaseOrderItemDao().getById(SEED_ID, "new-line-1")!!
        assertThat(inserted.purchaseOrderId).isEqualTo(poId)
        assertThat(inserted.itemId).isEqualTo("item-2")
        assertThat(inserted.lineTotalPaise).isEqualTo(500L)
        assertThat(inserted.rowVersion).isEqualTo(1L)
        assertThat(inserted.createdAt).isEqualTo(LATER)

        val removed = db.purchaseOrderItemDao().getById(SEED_ID, line2.id)!!
        assertThat(removed.removedAt).isEqualTo(LATER)
        assertThat(removed.updatedAt).isEqualTo(LATER)
        assertThat(removed.rowVersion).isEqualTo(2L)
        val actives = db.purchaseOrderItemDao().listByPo(SEED_ID, poId, activeOnly = true)
        assertThat(actives.map { it.id }).containsExactly(line1.id, "new-line-1").inOrder()

        // Outbox: header UPSERT carries the pre-bump base, payload row_version 2.
        val pending = db.syncOutboxDao().pending(limit = 50)
        val editHeaderRows = pending.filter {
            it.entityType == "purchase_order" && it.entityId == poId && it.baseRowVersion == 1L
        }
        assertThat(editHeaderRows).hasSize(1)
        val editHeaderPayload = JSONObject(editHeaderRows.single().payloadJson)
        assertThat(editHeaderPayload.getLong("row_version")).isEqualTo(2L)
        assertThat(editHeaderPayload.getLong("total_cost_paise")).isEqualTo(3_500L)
        assertThat(editHeaderPayload.getString("supplier_name")).isEqualTo("Beta Traders")

        val editLineRows = pending.filter {
            it.entityType == "purchase_order_item" && it.baseRowVersion != null
        }
        assertThat(editLineRows.map { it.entityId }.toSet()).containsExactly(line1.id, line2.id)
        val insertedRow = pending.single {
            it.entityType == "purchase_order_item" && it.entityId == "new-line-1"
        }
        assertThat(insertedRow.baseRowVersion).isNull()
        assertThat(JSONObject(insertedRow.payloadJson).getLong("line_total_paise")).isEqualTo(500L)
    }

    @Test
    fun editAfterReceiptIsHasReceiptsWithInterpolatedNumberAndNoWrites(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN, createInput(lines = listOf(lineInput())),
        ) as PurchaseOrderResult.Created
        db.purchaseOrderReceiptDao().insert(
            PurchaseOrderReceiptEntity(
                id = "receipt-1", companyId = SEED_ID, purchaseOrderId = created.poId,
                receiptNumber = 1, voucherId = null, idempotencyKey = "rcpt-key-1",
                totalAmountPaise = 1_000L, notes = null,
                createdAt = NOW, updatedAt = NOW, rowVersion = 1L, deletedAt = null,
            ),
        )
        val outboxBefore = db.syncOutboxDao().pending(limit = 50).size

        val result = repository.updatePurchaseOrder(
            SEED_ID, Role.ADMIN,
            PurchaseOrderUpdateInput(
                poId = created.poId,
                order = PurchaseOrderHeaderInput("supplier-1", null, null),
                lines = listOf(lineInput()),
            ),
        )

        assertFailure(
            result, PurchaseFailure.HAS_RECEIPTS,
            "Purchase order PO/1 has receipts and cannot be updated.",
        )
        assertThat(db.purchaseOrderDao().getById(SEED_ID, created.poId)!!.rowVersion).isEqualTo(1L)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore)
    }

    @Test
    fun editCancelledPoInvalidStateAndMissingPoNotFound(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN, createInput(lines = listOf(lineInput())),
        ) as PurchaseOrderResult.Created
        val cancelled = repository.cancelPurchaseOrder(SEED_ID, Role.ADMIN, created.poId)
        assertThat(cancelled).isInstanceOf(PurchaseOrderResult.Cancelled::class.java)

        assertFailure(
            repository.updatePurchaseOrder(
                SEED_ID, Role.ADMIN,
                PurchaseOrderUpdateInput(
                    poId = created.poId,
                    order = PurchaseOrderHeaderInput("supplier-1", null, null),
                    lines = listOf(lineInput()),
                ),
            ),
            PurchaseFailure.INVALID_STATE, "Only a submitted purchase order can be updated.",
        )
        assertFailure(
            repository.updatePurchaseOrder(
                SEED_ID, Role.ADMIN,
                PurchaseOrderUpdateInput(
                    poId = "no-such-po",
                    order = PurchaseOrderHeaderInput("supplier-1", null, null),
                    lines = listOf(lineInput()),
                ),
            ),
            PurchaseFailure.NOT_FOUND, "Purchase order not found.",
        )
    }

    @Test
    fun editWithAnotherPosLineIdIsLineNotFoundAndWritesNothing(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val first = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN, createInput(key = "k1", lines = listOf(lineInput())),
        ) as PurchaseOrderResult.Created
        val second = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN, createInput(key = "k2", lines = listOf(lineInput())),
        ) as PurchaseOrderResult.Created
        val foreignLineId = db.purchaseOrderItemDao()
            .listByPo(SEED_ID, second.poId, activeOnly = true).single().id
        val outboxBefore = db.syncOutboxDao().pending(limit = 50).size

        val result = repository.updatePurchaseOrder(
            SEED_ID, Role.ADMIN,
            PurchaseOrderUpdateInput(
                poId = first.poId,
                order = PurchaseOrderHeaderInput("supplier-1", null, null),
                lines = listOf(PurchaseOrderLineInput(foreignLineId, "item-1", 1_000L, 100L)),
            ),
        )

        assertFailure(result, PurchaseFailure.LINE_NOT_FOUND, "Purchase order line not found.")
        assertThat(db.purchaseOrderDao().getById(SEED_ID, first.poId)!!.rowVersion).isEqualTo(1L)
        assertThat(db.purchaseOrderItemDao().listByPo(SEED_ID, first.poId, activeOnly = true))
            .hasSize(1)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore)
    }

    @Test
    fun editLineValidationMirrorsCreateAndWritesNothing(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN, createInput(lines = listOf(lineInput())),
        ) as PurchaseOrderResult.Created

        val result = repository.updatePurchaseOrder(
            SEED_ID, Role.ADMIN,
            PurchaseOrderUpdateInput(
                poId = created.poId,
                order = PurchaseOrderHeaderInput("supplier-1", null, null),
                lines = listOf(lineInput(qtyMilli = 0L)),
            ),
        )

        assertFailure(result, PurchaseFailure.VALIDATION, "Quantity ordered must be greater than 0.")
        assertThat(db.purchaseOrderDao().getById(SEED_ID, created.poId)!!.rowVersion).isEqualTo(1L)
    }

    @Test
    fun cancelSubmittedSetsCancelledAtAndLeavesLinesUntouched(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN, createInput(lines = listOf(lineInput())),
        ) as PurchaseOrderResult.Created
        clock.now = LATER

        val result = repository.cancelPurchaseOrder(SEED_ID, Role.ADMIN, created.poId)

        assertThat(result).isInstanceOf(PurchaseOrderResult.Cancelled::class.java)
        assertThat(result).isEqualTo(PurchaseOrderResult.Cancelled(created.poId, "PO/1"))
        val stored = db.purchaseOrderDao().getById(SEED_ID, created.poId)!!
        assertThat(stored.status).isEqualTo("cancelled")
        assertThat(stored.cancelledAt).isEqualTo(LATER)
        assertThat(stored.updatedAt).isEqualTo(LATER)
        assertThat(stored.rowVersion).isEqualTo(2L)
        val lines = db.purchaseOrderItemDao().listByPo(SEED_ID, created.poId, activeOnly = true)
        assertThat(lines).hasSize(1)
        assertThat(lines.single().rowVersion).isEqualTo(1L)
        assertThat(lines.single().removedAt).isNull()

        val cancelRow = db.syncOutboxDao().pending(limit = 50).single {
            it.entityType == "purchase_order" && it.entityId == created.poId && it.baseRowVersion == 1L
        }
        val payload = JSONObject(cancelRow.payloadJson)
        assertThat(payload.getString("status")).isEqualTo("cancelled")
        assertThat(payload.getLong("cancelled_at")).isEqualTo(LATER)
        assertThat(payload.getLong("row_version")).isEqualTo(2L)
    }

    @Test
    fun cancelReceivedOrCancelledIsInvalidStateAndMissingIsNotFound(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = repository.createPurchaseOrder(
            SEED_ID, Role.ADMIN, createInput(lines = listOf(lineInput())),
        ) as PurchaseOrderResult.Created
        val stored = db.purchaseOrderDao().getById(SEED_ID, created.poId)!!
        db.purchaseOrderDao().update(stored.copy(status = "received"))

        assertFailure(
            repository.cancelPurchaseOrder(SEED_ID, Role.ADMIN, created.poId),
            PurchaseFailure.INVALID_STATE, "Only a submitted purchase order can be cancelled.",
        )
        assertFailure(
            repository.cancelPurchaseOrder(SEED_ID, Role.ADMIN, "no-such-po"),
            PurchaseFailure.NOT_FOUND, "Purchase order not found.",
        )
        assertThat(db.purchaseOrderDao().getById(SEED_ID, created.poId)!!.status).isEqualTo("received")
    }

    @Test
    fun corruptStatusFailsClosedForUpdateAndCancelWritesNothing(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        // Direct DAO insert bypasses repository validation: corrupt status.
        db.purchaseOrderDao().insert(
            PurchaseOrderEntity(
                id = "po-bogus", companyId = SEED_ID, poNumber = "PO/99",
                idempotencyKey = null, supplierId = "supplier-1",
                supplierName = "Acme Supplies", status = "bogus",
                expectedDeliveryDate = "2026-02-01", notes = null,
                totalCostPaise = 1_000L, receivedAt = null, cancelledAt = null,
                createdAt = NOW, updatedAt = NOW, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.purchaseOrderItemDao().insertAll(
            listOf(
                PurchaseOrderItemEntity(
                    id = "po-bogus-line", companyId = SEED_ID, purchaseOrderId = "po-bogus",
                    itemId = "item-1", itemName = "Widget", sku = "SKU-1", modelNo = "W-100",
                    quantityOrderedMilli = 1_000L, quantityReceivedMilli = 0L,
                    unitCostPaise = 1_000L, lineTotalPaise = 1_000L,
                    removedAt = null, createdAt = NOW, updatedAt = NOW, rowVersion = 1L,
                    deletedAt = null,
                ),
            ),
        )
        val outboxBefore = db.syncOutboxDao().pending(limit = 50).size
        assertThat(db.purchaseOrderDao().getById(SEED_ID, "po-bogus")!!.status).isEqualTo("bogus")

        assertFailure(
            repository.updatePurchaseOrder(
                SEED_ID, Role.ADMIN,
                PurchaseOrderUpdateInput(
                    poId = "po-bogus",
                    order = PurchaseOrderHeaderInput("supplier-1", null, null),
                    lines = listOf(PurchaseOrderLineInput("po-bogus-line", "item-1", 1_000L, 100L)),
                ),
            ),
            PurchaseFailure.INVALID_STATE, "Only a submitted purchase order can be updated.",
        )
        assertFailure(
            repository.cancelPurchaseOrder(SEED_ID, Role.ADMIN, "po-bogus"),
            PurchaseFailure.INVALID_STATE, "Only a submitted purchase order can be cancelled.",
        )

        val stored = db.purchaseOrderDao().getById(SEED_ID, "po-bogus")!!
        assertThat(stored.status).isEqualTo("bogus")
        assertThat(stored.rowVersion).isEqualTo(1L)
        assertThat(stored.cancelledAt).isNull()
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore)
        val line = db.purchaseOrderItemDao().getById(SEED_ID, "po-bogus-line")!!
        assertThat(line.rowVersion).isEqualTo(1L)
        assertThat(line.unitCostPaise).isEqualTo(1_000L)
    }

    @Test
    fun outboxFailureOnSecondRecordRollsBackCreate(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val realOutbox = db.syncOutboxDao()
        val insertCount = AtomicInteger(0)
        // Create records header first, then lines: failing the 2nd record
        // lands after header+line inserts executed, so zero PO rows below
        // prove rollback, not merely absence of writes.
        val failingOnSecond = OutboxWriter({
            object : SyncOutboxDao by realOutbox {
                override suspend fun insertAll(rows: List<SyncOutboxEntity>) { rows.forEach { insert(it) } }

                override suspend fun insert(entry: SyncOutboxEntity) {
                    if (insertCount.incrementAndGet() == 2) {
                        throw RuntimeException("outbox boom on 2nd record")
                    }
                    realOutbox.insert(entry)
                }

                override suspend fun pending(limit: Int): List<SyncOutboxEntity> =
                    realOutbox.pending(limit)

                override suspend fun updateStatus(opId: String, status: String, error: String?) {
                    realOutbox.updateStatus(opId, status, error)
                }

                override suspend fun due(nowMillis: Long, limit: Int): List<SyncOutboxEntity> =
                    realOutbox.due(nowMillis, limit)

                override suspend fun ack(opIds: List<String>) = realOutbox.ack(opIds)

                override suspend fun markFailed(opId: String, attempt: Int, nextAttemptAt: Long, error: String) =
                    realOutbox.markFailed(opId, attempt, nextAttemptAt, error)

                override suspend fun markConflict(opId: String, error: String) =
                    realOutbox.markConflict(opId, error)

                override suspend fun pendingForEntity(entityType: String, entityId: String): List<SyncOutboxEntity> =
                    realOutbox.pendingForEntity(entityType, entityId)

                override suspend fun allNonTerminalForType(entityType: String, limit: Int): List<SyncOutboxEntity> =
                    realOutbox.allNonTerminalForType(entityType, limit)

                override suspend fun countPending(): Int = realOutbox.countPending()

                override suspend fun conflicts(): List<SyncOutboxEntity> = realOutbox.conflicts()
                override suspend fun stampNullCompany(companyId: String): Int = realOutbox.stampNullCompany(companyId)
            }
        }, clock)
        val repository = repository(outboxWriter = failingOnSecond)

        val thrown = runCatching {
            repository.createPurchaseOrder(SEED_ID, Role.ADMIN, createInput(lines = listOf(lineInput())))
        }

        assertThat(thrown.isFailure).isTrue()
        assertThat(countRows("purchase_orders")).isEqualTo(0)
        assertThat(countRows("purchase_order_items")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    // ---------- harness ----------

    private fun repository(
        outboxWriter: OutboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
    ): PurchaseOrderRepository = PurchaseOrderRepository(
        transactionRunner = TransactionRunner(dbProvider),
        purchaseOrderDao = db.purchaseOrderDao(),
        purchaseOrderItemDao = db.purchaseOrderItemDao(),
        purchaseOrderReceiptDao = db.purchaseOrderReceiptDao(),
        purchaseOrderReceiptItemDao = db.purchaseOrderReceiptItemDao(),
        partyDao = db.partyDao(),
        stockItemDao = db.stockItemDao(),
        stockMovementDao = db.stockMovementDao(),
        voucherDao = db.voucherDao(),
        outboxWriter = outboxWriter,
        clock = clock,
        permissionAllows = permissionAllows,
    )

    private fun assertFailure(result: PurchaseOrderResult, kind: PurchaseFailure, message: String) {
        assertThat(result).isInstanceOf(PurchaseOrderResult.Failure::class.java)
        val failure = result as PurchaseOrderResult.Failure
        assertThat(failure.kind).isEqualTo(kind)
        assertThat(failure.message).isEqualTo(message)
    }

    private fun createInput(
        supplierId: String = "supplier-1",
        expected: String? = "2026-02-01",
        notes: String? = "  rush  ",
        key: String? = "key-1",
        lines: List<PurchaseOrderLineInput>,
    ): PurchaseOrderCreateInput = PurchaseOrderCreateInput(
        order = PurchaseOrderHeaderInput(
            supplierId = supplierId, expectedDeliveryDateIso = expected, notes = notes,
        ),
        lines = lines,
        idempotencyKey = key,
    )

    private fun lineInput(
        itemId: String = "item-1",
        qtyMilli: Long = 1_000L,
        costPaise: Long = 1_000L,
    ): PurchaseOrderLineInput = PurchaseOrderLineInput(
        id = null, itemId = itemId, quantityOrderedMilli = qtyMilli, unitCostPaise = costPaise,
    )

    private suspend fun seedCompanyAndCatalog(
        companyId: String = SEED_ID,
        supplierId: String = "supplier-1",
        itemId: String = "item-1",
    ) {
        db.companyDao().insert(seedCompany(companyId))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-" + companyId, companyId = companyId, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        seedParty(id = supplierId, companyId = companyId, name = "Acme Supplies")
        db.stockItemDao().insert(
            stockItem(id = itemId, companyId = companyId, categoryId = "cat-" + companyId),
        )
        if (companyId == SEED_ID) {
            db.stockItemDao().insert(
                stockItem(
                    id = "item-2", companyId = companyId, categoryId = "cat-" + companyId,
                    name = "Gadget", sku = "SKU-2", modelNo = "G-200",
                ),
            )
        }
    }

    private suspend fun seedParty(
        id: String,
        companyId: String,
        name: String,
        partyType: String = "supplier",
        isActive: Boolean = true,
        deletedAt: Long? = null,
    ) {
        db.partyDao().insert(
            PartyEntity(
                id = id, companyId = companyId, name = name,
                nameKey = name.trim().lowercase(),
                partyType = partyType,
                parentGroup = if (partyType == "supplier") "Sundry Creditors" else "Sundry Debtors",
                balanceType = "Cr",
                phone = null, phoneNormalized = null, email = null, address = null, city = null,
                state = "West Bengal", stateCode = "19", gstin = null,
                openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
                currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
                paymentTerms = null, minOrderQtyMilli = null, isActive = isActive, tallyGuid = null,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
            ),
        )
    }

    private fun stockItem(
        id: String,
        companyId: String,
        categoryId: String,
        name: String = "Widget",
        sku: String = "SKU-1",
        modelNo: String? = "W-100",
    ): StockItemEntity = StockItemEntity(
        id = id, companyId = companyId, sku = sku, barcode = null, barcodeKey = null,
        name = name, brand = null, modelNo = modelNo, categoryId = categoryId,
        sourceName = name, hsnSac = "8528", gstRateBp = 0L, unit = "Nos",
        currentStockMilli = 10_000L, reorderPointMilli = 0L, costPricePaise = 0L,
        sellingPricePaise = 10_000L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = null,
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun seedCompany(id: String = SEED_ID): CompanyEntity = CompanyEntity(
        id = id,
        name = "Seed Traders",
        gstin = "19AAAAA0000A1Z5",
        phone = "9000000000",
        email = null,
        addressLine1 = "1 MG Road",
        addressLine2 = null,
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        pincode = "700001",
        invoicePrefix = "INV",
        bankName = "HDFC Bank",
        bankAccountHolder = "Seed Traders",
        bankAccountNumber = "123456789",
        bankBranch = "Park Street",
        bankIfsc = "HDFC0000001",
        shopType = "grocery",
        onboardingCompletedAt = 555L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun countRows(table: String): Int {
        db.query("SELECT COUNT(*) FROM " + table, null).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            return cursor.getInt(0)
        }
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val LATER = 1_700_000_600_000L
        const val SEED_ID = "seed-company"
        const val OTHER_ID = "other-company"
    }
}
