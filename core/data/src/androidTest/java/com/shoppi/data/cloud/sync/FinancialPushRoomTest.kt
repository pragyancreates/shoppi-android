package com.shoppi.data.cloud.sync

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.voucher.VoucherIds
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import com.shoppi.database.entity.VoucherEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** M23 Task 6: real-Room financial push with the strict [FakeSyncGateway]. */
@RunWith(AndroidJUnit4::class)
class FinancialPushRoomTest {
    private lateinit var db: ShoppiDatabase
    private val now = 1_800_000_000_000L
    private val link = "cloud-company-1"

    private class RoomReader(
        private val db: ShoppiDatabase,
        private val companyId: String = "cloud-company-1",
    ) : MasterEntityReader, FinancialEntityReader {
        override suspend fun company(id: String) = db.companyDao().getById(id)
        override suspend fun category(id: String) = db.categoryDao().getById(id)
        override suspend fun party(id: String) = db.partyDao().getById(id)
        override suspend fun stockItem(id: String) = db.stockItemDao().getById(id)
        override suspend fun companyPreset(companyId: String, presetKey: String) =
            db.companyPresetDao().getByKey(companyId, presetKey)
        override suspend fun customPreset(id: String) = db.companyCustomPresetDao().getById(id)
        override suspend fun user(id: String) = db.localUserDao().getById(id)
        override suspend fun invoice(id: String) = db.invoiceDao().getById(companyId, id)
        override suspend fun invoiceLines(invoiceId: String) = db.invoiceLineDao().listForInvoice(companyId, invoiceId)
        override suspend fun invoiceSerials(invoiceId: String) = db.invoiceSerialDao().listForInvoice(companyId, invoiceId)
        override suspend fun receipt(id: String) = db.receiptDao().getById(companyId, id)
        override suspend fun allocationsForReceipt(receiptId: String) = db.receiptAllocationDao().listForReceipt(companyId, receiptId)
        override suspend fun purchaseOrder(id: String) = db.purchaseOrderDao().getById(companyId, id)
        override suspend fun poItems(poId: String) = db.purchaseOrderItemDao().listByPo(companyId, poId, activeOnly = false)
        override suspend fun poReceipt(receiptId: String) = db.purchaseOrderReceiptDao().getById(companyId, receiptId)
        override suspend fun poReceiptItems(receiptId: String) = db.purchaseOrderReceiptItemDao().listByReceipt(companyId, receiptId)
        override suspend fun stockMovement(id: String) = db.stockMovementDao().getById(id)
    }

    private class RoomWriter(private val db: ShoppiDatabase) : FinancialEntityWriter {
        override suspend fun restampReceiptNumber(companyId: String, receiptId: String, number: String) =
            db.receiptDao().updateReceiptNumber(companyId, receiptId, number)
        override suspend fun restampPoNumber(companyId: String, poId: String, number: String) =
            db.purchaseOrderDao().updatePoNumber(companyId, poId, number)
        override suspend fun restampPoReceiptNumber(companyId: String, receiptId: String, number: Int) =
            db.purchaseOrderReceiptDao().updateReceiptNumber(companyId, receiptId, number)
        override suspend fun replaceAllocations(companyId: String, receiptId: String, rows: List<ReceiptAllocationEntity>) {
            db.receiptAllocationDao().deleteForReceipt(companyId, receiptId)
            if (rows.isNotEmpty()) db.receiptAllocationDao().insertAll(rows)
        }
        override suspend fun upsertVoucher(voucher: VoucherEntity) = db.voucherDao().upsert(voucher)
        override suspend fun deleteVoucher(companyId: String, voucherId: String) = db.voucherDao().deleteById(companyId, voucherId)
        override suspend fun repointInvoiceVoucher(companyId: String, invoiceId: String, voucherId: String) =
            db.invoiceDao().updateVoucherId(companyId, invoiceId, voucherId)
        override suspend fun repointReceiptVoucher(companyId: String, receiptId: String, voucherId: String) =
            db.receiptDao().updateVoucherId(companyId, receiptId, voucherId)
        override suspend fun repointPurchaseOrderReceiptVoucher(companyId: String, receiptId: String, voucherId: String) =
            db.purchaseOrderReceiptDao().updateVoucherId(companyId, receiptId, voucherId)
        override suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction { block() }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries().build()
        runBlocking {
            db.companyDao().insert(company())
            db.categoryDao().insert(CategoryEntity("cat1", link, "General", "general", 1L, 1L, 1L, null))
            db.partyDao().insert(party())
            db.syncStateDao().put(SyncStateEntity("cloud_company_id", link, 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_status", "active", 1L))
        }
    }

    private fun company() = CompanyEntity(
        id = link, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = "cloud-c1", createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    @After
    fun tearDown() { db.close() }

    private fun engine(gw: FakeSyncGateway) = SyncEngine(
        outboxDao = db.syncOutboxDao(), syncStateDao = db.syncStateDao(), gateway = gw,
        entityReader = RoomReader(db), hasSession = { true },
        clock = object : Clock { override fun nowMillis() = now },
        financialReader = RoomReader(db), financialWriter = RoomWriter(db),
        mergeWriter = RoomMergeWriter(db, link),
        hasLocalBusinessRows = { false },
        // Wave #2: real Room must use the same version-resync writer as AppGraph.
        versionWriter = ProductionMasterVersionWriter(db),
    )

    private fun op(
        type: String, id: String, base: Long? = null, opType: String = "UPSERT",
        payload: String = "{}", stamp: String? = link, opId: String = UUID.randomUUID().toString(),
    ) = SyncOutboxEntity(opId = opId, entityType = type, entityId = id, opType = opType,
        payloadJson = payload, baseRowVersion = base, createdAt = 1L, status = "PENDING",
        error = null, companyId = stamp)

    private fun obj(text: String) = Json.parseToJsonElement(text) as JsonObject
    private fun applied(body: JsonObject = obj("""{"success":true}""")) = RpcOutcome.Applied(body)

    private fun party() = PartyEntity(
        id = "p1", companyId = link, name = "Acme", nameKey = "acme", partyType = "customer",
        parentGroup = "", balanceType = "debit", phone = null, phoneNormalized = null, email = null,
        address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun item(stock: Long) = StockItemEntity(
        id = "i1", companyId = link, sku = "SKU-i1", barcode = null, barcodeKey = null, name = "Widget",
        brand = null, modelNo = null, categoryId = "cat1", sourceName = "manual", hsnSac = null,
        gstRateBp = 1800L, unit = "pcs", currentStockMilli = stock, reorderPointMilli = 1000L,
        costPricePaise = 10000L, sellingPricePaise = 15000L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
        needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 3L, deletedAt = null,
    )
    private fun invoice(paid: Long = 0L) = InvoiceEntity(
        id = "inv1", companyId = link, invoiceNo = "INV-1", invoiceDate = "2026-01-15",
        buyerName = "Acme", buyerNameKey = "acme", buyerContact = null, buyerAddress = null,
        buyerGstin = null, buyerState = null, buyerStateCode = null, placeOfSupply = null,
        placeOfSupplyCode = null, paymentTerms = "Cash / UPI", taxableSubtotalPaise = 30_000L,
        cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L, grandTotalPaise = 30_000L,
        roundOffPaise = 0L, amountPaidPaise = paid, partyId = "p1", sellerName = "Shop",
        sellerGstin = null, sellerAddressLine1 = null, sellerAddressLine2 = null, sellerCity = null,
        sellerState = null, sellerStateCode = null, sellerPincode = null, sellerPhone = null,
        sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
        sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
        voucherId = VoucherIds.voucherIdForSales("inv1"), idempotencyKey = "idem-inv1",
        payloadFingerprint = "fp", source = "app", createdAt = 1L, updatedAt = 1L,
        rowVersion = 2L, deletedAt = null,
    )
    private fun line() = InvoiceLineEntity(
        id = "l1", companyId = link, invoiceId = "inv1", itemId = "i1", position = 1,
        description = "Widget", modelNo = null, hsnSac = null, quantityMilli = 3_000L, unit = "pcs",
        rateInclusivePaise = 10_000L, gstRatePercent = 0, discountBps = 0,
        taxableAmountPaise = 30_000L, cgstAmountPaise = 0L, sgstAmountPaise = 0L,
        igstAmountPaise = 0L, lineTotalPaise = 30_000L, serialNo = "", isStockTracked = true,
        serviceNote = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun sale() = StockMovementEntity(
        id = "m1", companyId = link, itemId = "i1", movementType = "sale", quantityDeltaMilli = -3_000L,
        referenceType = "invoice", referenceId = "inv1", referenceNo = "INV-1", notes = null,
        performedBy = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun movementPayload(m: StockMovementEntity) = kotlinx.serialization.json.buildJsonObject {
        put("id", JsonPrimitive(m.id)); put("itemId", m.itemId?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
        put("movementType", JsonPrimitive(m.movementType))
        put("quantityDeltaMilli", JsonPrimitive(m.quantityDeltaMilli))
        put("referenceType", m.referenceType?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
        put("referenceId", m.referenceId?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
    }.toString()
    private fun receipt() = ReceiptEntity(
        id = "r1", companyId = link, receiptNo = "RCPT-1", receiptDate = "2026-01-16",
        partyId = "p1", partyName = "Acme", partyPhone = null, amountPaise = 5_000L,
        paymentMode = "Cash", note = null, idempotencyKey = "idem-r1", createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null, voucherId = VoucherIds.voucherIdForReceipt("r1"),
    )
    private fun po(status: String = "submitted") = PurchaseOrderEntity(
        id = "po1", companyId = link, poNumber = "PO-1", idempotencyKey = "idem-po1",
        supplierId = "p1", supplierName = "Acme", status = status, expectedDeliveryDate = null,
        notes = null, totalCostPaise = 10_000L, receivedAt = null, cancelledAt = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun poItem() = PurchaseOrderItemEntity(
        id = "pi1", companyId = link, purchaseOrderId = "po1", itemId = "i1", itemName = "Widget",
        sku = null, modelNo = null, quantityOrderedMilli = 2_000L, quantityReceivedMilli = 0L,
        unitCostPaise = 10_000L, lineTotalPaise = 20_000L, removedAt = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun poReceipt() = PurchaseOrderReceiptEntity(
        id = "pr1", companyId = link, purchaseOrderId = "po1", receiptNumber = 1,
        voucherId = "v-po-pr1", idempotencyKey = "idem-pr1", totalAmountPaise = 10_000L,
        notes = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun poReceiptItem() = PurchaseOrderReceiptItemEntity(
        id = "pri1", companyId = link, receiptId = "pr1", purchaseOrderItemId = "pi1",
        quantityMilli = 2_000L, unitCostPaise = 10_000L, lineTotalPaise = 20_000L,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    @Test
    fun tiedTimestampsAcrossPageBoundaryStillReachDueParty() = runBlocking {
        val outbox = db.syncOutboxDao()
        db.withTransaction {
            repeat(500) { outbox.insert(op("voucher", "inert-$it")) }
            outbox.insert(op("party", "p1"))
        }
        val gw = FakeSyncGateway()
        gw.enqueue("upsertMaster", applied())
        assertThat(engine(gw).runPushOnly().acked).isEqualTo(1)
        assertThat(gw.calls.single().arg("table")).isEqualTo("parties")
        assertThat(outbox.countPending()).isEqualTo(500)
    }

    @Test
    fun invoiceCreateOverRealRoomOrdersPartyAdjustedItemThenRpcAndSupersedes() = runBlocking {
        db.stockItemDao().insert(item(7_000L))
        db.invoiceDao().insert(invoice()); db.invoiceLineDao().insertAll(listOf(line()))
        val sale = sale()
        listOf(
            op("party", "p1"), op("stock_item", "i1", base = 1L),
            op("stock_movement", "m1", payload = movementPayload(sale)),
            op("voucher", VoucherIds.voucherIdForSales("inv1")), op("invoice", "inv1", opId = "op-inv"),
        ).forEach { db.syncOutboxDao().insert(it) }
        val gw = FakeSyncGateway()
        gw.enqueue("upsertMaster", applied(), applied()); gw.enqueue("createInvoiceV2", applied())

        val report = engine(gw).runPushOnly()

        assertThat(report.acked).isEqualTo(5)
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster", "upsertMaster", "createInvoiceV2").inOrder()
        assertThat(gw.calls[0].arg("table")).isEqualTo("parties")
        assertThat(gw.calls[1].arg("table")).isEqualTo("stock_items")
        assertThat(obj(gw.calls[1].arg("row")!!)["current_stock"]).isEqualTo(JsonPrimitive("10.000"))
        assertThat(gw.calls.map { it.method }).doesNotContain("recordMovementV2")
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
    }

    @Test
    fun receiptCreateRestampsNumberAndReplacesAllocationsOverRealRoom() = runBlocking {
        db.receiptDao().insert(receipt())
        db.invoiceDao().insert(invoice())
        db.receiptAllocationDao().insertAll(listOf(
            ReceiptAllocationEntity("a1", link, "r1", "inv1", "invoice", "INV-1", 5_000L, 1L, 1L, 1L, null),
        ))
        listOf(op("receipt", "r1", opId = "op-r"), op("voucher", VoucherIds.voucherIdForReceipt("r1")))
            .forEach { db.syncOutboxDao().insert(it) }
        val gw = FakeSyncGateway()
        gw.enqueue("createReceiptV2", applied(obj("""{"success":true,"receipt_no":"RCPT-99"}""")))
        gw.rowsFor = { table, _ -> if (table == "receipt_allocations") listOf(obj("""{"id":"srv-a1","receipt_voucher_id":"r1","invoice_id":"inv1","allocation_type":"invoice","amount":"50.00"}""")) else emptyList() }

        assertThat(engine(gw).runPushOnly().acked).isEqualTo(2)

        assertThat(db.receiptDao().getById(link, "r1")!!.receiptNo).isEqualTo("RCPT-99")
        val replaced = db.receiptAllocationDao().listForReceipt(link, "r1")
        assertThat(replaced).hasSize(1)
        assertThat(replaced.single().id).isEqualTo("srv-a1")
        assertThat(replaced.single().receiptId).isEqualTo("r1")
        assertThat(replaced.single().amountPaise).isEqualTo(5_000L)
        assertThat(gw.calls.first { it.method == "fetchRowsByIds" }.arg("idColumn")).isEqualTo("receipt_voucher_id")
    }

    @Test
    fun poCreateThenReceiveSamePassRestampsNumbersOverRealRoom() = runBlocking {
        db.purchaseOrderDao().insert(po(status = "received"))
        db.stockItemDao().insert(item(9_000L))
        db.purchaseOrderItemDao().insertAll(listOf(poItem()))
        db.voucherDao().insert(VoucherEntity(
            id = "v-po-pr1", companyId = link, voucherNumber = "PV-1", voucherType = "Purchase",
            voucherDate = "2026-01-17", partyId = "p1", partyName = "Acme", totalAmountPaise = 10_000L,
            narration = "", stateName = null, paymentMode = null, source = "app", tallyGuid = null,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        ))
        db.purchaseOrderReceiptDao().insert(poReceipt())
        db.purchaseOrderReceiptItemDao().insertAll(listOf(poReceiptItem()))
        listOf(
            op("purchase_order", "po1", opId = "op-create"),
            op("purchase_order_receipt", "pr1", opId = "op-recv"),
            op("purchase_order_receipt_item", "pri1"),
            op("stock_item", "i1", base = 3L), op("voucher", "v-po-pr1"),
        ).forEach { db.syncOutboxDao().insert(it) }
        val gw = FakeSyncGateway()
        gw.enqueue("createPurchaseOrderV2", applied(obj("""{"success":true,"po_number":"PO-77"}""")))
        gw.enqueue("upsertMaster", applied())
        gw.enqueue("receivePurchaseOrderV2", applied(obj("""{"success":true,"receipt_number":2,"voucher_no":"PV-2"}""")))

        val report = engine(gw).runPushOnly()

        assertThat(report.acked).isEqualTo(5)
        assertThat(gw.calls.map { it.method }).containsExactly("createPurchaseOrderV2", "upsertMaster", "receivePurchaseOrderV2").inOrder()
        assertThat(db.purchaseOrderDao().getById(link, "po1")!!.poNumber).isEqualTo("PO-77")
        assertThat(db.purchaseOrderReceiptDao().getById(link, "pr1")!!.receiptNumber).isEqualTo(2)
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
    }

    @Test
    fun standaloneMovementUsesV2WithClientRefOverRealRoom() = runBlocking {
        db.stockItemDao().insert(item(12_000L))
        val manual = StockMovementEntity(
            id = "mm", companyId = link, itemId = "i1", movementType = "adjustment",
            quantityDeltaMilli = 2_000L, referenceType = "manual", referenceId = null,
            referenceNo = "Stock adjusted", notes = null, performedBy = null, createdAt = 1L,
            updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        db.stockMovementDao().insert(manual)
        val moveOp = op("stock_movement", "mm", payload = movementPayload(manual), opId = "op-mm")
        listOf(op("stock_item", "i1", base = 1L), moveOp).forEach { db.syncOutboxDao().insert(it) }
        val gw = FakeSyncGateway()
        gw.enqueue("upsertMaster", applied()); gw.enqueue("recordMovementV2", RpcOutcome.Applied(JsonPrimitive("14")))

        assertThat(engine(gw).runPushOnly().acked).isEqualTo(2)

        val mv = gw.calls.single { it.method == "recordMovementV2" }
        assertThat(mv.arg("ref")).isEqualTo("op-mm")
        assertThat(mv.arg("itemId")).isEqualTo("i1")
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
    }

    /**
     * Wave #2 covered shape: an invoice and a standalone adjustment on the SAME
     * item in one backlog. The covered item is pushed with its snapshot adjusted
     * back by the movement delta, the movement goes via recordMovementV2 keyed by
     * its op id, and the ack resync adopts the server-bumped row_version.
     */
    @Test
    fun coveredAdjustmentAndInvoiceOnSameItemPushTogetherOverRealRoom() = runBlocking {
        db.stockItemDao().insert(item(12_000L).copy(rowVersion = 4L))
        db.invoiceDao().insert(invoice()); db.invoiceLineDao().insertAll(listOf(line()))
        val manual = StockMovementEntity(
            id = "mm", companyId = link, itemId = "i1", movementType = "adjustment",
            quantityDeltaMilli = 2_000L, referenceType = "manual", referenceId = null,
            referenceNo = "Stock adjusted", notes = "Manual stock adjustment", performedBy = null,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        db.stockMovementDao().insert(manual)
        listOf(
            op("stock_movement", "mm", payload = movementPayload(manual), opId = "op-mm"),
            op("invoice", "inv1", opId = "op-inv"),
            op("stock_item", "i1", base = 4L),
        ).forEach { db.syncOutboxDao().insert(it) }
        val gw = FakeSyncGateway().apply {
            simulateServerVersions = true
            serverVersions["stock_items:i1"] = 4L
            defaultOutcome = applied()
        }

        val report = engine(gw).runPushOnly()

        assertThat(report.conflicts).isEqualTo(0)
        assertThat(report.failed).isEqualTo(0)
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
        val mv = gw.calls.single { it.method == "recordMovementV2" }
        assertThat(mv.arg("ref")).isEqualTo("op-mm")
        assertThat(mv.arg("itemId")).isEqualTo("i1")
        assertThat(gw.calls.map { it.method }).contains("createInvoiceV2")
        val itemCall = gw.calls.single { it.method == "upsertMaster" && it.arg("table") == "stock_items" }
        assertThat(itemCall.arg("expectedVersion")).isEqualTo("4")
        // Local 12.000 minus the +2.000 adjustment = pre-adjustment 10.000 snapshot.
        assertThat(obj(itemCall.arg("row")!!)["current_stock"]).isEqualTo(JsonPrimitive("10.000"))
        // Server bumps 4 -> 5; ack resync adopts it on the covered item.
        assertThat(db.stockItemDao().getById("i1")!!.rowVersion).isEqualTo(5L)
    }

    @Test
    fun ambiguousMovementPayloadDefersEverythingWithoutGatewayCalls() = runBlocking {
        db.stockItemDao().insert(item(7_000L))
        db.invoiceDao().insert(invoice()); db.invoiceLineDao().insertAll(listOf(line()))
        listOf(
            op("invoice", "inv1"), op("stock_movement", "bad", payload = "NOT-JSON"),
            op("stock_item", "i1"),
        ).forEach { db.syncOutboxDao().insert(it) }
        val gw = FakeSyncGateway()

        val report = engine(gw).runPushOnly()

        assertThat(report.deferred).isEqualTo(3)
        assertThat(gw.calls).isEmpty()
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(3)
    }

    @Test
    fun strictGatewayThrowsOnUnscriptedCall() = runBlocking {
        val gw = FakeSyncGateway()
        try {
            gw.upsertMaster("parties", obj("{}"), null)
            throw AssertionError("expected unscripted-call failure")
        } catch (e: IllegalStateException) {
            assertThat(e.message).contains("Unscripted gateway call")
        }
    }
}
