package com.shoppi.data.invoice

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.daybook.DaybookRepository
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.ledger.LedgerRepository
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.receipt.ReverseReceiptResult
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceDraftEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.daybook.DaybookQuery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class InvoiceRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_invoice_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_invoice_test_" + suffix + ".db"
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
    fun happyCashSalePaidInFullWritesInvoiceStockMovementOutboxAndDeletesDraft(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        db.invoiceDraftDao().upsert(
            InvoiceDraftEntity(
                id = "draft-1", companyId = SEED_ID, payloadJson = "{}",
                idempotencyKey = "key-1", createdAt = 1L, updatedAt = 1L, rowVersion = 1L,
            ),
        )
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "key-1", draftId = "draft-1", amountPaidPaise = 23_600L,
                buyer = buyer(name = "Jiban Das"),
                lines = listOf(line(quantity = 2, rateInclusivePaise = 11_800L, gstRatePercent = 18)),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        assertThat(success.invoiceNo).isEqualTo("INV/20260115/001")
        assertThat(success.paymentStatus).isEqualTo(PaymentStatus.PAID)
        assertThat(success.balanceDuePaise).isEqualTo(0L)
        assertThat(success.trackedLineCount).isEqualTo(1)
        assertThat(success.negativeDetail).isNull()
        assertThat(success.duplicateSerials).isEmpty()
        assertThat(success.partyCreated).isTrue()
        assertThat(success.duplicate).isFalse()

        val stored = db.invoiceDao().getById(SEED_ID, success.invoiceId)
        assertThat(stored).isNotNull()
        assertThat(stored!!.taxableSubtotalPaise).isEqualTo(20_000L)
        assertThat(stored.cgstTotalPaise).isEqualTo(1_800L)
        assertThat(stored.sgstTotalPaise).isEqualTo(1_800L)
        assertThat(stored.igstTotalPaise).isEqualTo(0L)
        assertThat(stored.grandTotalPaise).isEqualTo(23_600L)
        assertThat(stored.roundOffPaise).isEqualTo(0L)
        assertThat(stored.amountPaidPaise).isEqualTo(23_600L)
        assertThat(stored.partyId).isNotNull()
        assertThat(stored.buyerNameKey).isEqualTo("jiban das")

        val lines = db.invoiceLineDao().listForInvoice(SEED_ID, success.invoiceId)
        assertThat(lines).hasSize(1)
        assertThat(lines[0].position).isEqualTo(1)
        assertThat(lines[0].quantityMilli).isEqualTo(2_000L)
        assertThat(lines[0].taxableAmountPaise).isEqualTo(20_000L)
        assertThat(lines[0].lineTotalPaise).isEqualTo(23_600L)

        assertThat(stockOf("item-1")).isEqualTo(3_000L)
        val movements = db.stockMovementDao().observeByItem(SEED_ID, "item-1").first()
        assertThat(movements).hasSize(1)
        val movement = movements.single()
        assertThat(movement.movementType).isEqualTo("sale")
        assertThat(movement.quantityDeltaMilli).isEqualTo(-2_000L)
        assertThat(movement.referenceType).isEqualTo("invoice")
        assertThat(movement.referenceId).isEqualTo(success.invoiceId)
        assertThat(movement.referenceNo).isEqualTo("INV/20260115/001")
        assertThat(movement.notes).isEqualTo("Sold on invoice INV/20260115/001")
        assertThat(movement.performedBy).isNull()

        val pending = db.syncOutboxDao().pending(limit = 50)
        val invoiceRows = pending.filter { it.entityType == "invoice" }
        assertThat(invoiceRows).hasSize(1)
        val invoicePayload = JSONObject(invoiceRows.single().payloadJson)
        assertThat(invoicePayload.has("invoice_no")).isTrue()
        assertThat(invoicePayload.has("buyer_name")).isTrue()
        assertThat(invoicePayload.has("grand_total_paise")).isTrue()
        assertThat(invoicePayload.has("seller")).isTrue()
        assertThat(invoicePayload.getJSONArray("lines").length()).isEqualTo(1)
        assertThat(invoicePayload.getJSONArray("lines").getJSONObject(0).has("serials")).isTrue()

        val stockItemRows = pending.filter { it.entityType == "stock_item" }
        assertThat(stockItemRows).hasSize(1)
        val stockPayload = JSONObject(stockItemRows.single().payloadJson)
        assertThat(stockPayload.has("currentStockMilli")).isTrue()
        assertThat(stockPayload.has("current_stock_milli")).isFalse()

        val movementRows = pending.filter { it.entityType == "stock_movement" }
        assertThat(movementRows).hasSize(1)
        val movementPayload = JSONObject(movementRows.single().payloadJson)
        assertThat(movementPayload.has("quantityDeltaMilli")).isTrue()
        assertThat(movementPayload.getLong("quantityDeltaMilli")).isEqualTo(-2_000L)
        assertThat(movementPayload.getString("movementType")).isEqualTo("sale")

        val partyRows = pending.filter { it.entityType == "party" }
        assertThat(partyRows).hasSize(1)
        assertThat(JSONObject(partyRows.single().payloadJson).getString("parent_group"))
            .isEqualTo("Sundry Debtors")

        assertThat(db.invoiceDraftDao().getForCompany(SEED_ID)).isNull()
    }

    @Test
    fun creditSaleWithPartialPaymentIsPartialWithBalanceDue(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                amountPaidPaise = 4_000L,
                buyer = buyer(name = "Jiban Das"),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        assertThat(success.paymentStatus).isEqualTo(PaymentStatus.PARTIAL)
        assertThat(success.balanceDuePaise).isEqualTo(6_000L)
    }

    @Test
    fun creditToCashCustomerRejectedAndNothingWritten(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                amountPaidPaise = 0L,
                buyer = buyer(name = "   "),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Error::class.java)
        val error = result as InvoiceResult.Error
        assertThat(error.code).isEqualTo(InvoiceErrorCode.VALIDATION)
        assertThat(error.message).isEqualTo("A customer is required for a credit or part-paid sale.")
        assertThat(countRows("invoices")).isEqualTo(0)
        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(countRows("stock_movements")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun newBuyerPartyCreatedInTxWithDefaults(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                amountPaidPaise = 10_000L,
                buyer = buyer(
                    name = "  Jiban Das ",
                    phone = "9000000001",
                    address = "12 MG Road",
                    stateName = "West Bengal",
                ),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        assertThat(success.partyCreated).isTrue()
        assertThat(countRows("parties")).isEqualTo(1)
        val stored = db.invoiceDao().getById(SEED_ID, success.invoiceId)
        val party = db.partyDao().getById(stored!!.partyId!!)
        assertThat(party).isNotNull()
        assertThat(party!!.name).isEqualTo("Jiban Das")
        assertThat(party.nameKey).isEqualTo("jiban das")
        assertThat(party.partyType).isEqualTo("customer")
        assertThat(party.parentGroup).isEqualTo("Sundry Debtors")
        assertThat(party.balanceType).isEqualTo("Dr")
        assertThat(party.phone).isEqualTo("9000000001")
        assertThat(party.address).isEqualTo("12 MG Road")
        assertThat(party.state).isEqualTo("West Bengal")
        assertThat(party.stateCode).isEqualTo("19")
        assertThat(stored.buyerName).isEqualTo("Jiban Das")
    }

    @Test
    fun secondSaveReusesPartySentinelPhoneAndSellerFallbackNeverOverwrite(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val existing = party(id = "cust-1", name = "Jiban Das", phone = "9000000001")
            .copy(
                address = "Old Addr", state = "Karnataka", stateCode = "29",
                gstin = "29AAAAA0000A1Z5",
            )
        db.partyDao().insert(existing)
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "key-reuse", amountPaidPaise = 10_000L,
                buyer = buyer(
                    name = "  jiban DAS ",
                    phone = "+91-",
                    address = " New Addr ",
                    stateName = "",
                    stateCode = "",
                    gstin = "",
                ),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        assertThat(success.partyCreated).isFalse()
        assertThat(countRows("parties")).isEqualTo(1)
        val stored = db.invoiceDao().getById(SEED_ID, success.invoiceId)
        assertThat(stored!!.partyId).isEqualTo("cust-1")
        val refreshed = db.partyDao().getById("cust-1")
        assertThat(refreshed!!.phone).isEqualTo("9000000001")
        assertThat(refreshed.address).isEqualTo("New Addr")
        assertThat(refreshed.state).isEqualTo("Karnataka")
        assertThat(refreshed.stateCode).isEqualTo("29")
        assertThat(refreshed.gstin).isEqualTo("29AAAAA0000A1Z5")
    }

    @Test
    fun perLineNegativesUseIntermediateStocksAndTrackedCountExcludesServiceAndUntracked(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 1_000L)
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                amountPaidPaise = 115_000L,
                buyer = buyer(name = ""),
                lines = listOf(
                    line(quantity = 4, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                    line(quantity = 4, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                    line(
                        itemId = null, description = "Delivery", quantity = 1,
                        rateInclusivePaise = 5_000L, gstRatePercent = 0,
                        isStockTracked = false, isService = true,
                    ),
                    line(
                        description = "Widget (untracked)", quantity = 3,
                        rateInclusivePaise = 10_000L, gstRatePercent = 0,
                        isStockTracked = false,
                    ),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        assertThat(success.trackedLineCount).isEqualTo(2)
        assertThat(success.negativeDetail).isEqualTo("Widget: -3, Widget: -7")
        assertThat(success.paymentStatus).isEqualTo(PaymentStatus.PAID)
        assertThat(movementDeltas()).containsExactly(-4_000L, -4_000L).inOrder()
        assertThat(stockOf("item-1")).isEqualTo(-7_000L)
        assertThat(countRows("stock_movements")).isEqualTo(2)
    }

    @Test
    fun interStateSaleChargesIgstOnlyAndPosFollowsBuyer(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                amountPaidPaise = 11_800L,
                buyer = buyer(
                    name = "Meera Nair", stateName = "Karnataka", stateCode = "29",
                    placeOfSupplyName = "", placeOfSupplyCode = "",
                ),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 11_800L, gstRatePercent = 18),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        val stored = db.invoiceDao().getById(SEED_ID, success.invoiceId)
        assertThat(stored!!.igstTotalPaise).isEqualTo(1_800L)
        assertThat(stored.cgstTotalPaise).isEqualTo(0L)
        assertThat(stored.sgstTotalPaise).isEqualTo(0L)
        assertThat(stored.placeOfSupply).isEqualTo("Karnataka")
        assertThat(stored.placeOfSupplyCode).isEqualTo("29")
        assertThat(stored.buyerStateCode).isEqualTo("29")
    }

    @Test
    fun outOfStateGstinWithBlankBuyerStatePersistsResolvedStateAndChargesIgst(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "gstin-resolved-state", amountPaidPaise = 11_800L,
                buyer = buyer(
                    name = "Out Of State Buyer",
                    gstin = "27AAAAA0000A1Z5",
                    stateName = "", stateCode = "",
                    placeOfSupplyName = "", placeOfSupplyCode = "",
                ),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 11_800L, gstRatePercent = 18),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        val stored = db.invoiceDao().getById(SEED_ID, success.invoiceId)
        assertThat(stored).isNotNull()
        // The GSTIN-derived state must be the state that was used to pick
        // IGST, not the company state that the blank editor fields suggest.
        assertThat(stored!!.buyerState).isEqualTo("Maharashtra")
        assertThat(stored.buyerStateCode).isEqualTo("27")
        assertThat(stored.placeOfSupply).isEqualTo("Maharashtra")
        assertThat(stored.placeOfSupplyCode).isEqualTo("27")
        assertThat(stored.igstTotalPaise).isEqualTo(1_800L)
        assertThat(stored.cgstTotalPaise).isEqualTo(0L)
        assertThat(stored.sgstTotalPaise).isEqualTo(0L)
        val lines = db.invoiceLineDao().listForInvoice(SEED_ID, success.invoiceId)
        assertThat(lines).hasSize(1)
        assertThat(lines[0].igstAmountPaise).isEqualTo(1_800L)
        assertThat(lines[0].cgstAmountPaise).isEqualTo(0L)
        assertThat(lines[0].sgstAmountPaise).isEqualTo(0L)
    }

    @Test
    fun blankBuyerStateCustomerCreationFallsBackToCompanyState(): Unit = runBlocking {
        // Web mig 00043:208-213: a customer created during invoice save
        // inherits the company's state when the invoice buyer state is
        // blank. (WB is code 19 in both state tables; partyResolveState
        // keeps the canonical pair.) This also proves the fallback reaches
        // the party write path, not just the invoice snapshot.
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "customer-company-fallback", amountPaidPaise = 10_000L,
                buyer = buyer(
                    name = "New Customer",
                    stateName = "", stateCode = "", gstin = "",
                ),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        assertThat(success.partyCreated).isTrue()
        val stored = db.invoiceDao().getById(SEED_ID, success.invoiceId)
        assertThat(stored).isNotNull()
        val party = db.partyDao().getById(stored!!.partyId!!)
        assertThat(party).isNotNull()
        assertThat(party!!.state).isEqualTo("West Bengal")
        assertThat(party.stateCode).isEqualTo("19")
        assertThat(stored.buyerState).isEqualTo("West Bengal")
        assertThat(stored.buyerStateCode).isEqualTo("19")
    }

    @Test
    fun explicitBuyerStateWinsOverCompanyFallback(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "explicit-buyer-state", amountPaidPaise = 11_800L,
                buyer = buyer(
                    name = "Karnataka Buyer",
                    stateName = "Karnataka", stateCode = "29",
                    // An explicit state wins over both the GSTIN hint and
                    // the West Bengal company fallback.
                    gstin = "27AAAAA0000A1Z5",
                ),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 11_800L, gstRatePercent = 18),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success
        val stored = db.invoiceDao().getById(SEED_ID, success.invoiceId)
        assertThat(stored).isNotNull()
        assertThat(stored!!.buyerState).isEqualTo("Karnataka")
        assertThat(stored.buyerStateCode).isEqualTo("29")
        assertThat(stored.placeOfSupply).isEqualTo("Karnataka")
        assertThat(stored.placeOfSupplyCode).isEqualTo("29")
        assertThat(stored.igstTotalPaise).isEqualTo(1_800L)
        assertThat(stored.cgstTotalPaise).isEqualTo(0L)
        assertThat(stored.sgstTotalPaise).isEqualTo(0L)
    }

    @Test
    fun numberingAutoSequenceManualSquatSkipPatternAndBackdateSegment(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        suspend fun autoSave(key: String, date: String): String {
            val r = repository.saveInvoice(
                SEED_ID, Role.ADMIN,
                saveInput(
                    key = key, date = date, amountPaidPaise = 10_000L,
                    buyer = buyer(name = ""),
                    lines = listOf(
                        line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                    ),
                ),
            )
            assertThat(r).isInstanceOf(InvoiceResult.Success::class.java)
            return (r as InvoiceResult.Success).invoiceNo
        }

        assertThat(autoSave("n1", "2026-01-15")).isEqualTo("INV/20260115/001")
        assertThat(autoSave("n2", "2026-01-15")).isEqualTo("INV/20260115/002")

        val manual = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "n3", amountPaidPaise = 10_000L, manualInvoiceNo = "INV/20260115/003",
                buyer = buyer(name = ""),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )
        assertThat(manual).isInstanceOf(InvoiceResult.Success::class.java)
        assertThat((manual as InvoiceResult.Success).invoiceNo).isEqualTo("INV/20260115/003")

        assertThat(autoSave("n4", "2026-01-15")).isEqualTo("INV/20260115/004")

        val badPattern = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "n5", amountPaidPaise = 10_000L, manualInvoiceNo = "INV 2026!",
                buyer = buyer(name = ""),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )
        assertThat(badPattern).isInstanceOf(InvoiceResult.Error::class.java)
        assertThat((badPattern as InvoiceResult.Error).code).isEqualTo(InvoiceErrorCode.VALIDATION)
        assertThat(countRows("invoices")).isEqualTo(4)

        assertThat(autoSave("n6", "2025-12-31")).isEqualTo("INV/20251231/001")
    }

    @Test
    fun manualDuplicateInvoiceNoReturnsDuplicateCodeAndWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()
        val first = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "dup-1", amountPaidPaise = 10_000L, manualInvoiceNo = "INV-DUP-001",
                buyer = buyer(name = "First Buyer"),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )
        assertThat(first).isInstanceOf(InvoiceResult.Success::class.java)
        val outboxBefore = db.syncOutboxDao().pending(limit = 50).size

        val second = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "dup-2", amountPaidPaise = 10_000L, manualInvoiceNo = "INV-DUP-001",
                buyer = buyer(name = "Second Buyer"),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(second).isInstanceOf(InvoiceResult.Error::class.java)
        val error = second as InvoiceResult.Error
        assertThat(error.code).isEqualTo(InvoiceErrorCode.DUPLICATE_INVOICE_NO)
        assertThat(error.message).isEqualTo(
            "Invoice number INV-DUP-001 is already in use. Refresh the invoice number and try again.",
        )
        assertThat(countRows("invoices")).isEqualTo(1)
        assertThat(countRows("parties")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore)
    }

    @Test
    fun idempotencyMatchReturnsStoredInvoiceAndRefreshesParty(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val existing = party(id = "cust-1", name = "Jiban Das", phone = "1111111111")
        db.partyDao().insert(existing)
        val repository = repository()
        val input = saveInput(
            key = "m1", amountPaidPaise = 10_000L,
            buyer = buyer(name = "Jiban Das", phone = "2222222222"),
            lines = listOf(
                line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
            ),
        )
        val first = repository.saveInvoice(SEED_ID, Role.ADMIN, input)
        assertThat(first).isInstanceOf(InvoiceResult.Success::class.java)
        val firstSuccess = first as InvoiceResult.Success
        assertThat(db.partyDao().getById("cust-1")!!.phone).isEqualTo("2222222222")

        val drifted = db.partyDao().getById("cust-1")!!
        db.partyDao().update(drifted.copy(phone = "3333333333"))

        val second = repository.saveInvoice(SEED_ID, Role.ADMIN, input)
        assertThat(second).isInstanceOf(InvoiceResult.Success::class.java)
        val secondSuccess = second as InvoiceResult.Success
        assertThat(secondSuccess.duplicate).isTrue()
        assertThat(secondSuccess.invoiceId).isEqualTo(firstSuccess.invoiceId)
        assertThat(secondSuccess.invoiceNo).isEqualTo(firstSuccess.invoiceNo)
        assertThat(secondSuccess.balanceDuePaise).isEqualTo(firstSuccess.balanceDuePaise)
        assertThat(secondSuccess.negativeDetail).isNull()
        assertThat(secondSuccess.duplicateSerials).isEmpty()
        assertThat(countRows("invoices")).isEqualTo(1)
        assertThat(countRows("parties")).isEqualTo(1)
        assertThat(db.partyDao().getById("cust-1")!!.phone).isEqualTo("2222222222")
    }

    @Test
    fun idempotencyConflictOnChangedAmountWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()
        val firstInput = saveInput(
            key = "c1", amountPaidPaise = 10_000L,
            buyer = buyer(name = "Jiban Das"),
            lines = listOf(
                line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
            ),
        )
        val first = repository.saveInvoice(SEED_ID, Role.ADMIN, firstInput)
        assertThat(first).isInstanceOf(InvoiceResult.Success::class.java)
        val outboxBefore = db.syncOutboxDao().pending(limit = 50).size

        val changed = firstInput.copy(amountPaidPaise = 0L)
        val second = repository.saveInvoice(SEED_ID, Role.ADMIN, changed)

        assertThat(second).isInstanceOf(InvoiceResult.Error::class.java)
        val error = second as InvoiceResult.Error
        assertThat(error.code).isEqualTo(InvoiceErrorCode.CONFLICT)
        assertThat(countRows("invoices")).isEqualTo(1)
        assertThat(countRows("parties")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore)
    }

    @Test
    fun idempotencyMatchWhenOnlyBuyerResolutionChanges(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(party(id = "cust-x", name = "Someone Else"))
        val repository = repository()
        val firstInput = saveInput(
            key = "p1", amountPaidPaise = 10_000L,
            buyer = buyer(name = ""),
            selectedPartyId = null,
            lines = listOf(
                line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
            ),
        )
        val first = repository.saveInvoice(SEED_ID, Role.ADMIN, firstInput)
        assertThat(first).isInstanceOf(InvoiceResult.Success::class.java)

        val retry = firstInput.copy(selectedPartyId = "cust-x")
        val second = repository.saveInvoice(SEED_ID, Role.ADMIN, retry)

        assertThat(second).isInstanceOf(InvoiceResult.Success::class.java)
        val secondSuccess = second as InvoiceResult.Success
        assertThat(secondSuccess.duplicate).isTrue()
        assertThat(countRows("invoices")).isEqualTo(1)
        val stored = db.invoiceDao().getById(SEED_ID, secondSuccess.invoiceId)
        assertThat(stored!!.partyId).isNull()
    }

    @Test
    fun archivedItemLineRejectedWithZeroWrites(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L, status = "archived")
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                amountPaidPaise = 10_000L,
                buyer = buyer(name = "New Buyer"),
                lines = listOf(
                    line(quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Error::class.java)
        assertThat((result as InvoiceResult.Error).code).isEqualTo(InvoiceErrorCode.VALIDATION)
        assertThat(countRows("invoices")).isEqualTo(0)
        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(countRows("stock_movements")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(stockOf("item-1")).isEqualTo(5_000L)
    }

    @Test
    fun missingItemNonSlabGstAndSerialsOverQtyRejectedWithZeroWrites(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        val repository = repository()

        val missing = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "v1", amountPaidPaise = 10_000L, buyer = buyer(name = "New Buyer"),
                lines = listOf(
                    line(itemId = "missing-item", quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )
        assertThat(missing).isInstanceOf(InvoiceResult.Error::class.java)
        assertThat((missing as InvoiceResult.Error).code).isEqualTo(InvoiceErrorCode.VALIDATION)

        val nonSlab = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "v2", amountPaidPaise = 10_000L, buyer = buyer(name = "New Buyer"),
                lines = listOf(
                    line(quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 15),
                ),
            ),
        )
        assertThat(nonSlab).isInstanceOf(InvoiceResult.Error::class.java)
        assertThat((nonSlab as InvoiceResult.Error).code).isEqualTo(InvoiceErrorCode.VALIDATION)

        val serialsOver = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "v3", amountPaidPaise = 10_000L, buyer = buyer(name = "New Buyer"),
                lines = listOf(
                    line(quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0, serials = listOf("A", "B")),
                ),
            ),
        )
        assertThat(serialsOver).isInstanceOf(InvoiceResult.Error::class.java)
        assertThat((serialsOver as InvoiceResult.Error).code).isEqualTo(InvoiceErrorCode.VALIDATION)

        val half = line(rateInclusivePaise = 500_000_000_000_000L)
        val oversized = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(key = "sum", amountPaidPaise = 0L, buyer = buyer(name = "New Buyer"), lines = listOf(half, half)),
        )
        assertThat((oversized as InvoiceResult.Error).code).isEqualTo(InvoiceErrorCode.VALIDATION)

        assertThat(countRows("invoices")).isEqualTo(0)
        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(countRows("stock_movements")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun duplicateSerialAcrossInvoicesSavesWithWarning(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val first = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "s1", amountPaidPaise = 10_000L, buyer = buyer(name = ""),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0, serials = listOf("SN-1")),
                ),
            ),
        )
        assertThat(first).isInstanceOf(InvoiceResult.Success::class.java)
        assertThat((first as InvoiceResult.Success).duplicateSerials).isEmpty()

        val second = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "s2", amountPaidPaise = 10_000L, buyer = buyer(name = ""),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0, serials = listOf("sn-1")),
                ),
            ),
        )
        assertThat(second).isInstanceOf(InvoiceResult.Success::class.java)
        assertThat((second as InvoiceResult.Success).duplicateSerials).containsExactly("sn-1")
        assertThat(countRows("invoices")).isEqualTo(2)
    }

    @Test
    fun midTransactionFailureRollsBackPartyInvoiceAndStock(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        // Fails on the invoice outbox record — the LAST write in the save
        // transaction, after the party insert, invoice insert, line and
        // stock updates, and movement inserts have all executed — so the
        // zero counts below prove rollback, not merely absence of writes.
        val realPendingEntry = db.syncOutboxDao()
        val failingOnInvoice = OutboxWriter({
            object : SyncOutboxDao by realPendingEntry {
                override suspend fun insertAll(rows: List<SyncOutboxEntity>) { rows.forEach { insert(it) } }

                override suspend fun insert(entry: SyncOutboxEntity) {
                    if (entry.entityType == "invoice") {
                        throw RuntimeException("outbox boom on invoice")
                    }
                    realPendingEntry.insert(entry)
                }

                override suspend fun pending(limit: Int): List<SyncOutboxEntity> =
                    realPendingEntry.pending(limit)

                override suspend fun updateStatus(opId: String, status: String, error: String?) {
                    realPendingEntry.updateStatus(opId, status, error)
                }

                override suspend fun due(nowMillis: Long, limit: Int): List<SyncOutboxEntity> =
                    realPendingEntry.due(nowMillis, limit)

                override suspend fun ack(opIds: List<String>) = realPendingEntry.ack(opIds)

                override suspend fun markFailed(opId: String, attempt: Int, nextAttemptAt: Long, error: String) =
                    realPendingEntry.markFailed(opId, attempt, nextAttemptAt, error)

                override suspend fun markConflict(opId: String, error: String) =
                    realPendingEntry.markConflict(opId, error)

                override suspend fun pendingForEntity(entityType: String, entityId: String): List<SyncOutboxEntity> =
                    realPendingEntry.pendingForEntity(entityType, entityId)

                override suspend fun allNonTerminalForType(entityType: String, limit: Int): List<SyncOutboxEntity> =
                    realPendingEntry.allNonTerminalForType(entityType, limit)

                override suspend fun countPending(): Int = realPendingEntry.countPending()

                override suspend fun conflicts(): List<SyncOutboxEntity> = realPendingEntry.conflicts()
                override suspend fun stampNullCompany(companyId: String): Int = realPendingEntry.stampNullCompany(companyId)
            }
        }, clock)
        val repository = repository(outboxWriter = failingOnInvoice)

        val thrown = runCatching {
            repository.saveInvoice(
                SEED_ID, Role.ADMIN,
                saveInput(
                    amountPaidPaise = 10_000L, buyer = buyer(name = "New Buyer"),
                    lines = listOf(
                        line(quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                    ),
                ),
            )
        }

        assertThat(thrown.isFailure).isTrue()
        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(countRows("invoices")).isEqualTo(0)
        assertThat(countRows("invoice_lines")).isEqualTo(0)
        assertThat(countRows("stock_movements")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(stockOf("item-1")).isEqualTo(5_000L)
    }

    @Test
    fun staleDraftIdStillDeletesLiveDraftOnSave(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.invoiceDraftDao().upsert(
            InvoiceDraftEntity(
                id = "draft-live", companyId = SEED_ID, payloadJson = "{}",
                idempotencyKey = "key-1", createdAt = 1L, updatedAt = 1L, rowVersion = 1L,
            ),
        )
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "key-1", draftId = "draft-stale", amountPaidPaise = 10_000L,
                buyer = buyer(name = ""),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        assertThat(db.invoiceDraftDao().getForCompany(SEED_ID)).isNull()
    }

    @Test
    fun sellerSnapshotFrozenAfterCompanyMutation(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                amountPaidPaise = 10_000L, buyer = buyer(name = ""),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )
        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        val success = result as InvoiceResult.Success

        val company = db.companyDao().getById(SEED_ID)!!
        db.companyDao().update(company.copy(gstin = "27AAAAA0000A1Z5", name = "Renamed Traders"))

        val stored = db.invoiceDao().getById(SEED_ID, success.invoiceId)
        assertThat(stored!!.sellerGstin).isEqualTo("19AAAAA0000A1Z5")
        assertThat(stored.sellerName).isEqualTo("Seed Traders")
        assertThat(stored.sellerBankName).isEqualTo("HDFC Bank")

        val detail = repository.invoiceById(SEED_ID, success.invoiceId)
        assertThat(detail).isNotNull()
        assertThat(detail!!.sellerCity).isEqualTo("Kolkata")
        assertThat(detail.sellerStateCode).isEqualTo("19")
        assertThat(detail.sellerPincode).isEqualTo("700001")
        assertThat(detail.sellerPhone).isEqualTo("9000000000")
        assertThat(detail.sellerEmail).isEqualTo("")
        assertThat(detail.sellerBankName).isEqualTo("HDFC Bank")
        assertThat(detail.sellerBankAccountHolder).isEqualTo("Seed Traders")
        assertThat(detail.sellerBankAccountNumber).isEqualTo("123456789")
        assertThat(detail.sellerBankBranch).isEqualTo("Park Street")
        assertThat(detail.sellerBankIfsc).isEqualTo("HDFC0000001")
    }

    @Test
    fun permissionDeniedWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository(permissionAllows = { _, _ -> false })

        val result = repository.saveInvoice(
            SEED_ID, Role.INVENTOR,
            saveInput(
                amountPaidPaise = 10_000L, buyer = buyer(name = "Jiban Das"),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Error::class.java)
        val error = result as InvoiceResult.Error
        assertThat(error.code).isEqualTo(InvoiceErrorCode.PERMISSION_DENIED)
        assertThat(countRows("invoices")).isEqualTo(0)
        assertThat(countRows("parties")).isEqualTo(0)
    }

    @Test
    fun missingCompanyIsNotFound(): Unit = runBlocking {
        val repository = repository()

        val result = repository.saveInvoice(
            "no-such-company", Role.ADMIN,
            saveInput(
                amountPaidPaise = 10_000L, buyer = buyer(name = ""),
                lines = listOf(
                    line(itemId = null, quantity = 1, rateInclusivePaise = 10_000L, gstRatePercent = 0),
                ),
            ),
        )

        assertThat(result).isInstanceOf(InvoiceResult.Error::class.java)
        assertThat((result as InvoiceResult.Error).code).isEqualTo(InvoiceErrorCode.NOT_FOUND)
    }

    // ---- Wave #4: locally-only renumber (spec 6.5 / C9) ----

    private suspend fun saveLocalInvoice(
        repository: InvoiceRepository,
        key: String = "key-1",
        manualNo: String? = null,
    ): InvoiceResult.Success {
        val result = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = key, manualInvoiceNo = manualNo,
                amountPaidPaise = 10_000L, buyer = buyer(name = ""),
                lines = listOf(
                    line(
                        itemId = null, quantity = 1,
                        rateInclusivePaise = 10_000L, gstRatePercent = 0,
                    ),
                ),
            ),
        )
        assertThat(result).isInstanceOf(InvoiceResult.Success::class.java)
        return result as InvoiceResult.Success
    }

    @Test
    fun renumberAfterPartialReceiptKeepsSaleAndPaymentLinked(): Unit = runBlocking {
        seedCompanyAndCatalog(stockMilli = 5_000L)
        val invoices = repository()
        val tx = TransactionRunner(dbProvider)
        val writer = OutboxWriter({ db.syncOutboxDao() }, clock)
        val receipts = ReceiptRepository(
            tx, db.receiptDao(), db.receiptAllocationDao(), db.invoiceDao(), db.invoiceLineDao(),
            db.invoiceSerialDao(), db.partyDao(), writer, clock, RolePermissions::allows,
        )
        val sale = invoices.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(amountPaidPaise = 0L, buyer = buyer("Jiban Das"), lines = listOf(line())),
        ) as InvoiceResult.Success
        val party = db.invoiceDao().getById(SEED_ID, sale.invoiceId)!!.partyId!!
        val payment = receipts.createReceipt(
            SEED_ID, Role.ADMIN, ReceiptCreateInput(party, "2026-01-15", 4_000L, "Cash", null, "r1"),
        ) as ReceiptCreateResult.Success
        val outbox = db.syncOutboxDao()
        val group = outbox.pendingForEntity("invoice", sale.invoiceId)
        assertThat(group).hasSize(2)
        group.forEach { outbox.markConflict(it.opId, "invoice_no already exists for company") }
        val number = "INV/20260115/099"
        assertThat(invoices.renumberInvoice(SEED_ID, Role.ADMIN, sale.invoiceId, number))
            .isEqualTo(RenumberInvoiceResult.Success(number))
        assertThat(outbox.pendingForEntity("invoice", sale.invoiceId).map { it.opId })
            .containsExactlyElementsIn(group.map { it.opId })
        val daybook = DaybookRepository(db.voucherDao(), tx)
        suspend fun search(no: String) = daybook.allFiltered(SEED_ID, DaybookQuery(search = no))
        assertThat(search(number).single().invoiceId).isEqualTo(sale.invoiceId)
        assertThat(db.invoiceDao().getById(SEED_ID, search(number).single().invoiceId!!)!!.invoiceNo)
            .isEqualTo(number)
        assertThat(search(sale.invoiceNo)).isEmpty()
        val movement = db.stockMovementDao().observeByItem(SEED_ID, "item-1").first().single()
        assertThat(movement.referenceId).isEqualTo(sale.invoiceId)
        assertThat(movement.referenceNo).isEqualTo(number)
        assertThat(db.stockMovementDao().observePreview(SEED_ID, "item-1").first().single().movement.notes)
            .isEqualTo("Sold on invoice $number")
        val receiptId = payment.result.receiptId
        val detail = receipts.receiptById(SEED_ID, receiptId)!!
        assertThat(detail.allocations.single().invoiceNo).isEqualTo(number)
        val parties = PartyRepository(
            transactionRunner = tx, partyDao = db.partyDao(), stockItemDao = db.stockItemDao(),
            invoiceDao = db.invoiceDao(), receiptAllocationDao = db.receiptAllocationDao(),
            outboxWriter = writer, clock = clock, softDelete = SoftDelete(clock),
            permissionAllows = RolePermissions::allows,
        )
        val ledger = LedgerRepository(
            tx, db.partyDao(), db.invoiceDao(), db.receiptDao(), db.receiptAllocationDao(), parties,
        )
        val statement = ledger.statementData(SEED_ID, party)!!
        assertThat(statement.invoices.single().invoiceNo).isEqualTo(number)
        assertThat(statement.receipts.single().allocations.single().invoiceNo).isEqualTo(number)
        assertThat(statement.totalDebtPaise).isEqualTo(6_000L)
        val reversed = receipts.reverseReceipt(SEED_ID, Role.ADMIN, receiptId) as ReverseReceiptResult.Success
        assertThat(reversed.restored.single().invoiceNo).isEqualTo(number)
        assertThat(ledger.statementData(SEED_ID, party)!!.totalDebtPaise).isEqualTo(10_000L)
        assertThat(stockOf("item-1")).isEqualTo(4_000L)
    }

    @Test
    fun renumberLocallyOnlyInvoiceUpdatesNumberAndClearsCollisionConflictToPending(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()
        val saved = saveLocalInvoice(repository)
        val createOp = db.syncOutboxDao().pendingForEntity("invoice", saved.invoiceId)
            .single { it.opType == "UPSERT" && it.baseRowVersion == null }
        db.syncOutboxDao().markConflict(createOp.opId, "Invoice number ${saved.invoiceNo} is already in use.")
        assertThat(repository.isLocallyOnlyInvoice(SEED_ID, saved.invoiceId)).isTrue()

        val revisions = com.shoppi.data.invoiceCheck(db, SEED_ID)
        val result = repository.renumberInvoice(SEED_ID, Role.ADMIN, saved.invoiceId, "INV/20260115/099")
        revisions(true)

        assertThat(result).isEqualTo(RenumberInvoiceResult.Success("INV/20260115/099"))
        assertThat(db.invoiceDao().getById(SEED_ID, saved.invoiceId)!!.invoiceNo)
            .isEqualTo("INV/20260115/099")
        val cleared = db.syncOutboxDao().pendingForEntity("invoice", saved.invoiceId)
            .single { it.opId == createOp.opId }
        assertThat(cleared.status).isEqualTo("PENDING")
        assertThat(cleared.error).isNull()
        assertThat(db.syncOutboxDao().conflicts()).isEmpty()
        assertThat(repository.isLocallyOnlyInvoice(SEED_ID, saved.invoiceId)).isTrue()
    }

    @Test
    fun renumberRejectsDuplicateNumberInvalidFormatAndSyncedInvoice(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()
        val first = saveLocalInvoice(repository, key = "key-1")
        val second = saveLocalInvoice(repository, key = "key-2")
        val createOp = db.syncOutboxDao().pendingForEntity("invoice", first.invoiceId)
            .single { it.opType == "UPSERT" && it.baseRowVersion == null }
        db.syncOutboxDao().markConflict(createOp.opId, "collision")

        val duplicate = repository.renumberInvoice(SEED_ID, Role.ADMIN, first.invoiceId, second.invoiceNo)
        assertThat((duplicate as RenumberInvoiceResult.Error).code)
            .isEqualTo(InvoiceErrorCode.DUPLICATE_INVOICE_NO)
        assertThat(db.invoiceDao().getById(SEED_ID, first.invoiceId)!!.invoiceNo)
            .isEqualTo(first.invoiceNo)
        assertThat(db.syncOutboxDao().conflicts()).hasSize(1)

        for (bad in listOf("", "   ", "<bad>", "A".repeat(65))) {
            val invalid = repository.renumberInvoice(SEED_ID, Role.ADMIN, first.invoiceId, bad)
            assertThat((invalid as RenumberInvoiceResult.Error).code)
                .isEqualTo(InvoiceErrorCode.VALIDATION)
        }
        assertThat(db.invoiceDao().getById(SEED_ID, first.invoiceId)!!.invoiceNo)
            .isEqualTo(first.invoiceNo)

        // Synced invoice: its create op is acked (no pending/conflict create op).
        val syncedOp = db.syncOutboxDao().pendingForEntity("invoice", second.invoiceId)
            .single { it.opType == "UPSERT" && it.baseRowVersion == null }
        db.syncOutboxDao().ack(listOf(syncedOp.opId))
        assertThat(repository.isLocallyOnlyInvoice(SEED_ID, second.invoiceId)).isFalse()
        val notLocal = repository.renumberInvoice(SEED_ID, Role.ADMIN, second.invoiceId, "INV/20260115/098")
        assertThat((notLocal as RenumberInvoiceResult.Error).code)
            .isEqualTo(InvoiceErrorCode.VALIDATION)
        assertThat(db.invoiceDao().getById(SEED_ID, second.invoiceId)!!.invoiceNo)
            .isEqualTo(second.invoiceNo)
    }

    private fun repository(
        outboxWriter: OutboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
    ): InvoiceRepository = InvoiceRepository(
        transactionRunner = TransactionRunner(dbProvider),
        invoiceDao = db.invoiceDao(),
        invoiceLineDao = db.invoiceLineDao(),
        invoiceSerialDao = db.invoiceSerialDao(),
        invoiceDraftDao = db.invoiceDraftDao(),
        partyDao = db.partyDao(),
        outboxWriter = outboxWriter,
        clock = clock,
        permissionAllows = permissionAllows,
    )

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

    private fun stockOf(itemId: String): Long = runBlocking {
        db.stockItemDao().getById(itemId)!!.currentStockMilli
    }

    private fun movementDeltas(): List<Long> {
        val out = mutableListOf<Long>()
        db.query("SELECT quantity_delta_milli FROM stock_movements ORDER BY rowid ASC", null).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(cursor.getLong(0))
            }
        }
        return out
    }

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
        const val SEED_ID = "seed-company"
    }
}
