package com.shoppi.data.cloud.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.SyncChange
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** M23 Task 7: snapshot repair with real Room + [FakeSyncGateway] (fake only). */
@RunWith(AndroidJUnit4::class)
class SnapshotRepairRoomTest {
    private lateinit var db: ShoppiDatabase
    private val now = 1_800_000_000_000L
    private val link = "c1"

    private class RoomReader(private val db: ShoppiDatabase) : MasterEntityReader {
        override suspend fun company(id: String) = db.companyDao().getById(id)
        override suspend fun category(id: String) = db.categoryDao().getById(id)
        override suspend fun party(id: String) = db.partyDao().getById(id)
        override suspend fun stockItem(id: String) = db.stockItemDao().getById(id)
        override suspend fun companyPreset(c: String, key: String) = db.companyPresetDao().getByKey(c, key)
        override suspend fun customPreset(id: String) = db.companyCustomPresetDao().getById(id)
        override suspend fun user(id: String) = db.localUserDao().getById(id)
    }

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, ShoppiDatabase::class.java).allowMainThreadQueries().build()
        runBlocking {
            db.syncStateDao().put(SyncStateEntity("cloud_session", "s", 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_id", link, 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_status", "active", 1L))
            db.companyDao().insert(company())
        }
    }

    @After fun tearDown() { db.close() }

    private fun engine(gw: FakeSyncGateway) = SyncEngine(
        db.syncOutboxDao(), db.syncStateDao(), gw, RoomReader(db), { true },
        object : Clock { override fun nowMillis() = now },
        mergeWriter = RoomMergeWriter(db, link),
        financialReader = ProductionFinancialEntityReader(db) { link },
        financialWriter = ProductionFinancialEntityWriter(db) { link },
        hasLocalBusinessRows = { false },
    )

    private fun companyJson() = json("""{"id":"$link","name":"Test Co","invoice_prefix":"INV"}""")
    private fun categoryJson(id: String, name: String) = json(
        """{"id":"$id","company_id":"$link","name":"$name","slug":"$name"}"""
    )
    private fun partyJson(id: String, name: String) = json(
        """{"id":"$id","company_id":"$link","name":"$name","party_type":"customer","row_version":2}"""
    )
    private fun itemJson(id: String, categoryId: String) = json(
        """{"id":"$id","company_id":"$link","sku":"$id","name":"Widget","category_id":"$categoryId","current_stock":"5.000"}"""
    )

    private fun localParty(id: String, created: Long = 1L) = PartyEntity(
        id = id, companyId = link, name = id, nameKey = id, partyType = "customer",
        parentGroup = "", balanceType = "Dr", phone = null, phoneNormalized = null, email = null,
        address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = created, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun localCategory(id: String) = CategoryEntity(
        id = id, companyId = link, name = id, slug = id, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )
    private fun localItem(id: String, categoryId: String) = StockItemEntity(
        id = id, companyId = link, sku = id, barcode = null, barcodeKey = null, name = "Widget",
        brand = null, modelNo = null, categoryId = categoryId, sourceName = "manual", hsnSac = null,
        gstRateBp = 1800L, unit = "Nos", currentStockMilli = 1000L, reorderPointMilli = 1000L,
        costPricePaise = 100L, sellingPricePaise = 200L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
        needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L,
        deletedAt = null,
    )

    private fun configureDownload(
        gw: FakeSyncGateway,
        parties: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        categories: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        items: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        profiles: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        partyCount: Int = parties.size,
        vouchers: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        allocations: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        invoices: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        invoiceItems: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        invoiceSerials: List<kotlinx.serialization.json.JsonObject> = emptyList(),
        movements: List<kotlinx.serialization.json.JsonObject> = emptyList(),
    ) {
        gw.companyRow = companyJson()
        val pages = mapOf(
            "parties" to parties, "categories" to categories, "stock_items" to items,
            "user_profiles" to profiles, "vouchers" to vouchers,
            "receipt_allocations" to allocations, "invoices" to invoices,
            "invoice_items" to invoiceItems, "invoice_item_serial_numbers" to invoiceSerials,
            "stock_movements" to movements,
        )
        gw.pageFor = { table, from -> if (from == 0) pages[table].orEmpty() else emptyList() }
        gw.countFor = { table ->
            when (table) {
                "parties" -> partyCount
                "stock_items" -> items.size
                "vouchers" -> vouchers.size
                "invoices" -> invoices.size
                "stock_movements" -> movements.size
                else -> 0
            }
        }
    }


    private fun localUser(id: String, cloudId: String?, failed: Int, locked: Long?) = LocalUserEntity(
        id = id, companyId = link, username = id, email = "$id@t.local", displayName = id,
        role = "inventor", passwordHash = "h", passwordSalt = "s", passwordParams = "p",
        isActive = true, failedAttempts = failed, lockedUntil = locked, lastLoginAt = 888L,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null, cloudUserId = cloudId,
    )
    private fun localReceipt(id: String) = ReceiptEntity(
        id = id, companyId = link, receiptNo = "RCPT-$id", receiptDate = "2026-01-01",
        partyId = "p1", partyName = "Acme", partyPhone = null, amountPaise = 100L,
        paymentMode = "Cash", note = null, idempotencyKey = id, createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null, voucherId = id,
    )
    private fun company() = CompanyEntity(
        id = link, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = link, createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    @Test fun truncatedSnapshotCausesZeroDeletions() = runBlocking {
        db.partyDao().insert(localParty("p-old"))
        val gw = FakeSyncGateway()
        // Count says 2 parties but only 1 page row arrives -> truncated.
        configureDownload(gw, parties = listOf(partyJson("p1", "Acme")), partyCount = 2)
        gw.maxSeq = 77L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.repairPerformed).isFalse()
        assertThat(db.partyDao().getById("p-old")).isNotNull() // no deletion on incomplete
        assertThat(db.partyDao().getById("p1")).isNull() // no insert either
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)).isNull()
        assertThat(result.cursorSeq).isEqualTo(0L)
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value).isEqualTo("REPAIR_INCOMPLETE")
    }

    @Test fun completeSnapshotDeletesAbsentEntityAndStampsState() = runBlocking {
        db.partyDao().insert(localParty("p-old"))
        val gw = FakeSyncGateway()
        configureDownload(gw, parties = listOf(partyJson("p1", "Acme")))
        gw.maxSeq = 77L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertWithMessage("lastResult=" + db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value +
            " lastError=" + db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_ERROR)?.value)
            .that(result.repairPerformed).isTrue()
        assertThat(db.partyDao().getById("p-old")).isNull()
        assertThat(db.partyDao().getById("p1")).isNotNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("77")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNotNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_SNAPSHOT_COUNTS)).isNotNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value).isEqualTo("OK")
    }

    @Test fun categoryDeleteAfterItemUpdateIsFkSafe() = runBlocking {
        db.categoryDao().insert(localCategory("cat1"))
        db.stockItemDao().insert(localItem("i1", "cat1"))
        val gw = FakeSyncGateway()
        configureDownload(
            gw,
            categories = listOf(categoryJson("cat2", "General")),
            items = listOf(itemJson("i1", "cat2")),
        )
        gw.maxSeq = 9L

        engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(db.categoryDao().getById("cat1")).isNull()
        assertThat(db.categoryDao().getById("cat2")).isNotNull()
        assertThat(db.stockItemDao().getById("i1")?.categoryId).isEqualTo("cat2")
    }

    @Test fun suspendedPullRunsWhilePushPaused() = runBlocking {
        runBlocking {
            db.syncStateDao().put(SyncStateEntity("cloud_company_status", "suspended", 1L))
            db.syncStateDao().put(SyncStateEntity(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT, (now - 1000L).toString(), 1L))
            db.syncOutboxDao().insert(SyncOutboxEntity(
                opId = UUID.randomUUID().toString(), entityType = "category", entityId = "cat1",
                opType = "UPSERT", payloadJson = "{}", baseRowVersion = null, createdAt = 1L,
                status = "PENDING", error = null, companyId = link,
            ))
        }
        val gw = FakeSyncGateway()
        gw.changeLog = listOf(SyncChange(5L, "parties", "p1", "INSERT"))
        gw.rowsFor = { table, _ -> if (table == "parties") listOf(partyJson("p1", "Acme")) else emptyList() }

        val result = engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(result.push.pausedSuspended).isTrue()
        assertThat(result.push.acked).isEqualTo(0)
        assertThat(gw.calls.none { it.method == "upsertMaster" }).isTrue()
        assertThat(db.partyDao().getById("p1")).isNotNull() // pull still ran
        assertThat(db.syncOutboxDao().due(now, 10).single().status).isEqualTo("PENDING")
    }
    @Test fun repairNeverDeletesUsersAndPreservesLockout() = runBlocking {
        val imported = localUser("u-imp", "cloud-u1", failed = 7, locked = 999L)
        val localOnly = localUser("u-local", null, failed = 3, locked = 555L)
        db.localUserDao().insert(imported)
        db.localUserDao().insert(localOnly)
        val gw = FakeSyncGateway()
        configureDownload(
            gw,
            profiles = listOf(json(
                """{"id":"cloud-u1","company_id":"$link","username":"admin","role":"manager","row_version":3}"""
            )),
        )
        gw.maxSeq = 12L

        engine(gw).runSyncPass(SyncTrigger.MANUAL)

        // F1: snapshot absence must never wipe users (imported or local-only).
        assertThat(db.localUserDao().getById("u-imp")).isNotNull()
        assertThat(db.localUserDao().getById("u-local")).isNotNull()
        val updated = db.localUserDao().getById("u-imp")!!
        assertThat(updated.role).isEqualTo("manager")
        assertThat(updated.failedAttempts).isEqualTo(7) // auth lockout preserved
        assertThat(updated.lockedUntil).isEqualTo(999L)
        assertThat(db.localUserDao().getById("u-local")!!.failedAttempts).isEqualTo(3)
    }

    @Test fun malformedSnapshotRowAbortsRepairWithNoWrites() = runBlocking {
        db.partyDao().insert(localParty("p-old"))
        val gw = FakeSyncGateway()
        // Array cannot decode to CloudPartyDto -> decode failure (F3).
        configureDownload(gw, parties = listOf(json("""{"id":{"bad":1},"party_type":"customer"}""")))
        gw.maxSeq = 77L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.repairPerformed).isFalse()
        assertThat(db.partyDao().getById("p-old")).isNotNull() // no absence-delete
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNull()
        assertThat(result.cursorSeq).isEqualTo(0L) // stored cursor, not repair's 0 head
    }

    @Test fun pullStartGuardsRowsCreatedAfterRepairStart() = runBlocking {
        db.partyDao().insert(localParty("p-old", created = 1L))
        db.partyDao().insert(localParty("p-late", created = now + 5_000L))
        val gw = FakeSyncGateway()
        configureDownload(gw, parties = listOf(partyJson("p-new", "New")))
        gw.maxSeq = 12L

        engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(db.partyDao().getById("p-old")).isNull() // pre-existing -> deleted
        assertThat(db.partyDao().getById("p-late")).isNotNull() // created after pull start -> survives
    }

    private suspend fun pendingOp(type: String, id: String) {
        db.syncOutboxDao().insert(SyncOutboxEntity(
            opId = UUID.randomUUID().toString(), entityType = type, entityId = id,
            opType = "UPSERT", payloadJson = "{}", baseRowVersion = null, createdAt = 1L,
            status = "PENDING", error = null, companyId = link,
        ))
    }
    private fun pausedStatus() {
        runBlocking {
            db.syncStateDao().put(SyncStateEntity("cloud_company_status", "suspended", 1L))
        }
    }
    private fun localMovement(id: String) = StockMovementEntity(
        id = id, companyId = link, itemId = null, movementType = "adjustment",
        quantityDeltaMilli = 5000L, referenceType = "manual", referenceId = null,
        referenceNo = null, notes = "Manual adjustment", performedBy = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun localPo(id: String) = PurchaseOrderEntity(
        id = id, companyId = link, poNumber = "PO/$id", idempotencyKey = null,
        supplierId = "s1", supplierName = "Supplier", status = "submitted",
        expectedDeliveryDate = null, notes = null, totalCostPaise = 5000L,
        receivedAt = null, cancelledAt = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )
    private fun localPoItem(id: String, poId: String) = PurchaseOrderItemEntity(
        id = id, companyId = link, purchaseOrderId = poId, itemId = null,
        itemName = "Widget", sku = null, modelNo = null, quantityOrderedMilli = 5000L,
        quantityReceivedMilli = 0L, unitCostPaise = 100L, lineTotalPaise = 5000L,
        removedAt = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun localInvoice(id: String) = InvoiceEntity(
        id = id, companyId = link, invoiceNo = "INV/$id", invoiceDate = "2026-01-01",
        buyerName = "Acme", buyerNameKey = "acme", buyerContact = null, buyerAddress = null,
        buyerGstin = null, buyerState = null, buyerStateCode = null, placeOfSupply = null,
        placeOfSupplyCode = null, paymentTerms = "Cash / UPI", taxableSubtotalPaise = 10000L,
        cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L,
        grandTotalPaise = 10000L, roundOffPaise = 0L, amountPaidPaise = 0L, partyId = null,
        sellerName = "Test Co", sellerGstin = null, sellerAddressLine1 = null,
        sellerAddressLine2 = null, sellerCity = null, sellerState = null,
        sellerStateCode = null, sellerPincode = null, sellerPhone = null,
        sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
        sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
        voucherId = null, idempotencyKey = "idem-$id", payloadFingerprint = "fp-$id",
        source = "app", createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun localInvoiceLine(id: String, invoiceId: String) = InvoiceLineEntity(
        id = id, companyId = link, invoiceId = invoiceId, itemId = null, position = 1,
        description = "Widget", modelNo = null, hsnSac = null, quantityMilli = 1000L,
        unit = "Nos", rateInclusivePaise = 10000L, gstRatePercent = 0, discountBps = 0,
        taxableAmountPaise = 10000L, cgstAmountPaise = 0L, sgstAmountPaise = 0L,
        igstAmountPaise = 0L, lineTotalPaise = 10000L, serialNo = "", isStockTracked = false,
        serviceNote = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    @Test fun pendingStockMovementOpSurvivesSnapshotAbsenceDelete() = runBlocking {
        db.stockMovementDao().insert(localMovement("m1"))
        pendingOp("stock_movement", "m1")
        pausedStatus()
        val gw = FakeSyncGateway()
        configureDownload(gw)
        gw.maxSeq = 12L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        // Wave #5: deferred rows hold the cursor and do not stamp verified_at.
        assertThat(result.repairPerformed).isFalse()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value)
            .isEqualTo("REPAIR_INCOMPLETE")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNull()
        assertThat(db.stockMovementDao().getById("m1")).isNotNull()
    }

    @Test fun pendingPurchaseOrderItemOpSurvivesSnapshotAbsenceDelete() = runBlocking {
        db.purchaseOrderDao().insert(localPo("po1"))
        db.purchaseOrderItemDao().insertAll(listOf(localPoItem("poi1", "po1")))
        pendingOp("purchase_order", "po1")
        pendingOp("purchase_order_item", "poi1")
        pausedStatus()
        val gw = FakeSyncGateway()
        configureDownload(gw)
        gw.maxSeq = 12L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.repairPerformed).isFalse()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value)
            .isEqualTo("REPAIR_INCOMPLETE")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNull()
        assertThat(db.purchaseOrderDao().getById(link, "po1")).isNotNull()
        assertThat(db.purchaseOrderItemDao().getById(link, "poi1")).isNotNull()
    }

    @Test fun pendingInvoiceOpBlocksInvoiceLineAbsenceDelete() = runBlocking {
        db.invoiceDao().insert(localInvoice("inv1"))
        db.invoiceLineDao().insertAll(listOf(localInvoiceLine("line1", "inv1")))
        pendingOp("invoice", "inv1")
        pausedStatus()
        val gw = FakeSyncGateway()
        configureDownload(gw)
        gw.maxSeq = 12L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.repairPerformed).isFalse()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value)
            .isEqualTo("REPAIR_INCOMPLETE")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNull()
        assertThat(db.invoiceDao().getById(link, "inv1")).isNotNull()
        assertThat(db.invoiceLineDao().listForInvoice(link, "inv1").map { it.id }).contains("line1")
    }

    @Test fun pendingReceiptOpBlocksAllocationAbsenceDelete(): Unit = runBlocking {
        db.partyDao().insert(localParty("p1"))
        db.receiptDao().insert(localReceipt("r-local"))
        db.receiptAllocationDao().insertAll(listOf(
            ReceiptAllocationEntity(
                id = "alloc1", companyId = link, receiptId = "r-local", invoiceId = null,
                allocationType = "opening", invoiceNo = null, amountPaise = 100L,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        ))
        pendingOp("receipt", "r-local")
        pausedStatus()
        val gw = FakeSyncGateway()
        // Keep the party present in the snapshot so repair completes instead
        // of tripping the receipts→party RESTRICT FK on party absence-delete.
        configureDownload(gw, parties = listOf(partyJson("p1", "p1")))
        gw.maxSeq = 12L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.repairPerformed).isFalse()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value)
            .isEqualTo("REPAIR_INCOMPLETE")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNull()
        assertThat(db.receiptAllocationDao().listForReceipt(link, "r-local").map { it.id })
            .containsExactly("alloc1")
    }

    @Test fun appReceiptVoucherAbsentInSnapshotRemovesDerivedReceipt() = runBlocking {
        db.partyDao().insert(localParty("p1"))
        db.receiptDao().insert(localReceipt("r-local"))
        val gw = FakeSyncGateway()
        configureDownload(gw)
        gw.maxSeq = 12L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.repairPerformed).isTrue()
        assertThat(db.receiptDao().getById(link, "r-local")).isNull()
    }

    @Test fun snapshotRepairSynthesizesAppReceiptAllocationAndUsesPreDownloadHead() = runBlocking {
        val gw = FakeSyncGateway()
        configureDownload(
            gw,
            parties = listOf(partyJson("p1", "Acme")),
            vouchers = listOf(json(
                """{"id":"v1","company_id":"$link","voucher_number":"RCPT/S1","voucher_type":"Receipt","voucher_date":"2026-01-02","party_id":"p1","party_name":"Acme","total_amount":"50.00","idempotency_key":"idem-s1","raw_payload":{"source":"app","payment_mode":"UPI","note":"snap"},"created_at":"2026-01-02T00:00:00Z","updated_at":"2026-01-02T00:00:00Z","source":"app"}""",
            )),
            allocations = listOf(json(
                """{"id":"a1","company_id":"$link","receipt_voucher_id":"v1","invoice_id":null,"allocation_type":"opening","amount":"50.00","created_at":"2026-01-02T00:00:00Z","updated_at":"2026-01-02T00:00:00Z"}""",
            )),
        )
        gw.maxSeq = 25L
        val basePage = gw.pageFor
        // Head moves mid-download; repair must use the pre-download captured head (25).
        gw.pageFor = { table, from ->
            if (table == "vouchers" && from == 0) gw.maxSeq = 99L
            basePage(table, from)
        }

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.repairPerformed).isTrue()
        assertThat(result.cursorSeq).isEqualTo(25L)
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("25")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNotNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_SNAPSHOT_COUNTS)?.value)
            .isEqualTo("0:1:0:1:0:0")
        val receipt = db.receiptDao().getById(link, "v1")!!
        assertThat(receipt.receiptNo).isEqualTo("RCPT/S1")
        assertThat(receipt.partyName).isEqualTo("Acme")
        assertThat(receipt.amountPaise).isEqualTo(5_000L)
        assertThat(receipt.paymentMode).isEqualTo("UPI")
        assertThat(receipt.note).isEqualTo("snap")
        val allocation = db.receiptAllocationDao().listForReceipt(link, "v1").single()
        assertThat(allocation.id).isEqualTo("a1")
        assertThat(allocation.receiptId).isEqualTo("v1")
        assertThat(db.voucherDao().getById(link, "v1")!!.paymentMode).isEqualTo("UPI")
    }

    @Test fun repairWithDeferredRowDoesNotStampVerifiedOrAdvanceCursor() = runBlocking {
        db.partyDao().insert(localParty("p1"))
        pendingOp("party", "p1")
        db.syncStateDao().put(SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, "10", 1L))
        val gw = FakeSyncGateway()
        configureDownload(gw, parties = listOf(partyJson("p1", "Updated")))
        gw.maxSeq = 40L

        val result = engine(gw).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.repairPerformed).isFalse()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_CURSOR_SEQ)?.value).isEqualTo("10")
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT)).isNull()
        assertThat(db.syncStateDao().getByKey(SyncStateKeys.SYNC_LAST_RESULT)?.value)
            .isEqualTo("REPAIR_INCOMPLETE")
        // Deferred party row was not overwritten.
        assertThat(db.partyDao().getById("p1")?.name).isEqualTo("p1")
    }
}
