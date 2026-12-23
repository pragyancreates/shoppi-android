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
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.party.PartyResult
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrderStatus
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
import java.time.Instant
import java.time.ZoneId

/**
 * M16 Task 4: atomic PO receive (mig 00047 mirror) — stock/cost/
 * movements/Purchase voucher in one transaction, replay-before-
 * status, aggregation, validation-before-writes rollback pins,
 * and the Daybook/supplier-delete agreement pins (spec Dv6/Dv15).
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrderReceiveTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_po_recv_" + suffix + ".preferences_pb")
        databaseName = "shoppi_po_recv_" + suffix + ".db"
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
    fun fullReceivePostsStockCostMovementsVoucherReceiptAndOutboxInPinnedOrder(): Unit = runBlocking {
        val revisions = com.shoppi.data.invoiceCheck(db, SEED_ID)
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(
                lineInput(itemId = "item-1", qtyMilli = 2_500L, costPaise = 1_001L),
                lineInput(itemId = "item-2", qtyMilli = 2_000L, costPaise = 5_000L),
            ),
        )
        val poLines = activeLines(created.poId)
        val outboxBefore = countRows("sync_outbox")
        clock.now = LATER

        val result = repository.receivePurchaseOrder(
            SEED_ID, Role.ADMIN,
            receiveInput(
                created.poId,
                listOf(
                    recvLine(poLines[0].id, 2_500L),
                    recvLine(poLines[1].id, 2_000L),
                ),
                key = "rcpt-key-1",
                notes = "  delivered  ",
            ),
        )

        val received = assertReceived(result)
        revisions(false)
        assertThat(received.receiptNumber).isEqualTo(1)
        assertThat(received.voucherNo).isEqualTo("PO/1")
        // 2.5 x 1001p = 2502.5p -> HALF_UP 2503; 2 x 5000p = 10000.
        assertThat(received.totalAmountPaise).isEqualTo(12_503L)
        assertThat(received.status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(received.duplicate).isFalse()
        assertThat(received.lines.map { it.purchaseOrderItemId })
            .containsExactly(poLines[0].id, poLines[1].id).inOrder()

        // Voucher row exact (mig 00047 insert order/values).
        val voucher = db.voucherDao().getById(SEED_ID, received.voucherId)!!
        assertThat(voucher.voucherNumber).isEqualTo("PO/1")
        assertThat(voucher.voucherType).isEqualTo("Purchase")
        assertThat(voucher.voucherDate).isEqualTo(localToday(LATER))
        assertThat(voucher.partyId).isEqualTo("supplier-1")
        assertThat(voucher.partyName).isEqualTo("Acme Supplies")
        assertThat(voucher.totalAmountPaise).isEqualTo(12_503L)
        assertThat(voucher.narration).isEqualTo("Purchase receipt 1 against purchase order PO/1")
        // Supplier state (Maharashtra) wins over company state (West Bengal).
        assertThat(voucher.stateName).isEqualTo("Maharashtra")
        assertThat(voucher.paymentMode).isNull()
        assertThat(voucher.source).isEqualTo("app")
        assertThat(voucher.tallyGuid).isNull()
        assertThat(voucher.createdAt).isEqualTo(LATER)
        assertThat(voucher.updatedAt).isEqualTo(LATER)
        assertThat(voucher.rowVersion).isEqualTo(1L)

        val receipt = db.purchaseOrderReceiptDao().getById(SEED_ID, received.receiptId)!!
        assertThat(receipt.purchaseOrderId).isEqualTo(created.poId)
        assertThat(receipt.receiptNumber).isEqualTo(1)
        assertThat(receipt.voucherId).isEqualTo(received.voucherId)
        assertThat(receipt.idempotencyKey).isEqualTo("rcpt-key-1")
        assertThat(receipt.totalAmountPaise).isEqualTo(12_503L)
        assertThat(receipt.notes).isEqualTo("delivered")
        assertThat(receipt.rowVersion).isEqualTo(1L)

        val receiptLines = db.purchaseOrderReceiptItemDao().listByReceipt(SEED_ID, received.receiptId)
        assertThat(receiptLines).hasSize(2)
        assertThat(receiptLines[0].purchaseOrderItemId).isEqualTo(poLines[0].id)
        assertThat(receiptLines[0].quantityMilli).isEqualTo(2_500L)
        assertThat(receiptLines[0].unitCostPaise).isEqualTo(1_001L)
        assertThat(receiptLines[0].lineTotalPaise).isEqualTo(2_503L)
        assertThat(receiptLines[1].quantityMilli).isEqualTo(2_000L)
        assertThat(receiptLines[1].unitCostPaise).isEqualTo(5_000L)
        assertThat(receiptLines[1].lineTotalPaise).isEqualTo(10_000L)

        val header = db.purchaseOrderDao().getById(SEED_ID, created.poId)!!
        assertThat(header.status).isEqualTo("received")
        assertThat(header.receivedAt).isEqualTo(LATER)
        assertThat(header.updatedAt).isEqualTo(LATER)
        assertThat(header.rowVersion).isEqualTo(2L)

        val storedLines = activeLines(created.poId)
        assertThat(storedLines[0].quantityReceivedMilli).isEqualTo(2_500L)
        assertThat(storedLines[0].rowVersion).isEqualTo(2L)
        assertThat(storedLines[0].updatedAt).isEqualTo(LATER)
        assertThat(storedLines[1].quantityReceivedMilli).isEqualTo(2_000L)

        // Stock + unconditional cost overwrite (seed costs 111/222).
        val item1 = db.stockItemDao().getById("item-1")!!
        assertThat(item1.currentStockMilli).isEqualTo(12_500L)
        assertThat(item1.costPricePaise).isEqualTo(1_001L)
        assertThat(item1.rowVersion).isEqualTo(2L)
        assertThat(item1.updatedAt).isEqualTo(LATER)
        val item2 = db.stockItemDao().getById("item-2")!!
        assertThat(item2.currentStockMilli).isEqualTo(12_000L)
        assertThat(item2.costPricePaise).isEqualTo(5_000L)
        assertThat(item2.rowVersion).isEqualTo(2L)

        // Movements exact fields; reference_no is the PO number.
        val movements1 = movementsForItem("item-1")
        assertThat(movements1).hasSize(1)
        assertMovement(movements1.single(), delta = 2_500L, poId = created.poId, poNumber = "PO/1", receiptNumber = 1)
        val movements2 = movementsForItem("item-2")
        assertThat(movements2).hasSize(1)
        assertMovement(movements2.single(), delta = 2_000L, poId = created.poId, poNumber = "PO/1", receiptNumber = 1)

        // Outbox sequence in pinned order (rowid = insertion order).
        val receiveRows = outboxInRowidOrder().drop(outboxBefore)
        assertThat(receiveRows.map { it.entityType }).containsExactly(
            "voucher",
            "purchase_order_receipt",
            "purchase_order_receipt_item",
            "purchase_order_receipt_item",
            "purchase_order_item",
            "purchase_order_item",
            "purchase_order",
            "stock_movement",
            "stock_movement",
            "stock_item",
            "stock_item",
        ).inOrder()
        assertThat(receiveRows.all { it.opType == "UPSERT" }).isTrue()
        assertThat(receiveRows.map { it.baseRowVersion }).containsExactly(
            null, null, null, null, 1L, 1L, 1L, null, null, 1L, 1L,
        ).inOrder()

        val voucherPayload = JSONObject(receiveRows[0].payloadJson)
        assertThat(voucherPayload.getString("voucher_number")).isEqualTo("PO/1")
        assertThat(voucherPayload.getString("voucher_type")).isEqualTo("Purchase")
        assertThat(voucherPayload.has("idempotency_key")).isFalse()
        val raw = voucherPayload.getJSONObject("raw_payload")
        assertThat(raw.getString("source")).isEqualTo("purchase_order")
        assertThat(raw.getString("purchase_order_id")).isEqualTo(created.poId)
        assertThat(raw.getString("purchase_order_number")).isEqualTo("PO/1")
        assertThat(raw.getString("receipt_id")).isEqualTo(received.receiptId)
        assertThat(raw.getInt("receipt_number")).isEqualTo(1)
        assertThat(raw.has("idempotency_key")).isFalse()
        val rawLines = raw.getJSONArray("lines")
        assertThat(rawLines.length()).isEqualTo(2)
        val rawLine0 = rawLines.getJSONObject(0)
        assertThat(rawLine0.getString("purchase_order_item_id")).isEqualTo(poLines[0].id)
        assertThat(rawLine0.getDouble("quantity")).isWithin(1e-9).of(2.5)
        assertThat(rawLine0.getDouble("unit_cost")).isWithin(1e-9).of(10.01)
        assertThat(rawLine0.getDouble("line_total")).isWithin(1e-9).of(25.03)
        val rawLine1 = rawLines.getJSONObject(1)
        assertThat(rawLine1.getDouble("quantity")).isWithin(1e-9).of(2.0)
        assertThat(rawLine1.getDouble("unit_cost")).isWithin(1e-9).of(50.0)
        assertThat(rawLine1.getDouble("line_total")).isWithin(1e-9).of(100.0)

        val receiptPayload = JSONObject(receiveRows[1].payloadJson)
        assertThat(receiptPayload.getString("purchase_order_id")).isEqualTo(created.poId)
        assertThat(receiptPayload.getInt("receipt_number")).isEqualTo(1)
        assertThat(receiptPayload.getString("voucher_id")).isEqualTo(received.voucherId)
        assertThat(receiptPayload.getString("idempotency_key")).isEqualTo("rcpt-key-1")
        assertThat(receiptPayload.getLong("total_amount_paise")).isEqualTo(12_503L)
        assertThat(receiptPayload.getString("notes")).isEqualTo("delivered")

        val headerPayload = JSONObject(receiveRows[6].payloadJson)
        assertThat(headerPayload.getString("status")).isEqualTo("received")
        assertThat(headerPayload.getLong("received_at")).isEqualTo(LATER)
        assertThat(headerPayload.getLong("row_version")).isEqualTo(2L)

        val movementPayload = JSONObject(receiveRows[7].payloadJson)
        assertThat(movementPayload.getString("movementType")).isEqualTo("purchase")
        assertThat(movementPayload.getLong("quantityDeltaMilli")).isEqualTo(2_500L)
        assertThat(movementPayload.getString("referenceType")).isEqualTo("purchase_order")
        assertThat(movementPayload.getString("referenceNo")).isEqualTo("PO/1")

        val stockPayload = JSONObject(receiveRows[9].payloadJson)
        assertThat(stockPayload.getString("id")).isEqualTo("item-1")
        assertThat(stockPayload.getLong("currentStockMilli")).isEqualTo(12_500L)
        assertThat(stockPayload.getLong("costPricePaise")).isEqualTo(1_001L)
        assertThat(stockPayload.getLong("rowVersion")).isEqualTo(2L)
    }

    @Test
    fun purchaseVoucherPayloadGoldenNumbers(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val voucher = VoucherEntity(
            id = "voucher-1", companyId = SEED_ID, voucherNumber = "PO/7",
            voucherType = "Purchase", voucherDate = "2026-01-01", partyId = "supplier-1",
            partyName = "Acme Supplies", totalAmountPaise = 12_503L, narration = "n",
            stateName = "Maharashtra", paymentMode = null, source = "app", tallyGuid = null,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        val lines = listOf(
            receiptLineEntity(id = "rl-1", poItemId = "poi-1", qtyMilli = 2_500L, unitCostPaise = 1_001L, lineTotalPaise = 2_503L),
            receiptLineEntity(id = "rl-2", poItemId = "poi-2", qtyMilli = 2_000L, unitCostPaise = 5_000L, lineTotalPaise = 10_000L),
        )
        val payload = JSONObject(
            PurchaseVoucherPayloads.purchaseVoucherPayload(voucher, "po-9", "PO/7", "receipt-9", 1, lines),
        )
        assertThat(payload.has("idempotency_key")).isFalse()
        val raw = payload.getJSONObject("raw_payload")
        assertThat(raw.getString("source")).isEqualTo("purchase_order")
        assertThat(raw.getString("purchase_order_id")).isEqualTo("po-9")
        assertThat(raw.getString("purchase_order_number")).isEqualTo("PO/7")
        assertThat(raw.getString("receipt_id")).isEqualTo("receipt-9")
        assertThat(raw.getInt("receipt_number")).isEqualTo(1)
        assertThat(raw.has("idempotency_key")).isFalse()
        assertThat(raw.getJSONArray("lines").length()).isEqualTo(2)
        val first = raw.getJSONArray("lines").getJSONObject(0)
        assertThat(first.getString("purchase_order_item_id")).isEqualTo("poi-1")
        assertThat(first.getDouble("quantity")).isWithin(1e-9).of(2.5)
        assertThat(first.getDouble("unit_cost")).isWithin(1e-9).of(10.01)
        assertThat(first.getDouble("line_total")).isWithin(1e-9).of(25.03)
        val second = raw.getJSONArray("lines").getJSONObject(1)
        assertThat(second.getDouble("quantity")).isWithin(1e-9).of(2.0)
        assertThat(second.getDouble("unit_cost")).isWithin(1e-9).of(50.0)
    }

    @Test
    fun partialReceiveStaysSubmittedSecondReceiveCompletesWithR2Voucher(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(
                lineInput(itemId = "item-1", qtyMilli = 3_000L, costPaise = 1_000L),
                lineInput(itemId = "item-2", qtyMilli = 2_000L, costPaise = 2_000L),
            ),
        )
        val poLines = activeLines(created.poId)

        val first = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(poLines[0].id, 1_000L)), key = "p1"),
            ),
        )
        assertThat(first.receiptNumber).isEqualTo(1)
        assertThat(first.voucherNo).isEqualTo("PO/1")
        assertThat(first.totalAmountPaise).isEqualTo(1_000L)
        assertThat(first.status).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        val headerAfterFirst = db.purchaseOrderDao().getById(SEED_ID, created.poId)!!
        assertThat(headerAfterFirst.status).isEqualTo("submitted")
        assertThat(headerAfterFirst.receivedAt).isNull()
        assertThat(headerAfterFirst.rowVersion).isEqualTo(2L)
        assertThat(activeLines(created.poId)[0].quantityReceivedMilli).isEqualTo(1_000L)
        assertThat(activeLines(created.poId)[1].quantityReceivedMilli).isEqualTo(0L)
        assertThat(activeLines(created.poId)[1].rowVersion).isEqualTo(1L)
        assertThat(db.stockItemDao().getById("item-2")!!.costPricePaise).isEqualTo(222L)

        val second = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(
                    created.poId,
                    listOf(recvLine(poLines[0].id, 2_000L), recvLine(poLines[1].id, 2_000L)),
                    key = "p2",
                ),
            ),
        )
        assertThat(second.receiptNumber).isEqualTo(2)
        assertThat(second.voucherNo).isEqualTo("PO/1/R2")
        assertThat(second.totalAmountPaise).isEqualTo(6_000L)
        assertThat(second.status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(db.purchaseOrderDao().getById(SEED_ID, created.poId)!!.status).isEqualTo("received")
        assertThat(db.purchaseOrderDao().getById(SEED_ID, created.poId)!!.rowVersion).isEqualTo(3L)

        val voucher2 = db.voucherDao().getById(SEED_ID, second.voucherId)!!
        assertThat(voucher2.voucherNumber).isEqualTo("PO/1/R2")
        assertThat(voucher2.narration).isEqualTo("Purchase receipt 2 against purchase order PO/1")
        // Movement reference_no stays the PO number even on R2 receipts.
        val movements = movementsForItem("item-1")
        assertThat(movements).hasSize(2)
        assertMovement(movements[1], delta = 2_000L, poId = created.poId, poNumber = "PO/1", receiptNumber = 2)
        assertThat(db.stockItemDao().getById("item-1")!!.currentStockMilli).isEqualTo(13_000L)
        assertThat(countRows("purchase_order_receipts")).isEqualTo(2)
        assertThat(countRows("vouchers", "voucher_type = 'Purchase'")).isEqualTo(2)
    }

    @Test
    fun replayAfterFullReceiveDuplicatesWithoutWritesCrossPoConflictsAndLinesSorted(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(
                lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L),
                lineInput(itemId = "item-2", qtyMilli = 1_000L, costPaise = 1_000L),
            ),
        )
        val poLines = activeLines(created.poId)
        val sortedIds = poLines.map { it.id }.sorted()
        // Receive in descending id order so insertion order != sorted order.
        val descending = poLines.sortedByDescending { it.id }
        val first = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(
                    created.poId,
                    descending.map { recvLine(it.id, 1_000L) },
                    key = "replay-key",
                ),
            ),
        )
        assertThat(first.status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(first.lines.map { it.purchaseOrderItemId })
            .containsExactly(descending[0].id, descending[1].id).inOrder()
        val outboxBefore = countRows("sync_outbox")

        // Replay with an over-quantity payload: replay runs before qty
        // validation and before the submitted-status check.
        val replay = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(poLines[0].id, 999_999L)), key = "replay-key"),
            ),
        )
        assertThat(replay.duplicate).isTrue()
        assertThat(replay.receiptId).isEqualTo(first.receiptId)
        assertThat(replay.receiptNumber).isEqualTo(1)
        assertThat(replay.voucherId).isEqualTo(first.voucherId)
        assertThat(replay.voucherNo).isEqualTo("PO/1")
        assertThat(replay.totalAmountPaise).isEqualTo(first.totalAmountPaise)
        assertThat(replay.status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(replay.lines.map { it.purchaseOrderItemId }).containsExactlyElementsIn(sortedIds).inOrder()
        assertThat(countRows("purchase_order_receipts")).isEqualTo(1)
        assertThat(countRows("vouchers")).isEqualTo(1)
        assertThat(countRows("stock_movements")).isEqualTo(2)
        assertThat(countRows("sync_outbox")).isEqualTo(outboxBefore)
        assertThat(db.stockItemDao().getById("item-1")!!.currentStockMilli).isEqualTo(11_000L)

        // Same key, different PO -> conflict, nothing written for PO2.
        val other = createPo(
            repository, key = "create-key-2",
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(other.poId, listOf(recvLine(activeLines(other.poId).single().id, 1_000L)), key = "replay-key"),
            ),
            PurchaseFailure.IDEMPOTENCY_CONFLICT,
            "Idempotency key was already used for a different purchase order.",
        )
        assertThat(countRows("purchase_order_receipts")).isEqualTo(1)
        assertThat(db.purchaseOrderDao().getById(SEED_ID, other.poId)!!.status).isEqualTo("submitted")
    }

    @Test
    fun replayWithVoucherRowGoneCarriesNullVoucherNo(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val lineId = activeLines(created.poId).single().id
        val first = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(lineId, 1_000L)), key = "gone-key"),
            ),
        )
        // Hard-delete the voucher: receipt voucher_id SET NULLs (FK).
        db.voucherDao().deleteById(SEED_ID, first.voucherId)
        assertThat(db.purchaseOrderReceiptDao().getById(SEED_ID, first.receiptId)!!.voucherId).isNull()

        val replay = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(lineId, 1_000L)), key = "gone-key"),
            ),
        )
        assertThat(replay.duplicate).isTrue()
        assertThat(replay.voucherId).isEqualTo("")
        assertThat(replay.voucherNo).isNull()
        assertThat(replay.receiptId).isEqualTo(first.receiptId)
        assertThat(countRows("purchase_order_receipts")).isEqualTo(1)
    }

    @Test
    fun sameReceiptKeySucceedsUnderDifferentCompany(): Unit = runBlocking {
        seedCompanyAndCatalog()
        seedOtherCompanyCatalog()
        val repository = repository()
        val first = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val firstLineId = activeLines(first.poId).single().id
        assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(first.poId, listOf(recvLine(firstLineId, 1_000L)), key = "shared-key"),
            ),
        )

        val otherCreated = createPo(
            repository, companyId = OTHER_ID, supplierId = "supplier-other", key = "other-create-key",
            lines = listOf(lineInput(itemId = "item-other", qtyMilli = 1_000L, costPaise = 2_000L)),
        )
        val otherLineId = db.purchaseOrderItemDao()
            .listByPo(OTHER_ID, otherCreated.poId, activeOnly = true).single().id
        val otherReceived = assertReceived(
            repository.receivePurchaseOrder(
                OTHER_ID, Role.ADMIN,
                PurchaseOrderReceiveInput(otherCreated.poId, listOf(recvLine(otherLineId, 1_000L)), "shared-key", null),
            ),
        )
        assertThat(otherReceived.duplicate).isFalse()
        assertThat(otherReceived.receiptNumber).isEqualTo(1)
        assertThat(otherReceived.voucherNo).isEqualTo("PO/1")
        assertThat(countRows("purchase_order_receipts", "company_id = '$OTHER_ID'")).isEqualTo(1)
    }

    @Test
    fun aggregationFitsJointlySumsAndJointOverAndBadLinesWriteNothing(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 3_000L, costPaise = 1_000L)),
        )
        val lineId = activeLines(created.poId).single().id

        // Duplicate payload lines for one PO line aggregate into one.
        val aggregated = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(lineId, 1_000L), recvLine(lineId, 1_500L)), key = "agg-1"),
            ),
        )
        assertThat(aggregated.totalAmountPaise).isEqualTo(2_500L)
        assertThat(aggregated.lines).hasSize(1)
        assertThat(aggregated.lines.single().quantityMilli).isEqualTo(2_500L)
        val receiptLines = db.purchaseOrderReceiptItemDao().listByReceipt(SEED_ID, aggregated.receiptId)
        assertThat(receiptLines).hasSize(1)
        assertThat(receiptLines.single().quantityMilli).isEqualTo(2_500L)
        assertThat(movementsForItem("item-1").single().quantityDeltaMilli).isEqualTo(2_500L)
        assertThat(activeLines(created.poId).single().quantityReceivedMilli).isEqualTo(2_500L)

        val outboxBefore = countRows("sync_outbox")
        // Jointly over remaining (500 left; 300 + 300 > 500) -> OVER_RECEIVE.
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(lineId, 300L), recvLine(lineId, 300L)), key = "agg-2"),
            ),
            PurchaseFailure.OVER_RECEIVE,
            "Quantity cannot exceed the remaining amount for a purchase order line.",
        )
        // Zero qty, blank id, unknown id.
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(lineId, 0L)), key = "agg-3"),
            ),
            PurchaseFailure.VALIDATION, "Quantity must be greater than 0.",
        )
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine("", 100L)), key = "agg-4"),
            ),
            PurchaseFailure.VALIDATION, "Purchase order line is required.",
        )
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine("no-such-line", 100L)), key = "agg-5"),
            ),
            PurchaseFailure.LINE_NOT_FOUND, "Purchase order line not found.",
        )
        assertThat(countRows("purchase_order_receipts")).isEqualTo(1)
        assertThat(countRows("vouchers")).isEqualTo(1)
        assertThat(countRows("stock_movements")).isEqualTo(1)
        assertThat(countRows("sync_outbox")).isEqualTo(outboxBefore)
        assertThat(db.stockItemDao().getById("item-1")!!.currentStockMilli).isEqualTo(12_500L)
        assertThat(activeLines(created.poId).single().quantityReceivedMilli).isEqualTo(2_500L)
        assertThat(db.purchaseOrderDao().getById(SEED_ID, created.poId)!!.rowVersion).isEqualTo(2L)
    }

    @Test
    fun removedLineEmptyLinesAndTerminalStatesRejected(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(
                lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L),
                lineInput(itemId = "item-2", qtyMilli = 1_000L, costPaise = 1_000L),
            ),
        )
        val poLines = activeLines(created.poId)
        // Soft-remove the second line (edit-gate shape).
        val second = poLines[1]
        db.purchaseOrderItemDao().update(second.copy(removedAt = NOW, updatedAt = NOW, rowVersion = second.rowVersion + 1))

        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(second.id, 100L)), key = "rm-1"),
            ),
            PurchaseFailure.LINE_NOT_FOUND, "Purchase order line not found.",
        )
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, emptyList(), key = "rm-2"),
            ),
            PurchaseFailure.VALIDATION, "At least one receive line is required.",
        )
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput("no-such-po", listOf(recvLine(poLines[0].id, 100L)), key = "rm-3"),
            ),
            PurchaseFailure.NOT_FOUND, "Purchase order not found.",
        )
        assertThat(countRows("purchase_order_receipts")).isEqualTo(0)

        // Cancelled PO cannot be received.
        val cancelledPo = createPo(
            repository, key = "create-key-cancel",
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val cancelledLineId = activeLines(cancelledPo.poId).single().id
        repository.cancelPurchaseOrder(SEED_ID, Role.ADMIN, cancelledPo.poId)
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(cancelledPo.poId, listOf(recvLine(cancelledLineId, 100L)), key = "rm-4"),
            ),
            PurchaseFailure.INVALID_STATE, "Only a submitted purchase order can be received.",
        )

        // Fully received PO with a fresh key also rejects (replay is key-scoped).
        val done = createPo(
            repository, key = "create-key-done",
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val doneLineId = activeLines(done.poId).single().id
        assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(done.poId, listOf(recvLine(doneLineId, 1_000L)), key = "done-key"),
            ),
        )
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(done.poId, listOf(recvLine(doneLineId, 1L)), key = "done-key-2"),
            ),
            PurchaseFailure.INVALID_STATE, "Only a submitted purchase order can be received.",
        )
        // Empty-lines check precedes replay (web mig 00047 order).
        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(done.poId, emptyList(), key = "done-key"),
            ),
            PurchaseFailure.VALIDATION, "At least one receive line is required.",
        )
    }

    @Test
    fun corruptStatusFailsClosedForReceiveWritesNothing(): Unit = runBlocking {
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
        val outboxBefore = countRows("sync_outbox")
        assertThat(db.purchaseOrderDao().getById(SEED_ID, "po-bogus")!!.status).isEqualTo("bogus")

        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput("po-bogus", listOf(recvLine("po-bogus-line", 1_000L)), key = "bogus-recv-1"),
            ),
            PurchaseFailure.INVALID_STATE, "Only a submitted purchase order can be received.",
        )

        val stored = db.purchaseOrderDao().getById(SEED_ID, "po-bogus")!!
        assertThat(stored.status).isEqualTo("bogus")
        assertThat(stored.rowVersion).isEqualTo(1L)
        assertThat(stored.receivedAt).isNull()
        assertThat(countRows("purchase_order_receipts")).isEqualTo(0)
        assertThat(countRows("purchase_order_receipt_items")).isEqualTo(0)
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(countRows("stock_movements")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(outboxBefore)
        val line = db.purchaseOrderItemDao().getById(SEED_ID, "po-bogus-line")!!
        assertThat(line.quantityReceivedMilli).isEqualTo(0L)
        assertThat(line.rowVersion).isEqualTo(1L)
        assertThat(db.stockItemDao().getById("item-1")!!.currentStockMilli).isEqualTo(10_000L)
    }

    @Test
    fun tombstonedItemFailsItemNotFoundWithFullRollback(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val lineId = activeLines(created.poId).single().id
        // Tombstone the item after PO create (hard-missing for receive).
        val item = db.stockItemDao().getById("item-1")!!
        db.stockItemDao().update(item.copy(deletedAt = NOW))
        val outboxBefore = countRows("sync_outbox")

        assertFailure(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(lineId, 1_000L)), key = "tomb-1"),
            ),
            PurchaseFailure.ITEM_NOT_FOUND, "Purchase order item not found.",
        )
        // Validation-before-writes: no voucher/receipt/movement leaked.
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(countRows("purchase_order_receipts")).isEqualTo(0)
        assertThat(countRows("purchase_order_receipt_items")).isEqualTo(0)
        assertThat(countRows("stock_movements")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(outboxBefore)
        val storedLine = activeLines(created.poId).single()
        assertThat(storedLine.quantityReceivedMilli).isEqualTo(0L)
        assertThat(storedLine.rowVersion).isEqualTo(1L)
        assertThat(db.purchaseOrderDao().getById(SEED_ID, created.poId)!!.rowVersion).isEqualTo(1L)
    }

    @Test
    fun mixedTrackedUntrackedAndArchivedItems(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(
                lineInput(itemId = "item-3", qtyMilli = 1_000L, costPaise = 777L),
                lineInput(itemId = "item-4", qtyMilli = 2_000L, costPaise = 888L),
            ),
        )
        val poLines = activeLines(created.poId)
        val received = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(
                    created.poId,
                    listOf(recvLine(poLines[0].id, 1_000L), recvLine(poLines[1].id, 2_000L)),
                    key = "mix-1",
                ),
            ),
        )
        assertThat(received.status).isEqualTo(PurchaseOrderStatus.RECEIVED)

        // Untracked: cost overwritten, stock unchanged, no movement,
        // but the item is still bumped/UPSERTed once for the cost.
        val untracked = db.stockItemDao().getById("item-3")!!
        assertThat(untracked.currentStockMilli).isEqualTo(10_000L)
        assertThat(untracked.costPricePaise).isEqualTo(777L)
        assertThat(untracked.rowVersion).isEqualTo(2L)
        assertThat(movementsForItem("item-3")).isEmpty()

        // Archived tracked item still posts stock + movement (Dv6).
        val archived = db.stockItemDao().getById("item-4")!!
        assertThat(archived.status).isEqualTo("archived")
        assertThat(archived.currentStockMilli).isEqualTo(12_000L)
        assertThat(archived.costPricePaise).isEqualTo(888L)
        assertThat(movementsForItem("item-4")).hasSize(1)
        assertThat(movementsForItem("item-4").single().quantityDeltaMilli).isEqualTo(2_000L)
    }

    @Test
    fun nullItemLineReceivesWithoutStockOrMovement(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val trackedLineId = activeLines(created.poId).single().id
        db.purchaseOrderItemDao().insertAll(
            listOf(
                PurchaseOrderItemEntity(
                    id = "null-item-line", companyId = SEED_ID, purchaseOrderId = created.poId,
                    itemId = null, itemName = "Imported line", sku = null, modelNo = null,
                    quantityOrderedMilli = 500L, quantityReceivedMilli = 0L,
                    unitCostPaise = 100L, lineTotalPaise = 50L,
                    removedAt = null, createdAt = NOW, updatedAt = NOW, rowVersion = 1L, deletedAt = null,
                ),
            ),
        )
        val received = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(
                    created.poId,
                    listOf(recvLine(trackedLineId, 1_000L), recvLine("null-item-line", 500L)),
                    key = "null-1",
                ),
            ),
        )
        assertThat(received.status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(received.totalAmountPaise).isEqualTo(1_050L)
        assertThat(countRows("stock_movements")).isEqualTo(1)
        assertThat(db.purchaseOrderItemDao().getById(SEED_ID, "null-item-line")!!.quantityReceivedMilli)
            .isEqualTo(500L)
    }

    @Test
    fun duplicateItemLinesTwoMovementsStockSumCostLastWinsSingleItemUpsert(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(
                lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L),
                lineInput(itemId = "item-1", qtyMilli = 2_000L, costPaise = 2_000L),
            ),
        )
        val poLines = activeLines(created.poId)
        assertThat(poLines).hasSize(2)
        val outboxBefore = countRows("sync_outbox")

        assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(
                    created.poId,
                    listOf(recvLine(poLines[0].id, 1_000L), recvLine(poLines[1].id, 2_000L)),
                    key = "dup-1",
                ),
            ),
        )
        val movements = movementsForItem("item-1")
        assertThat(movements).hasSize(2)
        assertThat(movements.map { it.quantityDeltaMilli }).containsExactly(1_000L, 2_000L).inOrder()

        val item = db.stockItemDao().getById("item-1")!!
        assertThat(item.currentStockMilli).isEqualTo(13_000L)
        assertThat(item.costPricePaise).isEqualTo(2_000L)
        assertThat(item.rowVersion).isEqualTo(2L)

        val receiveRows = outboxInRowidOrder().drop(outboxBefore)
        val stockRows = receiveRows.filter { it.entityType == "stock_item" && it.entityId == "item-1" }
        assertThat(stockRows).hasSize(1)
        val stockPayload = JSONObject(stockRows.single().payloadJson)
        assertThat(stockPayload.getLong("currentStockMilli")).isEqualTo(13_000L)
        assertThat(stockPayload.getLong("costPricePaise")).isEqualTo(2_000L)
        assertThat(receiveRows.count { it.entityType == "stock_movement" }).isEqualTo(2)
    }

    @Test
    fun agreementVoucherTotalsEqualReceiptTotalsAcrossCompanies(): Unit = runBlocking {
        seedCompanyAndCatalog()
        seedOtherCompanyCatalog()
        val repository = repository()

        // PO1: two receipts (partial + completion).
        val po1 = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 2_000L, costPaise = 1_500L)),
        )
        val po1Line = activeLines(po1.poId).single().id
        assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(po1.poId, listOf(recvLine(po1Line, 1_000L)), key = "agree-1"),
            ),
        )
        assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(po1.poId, listOf(recvLine(po1Line, 1_000L)), key = "agree-2"),
            ),
        )
        // PO2: one partial receipt.
        val po2 = createPo(
            repository, key = "agree-create-2",
            lines = listOf(lineInput(itemId = "item-2", qtyMilli = 1_000L, costPaise = 2_500L)),
        )
        val po2Line = activeLines(po2.poId).single().id
        assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(po2.poId, listOf(recvLine(po2Line, 400L)), key = "agree-3"),
            ),
        )
        // Other company PO.
        val other = createPo(
            repository, companyId = OTHER_ID, supplierId = "supplier-other", key = "agree-create-other",
            lines = listOf(lineInput(itemId = "item-other", qtyMilli = 1_000L, costPaise = 3_000L)),
        )
        val otherLine = db.purchaseOrderItemDao()
            .listByPo(OTHER_ID, other.poId, activeOnly = true).single().id
        assertReceived(
            repository.receivePurchaseOrder(
                OTHER_ID, Role.ADMIN,
                PurchaseOrderReceiveInput(other.poId, listOf(recvLine(otherLine, 1_000L)), "agree-other", null),
            ),
        )

        // SEED: 1500 + 1500 + 1000 (0.4 x 2500p) = 4000.
        assertThat(sumPaise("vouchers", SEED_ID, "voucher_type = 'Purchase'")).isEqualTo(4_000L)
        assertThat(sumPaise("purchase_order_receipts", SEED_ID)).isEqualTo(4_000L)
        assertThat(sumPaise("vouchers", OTHER_ID, "voucher_type = 'Purchase'")).isEqualTo(3_000L)
        assertThat(sumPaise("purchase_order_receipts", OTHER_ID)).isEqualTo(3_000L)
        assertThat(sumPaise("vouchers", SEED_ID, "voucher_type = 'Purchase'"))
            .isEqualTo(sumPaise("purchase_order_receipts", SEED_ID))
    }

    @Test
    fun supplierDeleteBlockedAfterReceiveAllowedBeforeReceiveAndTombstonedStateUsed(): Unit = runBlocking {
        seedCompanyAndCatalog()
        seedParty(id = "supplier-2", companyId = SEED_ID, name = "Beta Traders", state = "Gujarat")
        val repository = repository()
        val partyRepository = partyRepository()

        // --- before any receive: submitted-only PO does not block ---
        val submittedOnly = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val deleteBefore = partyRepository.deleteSupplier(SEED_ID, Role.ADMIN, "supplier-1")
        assertThat(deleteBefore).isInstanceOf(PartyResult.Success::class.java)
        assertThat(db.partyDao().getByIdIncludingTombstoned("supplier-1")!!.deletedAt).isNotNull()

        // PO still receives afterwards; state reads the tombstoned row.
        val submittedLine = activeLines(submittedOnly.poId).single().id
        val receivedAfterDelete = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(submittedOnly.poId, listOf(recvLine(submittedLine, 1_000L)), key = "del-1"),
            ),
        )
        val voucher = db.voucherDao().getById(SEED_ID, receivedAfterDelete.voucherId)!!
        assertThat(voucher.stateName).isEqualTo("Maharashtra")
        assertThat(voucher.partyName).isEqualTo("Acme Supplies")
        assertThat(voucher.partyId).isEqualTo("supplier-1")

        // --- after a receive: HAS_HISTORY blocks ---
        val receivedPo = createPo(
            repository, supplierId = "supplier-2", key = "create-key-del-2",
            lines = listOf(lineInput(itemId = "item-2", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val receivedLine = activeLines(receivedPo.poId).single().id
        assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(receivedPo.poId, listOf(recvLine(receivedLine, 1_000L)), key = "del-2"),
            ),
        )
        val deleteAfter = partyRepository.deleteSupplier(SEED_ID, Role.ADMIN, "supplier-2")
        assertThat(deleteAfter).isInstanceOf(PartyResult.Failure::class.java)
        val failure = deleteAfter as PartyResult.Failure
        assertThat(failure.reason).isEqualTo(PartyFailure.HAS_HISTORY)
        assertThat(failure.message)
            .isEqualTo("This supplier has purchase history and cannot be deleted. Deactivate it instead.")
        assertThat(db.partyDao().getByIdIncludingTombstoned("supplier-2")!!.deletedAt).isNull()
    }

    @Test
    fun voucherStateFallsBackToCompanyStateWhenSupplierStateBlank(): Unit = runBlocking {
        seedCompanyAndCatalog()
        seedParty(id = "supplier-blank", companyId = SEED_ID, name = "NoState Co", state = "   ")
        val repository = repository()
        val created = createPo(
            repository, supplierId = "supplier-blank", key = "blank-create",
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val lineId = activeLines(created.poId).single().id
        val received = assertReceived(
            repository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(lineId, 1_000L)), key = "blank-1"),
            ),
        )
        assertThat(db.voucherDao().getById(SEED_ID, received.voucherId)!!.stateName)
            .isEqualTo("West Bengal")
    }

    @Test
    fun failingVoucherOutboxRollsBackEverything(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val lineId = activeLines(created.poId).single().id
        val outboxBefore = countRows("sync_outbox")

        val realOutbox = db.syncOutboxDao()
        val failingOnFirst = OutboxWriter({
            object : SyncOutboxDao by realOutbox {
                override suspend fun insertAll(rows: List<SyncOutboxEntity>) { rows.forEach { insert(it) } }

                override suspend fun insert(entry: SyncOutboxEntity) {
                    // First receive outbox record is the voucher (pinned order).
                    throw RuntimeException("outbox boom on voucher record")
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
        val failingRepository = repository(outboxWriter = failingOnFirst)

        val thrown = runCatching {
            failingRepository.receivePurchaseOrder(
                SEED_ID, Role.ADMIN,
                receiveInput(created.poId, listOf(recvLine(lineId, 1_000L)), key = "rollback-1"),
            )
        }
        assertThat(thrown.isFailure).isTrue()
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(countRows("purchase_order_receipts")).isEqualTo(0)
        assertThat(countRows("purchase_order_receipt_items")).isEqualTo(0)
        assertThat(countRows("stock_movements")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(outboxBefore)
        val item = db.stockItemDao().getById("item-1")!!
        assertThat(item.currentStockMilli).isEqualTo(10_000L)
        assertThat(item.costPricePaise).isEqualTo(111L)
        assertThat(item.rowVersion).isEqualTo(1L)
        assertThat(activeLines(created.poId).single().quantityReceivedMilli).isEqualTo(0L)
        assertThat(db.purchaseOrderDao().getById(SEED_ID, created.poId)!!.status).isEqualTo("submitted")
    }

    @Test
    fun permissionDeniedReceiveWritesNothingAndPrecedesEmptyCheck(): Unit = runBlocking {
        seedCompanyAndCatalog()
        val repository = repository()
        val created = createPo(
            repository,
            lines = listOf(lineInput(itemId = "item-1", qtyMilli = 1_000L, costPaise = 1_000L)),
        )
        val lineId = activeLines(created.poId).single().id
        val outboxBefore = countRows("sync_outbox")
        val denied = repository(permissionAllows = { _, _ -> false })

        assertFailure(
            denied.receivePurchaseOrder(
                SEED_ID, Role.INVENTOR,
                receiveInput(created.poId, listOf(recvLine(lineId, 1_000L)), key = "perm-1"),
            ),
            PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
        )
        assertFailure(
            denied.receivePurchaseOrder(
                SEED_ID, Role.INVENTOR,
                receiveInput(created.poId, emptyList(), key = "perm-2"),
            ),
            PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
        )
        assertThat(countRows("purchase_order_receipts")).isEqualTo(0)
        assertThat(countRows("vouchers")).isEqualTo(0)
        assertThat(countRows("stock_movements")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(outboxBefore)
        assertThat(db.stockItemDao().getById("item-1")!!.currentStockMilli).isEqualTo(10_000L)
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

    private fun partyRepository(): PartyRepository = PartyRepository(
        transactionRunner = TransactionRunner(dbProvider),
        partyDao = db.partyDao(),
        stockItemDao = db.stockItemDao(),
        invoiceDao = db.invoiceDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
        softDelete = SoftDelete(clock),
    )

    private fun assertFailure(result: PurchaseOrderResult, kind: PurchaseFailure, message: String) {
        assertThat(result).isInstanceOf(PurchaseOrderResult.Failure::class.java)
        val failure = result as PurchaseOrderResult.Failure
        assertThat(failure.kind).isEqualTo(kind)
        assertThat(failure.message).isEqualTo(message)
    }

    private fun assertReceived(result: PurchaseOrderResult): PurchaseOrderResult.Received {
        assertThat(result).isInstanceOf(PurchaseOrderResult.Received::class.java)
        return result as PurchaseOrderResult.Received
    }

    private suspend fun createPo(
        repository: PurchaseOrderRepository,
        companyId: String = SEED_ID,
        supplierId: String = "supplier-1",
        key: String? = "create-key-1",
        lines: List<PurchaseOrderLineInput>,
    ): PurchaseOrderResult.Created {
        val result = repository.createPurchaseOrder(
            companyId, Role.ADMIN,
            PurchaseOrderCreateInput(
                order = PurchaseOrderHeaderInput(
                    supplierId = supplierId, expectedDeliveryDateIso = "2026-02-01", notes = null,
                ),
                lines = lines,
                idempotencyKey = key,
            ),
        )
        assertThat(result).isInstanceOf(PurchaseOrderResult.Created::class.java)
        return result as PurchaseOrderResult.Created
    }

    private fun lineInput(
        itemId: String = "item-1",
        qtyMilli: Long = 1_000L,
        costPaise: Long = 1_000L,
    ): PurchaseOrderLineInput = PurchaseOrderLineInput(
        id = null, itemId = itemId, quantityOrderedMilli = qtyMilli, unitCostPaise = costPaise,
    )

    private fun recvLine(lineId: String, qtyMilli: Long) =
        PurchaseOrderReceiveLineInput(purchaseOrderItemId = lineId, quantityMilli = qtyMilli)

    private fun receiveInput(
        poId: String,
        lines: List<PurchaseOrderReceiveLineInput>,
        key: String,
        notes: String? = null,
    ): PurchaseOrderReceiveInput = PurchaseOrderReceiveInput(
        poId = poId, lines = lines, idempotencyKey = key, notes = notes,
    )

    private suspend fun activeLines(poId: String) =
        db.purchaseOrderItemDao().listByPo(SEED_ID, poId, activeOnly = true)

    private fun localToday(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate().toString()

    private data class MovementRow(
        val itemId: String,
        val movementType: String,
        val quantityDeltaMilli: Long,
        val referenceType: String?,
        val referenceId: String?,
        val referenceNo: String?,
        val notes: String?,
        val performedBy: String?,
    )

    private fun movementsForItem(itemId: String): List<MovementRow> {
        val rows = mutableListOf<MovementRow>()
        db.query(
            """
            SELECT item_id, movement_type, quantity_delta_milli, reference_type,
                   reference_id, reference_no, notes, performed_by
            FROM stock_movements
            WHERE company_id = ? AND item_id = ?
            ORDER BY rowid ASC
            """.trimIndent(),
            arrayOf(SEED_ID, itemId),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(
                    MovementRow(
                        itemId = cursor.getString(0),
                        movementType = cursor.getString(1),
                        quantityDeltaMilli = cursor.getLong(2),
                        referenceType = cursor.getString(3),
                        referenceId = cursor.getString(4),
                        referenceNo = cursor.getString(5),
                        notes = cursor.getString(6),
                        performedBy = cursor.getString(7),
                    ),
                )
            }
        }
        return rows
    }

    private fun assertMovement(
        movement: MovementRow,
        delta: Long,
        poId: String,
        poNumber: String,
        receiptNumber: Int,
    ) {
        assertThat(movement.movementType).isEqualTo("purchase")
        assertThat(movement.quantityDeltaMilli).isEqualTo(delta)
        assertThat(movement.referenceType).isEqualTo("purchase_order")
        assertThat(movement.referenceId).isEqualTo(poId)
        assertThat(movement.referenceNo).isEqualTo(poNumber)
        assertThat(movement.notes)
            .isEqualTo("Received on purchase order $poNumber receipt $receiptNumber")
        assertThat(movement.performedBy).isNull()
    }

    private data class OutboxRow(
        val entityType: String,
        val entityId: String,
        val opType: String,
        val payloadJson: String,
        val baseRowVersion: Long?,
    )

    private fun outboxInRowidOrder(): List<OutboxRow> {
        val rows = mutableListOf<OutboxRow>()
        db.query(
            """
            SELECT entity_type, entity_id, op_type, payload_json, base_row_version
            FROM sync_outbox ORDER BY rowid ASC
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(
                    OutboxRow(
                        entityType = cursor.getString(0),
                        entityId = cursor.getString(1),
                        opType = cursor.getString(2),
                        payloadJson = cursor.getString(3),
                        baseRowVersion = if (cursor.isNull(4)) null else cursor.getLong(4),
                    ),
                )
            }
        }
        return rows
    }

    private fun receiptLineEntity(
        id: String,
        poItemId: String,
        qtyMilli: Long,
        unitCostPaise: Long,
        lineTotalPaise: Long,
    ): com.shoppi.database.entity.PurchaseOrderReceiptItemEntity =
        com.shoppi.database.entity.PurchaseOrderReceiptItemEntity(
            id = id, companyId = SEED_ID, receiptId = "receipt-9",
            purchaseOrderItemId = poItemId, quantityMilli = qtyMilli,
            unitCostPaise = unitCostPaise, lineTotalPaise = lineTotalPaise,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )

    private suspend fun seedCompanyAndCatalog() {
        db.companyDao().insert(seedCompany(SEED_ID, state = "West Bengal"))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-" + SEED_ID, companyId = SEED_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        seedParty(id = "supplier-1", companyId = SEED_ID, name = "Acme Supplies", state = "Maharashtra")
        db.stockItemDao().insert(stockItem(id = "item-1", companyId = SEED_ID, categoryId = "cat-" + SEED_ID, name = "Widget", sku = "SKU-1", costPaise = 111L))
        db.stockItemDao().insert(stockItem(id = "item-2", companyId = SEED_ID, categoryId = "cat-" + SEED_ID, name = "Gadget", sku = "SKU-2", modelNo = "G-200", costPaise = 222L))
        db.stockItemDao().insert(stockItem(id = "item-3", companyId = SEED_ID, categoryId = "cat-" + SEED_ID, name = "Service-y", sku = "SKU-3", costPaise = 333L, tracked = false))
        db.stockItemDao().insert(stockItem(id = "item-4", companyId = SEED_ID, categoryId = "cat-" + SEED_ID, name = "Old Widget", sku = "SKU-4", costPaise = 444L, status = "archived"))
    }

    private suspend fun seedOtherCompanyCatalog() {
        db.companyDao().insert(seedCompany(OTHER_ID, state = "Karnataka"))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-" + OTHER_ID, companyId = OTHER_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        seedParty(id = "supplier-other", companyId = OTHER_ID, name = "Other Supplies", state = "Goa")
        db.stockItemDao().insert(
            stockItem(
                id = "item-other", companyId = OTHER_ID, categoryId = "cat-" + OTHER_ID,
                name = "Other Widget", sku = "SKU-OTHER", costPaise = 999L,
            ),
        )
    }

    private suspend fun seedParty(
        id: String,
        companyId: String,
        name: String,
        partyType: String = "supplier",
        state: String? = "Maharashtra",
        isActive: Boolean = true,
    ) {
        db.partyDao().insert(
            PartyEntity(
                id = id, companyId = companyId, name = name,
                nameKey = name.trim().lowercase(),
                partyType = partyType,
                parentGroup = if (partyType == "supplier") "Sundry Creditors" else "Sundry Debtors",
                balanceType = "Cr",
                phone = null, phoneNormalized = null, email = null, address = null, city = null,
                state = state, stateCode = "19", gstin = null,
                openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
                currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
                paymentTerms = null, minOrderQtyMilli = null, isActive = isActive, tallyGuid = null,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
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
        costPaise: Long = 111L,
        tracked: Boolean = true,
        status: String = "active",
    ): StockItemEntity = StockItemEntity(
        id = id, companyId = companyId, sku = sku, barcode = null, barcodeKey = null,
        name = name, brand = null, modelNo = modelNo, categoryId = categoryId,
        sourceName = name, hsnSac = "8528", gstRateBp = 0L, unit = "Nos",
        currentStockMilli = 10_000L, reorderPointMilli = 0L, costPricePaise = costPaise,
        sellingPricePaise = 10_000L, supplierId = null, status = status,
        isStockTracked = tracked, attributesJson = "{}", presetKey = null,
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun seedCompany(id: String, state: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Seed Traders",
        gstin = "19AAAAA0000A1Z5",
        phone = "9000000000",
        email = null,
        addressLine1 = "1 MG Road",
        addressLine2 = null,
        city = "Kolkata",
        state = state,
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

    private fun countRows(table: String, whereClause: String? = null): Int {
        val sql = if (whereClause == null) {
            "SELECT COUNT(*) FROM " + table
        } else {
            "SELECT COUNT(*) FROM " + table + " WHERE " + whereClause
        }
        db.query(sql, null).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            return cursor.getInt(0)
        }
    }

    private fun sumPaise(table: String, companyId: String, extraWhere: String? = null): Long {
        val sql = "SELECT COALESCE(SUM(total_amount_paise), 0) FROM " + table +
            " WHERE company_id = ? AND deleted_at IS NULL" +
            (if (extraWhere == null) "" else " AND " + extraWhere)
        db.query(sql, arrayOf(companyId)).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            return cursor.getLong(0)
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
