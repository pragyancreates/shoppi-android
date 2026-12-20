package com.shoppi.data.receipt

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.sync.ProductionFinancialEntityWriter
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.receipt.DebtKind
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

@RunWith(AndroidJUnit4::class)
class ReceiptRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_receipt_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_receipt_test_" + suffix + ".db"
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
        if (::db.isInitialized) db.close()
        try { runBlocking { keyManager.clearForTests() } } catch (_: Exception) {}
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete(); File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete(); File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) dataStoreFile.delete()
    }

    @Test
    fun openingOnlyReceiptAllocatesOpeningAndWritesOneReceiptOutbox(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 80_000L))
        val result = repository().createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 50_000L)).successResult()
        assertThat(result.receiptNo).isEqualTo("RCPT/20260115/001")
        assertThat(result.receiptDateIso).isEqualTo("2026-01-15")
        assertThat(result.amountPaise).isEqualTo(50_000L)
        assertThat(result.paymentMode).isEqualTo("Cash")
        assertThat(result.note).isNull()
        assertThat(result.duplicate).isFalse()
        assertThat(result.totalDebtAfterPaise).isEqualTo(30_000L)
        assertThat(result.allocations).hasSize(1)
        assertThat(result.allocations[0].kind).isEqualTo(DebtKind.OPENING)
        assertThat(result.allocations[0].invoiceId).isNull()
        assertThat(result.allocations[0].invoiceNo).isNull()
        assertThat(result.allocations[0].amountPaise).isEqualTo(50_000L)
        val stored = db.receiptDao().getById(SEED_ID, result.receiptId)
        assertThat(stored).isNotNull()
        assertThat(stored!!.partyId).isEqualTo("cust-1")
        assertThat(stored.partyName).isEqualTo("Jiban Das")
        assertThat(stored.partyPhone).isEqualTo("9000000001")
        assertThat(stored.rowVersion).isEqualTo(1L)
        val allocations = db.receiptAllocationDao().listForReceipt(SEED_ID, result.receiptId)
        assertThat(allocations).hasSize(1)
        assertThat(allocations[0].allocationType).isEqualTo("opening")
        assertThat(allocations[0].invoiceId).isNull()
        assertThat(allocations[0].invoiceNo).isNull()
        assertThat(allocations[0].amountPaise).isEqualTo(50_000L)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(50_000L)
        val pending = db.syncOutboxDao().pending(limit = 50)
        // M15 Task 3: the create now also writes the receipt's Daybook
        // voucher UPSERT, so one receipt + one voucher row.
        assertThat(pending).hasSize(2)
        val receiptRows = pending.filter { it.entityType == "receipt" }
        assertThat(receiptRows).hasSize(1)
        val voucherRows = pending.filter { it.entityType == "voucher" }
        assertThat(voucherRows).hasSize(1)
        assertThat(voucherRows.single().opType).isEqualTo("UPSERT")
        assertThat(receiptRows.single().entityId).isEqualTo(result.receiptId)
        assertThat(receiptRows.single().opType).isEqualTo("UPSERT")
        assertThat(receiptRows.single().baseRowVersion).isNull()
        val payload = JSONObject(receiptRows.single().payloadJson)
        assertThat(payload.getString("receipt_no")).isEqualTo("RCPT/20260115/001")
        assertThat(payload.getString("receipt_date")).isEqualTo("2026-01-15")
        assertThat(payload.getString("party_id")).isEqualTo("cust-1")
        assertThat(payload.getLong("amount_paise")).isEqualTo(50_000L)
        assertThat(payload.getString("payment_mode")).isEqualTo("Cash")
        assertThat(payload.isNull("note")).isTrue()
        val nested = payload.getJSONArray("allocations")
        assertThat(nested.length()).isEqualTo(1)
        assertThat(nested.getJSONObject(0).getString("allocation_type")).isEqualTo("opening")
        assertThat(nested.getJSONObject(0).isNull("invoice_id")).isTrue()
        assertThat(nested.getJSONObject(0).isNull("invoice_no")).isTrue()
        assertThat(nested.getJSONObject(0).getLong("amount_paise")).isEqualTo(50_000L)
    }

    @Test
    fun spanningOpeningAndTwoInvoicesBumpsPaidVersionsAndWritesOutbox(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 30_000L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 50_000L, amountPaidPaise = 10_000L, rowVersion = 2L)
        seedInvoice(id = "inv-2", invoiceNo = "INV/20260112/002", date = "2026-01-12", grandTotalPaise = 40_000L, amountPaidPaise = 0L, rowVersion = 5L)
        val result = repository().createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 75_000L, paymentMode = "UPI", note = "  paid  ")).successResult()
        assertThat(result.receiptNo).isEqualTo("RCPT/20260115/001")
        assertThat(result.paymentMode).isEqualTo("UPI")
        assertThat(result.note).isEqualTo("paid")
        assertThat(result.totalDebtAfterPaise).isEqualTo(35_000L)
        assertThat(result.allocations.map { it.kind }).containsExactly(DebtKind.OPENING, DebtKind.INVOICE, DebtKind.INVOICE).inOrder()
        assertThat(result.allocations.map { it.invoiceId }).containsExactly(null, "inv-1", "inv-2").inOrder()
        assertThat(result.allocations.map { it.invoiceNo }).containsExactly(null, "INV/20260110/001", "INV/20260112/002").inOrder()
        assertThat(result.allocations.map { it.amountPaise }).containsExactly(30_000L, 40_000L, 5_000L).inOrder()
        val inv1 = db.invoiceDao().getById(SEED_ID, "inv-1")!!
        assertThat(inv1.amountPaidPaise).isEqualTo(50_000L); assertThat(inv1.rowVersion).isEqualTo(3L); assertThat(inv1.updatedAt).isEqualTo(NOW)
        val inv2 = db.invoiceDao().getById(SEED_ID, "inv-2")!!
        assertThat(inv2.amountPaidPaise).isEqualTo(5_000L); assertThat(inv2.rowVersion).isEqualTo(6L); assertThat(inv2.updatedAt).isEqualTo(NOW)
        val allocations = db.receiptAllocationDao().listForReceipt(SEED_ID, result.receiptId)
        assertThat(allocations.map { it.allocationType }).containsExactly("opening", "invoice", "invoice").inOrder()
        assertThat(allocations.map { it.invoiceNo }).containsExactly(null, "INV/20260110/001", "INV/20260112/002").inOrder()
        assertThat(allocations.map { it.amountPaise }).containsExactly(30_000L, 40_000L, 5_000L).inOrder()
        val pending = db.syncOutboxDao().pending(limit = 50)
        // M15 Task 3: receipt create adds its Daybook voucher UPSERT.
        assertThat(pending).hasSize(4)
        assertThat(pending.filter { it.entityType == "voucher" }).hasSize(1)
        val receiptRows = pending.filter { it.entityType == "receipt" }
        assertThat(receiptRows).hasSize(1)
        assertThat(receiptRows.single().opType).isEqualTo("UPSERT")
        assertThat(receiptRows.single().baseRowVersion).isNull()
        val receiptPayload = JSONObject(receiptRows.single().payloadJson)
        assertThat(receiptPayload.getJSONArray("allocations").length()).isEqualTo(3)
        assertThat(receiptPayload.getJSONArray("allocations").getJSONObject(1).getString("invoice_no")).isEqualTo("INV/20260110/001")
        assertThat(receiptPayload.getJSONArray("allocations").getJSONObject(2).getLong("amount_paise")).isEqualTo(5_000L)
        val invoiceRows = pending.filter { it.entityType == "invoice" }
        assertThat(invoiceRows).hasSize(2)
        val byId = invoiceRows.associateBy { it.entityId }
        assertThat(byId["inv-1"]!!.opType).isEqualTo("UPSERT")
        assertThat(byId["inv-1"]!!.baseRowVersion).isEqualTo(2L)
        assertThat(JSONObject(byId["inv-1"]!!.payloadJson).getLong("amount_paid_paise")).isEqualTo(50_000L)
        assertThat(JSONObject(byId["inv-1"]!!.payloadJson).getLong("row_version")).isEqualTo(3L)
        assertThat(JSONObject(byId["inv-1"]!!.payloadJson).getJSONArray("lines").length()).isEqualTo(1)
        assertThat(byId["inv-2"]!!.baseRowVersion).isEqualTo(5L)
        assertThat(JSONObject(byId["inv-2"]!!.payloadJson).getLong("amount_paid_paise")).isEqualTo(5_000L)
        assertThat(JSONObject(byId["inv-2"]!!.payloadJson).getJSONArray("lines").length()).isEqualTo(1)
    }

    @Test
    fun sameDayIncrementsAndBackdatedReceiptTakesItsOwnSeries(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 100_000L))
        val repository = repository()
        val first = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L, key = "seq-1")).successResult()
        val second = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L, key = "seq-2")).successResult()
        val backdated = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L, date = "2026-01-10", key = "seq-3")).successResult()
        assertThat(first.receiptNo).isEqualTo("RCPT/20260115/001")
        assertThat(second.receiptNo).isEqualTo("RCPT/20260115/002")
        assertThat(backdated.receiptNo).isEqualTo("RCPT/20260110/001")
        assertThat(backdated.receiptDateIso).isEqualTo("2026-01-10")
        assertThat(countRows("receipts")).isEqualTo(3)
    }

    @Test
    fun numberingSkipsAnExistingReceiptNumberCollision(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        db.receiptDao().insert(ReceiptEntity(id = "pre-receipt", companyId = SEED_ID, receiptNo = "RCPT/20260115/001", receiptDate = "2026-01-15", partyId = "cust-1", partyName = "Jiban Das", partyPhone = null, amountPaise = 100L, paymentMode = "Cash", note = null, idempotencyKey = "pre-key", createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null))
        val result = repository().createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L)).successResult()
        assertThat(result.receiptNo).isEqualTo("RCPT/20260115/002")
        val sequence = db.numberSequenceDao().get(SEED_ID, "RCPT", "20260115")
        assertThat(sequence).isNotNull(); assertThat(sequence!!.lastSequence).isEqualTo(2)
    }

    @Test
    fun blankModeStoresCashAndBlankNoteStoresNull(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        val result = repository().createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L, paymentMode = "   ", note = "   ")).successResult()
        assertThat(result.paymentMode).isEqualTo("Cash"); assertThat(result.note).isNull()
        val stored = db.receiptDao().getById(SEED_ID, result.receiptId)!!
        assertThat(stored.paymentMode).isEqualTo("Cash"); assertThat(stored.note).isNull()
    }

    @Test
    fun zeroAmountRejectedWithZeroWrites(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 10_000L, amountPaidPaise = 2_000L)
        val error = repository().createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 0L)).errorResult()
        assertThat(error.code).isEqualTo(ReceiptErrorCode.VALIDATION)
        assertThat(error.message).isEqualTo("Receipt amount must be greater than zero.")
        assertNoReceiptWrites()
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-1")!!.amountPaidPaise).isEqualTo(2_000L)
    }

    @Test
    fun overpayByOnePaiseRejectedWithExactMaximumAndZeroWrites(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 10_000L, amountPaidPaise = 5_000L)
        val error = repository().createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 15_001L)).errorResult()
        assertThat(error.code).isEqualTo(ReceiptErrorCode.VALIDATION)
        assertThat(error.message).isEqualTo("Receipt exceeds outstanding debt. The maximum is \u20B9150.00.")
        assertNoReceiptWrites()
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-1")!!.amountPaidPaise).isEqualTo(5_000L)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(0L)
    }

    @Test
    fun noDebtRejectedWithZeroMaximumAndZeroWrites(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 0L))
        val error = repository().createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L)).errorResult()
        assertThat(error.code).isEqualTo(ReceiptErrorCode.VALIDATION)
        assertThat(error.message).isEqualTo("Receipt exceeds outstanding debt. The maximum is \u20B90.00.")
        assertNoReceiptWrites()
    }

    @Test
    fun supplierOtherCompanyAndMissingPartyAreNotFoundWithZeroWrites(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.companyDao().insert(seedCompany().copy(id = "other-company"))
        db.partyDao().insert(customer(id = "supp-1", partyType = "supplier", openingBalancePaise = 10_000L))
        db.partyDao().insert(customer(id = "cust-other", companyId = "other-company", openingBalancePaise = 10_000L))
        val repository = repository()
        val supplier = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(partyId = "supp-1", amountPaise = 1_000L, key = "bad-1")).errorResult()
        assertThat(supplier.code).isEqualTo(ReceiptErrorCode.NOT_FOUND); assertThat(supplier.message).isEqualTo("Customer not found.")
        val otherCompany = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(partyId = "cust-other", amountPaise = 1_000L, key = "bad-2")).errorResult()
        assertThat(otherCompany.code).isEqualTo(ReceiptErrorCode.NOT_FOUND); assertThat(otherCompany.message).isEqualTo("Customer not found.")
        val missing = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(partyId = "no-such-customer", amountPaise = 1_000L, key = "bad-3")).errorResult()
        assertThat(missing.code).isEqualTo(ReceiptErrorCode.NOT_FOUND); assertThat(missing.message).isEqualTo("Customer not found.")
        assertNoReceiptWrites()
    }

    @Test
    fun malformedDatesRejectedWithZeroWrites(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 10_000L, amountPaidPaise = 0L)
        val repository = repository()
        val impossible = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L, date = "2026-13-40", key = "date-1")).errorResult()
        assertThat(impossible.code).isEqualTo(ReceiptErrorCode.VALIDATION); assertThat(impossible.message).isEqualTo("Receipt date is invalid.")
        val wrongShape = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L, date = "12/12/2026", key = "date-2")).errorResult()
        assertThat(wrongShape.code).isEqualTo(ReceiptErrorCode.VALIDATION); assertThat(wrongShape.message).isEqualTo("Receipt date is invalid.")
        assertNoReceiptWrites()
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-1")!!.amountPaidPaise).isEqualTo(0L)
    }

    @Test
    fun inventorAllowedAndGateUsesBillingPermission(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        var seenPermission: Permission? = null
        val repository = repository(permissionAllows = { role, permission -> seenPermission = permission; RolePermissions.allows(role, permission) })
        val result = repository.createReceipt(SEED_ID, Role.INVENTOR, receiptInput(amountPaise = 1_000L)).successResult()
        assertThat(seenPermission).isEqualTo(Permission.BILLING)
        assertThat(result.receiptNo).isEqualTo("RCPT/20260115/001")
        assertThat(countRows("receipts")).isEqualTo(1)
    }

    @Test
    fun permissionDeniedWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        val error = repository(permissionAllows = { _, _ -> false }).createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 1_000L)).errorResult()
        assertThat(error.code).isEqualTo(ReceiptErrorCode.PERMISSION_DENIED)
        assertThat(error.message).isEqualTo("You do not have permission to create receipts.")
        assertNoReceiptWrites()
    }

    @Test
    fun missingCompanyIsNotFoundWithZeroWrites(): Unit = runBlocking {
        val error = repository().createReceipt("no-such-company", Role.ADMIN, receiptInput(amountPaise = 1_000L)).errorResult()
        assertThat(error.code).isEqualTo(ReceiptErrorCode.NOT_FOUND)
        assertThat(error.message).isEqualTo("Company not found.")
        assertNoReceiptWrites()
    }

    @Test
    fun inactiveCustomerMayReceiveReceipt(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 10_000L, isActive = false))
        val result = repository().createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 4_000L)).successResult()
        assertThat(result.totalDebtAfterPaise).isEqualTo(6_000L)
        assertThat(countRows("receipts")).isEqualTo(1)
    }

    @Test
    fun idempotentRetryReturnsStoredReceiptMoneyOnceAndLiveDebtAfter(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 50_000L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 50_000L, amountPaidPaise = 0L)
        val repository = repository()
        val input = receiptInput(amountPaise = 30_000L, key = "dup-key")
        val first = repository.createReceipt(SEED_ID, Role.ADMIN, input).successResult()
        assertThat(first.totalDebtAfterPaise).isEqualTo(70_000L)
        val outboxAfterFirst = db.syncOutboxDao().pending(limit = 50).size
        seedInvoice(id = "inv-2", invoiceNo = "INV/20260114/002", date = "2026-01-14", grandTotalPaise = 20_000L, amountPaidPaise = 0L)
        val retrySame = repository.createReceipt(SEED_ID, Role.ADMIN, input).successResult()
        assertThat(retrySame.duplicate).isTrue()
        assertThat(retrySame.receiptId).isEqualTo(first.receiptId)
        assertThat(retrySame.receiptNo).isEqualTo(first.receiptNo)
        assertThat(retrySame.totalDebtAfterPaise).isEqualTo(90_000L)
        assertThat(retrySame.allocations.map { it.amountPaise }).containsExactly(30_000L)
        val retryNormalized = repository.createReceipt(SEED_ID, Role.ADMIN, input.copy(paymentMode = "  Cash  ", note = "   ")).successResult()
        assertThat(retryNormalized.duplicate).isTrue()
        assertThat(retryNormalized.receiptId).isEqualTo(first.receiptId)
        assertThat(countRows("receipts")).isEqualTo(1)
        assertThat(countRows("receipt_allocations")).isEqualTo(1)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(30_000L)
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-1")!!.amountPaidPaise).isEqualTo(0L)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxAfterFirst)
    }

    @Test
    fun idempotencyConflictOnDifferentAmountOrModeWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 50_000L))
        val repository = repository()
        val input = receiptInput(amountPaise = 10_000L, key = "conflict-key")
        val first = repository.createReceipt(SEED_ID, Role.ADMIN, input).successResult()
        assertThat(first.receiptNo).isEqualTo("RCPT/20260115/001")
        val outboxAfterFirst = db.syncOutboxDao().pending(limit = 50).size
        val differentAmount = repository.createReceipt(SEED_ID, Role.ADMIN, input.copy(amountPaise = 10_001L)).errorResult()
        assertThat(differentAmount.code).isEqualTo(ReceiptErrorCode.CONFLICT)
        assertThat(differentAmount.message).isEqualTo("A receipt with this reference was already recorded with different details.")
        val differentMode = repository.createReceipt(SEED_ID, Role.ADMIN, input.copy(paymentMode = "UPI")).errorResult()
        assertThat(differentMode.code).isEqualTo(ReceiptErrorCode.CONFLICT)
        assertThat(differentMode.message).isEqualTo("A receipt with this reference was already recorded with different details.")
        assertThat(countRows("receipts")).isEqualTo(1)
        assertThat(countRows("receipt_allocations")).isEqualTo(1)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(10_000L)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxAfterFirst)
    }

    @Test
    fun idempotencyConflictOnDifferentPartyDateOrNoteWritesNothing(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 50_000L))
        db.partyDao().insert(
            customer(id = "cust-2", openingBalancePaise = 50_000L)
                .copy(name = "Second Customer", nameKey = "second customer"),
        )
        val repository = repository()
        val input = receiptInput(
            amountPaise = 10_000L,
            note = "original note",
            key = "conflict-party-date-note-key",
        )
        val first = repository.createReceipt(SEED_ID, Role.ADMIN, input).successResult()
        assertThat(first.receiptNo).isEqualTo("RCPT/20260115/001")
        assertThat(first.note).isEqualTo("original note")
        val outboxAfterFirst = db.syncOutboxDao().pending(limit = 50).size
        val differentParty = repository.createReceipt(
            SEED_ID, Role.ADMIN, input.copy(partyId = "cust-2"),
        ).errorResult()
        assertThat(differentParty.code).isEqualTo(ReceiptErrorCode.CONFLICT)
        assertThat(differentParty.message)
            .isEqualTo("A receipt with this reference was already recorded with different details.")
        val differentDate = repository.createReceipt(
            SEED_ID, Role.ADMIN, input.copy(receiptDateIso = "2026-01-16"),
        ).errorResult()
        assertThat(differentDate.code).isEqualTo(ReceiptErrorCode.CONFLICT)
        assertThat(differentDate.message)
            .isEqualTo("A receipt with this reference was already recorded with different details.")
        val differentNote = repository.createReceipt(
            SEED_ID, Role.ADMIN, input.copy(note = "different note"),
        ).errorResult()
        assertThat(differentNote.code).isEqualTo(ReceiptErrorCode.CONFLICT)
        assertThat(differentNote.message)
            .isEqualTo("A receipt with this reference was already recorded with different details.")
        assertThat(countRows("receipts")).isEqualTo(1)
        assertThat(countRows("receipt_allocations")).isEqualTo(1)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(10_000L)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-2")).isEqualTo(0L)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxAfterFirst)
    }

    @Test
    fun retryAfterPartySoftDeleteReturnsNotFoundNotDuplicate(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        val repository = repository()
        val input = receiptInput(amountPaise = 4_000L, key = "deleted-retry-key")
        val first = repository.createReceipt(SEED_ID, Role.ADMIN, input).successResult()
        assertThat(first.receiptNo).isEqualTo("RCPT/20260115/001")
        val party = db.partyDao().getById("cust-1")!!
        db.partyDao().update(party.copy(deletedAt = 999L))
        val retry = repository.createReceipt(SEED_ID, Role.ADMIN, input).errorResult()
        assertThat(retry.code).isEqualTo(ReceiptErrorCode.NOT_FOUND)
        assertThat(retry.message).isEqualTo("Customer not found.")
        assertThat(countRows("receipts")).isEqualTo(1)
        assertThat(countRows("receipt_allocations")).isEqualTo(1)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(4_000L)
    }

    @Test
    fun tallyInvoiceExcludedFromSnapshotAndAllocations(): Unit = runBlocking {
        db.companyDao().insert(seedCompany()); db.partyDao().insert(customer(openingBalancePaise = 0L))
        seedInvoice(id = "inv-tally", invoiceNo = "INV/20260101/900", date = "2026-01-01", grandTotalPaise = 10_000L, amountPaidPaise = 0L, source = "tally")
        seedInvoice(id = "inv-app", invoiceNo = "INV/20260102/001", date = "2026-01-02", grandTotalPaise = 5_000L, amountPaidPaise = 0L, source = "app")
        val repository = repository()
        val overAppOnly = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 5_001L, key = "tally-over")).errorResult()
        assertThat(overAppOnly.code).isEqualTo(ReceiptErrorCode.VALIDATION)
        assertThat(overAppOnly.message).isEqualTo("Receipt exceeds outstanding debt. The maximum is \u20B950.00.")
        assertNoReceiptWrites()
        val result = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 5_000L, key = "tally-ok")).successResult()
        assertThat(result.allocations).hasSize(1)
        assertThat(result.allocations[0].invoiceId).isEqualTo("inv-app")
        assertThat(result.allocations[0].amountPaise).isEqualTo(5_000L)
        assertThat(result.totalDebtAfterPaise).isEqualTo(0L)
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-tally")!!.amountPaidPaise).isEqualTo(0L)
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-app")!!.amountPaidPaise).isEqualTo(5_000L)
    }

    @Test
    fun replaceAllocationsTwiceIsIdempotentAndDetailReadReturnsPostSyncRows(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 80_000L))
        val repository = repository()
        val created = repository.createReceipt(
            SEED_ID, Role.ADMIN, receiptInput(amountPaise = 5_000L),
        ).successResult()
        val writer = ProductionFinancialEntityWriter(db) { SEED_ID }
        val serverRows = listOf(
            ReceiptAllocationEntity(
                id = "srv-a1", companyId = SEED_ID, receiptId = created.receiptId,
                invoiceId = null, allocationType = "opening", invoiceNo = null,
                amountPaise = 5_000L, createdAt = NOW, updatedAt = NOW,
                rowVersion = 1L, deletedAt = null,
            ),
        )

        writer.inTransaction {
            writer.replaceAllocations(SEED_ID, created.receiptId, serverRows)
            writer.replaceAllocations(SEED_ID, created.receiptId, serverRows)
        }

        val stored = db.receiptAllocationDao().listForReceipt(SEED_ID, created.receiptId)
        assertThat(stored.map { it.id }).containsExactly("srv-a1")
        assertThat(stored.single().receiptId).isEqualTo(created.receiptId)
        assertThat(countRows("receipt_allocations")).isEqualTo(1)
        val detail = repository.receiptById(SEED_ID, created.receiptId)
        assertThat(detail).isNotNull()
        assertThat(detail!!.allocations).hasSize(1)
        assertThat(detail.allocations.single().amountPaise).isEqualTo(5_000L)
        assertThat(detail.allocations.single().kind).isEqualTo(DebtKind.OPENING)
    }

    private fun repository(permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows): ReceiptRepository = ReceiptRepository(
        transactionRunner = TransactionRunner(dbProvider),
        receiptDao = db.receiptDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        invoiceDao = db.invoiceDao(),
        invoiceLineDao = db.invoiceLineDao(),
        invoiceSerialDao = db.invoiceSerialDao(),
        partyDao = db.partyDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
        permissionAllows = permissionAllows,
    )

    private fun receiptInput(
        partyId: String = "cust-1",
        date: String = "2026-01-15",
        amountPaise: Long,
        paymentMode: String = "Cash",
        note: String? = null,
        key: String = "r-key-1",
    ): ReceiptCreateInput = ReceiptCreateInput(
        partyId = partyId,
        receiptDateIso = date,
        amountPaise = amountPaise,
        paymentMode = paymentMode,
        note = note,
        idempotencyKey = key,
    )

    private fun ReceiptCreateResult.successResult(): ReceiptResult {
        assertThat(this).isInstanceOf(ReceiptCreateResult.Success::class.java)
        return (this as ReceiptCreateResult.Success).result
    }

    private fun ReceiptCreateResult.errorResult(): ReceiptCreateResult.Error {
        assertThat(this).isInstanceOf(ReceiptCreateResult.Error::class.java)
        return this as ReceiptCreateResult.Error
    }

    private fun assertNoReceiptWrites() {
        assertThat(countRows("receipts")).isEqualTo(0)
        assertThat(countRows("receipt_allocations")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    private suspend fun seedInvoice(
        id: String,
        invoiceNo: String,
        date: String,
        grandTotalPaise: Long,
        amountPaidPaise: Long,
        partyId: String = "cust-1",
        source: String = "app",
        rowVersion: Long = 1L,
    ) {
        db.invoiceDao().insert(
            InvoiceEntity(
                id = id, companyId = SEED_ID, invoiceNo = invoiceNo, invoiceDate = date,
                buyerName = "Jiban Das", buyerNameKey = "jiban das", buyerContact = null,
                buyerAddress = null, buyerGstin = null, buyerState = null, buyerStateCode = null,
                placeOfSupply = null, placeOfSupplyCode = null, paymentTerms = "Cash / UPI",
                taxableSubtotalPaise = grandTotalPaise, cgstTotalPaise = 0L, sgstTotalPaise = 0L,
                igstTotalPaise = 0L, grandTotalPaise = grandTotalPaise, roundOffPaise = 0L,
                amountPaidPaise = amountPaidPaise, partyId = partyId,
                sellerName = "Seed Traders", sellerGstin = null, sellerAddressLine1 = null,
                sellerAddressLine2 = null, sellerCity = null, sellerState = null,
                sellerStateCode = null, sellerPincode = null, sellerPhone = null, sellerEmail = null,
                sellerBankName = null, sellerBankAccountHolder = null, sellerBankAccountNumber = null,
                sellerBankBranch = null, sellerBankIfsc = null, voucherId = null,
                idempotencyKey = "seed-$id", payloadFingerprint = "seed-$id", source = source,
                createdAt = 1L, updatedAt = 1L, rowVersion = rowVersion, deletedAt = null,
            ),
        )
        db.invoiceLineDao().insertAll(
            listOf(
                InvoiceLineEntity(
                    id = "$id-line-1", companyId = SEED_ID, invoiceId = id, itemId = null,
                    position = 1, description = "Widget", modelNo = null, hsnSac = null,
                    quantityMilli = 1_000L, unit = "Nos", rateInclusivePaise = grandTotalPaise,
                    gstRatePercent = 0, discountBps = 0, taxableAmountPaise = grandTotalPaise,
                    cgstAmountPaise = 0L, sgstAmountPaise = 0L, igstAmountPaise = 0L,
                    lineTotalPaise = grandTotalPaise, serialNo = "", isStockTracked = false,
                    serviceNote = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L,
                    deletedAt = null,
                ),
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

    private fun customer(
        id: String = "cust-1",
        companyId: String = SEED_ID,
        partyType: String = "customer",
        phone: String? = "9000000001",
        openingBalancePaise: Long = 0L,
        isActive: Boolean = true,
    ): PartyEntity = PartyEntity(
        id = id, companyId = companyId, name = "Jiban Das", nameKey = "jiban das",
        partyType = partyType,
        parentGroup = if (partyType == "customer") "Sundry Debtors" else "Sundry Creditors",
        balanceType = if (partyType == "customer") "Dr" else "Cr",
        phone = phone, phoneNormalized = phone?.filter { it in '0'..'9' }?.takeLast(10),
        email = null, address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = openingBalancePaise, openingBalanceDate = null,
        openingBalanceNote = null, currentBalancePaise = 0L, contactPerson = null, notes = null,
        leadTimeDays = null, paymentTerms = null, minOrderQtyMilli = null, isActive = isActive,
        tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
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
        const val SEED_ID = "seed-company"
    }
}
