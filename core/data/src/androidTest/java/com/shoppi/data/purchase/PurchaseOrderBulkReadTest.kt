package com.shoppi.data.purchase

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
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
import com.shoppi.model.purchase.PurchaseOrderStatus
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
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * M19 Task 5: PurchaseOrderRepository.allOrdersWithReceipts bulk
 * read. Harness mirrors PurchaseOrderReadTest (encrypted DB
 * provider, fake clock, real outbox writer). Pins: receipts
 * populated for submitted-partial and received POs (never the
 * receipt-less list shape), active lines only, newest-first order,
 * tombstone/other-company exclusion, and bulk entries identical
 * to orderDetail assembly.
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrderBulkReadTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_po_bulk_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_po_bulk_test_" + suffix + ".db"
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
    fun allOrdersWithReceiptsReturnsReceiptsForSubmittedPartialAndReceivedNewestFirst(): Unit = runBlocking {
        seedCompanies()
        db.voucherDao().insert(voucher(id = "voucher-1", voucherNumber = "PO/2-R1"))
        db.voucherDao().insert(voucher(id = "voucher-2", voucherNumber = "PO/1-R1"))

        for (po in listOf(
            purchaseOrder(
                id = "po-rec", poNumber = "PO/1", status = "received",
                totalCostPaise = 2_000L, receivedAt = at("2026-01-22T09:00"),
                createdAt = at("2026-01-15T09:00"),
            ),
            purchaseOrder(
                id = "po-sub-partial", poNumber = "PO/2", status = "submitted",
                totalCostPaise = 1_500L, createdAt = at("2026-01-12T09:00"),
            ),
            purchaseOrder(
                id = "po-legacy-rec", poNumber = "PO/3", status = "received",
                totalCostPaise = 3_000L, receivedAt = at("2026-01-09T09:00"),
                createdAt = at("2026-01-08T09:00"),
            ),
            purchaseOrder(
                id = "po-cancelled", poNumber = "PO/4", status = "cancelled",
                totalCostPaise = 900L, cancelledAt = at("2026-01-06T09:00"),
                createdAt = at("2026-01-05T09:00"),
            ),
            purchaseOrder(
                id = "po-tomb", poNumber = "PO/9", createdAt = at("2026-01-20T09:00"),
                deletedAt = 99L,
            ),
            purchaseOrder(
                id = "po-other", companyId = OTHER_ID, poNumber = "PO/8",
                createdAt = at("2026-01-21T09:00"),
            ),
        )) {
            db.purchaseOrderDao().insert(po)
        }

        db.purchaseOrderItemDao().insertAll(
            listOf(
                poItem(id = "rec-active", purchaseOrderId = "po-rec", itemName = "Widget Active"),
                poItem(id = "rec-removed", purchaseOrderId = "po-rec", removedAt = 3L),
                poItem(id = "sub-active", purchaseOrderId = "po-sub-partial"),
            ),
        )
        db.purchaseOrderReceiptDao().insert(
            poReceipt(
                id = "receipt-rec", purchaseOrderId = "po-rec", receiptNumber = 1,
                voucherId = "voucher-1", totalAmountPaise = 2_000L,
                createdAt = at("2026-01-22T09:00"),
            ),
        )
        db.purchaseOrderReceiptDao().insert(
            poReceipt(
                id = "receipt-sub", purchaseOrderId = "po-sub-partial", receiptNumber = 1,
                voucherId = "voucher-2", totalAmountPaise = 1_500L,
                createdAt = at("2026-01-13T09:00"),
            ),
        )
        db.purchaseOrderReceiptItemDao().insertAll(
            listOf(
                poReceiptItem(
                    id = "rline-rec", receiptId = "receipt-rec", purchaseOrderItemId = "rec-active",
                    quantityMilli = 20_000L, unitCostPaise = 100L, lineTotalPaise = 2_000L,
                ),
                poReceiptItem(
                    id = "rline-sub", receiptId = "receipt-sub", purchaseOrderItemId = "sub-active",
                    quantityMilli = 15_000L, unitCostPaise = 100L, lineTotalPaise = 1_500L,
                ),
            ),
        )

        val repository = repository()
        val orders = repository.allOrdersWithReceipts(SEED_ID)

        // Newest first (created_at DESC); tombstone and other-company excluded.
        assertThat(orders.map { it.id })
            .containsExactly("po-rec", "po-sub-partial", "po-legacy-rec", "po-cancelled")
            .inOrder()

        val received = orders[0]
        assertThat(received.status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(received.items.map { it.id }).containsExactly("rec-active")
        assertThat(received.receipts).hasSize(1)
        assertThat(received.receipts.single().id).isEqualTo("receipt-rec")
        assertThat(received.receipts.single().voucherNo).isEqualTo("PO/2-R1")
        assertThat(received.receipts.single().totalAmountPaise).isEqualTo(2_000L)
        assertThat(received.receipts.single().lines.map { it.id }).containsExactly("rline-rec")
        assertThat(received.receipts.single().lines.single().quantityMilli).isEqualTo(20_000L)

        val submittedPartial = orders[1]
        assertThat(submittedPartial.status).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(submittedPartial.items.map { it.id }).containsExactly("sub-active")
        assertThat(submittedPartial.receipts).hasSize(1)
        assertThat(submittedPartial.receipts.single().totalAmountPaise).isEqualTo(1_500L)
        assertThat(submittedPartial.receipts.single().lines.single().lineTotalPaise).isEqualTo(1_500L)

        // Legacy received PO without receipts and cancelled PO keep empty receipts.
        assertThat(orders[2].status).isEqualTo(PurchaseOrderStatus.RECEIVED)
        assertThat(orders[2].receipts).isEmpty()
        assertThat(orders[3].status).isEqualTo(PurchaseOrderStatus.CANCELLED)
        assertThat(orders[3].receipts).isEmpty()

        // Bulk assembly is exactly the detail assembly.
        assertThat(received).isEqualTo(repository.orderDetail(SEED_ID, "po-rec"))
        assertThat(submittedPartial).isEqualTo(repository.orderDetail(SEED_ID, "po-sub-partial"))
        assertThat(orders[2]).isEqualTo(repository.orderDetail(SEED_ID, "po-legacy-rec"))
    }

    @Test
    fun allOrdersWithReceiptsEmptyCompanyReturnsEmpty(): Unit = runBlocking {
        seedCompanies()

        assertThat(repository().allOrdersWithReceipts(OTHER_ID)).isEmpty()
        assertThat(repository().allOrdersWithReceipts(SEED_ID)).isEmpty()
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

    private suspend fun seedCompanies() {
        db.companyDao().insert(company(id = SEED_ID))
        db.companyDao().insert(company(id = OTHER_ID))
    }

    private fun at(dateTime: String): Long =
        LocalDateTime.parse(dateTime).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun purchaseOrder(
        id: String,
        companyId: String = SEED_ID,
        poNumber: String = "PO/1",
        supplierId: String = "supplier-1",
        supplierName: String = "Acme Supplies",
        status: String = "submitted",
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
        expectedDeliveryDate = null,
        notes = null,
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
        itemName: String = "Widget",
        removedAt: Long? = null,
    ): PurchaseOrderItemEntity = PurchaseOrderItemEntity(
        id = id,
        companyId = SEED_ID,
        purchaseOrderId = purchaseOrderId,
        itemId = "item-1",
        itemName = itemName,
        sku = "SKU-1",
        modelNo = null,
        quantityOrderedMilli = 20_000L,
        quantityReceivedMilli = 0L,
        unitCostPaise = 100L,
        lineTotalPaise = 2_000L,
        removedAt = removedAt,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun poReceipt(
        id: String,
        purchaseOrderId: String,
        receiptNumber: Int = 1,
        voucherId: String? = null,
        totalAmountPaise: Long = 1_000L,
        createdAt: Long = 1L,
    ): PurchaseOrderReceiptEntity = PurchaseOrderReceiptEntity(
        id = id,
        companyId = SEED_ID,
        purchaseOrderId = purchaseOrderId,
        receiptNumber = receiptNumber,
        voucherId = voucherId,
        idempotencyKey = "idem-" + id,
        totalAmountPaise = totalAmountPaise,
        notes = null,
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
