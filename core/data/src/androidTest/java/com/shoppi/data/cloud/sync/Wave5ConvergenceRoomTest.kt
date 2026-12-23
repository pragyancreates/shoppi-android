package com.shoppi.data.cloud.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.SyncChange
import com.shoppi.data.voucher.MovementIds
import com.shoppi.data.voucher.VoucherIds
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import com.shoppi.database.entity.VoucherEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Wave #5 whole-branch convergence pins over real Room:
 * - voucher adoption on invoice ack + deterministic movement dedupe on pull
 *   (exactly one voucher, one movement per line);
 * - discard side effects free the covered item and clear voucher/movement/item ops.
 */
@RunWith(AndroidJUnit4::class)
class Wave5ConvergenceRoomTest {
    private lateinit var db: ShoppiDatabase
    private val now = 1_800_000_000_000L
    private val link = "c1"

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val file = "convergence-${UUID.randomUUID()}.db"
    private fun open() = Room.databaseBuilder(ctx, ShoppiDatabase::class.java, file)
        .allowMainThreadQueries().build()

    @Before fun setUp() {
        db = open()
        runBlocking {
            db.companyDao().insert(company())
            db.categoryDao().insert(CategoryEntity("cat1", link, "General", "general", 1L, 1L, 1L, null))
            db.partyDao().insert(party())
            db.syncStateDao().put(SyncStateEntity("cloud_session", "s", 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_id", link, 1L))
            db.syncStateDao().put(SyncStateEntity("cloud_company_status", "active", 1L))
        }
    }

    @After fun tearDown() {
        db.close()
        ctx.deleteDatabase(file)
    }

    private fun engine(gw: FakeSyncGateway) = SyncEngine(
        outboxDao = db.syncOutboxDao(), syncStateDao = db.syncStateDao(), gateway = gw,
        entityReader = ProductionMasterEntityReader(db), hasSession = { true },
        clock = object : Clock { override fun nowMillis() = now },
        financialReader = ProductionFinancialEntityReader(db) { link },
        financialWriter = ProductionFinancialEntityWriter(db) { link },
        mergeWriter = ProductionRoomMergeWriter(db) { link },
        hasLocalBusinessRows = { false },
    )

    private fun op(entityType: String, entityId: String, opType: String = "UPSERT", base: Long? = null, payload: String = "{}") =
        SyncOutboxEntity(
            opId = UUID.randomUUID().toString(), entityType = entityType, entityId = entityId,
            opType = opType, payloadJson = payload, baseRowVersion = base, createdAt = 1L,
            status = "PENDING", error = null, companyId = link,
        )

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    private fun serverVoucherRow(id: String) = obj(
        """{"id":"$id","company_id":"$link","voucher_number":"INV/1","voucher_type":"Sales","voucher_date":"2026-01-15","party_id":"p1","party_name":"Acme","total_amount":"100.00","narration":"Tax Invoice","source":"app"}""",
    )

    @Test
    fun pushedInvoiceAdoptsVoucherAndPullKeepsOneVoucherAndOneMovementPerLine() = runBlocking {
        db.stockItemDao().insert(item())
        db.invoiceDao().insert(invoice())
        db.invoiceLineDao().insertAll(listOf(line()))
        val localVoucherId = VoucherIds.voucherIdForSales("inv1")
        db.voucherDao().insert(voucher(localVoucherId))
        val movementId = MovementIds.saleMovementId("inv1", "line1")
        db.stockMovementDao().insert(movement(movementId))
        val payload = buildJsonObject {
            put("id", JsonPrimitive(movementId)); put("itemId", JsonPrimitive("i1"))
            put("movementType", JsonPrimitive("sale")); put("quantityDeltaMilli", JsonPrimitive(-1_000L))
            put("referenceType", JsonPrimitive("invoice")); put("referenceId", JsonPrimitive("inv1"))
        }.toString()
        db.syncOutboxDao().insert(op("invoice", "inv1", payload = "{}"))
        db.syncOutboxDao().insert(op("voucher", localVoucherId))
        db.syncOutboxDao().insert(op("stock_movement", movementId, payload = payload))

        val gw = FakeSyncGateway()
        gw.enqueue("createInvoiceV2", RpcOutcome.Applied(obj("""{"success":true,"invoice_id":"inv1","voucher_id":"srv-v1"}""")))
        gw.rowsFor = { table, _ -> if (table == "vouchers") listOf(serverVoucherRow("srv-v1")) else emptyList() }

        assertThat(db.syncOutboxDao().countPending()).isEqualTo(3)
        val push = engine(gw).runPushOnly()

        assertThat(push.acked).isEqualTo(3)
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
        assertThat(db.voucherDao().countLiveByCompany(link)).isEqualTo(1)
        assertThat(db.voucherDao().getById(link, "srv-v1")).isNotNull()
        assertThat(db.voucherDao().getById(link, localVoucherId)).isNull()
        assertThat(db.invoiceDao().getById(link, "inv1")!!.voucherId).isEqualTo("srv-v1")

        // Pull: server voucher + server movement (random server id, deterministic
        // client_ref) must converge onto the local deterministic movement PK.
        val serverMovementId = "srv-m-random-id"
        gw.changeLog = listOf(
            SyncChange(10L, "vouchers", "srv-v1", "UPDATE"),
            SyncChange(11L, "stock_movements", serverMovementId, "INSERT"),
            SyncChange(12L, "stock_items", "i1", "UPDATE"),
        )
        gw.maxSeq = gw.changeLog.last().seq
        gw.rowsFor = { table, _ ->
            when (table) {
                "stock_items" -> listOf(obj(
                    """{"id":"i1","company_id":"$link","sku":"SKU-i1","name":"Widget","category_id":"cat1","current_stock":"8.000","reorder_point":"1.000","cost_price":"100.00","selling_price":"150.00","gst_rate":"18","unit":"pcs","is_stock_tracked":true,"row_version":2}""",
                ))
                "vouchers" -> listOf(serverVoucherRow("srv-v1"))
                "stock_movements" -> listOf(obj(
                    """{"id":"$serverMovementId","company_id":"$link","item_id":"i1","movement_type":"sale","quantity_delta":"-1.000","reference_type":"invoice","reference_id":"inv1","client_ref":"$movementId","created_at":"2026-01-15T00:00:00Z"}""",
                ))
                else -> emptyList()
            }
        }
        val pass = engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(pass.pullApplied).isEqualTo(3)
        assertThat(db.voucherDao().countLiveByCompany(link)).isEqualTo(1)
        assertThat(db.voucherDao().getById(link, "srv-v1")).isNotNull()
        assertThat(db.stockMovementDao().countLiveByCompany(link)).isEqualTo(1)
        assertThat(db.stockMovementDao().getById(movementId)).isNotNull()
        assertThat(db.stockMovementDao().getById(serverMovementId)).isNull()
        assertThat(db.stockMovementDao().listByCompany(link).single().id).isEqualTo(movementId)

        suspend fun verifySnapshot() {
            val sale = db.invoiceDao().getById(link, "inv1")!!
            assertThat(sale.voucherId).isEqualTo("srv-v1")
            assertThat(sale.grandTotalPaise).isEqualTo(10_000L)
            assertThat(db.voucherDao().countLiveByCompany(link)).isEqualTo(1)
            assertThat(db.voucherDao().getById(link, "srv-v1")!!.totalAmountPaise).isEqualTo(10_000L)
            val movement = db.stockMovementDao().listByCompany(link).single()
            assertThat(movement.id).isEqualTo(movementId)
            assertThat(movement.quantityDeltaMilli).isEqualTo(-1_000L)
            assertThat(db.stockItemDao().getById("i1")!!.currentStockMilli).isEqualTo(8_000L)
            assertThat(db.syncStateDao().getByKey("sync_cursor_seq")?.value).isEqualTo(gw.maxSeq.toString())
            assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
            assertThat(db.syncOutboxDao().conflicts()).isEmpty()
            assertThat(gw.calls.count { it.method == "createInvoiceV2" }).isEqualTo(1)
        }
        verifySnapshot()
        engine(gw).runSyncPass(SyncTrigger.PERIODIC)
        verifySnapshot()
        db.close()
        db = open()
        verifySnapshot()
        engine(gw).runSyncPass(SyncTrigger.PERIODIC)
        verifySnapshot()
    }

    @Test
    fun discardInvoiceClearsVoucherMovementAndItemOpsFreesCoveredItemForPull() = runBlocking {
        db.stockItemDao().insert(item())
        db.invoiceDao().insert(invoice())
        db.invoiceLineDao().insertAll(listOf(line()))
        val localVoucherId = VoucherIds.voucherIdForSales("inv1")
        val movementId = MovementIds.saleMovementId("inv1", "line1")
        val payload = buildJsonObject {
            put("id", JsonPrimitive(movementId)); put("itemId", JsonPrimitive("i1"))
            put("movementType", JsonPrimitive("sale")); put("quantityDeltaMilli", JsonPrimitive(-1_000L))
            put("referenceType", JsonPrimitive("invoice")); put("referenceId", JsonPrimitive("inv1"))
        }.toString()
        db.syncOutboxDao().insert(op("invoice", "inv1").copy(status = "CONFLICT", error = "collision"))
        db.syncOutboxDao().insert(op("voucher", localVoucherId))
        db.syncOutboxDao().insert(op("stock_movement", movementId, payload = payload))
        db.syncOutboxDao().insert(op("stock_item", "i1", payload = """{"stockSource":"invoice:inv1"}"""))

        val gw = FakeSyncGateway()
        val removed = engine(gw).discardUpload("invoice", "inv1")

        assertThat(removed).isEqualTo(4)
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
        assertThat(db.syncOutboxDao().conflicts()).isEmpty()

        // Covered item is no longer blocked: delta pull applies the server stock snapshot.
        gw.changeLog = listOf(SyncChange(5L, "stock_items", "i1", "UPDATE"))
        gw.rowsFor = { table, _ ->
            if (table == "stock_items") listOf(obj(
                """{"id":"i1","company_id":"$link","sku":"SKU-i1","name":"Widget","category_id":"cat1","current_stock":"5.000","reorder_point":"1.000","cost_price":"100.00","selling_price":"150.00","gst_rate":"18","unit":"pcs","is_stock_tracked":true,"row_version":2}""",
            )) else emptyList()
        }
        val pass = engine(gw).runSyncPass(SyncTrigger.PERIODIC)

        assertThat(pass.pullApplied).isEqualTo(1)
        assertThat(db.stockItemDao().getById("i1")!!.currentStockMilli).isEqualTo(5_000L)
    }

    @Test
    fun pushDrainsMoreThanDueLimitBacklogWithinOnePass() = runBlocking {
        val categories = (1..501).map { n ->
            CategoryEntity("c$n", link, "Category $n", "cat-$n", n.toLong(), n.toLong(), 1L, null)
        }
        categories.forEach { c -> db.categoryDao().insert(c) }
        categories.forEach { c ->
            db.syncOutboxDao().insert(op("category", c.id).copy(createdAt = c.createdAt))
        }
        val gw = FakeSyncGateway().also {
            it.defaultOutcome = RpcOutcome.Applied(obj("""{"row_version":2}"""))
        }

        val report = engine(gw).runPushOnly()

        assertThat(report.acked).isEqualTo(501)
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
        assertThat(gw.calls.count { it.method == "upsertMaster" }).isEqualTo(501)
    }

    // ---------- fixtures ----------

    private fun company() = CompanyEntity(
        id = link, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = link, createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun party() = PartyEntity(
        id = "p1", companyId = link, name = "Acme", nameKey = "acme", partyType = "customer",
        parentGroup = "", balanceType = "Dr", phone = null, phoneNormalized = null, email = null,
        address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun item() = StockItemEntity(
        id = "i1", companyId = link, sku = "SKU-i1", barcode = null, barcodeKey = null,
        name = "Widget", brand = null, modelNo = null, categoryId = "cat1", sourceName = "manual",
        hsnSac = null, gstRateBp = 1800L, unit = "pcs", currentStockMilli = 9_000L,
        reorderPointMilli = 1_000L, costPricePaise = 10_000L, sellingPricePaise = 15_000L,
        supplierId = null, status = "active", isStockTracked = true, attributesJson = "{}",
        presetKey = null, modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun invoice() = InvoiceEntity(
        id = "inv1", companyId = link, invoiceNo = "INV/1", invoiceDate = "2026-01-15",
        buyerName = "Acme", buyerNameKey = "acme", buyerContact = null, buyerAddress = null,
        buyerGstin = null, buyerState = null, buyerStateCode = null, placeOfSupply = null,
        placeOfSupplyCode = null, paymentTerms = "Cash / UPI", taxableSubtotalPaise = 10_000L,
        cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L, grandTotalPaise = 10_000L,
        roundOffPaise = 0L, amountPaidPaise = 10_000L, partyId = "p1", sellerName = "Test Co",
        sellerGstin = null, sellerAddressLine1 = null, sellerAddressLine2 = null, sellerCity = null,
        sellerState = null, sellerStateCode = null, sellerPincode = null, sellerPhone = null,
        sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
        sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
        voucherId = VoucherIds.voucherIdForSales("inv1"), idempotencyKey = "idem-inv1",
        payloadFingerprint = "fp", source = "app", createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun line() = InvoiceLineEntity(
        id = "line1", companyId = link, invoiceId = "inv1", itemId = "i1", position = 1,
        description = "Widget", modelNo = null, hsnSac = null, quantityMilli = 1_000L,
        unit = "pcs", rateInclusivePaise = 10_000L, gstRatePercent = 0, discountBps = 0,
        taxableAmountPaise = 10_000L, cgstAmountPaise = 0L, sgstAmountPaise = 0L,
        igstAmountPaise = 0L, lineTotalPaise = 10_000L, serialNo = "", isStockTracked = true,
        serviceNote = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun voucher(id: String) = VoucherEntity(
        id = id, companyId = link, voucherNumber = "INV/1", voucherType = "Sales",
        voucherDate = "2026-01-15", partyId = "p1", partyName = "Acme", totalAmountPaise = 10_000L,
        narration = "Tax Invoice", stateName = null, paymentMode = null, source = "app",
        tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun movement(id: String) = StockMovementEntity(
        id = id, companyId = link, itemId = "i1", movementType = "sale",
        quantityDeltaMilli = -1_000L, referenceType = "invoice", referenceId = "inv1",
        referenceNo = "INV/1", notes = "Sold", performedBy = null, createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
}
