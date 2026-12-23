package com.shoppi.data.invoice

import androidx.room.Room
import androidx.room.RoomDatabase
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.purchase.*
import com.shoppi.data.receipt.*
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.*
import com.shoppi.model.auth.Role
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class BusinessWriteTest {
    private val statements = ConcurrentLinkedQueue<String>()
    private lateinit var db: ShoppiDatabase
    private lateinit var repository: InvoiceRepository
    private val clock = object : Clock {
        override fun nowMillis() = 1_700_000_000_000L
    }

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ShoppiDatabase::class.java)
            .setQueryCallback(object : RoomDatabase.QueryCallback {
                override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
                    val sql = sqlQuery.trimStart()
                    val verb = sql.takeWhile { it.isLetter() }.uppercase()
                    // Room's update adapter asks SQLite for the changed row count per entity.
                    // Include these statements in the total but distinguish them from table reads.
                    if (sql.startsWith("SELECT changes()", ignoreCase = true)) {
                        statements.add("CHANGES")
                        return
                    }
                    if (verb in setOf("SELECT", "WITH", "UPDATE", "DELETE", "INSERT") &&
                        !sqlQuery.contains("room_table_modification_log")) statements.add(verb)
                }
            }, Executor { it.run() })
            .build()
        repository = InvoiceRepository(
            TransactionRunner { db }, db.invoiceDao(), db.invoiceLineDao(), db.invoiceSerialDao(),
            db.invoiceDraftDao(), db.partyDao(), OutboxWriter({ db.syncOutboxDao() }, clock), clock,
        )
        runBlocking { seedCompanyAndCatalog(500_000L) }
    }

    @After
    fun close() {
        if (::db.isInitialized) db.close()
    }

    private suspend fun save(size: Int) = repository.saveInvoice(
        SEED_ID, Role.ADMIN, saveInput(
            key = "fixture-$size", amountPaidPaise = size * 10_000L, buyer = buyer(""),
            lines = List(size) { line(serials = listOf("serial-$it")) },
        ),
    ) as InvoiceResult.Success

    private fun report(action: String, size: Int) {
        val reads = statements.count { it == "SELECT" || it == "WITH" }
        val changes = statements.count { it == "CHANGES" }
        println("BusinessWriteCount $action lines=$size statements=${statements.size} reads=$reads changes=$changes")
        assertThat(reads).isIn(1..15)
    }

    @Test
    fun savesAndDeletesWithBoundedReads() = runBlocking {
        for (size in listOf(1, 10, 50, 200)) {
            val initial = db.syncOutboxDao().countPending()
            statements.clear()
            val saved = save(size)
            report("save", size)
            assertThat(saved.duplicateSerials).isEmpty()
            assertThat(db.stockItemDao().getById("item-1")!!.currentStockMilli).isEqualTo(500_000L - size * 1000L)
            assertThat(db.syncOutboxDao().countPending() - initial).isEqualTo(size + 3)
            statements.clear()
            val result = repository.deleteInvoice(SEED_ID, Role.ADMIN, saved.invoiceId)
            report("delete", size)
            assertThat(result).isInstanceOf(DeleteInvoiceResult.Success::class.java)
            assertThat(db.stockItemDao().getById("item-1")!!.currentStockMilli).isEqualTo(500_000L)
            assertThat(db.syncOutboxDao().countPending() - initial).isEqualTo(2 * (size + 3))
        }
    }

    @Test
    fun allocationsAndReversalsKeepInvoiceSnapshots() = runBlocking {
        val receipts = ReceiptRepository(
            TransactionRunner { db }, db.receiptDao(), db.receiptAllocationDao(), db.invoiceDao(),
            db.invoiceLineDao(), db.invoiceSerialDao(), db.partyDao(),
            OutboxWriter({ db.syncOutboxDao() }, clock), clock,
        )
        val ids = mutableListOf<String>()
        for (size in listOf(1, 10, 50, 200)) {
            while (ids.size < size) {
                val sale = repository.saveInvoice(SEED_ID, Role.ADMIN, saveInput(
                    key = "sale-${ids.size}", buyer = buyer("Buyer"), amountPaidPaise = 0L,
                    lines = listOf(line(serials = listOf("unit-${ids.size}"))),
                )) as InvoiceResult.Success
                ids.add(sale.invoiceId)
            }
            val partyId = db.invoiceDao().getById(SEED_ID, ids.first())!!.partyId!!
            val initial = db.syncOutboxDao().countPending()
            statements.clear()
            val paid = receipts.createReceipt(
                SEED_ID, Role.ADMIN, ReceiptCreateInput(partyId, "2026-01-15", size * 10_000L, "Cash", null, "r$size"),
            ) as ReceiptCreateResult.Success
            report("receipt", size)
            assertThat(paid.result.allocations).hasSize(size)
            assertThat(db.invoiceDao().getByIds(SEED_ID, ids).map { it.amountPaidPaise }.distinct())
                .containsExactly(10_000L)
            statements.clear()
            val reversed = receipts.reverseReceipt(SEED_ID, Role.ADMIN, paid.result.receiptId)
            report("reverse", size)
            assertThat((reversed as ReverseReceiptResult.Success).restored).hasSize(size)
            assertThat(db.invoiceDao().getByIds(SEED_ID, ids).map { it.amountPaidPaise }.distinct())
                .containsExactly(0L)
            assertThat(db.syncOutboxDao().countPending() - initial).isEqualTo(2 * (size + 2))
        }
    }

    @Test
    fun editTotalsIncludeNewAndUpdatedLinesAndExcludeRemovedLines() = runBlocking {
        db.partyDao().insert(party("supplier", "Seller").copy(partyType = "supplier"))
        val orders = PurchaseOrderRepository(
            TransactionRunner { db }, db.purchaseOrderDao(), db.purchaseOrderItemDao(),
            db.purchaseOrderReceiptDao(), db.purchaseOrderReceiptItemDao(), db.partyDao(),
            db.stockItemDao(), db.stockMovementDao(), db.voucherDao(),
            OutboxWriter({ db.syncOutboxDao() }, clock), clock,
        )
        val header = PurchaseOrderHeaderInput("supplier", null, null)
        val line = PurchaseOrderLineInput(null, "item-1", 1000L, 1000L)
        val created = orders.createPurchaseOrder(
            SEED_ID, Role.ADMIN, PurchaseOrderCreateInput(header, listOf(line, line), "edit"),
        ) as PurchaseOrderResult.Created
        val id = created.poId
        val retained = db.purchaseOrderItemDao().listByPo(SEED_ID, id, activeOnly = true).first()
        val edits = listOf(
            line.copy(id = retained.id, quantityOrderedMilli = 3000L),
            line.copy(id = "new", unitCostPaise = 500L),
        )
        val result = orders.updatePurchaseOrder(
            SEED_ID, Role.ADMIN, PurchaseOrderUpdateInput(id, header, edits),
        ) as PurchaseOrderResult.Updated
        assertThat(result.totalCostPaise).isEqualTo(3500L)
        assertThat(db.purchaseOrderDao().getById(SEED_ID, id)!!.totalCostPaise).isEqualTo(3500L)
    }

    @Test
    fun receiveAggregatesStockButKeepsMovements() = runBlocking {
        db.partyDao().insert(party("supplier", "Seller").copy(partyType = "supplier"))
        val orders = PurchaseOrderRepository(
            TransactionRunner { db }, db.purchaseOrderDao(), db.purchaseOrderItemDao(),
            db.purchaseOrderReceiptDao(), db.purchaseOrderReceiptItemDao(), db.partyDao(),
            db.stockItemDao(), db.stockMovementDao(), db.voucherDao(),
            OutboxWriter({ db.syncOutboxDao() }, clock), clock,
        )
        var stock = 500_000L
        for (size in listOf(1, 10, 50, 200)) {
            val header = PurchaseOrderHeaderInput("supplier", null, null)
            val lines = List(size) { PurchaseOrderLineInput(null, "item-1", 1000L, 500L + it) }
            statements.clear()
            val created = orders.createPurchaseOrder(
                SEED_ID, Role.ADMIN, PurchaseOrderCreateInput(header, lines, "po-$size"),
            ) as PurchaseOrderResult.Created
            report("order", size)
            val active = db.purchaseOrderItemDao().listByPo(SEED_ID, created.poId, activeOnly = true)
            val receive = active.map { PurchaseOrderReceiveLineInput(it.id, 1000L) }
            val initial = db.syncOutboxDao().countPending()
            statements.clear()
            val received = orders.receivePurchaseOrder(
                SEED_ID, Role.ADMIN, PurchaseOrderReceiveInput(created.poId, receive, "receive-$size", null),
            )
            report("receive", size)
            assertThat(received).isInstanceOf(PurchaseOrderResult.Received::class.java)
            stock += size * 1000L
            val item = db.stockItemDao().getById("item-1")!!
            assertThat(item.currentStockMilli).isEqualTo(stock)
            assertThat(item.costPricePaise).isEqualTo(499L + size)
            assertThat(db.syncOutboxDao().countPending() - initial).isEqualTo(3 * size + 4)
        }
    }

    @Test
    fun lateOutboxAbortRollsBackStockAndDocument() = runBlocking {
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER fail_op BEFORE INSERT ON sync_outbox WHEN NEW.entity_type = 'invoice'
            BEGIN SELECT RAISE(ABORT, 'forced failure'); END
        """)
        val failure = runCatching { save(10) }.exceptionOrNull()
        assertThat(failure).isNotNull()
        assertThat(failure).hasMessageThat().contains("forced failure")
        assertThat(db.invoiceDao().countLiveByCompany(SEED_ID)).isEqualTo(0)
        assertThat(db.syncOutboxDao().countPending()).isEqualTo(0)
        assertThat(db.stockItemDao().getById("item-1")!!.currentStockMilli).isEqualTo(500_000L)
    }

    @Test
    fun firstGapBehindOneThousandNumbers() = runBlocking {
        db.partyDao().insert(party("party", "Buyer"))
        val seed = db.invoiceDao().getById(SEED_ID, save(1).invoiceId)!!
        TransactionRunner { db }.inTransaction {
            for (i in 1..1001) {
                if (i == 998) continue
                val suffix = "$i".padStart(3, '0')
                if (i != 1) db.invoiceDao().insert(seed.copy(
                    id = "i$i", invoiceNo = "INV/20260115/$suffix", idempotencyKey = "i$i", voucherId = null,
                ))
                db.receiptDao().insert(ReceiptEntity(
                    "r$i", SEED_ID, "RCPT/20260115/$suffix", "2026-01-15", "party", "Buyer",
                    null, 100L, "Cash", null, "r$i", 1L, 1L, 1L, null,
                ))
            }
        }
        for ((start, expected) in listOf(1 to 998, 999 to 1002)) {
            assertThat(db.invoiceDao().firstFreeSequence(SEED_ID, "INV/20260115/", start)).isEqualTo(expected)
            assertThat(db.receiptDao().firstFreeSequence(SEED_ID, "RCPT/20260115/", start)).isEqualTo(expected)
        }
    }

    @Test
    fun maxTracksServerRestampAndIgnoresMalformedNumbers() = runBlocking {
        val dao = db.purchaseOrderDao()
        val po = PurchaseOrderEntity(
            "po", SEED_ID, "PO/1", null, "supplier", "Seller", "open", null, null, 0L,
            null, null, 1L, 1L, 1L, null,
        )
        dao.insert(po)
        for (no in listOf("PO/0009/R2", "PO/20/R", "PO/111x", "PO/2147483648", "po/30")) {
            dao.insert(po.copy(id = no, poNumber = no))
        }
        assertThat(dao.maxPoSequence(SEED_ID)).isEqualTo(9)
        dao.updatePoNumber(SEED_ID, po.id, "PO/42")
        assertThat(dao.maxPoSequence(SEED_ID)).isEqualTo(42)
    }

    private fun buyer(
        name: String,
        phone: String = "",
        address: String = "",
        gstin: String = "",
        stateName: String = "",
        stateCode: String = "",
        placeOfSupplyName: String = "",
        placeOfSupplyCode: String = "",
    ): InvoiceBuyerInput = InvoiceBuyerInput(
        name = name, phone = phone, address = address, gstin = gstin,
        stateName = stateName, stateCode = stateCode,
        placeOfSupplyName = placeOfSupplyName, placeOfSupplyCode = placeOfSupplyCode,
    )

    private fun line(
        itemId: String? = "item-1",
        description: String = "Widget",
        modelNo: String? = null,
        hsnSac: String? = "8528",
        quantity: Int = 1,
        unit: String = "Nos",
        rateInclusivePaise: Long = 10_000L,
        gstRatePercent: Int = 0,
        discountBps: Int = 0,
        serials: List<String> = emptyList(),
        isStockTracked: Boolean = true,
        isService: Boolean = false,
        serviceNote: String? = null,
    ): InvoiceLineInput = InvoiceLineInput(
        itemId = itemId, description = description, modelNo = modelNo, hsnSac = hsnSac,
        quantity = quantity, unit = unit, rateInclusivePaise = rateInclusivePaise,
        gstRatePercent = gstRatePercent, discountBps = discountBps, serials = serials,
        isStockTracked = isStockTracked, isService = isService, serviceNote = serviceNote,
    )

    private fun saveInput(
        key: String = "key-1",
        draftId: String? = null,
        date: String = "2026-01-15",
        manualInvoiceNo: String? = null,
        paymentTerms: String = "Cash / UPI",
        amountPaidPaise: Long,
        buyer: InvoiceBuyerInput,
        selectedPartyId: String? = null,
        lines: List<InvoiceLineInput>,
    ): InvoiceSaveInput = InvoiceSaveInput(
        draftId = draftId, idempotencyKey = key, invoiceDateIso = date,
        manualInvoiceNo = manualInvoiceNo, paymentTerms = paymentTerms,
        amountPaidPaise = amountPaidPaise, buyer = buyer,
        selectedPartyId = selectedPartyId, lines = lines,
    )

    private suspend fun seedCompanyAndCatalog(stockMilli: Long, status: String = "active") {
        db.companyDao().insert(seedCompany())
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.stockItemDao().insert(
            StockItemEntity(
                id = "item-1", companyId = SEED_ID, sku = "SKU-1", barcode = null, barcodeKey = null,
                name = "Widget", brand = null, modelNo = null, categoryId = "cat-1",
                sourceName = "Widget", hsnSac = "8528", gstRateBp = 0L, unit = "Nos",
                currentStockMilli = stockMilli, reorderPointMilli = 0L, costPricePaise = 0L,
                sellingPricePaise = 10_000L, supplierId = null, status = status,
                isStockTracked = true, attributesJson = "{}", presetKey = null,
                modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
    }

    private fun seedCompany(): CompanyEntity = CompanyEntity(
        id = SEED_ID,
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

    private fun party(
        id: String,
        name: String,
        phone: String? = null,
    ): PartyEntity = PartyEntity(
        id = id, companyId = SEED_ID, name = name,
        nameKey = name.trim().lowercase(),
        partyType = "customer", parentGroup = "Sundry Debtors", balanceType = "Dr",
        phone = phone, phoneNormalized = phone?.filter { it in '0'..'9' }?.takeLast(10),
        email = null, address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private companion object {
        const val SEED_ID = "seed-company"
    }
}
