package com.shoppi.data.receipt

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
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
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.receipt.DebtKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReceiptReverseAndReadsTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_receipt_reverse_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_receipt_reverse_test_" + suffix + ".db"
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
    fun reverseSpanningReceiptRestoresPaidExactlyHardDeletesAndWritesOutbox(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 30_000L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 50_000L, amountPaidPaise = 10_000L, rowVersion = 2L)
        seedInvoice(id = "inv-2", invoiceNo = "INV/20260112/002", date = "2026-01-12", grandTotalPaise = 40_000L, amountPaidPaise = 0L, rowVersion = 5L)
        val repository = repository()
        val created = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 75_000L)).successResult()
        // Pre-delete snapshot: the DELETE payload must equal the
        // payload built from exactly these stored rows.
        val preReceipt = db.receiptDao().getById(SEED_ID, created.receiptId)!!
        val preAllocations = db.receiptAllocationDao().listForReceipt(SEED_ID, created.receiptId)
        val expectedPayload = ReceiptPayloads.receiptPayload(preReceipt, preAllocations)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(30_000L)

        clock.now = LATER
        val result = repository.reverseReceipt(SEED_ID, Role.ADMIN, created.receiptId).successResult()
        assertThat(result.restored).containsExactly(
            RestoredInvoice(invoiceId = "inv-1", invoiceNo = "INV/20260110/001", amountPaise = 40_000L),
            RestoredInvoice(invoiceId = "inv-2", invoiceNo = "INV/20260112/002", amountPaise = 5_000L),
        ).inOrder()

        val inv1 = db.invoiceDao().getById(SEED_ID, "inv-1")!!
        assertThat(inv1.amountPaidPaise).isEqualTo(10_000L)
        assertThat(inv1.rowVersion).isEqualTo(4L)
        assertThat(inv1.updatedAt).isEqualTo(LATER)
        val inv2 = db.invoiceDao().getById(SEED_ID, "inv-2")!!
        assertThat(inv2.amountPaidPaise).isEqualTo(0L)
        assertThat(inv2.rowVersion).isEqualTo(7L)
        assertThat(inv2.updatedAt).isEqualTo(LATER)

        // Opening allocation vanished with its row: derived paid is
        // back to the prior value (zero here).
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(0L)
        assertThat(db.receiptDao().getById(SEED_ID, created.receiptId)).isNull()
        assertThat(db.receiptAllocationDao().listForReceipt(SEED_ID, created.receiptId)).isEmpty()
        assertThat(countRows("receipts")).isEqualTo(0)
        assertThat(countRows("receipt_allocations")).isEqualTo(0)

        val pending = db.syncOutboxDao().pending(limit = 50)
        // M15 Task 3: create+reverse add the voucher UPSERT/DELETE pair.
        assertThat(pending).hasSize(8)
        assertThat(pending.count { it.entityType == "voucher" && it.opType == "DELETE" })
            .isEqualTo(1)
        val deleteRows = pending.filter { it.entityType == "receipt" && it.opType == "DELETE" }
        assertThat(deleteRows).hasSize(1)
        assertThat(deleteRows.single().entityId).isEqualTo(created.receiptId)
        assertThat(deleteRows.single().payloadJson).isEqualTo(expectedPayload)
        assertThat(deleteRows.single().baseRowVersion).isEqualTo(1L)
        // Reverse invoice UPSERTs carry the restored paid and the
        // pre-reverse row version as base (create rows: base 2/5).
        val inv1Reverse = pending.single {
            it.entityType == "invoice" && it.entityId == "inv-1" && it.baseRowVersion == 3L
        }
        assertThat(inv1Reverse.opType).isEqualTo("UPSERT")
        assertThat(JSONObject(inv1Reverse.payloadJson).getLong("amount_paid_paise")).isEqualTo(10_000L)
        assertThat(JSONObject(inv1Reverse.payloadJson).getLong("row_version")).isEqualTo(4L)
        val inv2Reverse = pending.single {
            it.entityType == "invoice" && it.entityId == "inv-2" && it.baseRowVersion == 6L
        }
        assertThat(JSONObject(inv2Reverse.payloadJson).getLong("amount_paid_paise")).isEqualTo(0L)
        assertThat(JSONObject(inv2Reverse.payloadJson).getLong("row_version")).isEqualTo(7L)
    }

    @Test
    fun reverseOpeningOnlyReceiptRestoresEmptyList(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 80_000L))
        val repository = repository()
        val created = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 50_000L)).successResult()
        val result = repository.reverseReceipt(SEED_ID, Role.ADMIN, created.receiptId).successResult()
        assertThat(result.restored).isEmpty()
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(0L)
        assertThat(db.receiptDao().getById(SEED_ID, created.receiptId)).isNull()
        assertThat(countRows("receipts")).isEqualTo(0)
        assertThat(countRows("receipt_allocations")).isEqualTo(0)
        val pending = db.syncOutboxDao().pending(limit = 50)
        // M15 Task 3: receipt UPSERT + voucher UPSERT, then the reverse's
        // voucher DELETE + receipt DELETE.
        assertThat(pending).hasSize(4)
        assertThat(pending.count { it.entityType == "receipt" && it.opType == "DELETE" }).isEqualTo(1)
        assertThat(pending.count { it.entityType == "voucher" && it.opType == "DELETE" }).isEqualTo(1)
    }

    @Test
    fun reverseMissingReceiptReturnsNotFoundVerbatimWithZeroWrites(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 10_000L))
        val error = repository().reverseReceipt(SEED_ID, Role.ADMIN, "missing-receipt").errorResult()
        assertThat(error.code).isEqualTo(ReceiptErrorCode.NOT_FOUND)
        assertThat(error.message).isEqualTo("Receipt not found for this company.")
        assertThat(countRows("receipts")).isEqualTo(0)
        assertThat(countRows("receipt_allocations")).isEqualTo(0)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    @Test
    fun reverseAsInventorPermissionDeniedWithZeroWrites(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 80_000L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 50_000L, amountPaidPaise = 10_000L, rowVersion = 2L)
        val repository = repository()
        val created = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 50_000L)).successResult()
        val outboxBefore = db.syncOutboxDao().pending(limit = 50)
        val error = repository.reverseReceipt(SEED_ID, Role.INVENTOR, created.receiptId).errorResult()
        assertThat(error.code).isEqualTo(ReceiptErrorCode.PERMISSION_DENIED)
        assertThat(error.message).isEqualTo("You do not have permission to reverse receipts.")
        // Zero writes: receipt + allocations intact, paid unchanged,
        // outbox untouched.
        assertThat(db.receiptDao().getById(SEED_ID, created.receiptId)).isNotNull()
        assertThat(countRows("receipts")).isEqualTo(1)
        assertThat(countRows("receipt_allocations")).isEqualTo(1)
        assertThat(db.receiptAllocationDao().openingPaidPaise(SEED_ID, "cust-1")).isEqualTo(50_000L)
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-1")!!.amountPaidPaise).isEqualTo(10_000L)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore.size)
    }

    @Test
    fun reverseTruncatesRestoredPaidAtZero(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 0L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 50_000L, amountPaidPaise = 10_000L, rowVersion = 2L)
        val repository = repository()
        val created = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 40_000L)).successResult()
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-1")!!.amountPaidPaise).isEqualTo(50_000L)
        // Simulate drift: paid was lowered outside the receipt flow,
        // so paid - alloc would go negative without the floor.
        val drifted = db.invoiceDao().getById(SEED_ID, "inv-1")!!
        db.invoiceDao().update(drifted.copy(amountPaidPaise = 5_000L))
        val result = repository.reverseReceipt(SEED_ID, Role.ADMIN, created.receiptId).successResult()
        assertThat(result.restored).containsExactly(
            RestoredInvoice(invoiceId = "inv-1", invoiceNo = "INV/20260110/001", amountPaise = 40_000L),
        ).inOrder()
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-1")!!.amountPaidPaise).isEqualTo(0L)
    }

    @Test
    fun refreshAfterPageDropReconstructsOrderedReceipts(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer())
        val ids = (123 downTo 1).map { "r-${it.toString().padStart(3, '0')}" }
        for (id in ids.reversed()) seedReceipt(id, "RCPT/$id", "2026-01-15", "Jiban")
        val repo = repository()
        val source = repo.receiptPagingSource(SEED_ID, null)
        suspend fun load(params: PagingSource.LoadParams<Int>) =
            source.load(params) as PagingSource.LoadResult.Page<Int, ReceiptListItem>
        suspend fun key(start: Int, initial: Int): Int? {
            val page = load(PagingSource.LoadParams.Refresh(start, 20, false))
            val config = PagingConfig(pageSize = 20, initialLoadSize = initial, enablePlaceholders = false)
            return source.getRefreshKey(PagingState(listOf(page), 7, config, 0))
        }
        assertThat(key(0, 20)).isEqualTo(0)
        assertThat(key(60, 20)).isEqualTo(60)
        val refresh = key(60, 60)
        assertThat(refresh).isEqualTo(40)
        val middle = load(PagingSource.LoadParams.Refresh(refresh, 60, false))
        val rows = middle.data.toMutableList()
        assertThat(rows.map { it.id }).containsExactlyElementsIn(ids.subList(40, 100)).inOrder()
        var page = middle
        repeat(3) {
            val end = requireNotNull(page.prevKey)
            page = load(PagingSource.LoadParams.Prepend(end, 17, false))
            assertThat(page.nextKey).isEqualTo(end)
            rows.addAll(0, page.data)
        }
        assertThat(page.prevKey).isNull()
        page = middle
        repeat(2) {
            page = load(PagingSource.LoadParams.Append(requireNotNull(page.nextKey), 13, false))
            rows.addAll(page.data)
        }
        assertThat(page.nextKey).isNull()
        assertThat(rows.map { it.id }).containsExactlyElementsIn(ids).inOrder()

        db.openHelper.writableDatabase.execSQL("DELETE FROM receipts WHERE id > 'r-037'")
        val tail = load(PagingSource.LoadParams.Refresh(60, 20, false))
        assertThat(tail.data.map { it.id }).containsExactlyElementsIn(ids.takeLast(20)).inOrder()
        assertThat(tail.prevKey).isEqualTo(17)
        assertThat(tail.nextKey).isNull()
        val empty = repo.receiptPagingSource(SEED_ID, "%missing%")
            .load(PagingSource.LoadParams.Refresh(60, 20, false))
            as PagingSource.LoadResult.Page<Int, ReceiptListItem>
        assertThat(empty.data).isEmpty()
        assertThat(empty.prevKey).isNull()
        assertThat(empty.nextKey).isNull()
    }

    @Test
    fun pagingOrdersByDateDescNoDescAndFiltersCaseInsensitively(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.companyDao().insert(seedCompany().copy(id = OTHER_COMPANY_ID))
        db.partyDao().insert(customer())
        db.partyDao().insert(customer(id = "cust-other", companyId = OTHER_COMPANY_ID))
        seedReceipt(id = "r-old", receiptNo = "RCPT/20260115/001", date = "2026-01-15", partyName = "Jiban Das", partyPhone = "9000000001", amountPaise = 1_000L, paymentMode = "Cash")
        seedReceipt(id = "r-new-same-day", receiptNo = "RCPT/20260115/002", date = "2026-01-15", partyName = "Meera Nair", partyPhone = null, amountPaise = 2_000L, paymentMode = "UPI")
        seedReceipt(id = "r-latest", receiptNo = "RCPT/20260116/001", date = "2026-01-16", partyName = "jiban das", partyPhone = "9000000002", amountPaise = 3_000L, paymentMode = "Cash")
        seedReceipt(id = "r-other-company", companyId = OTHER_COMPANY_ID, partyId = "cust-other", receiptNo = "RCPT/20260117/001", date = "2026-01-17", partyName = "Aaa Other", amountPaise = 9_000L)
        val repository = repository()

        val pages = loadAllPages(repository.receiptPagingSource(SEED_ID, null), loadSize = 2)
        assertThat(pages).hasSize(2)
        assertThat(pages[0].map { it.id }).containsExactly("r-latest", "r-new-same-day").inOrder()
        assertThat(pages[1].map { it.id }).containsExactly("r-old").inOrder()
        val all = pages.flatten()
        assertThat(all.map { it.receiptNo }).containsExactly(
            "RCPT/20260116/001", "RCPT/20260115/002", "RCPT/20260115/001",
        ).inOrder()
        val latest = all[0]
        assertThat(latest.receiptDateIso).isEqualTo("2026-01-16")
        assertThat(latest.partyName).isEqualTo("jiban das")
        assertThat(latest.partyPhone).isEqualTo("9000000002")
        assertThat(latest.amountPaise).isEqualTo(3_000L)
        assertThat(latest.paymentMode).isEqualTo("Cash")
        assertThat(all[1].partyPhone).isNull()

        // Caller-escaped lowercased patterns (DAO convention):
        // party_name match is case-insensitive via lower() in SQL.
        val byParty = loadAll(repository.receiptPagingSource(SEED_ID, "%jiban%"))
        assertThat(byParty.map { it.id }).containsExactly("r-latest", "r-old").inOrder()
        val byNumber = loadAll(repository.receiptPagingSource(SEED_ID, "%20260115/002%"))
        assertThat(byNumber.map { it.id }).containsExactly("r-new-same-day").inOrder()
        val byNumberPrefix = loadAll(repository.receiptPagingSource(SEED_ID, "%rcpt/20260115%"))
        assertThat(byNumberPrefix.map { it.id }).containsExactly("r-new-same-day", "r-old").inOrder()
        val noMatch = loadAll(repository.receiptPagingSource(SEED_ID, "%zzzznope%"))
        assertThat(noMatch).isEmpty()
    }

    @Test
    fun receiptByIdReturnsDetailWithOpeningNullInvoice(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 30_000L))
        seedInvoice(id = "inv-1", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 50_000L, amountPaidPaise = 10_000L, rowVersion = 2L)
        val repository = repository()
        val created = repository.createReceipt(
            SEED_ID, Role.ADMIN,
            receiptInput(amountPaise = 70_000L, paymentMode = "UPI", note = "  paid  "),
        ).successResult()

        val detail = repository.receiptById(SEED_ID, created.receiptId)
        assertThat(detail).isNotNull()
        assertThat(detail!!.id).isEqualTo(created.receiptId)
        assertThat(detail.receiptNo).isEqualTo("RCPT/20260115/001")
        assertThat(detail.receiptDateIso).isEqualTo("2026-01-15")
        assertThat(detail.partyId).isEqualTo("cust-1")
        assertThat(detail.partyName).isEqualTo("Jiban Das")
        assertThat(detail.partyPhone).isEqualTo("9000000001")
        assertThat(detail.amountPaise).isEqualTo(70_000L)
        assertThat(detail.paymentMode).isEqualTo("UPI")
        assertThat(detail.note).isEqualTo("paid")
        assertThat(detail.allocations).hasSize(2)
        assertThat(detail.allocations[0].kind).isEqualTo(DebtKind.OPENING)
        assertThat(detail.allocations[0].invoiceId).isNull()
        assertThat(detail.allocations[0].invoiceNo).isNull()
        assertThat(detail.allocations[0].amountPaise).isEqualTo(30_000L)
        assertThat(detail.allocations[1].kind).isEqualTo(DebtKind.INVOICE)
        assertThat(detail.allocations[1].invoiceId).isEqualTo("inv-1")
        assertThat(detail.allocations[1].invoiceNo).isEqualTo("INV/20260110/001")
        assertThat(detail.allocations[1].amountPaise).isEqualTo(40_000L)

        assertThat(repository.receiptById(SEED_ID, "missing-receipt")).isNull()
        assertThat(repository.receiptById(OTHER_COMPANY_ID, created.receiptId)).isNull()
    }

    @Test
    fun observeOutstandingEmitsInitialExcludesTallyAndUpdatesAfterCreateAndReverse(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(customer(openingBalancePaise = 30_000L))
        seedInvoice(id = "inv-app", invoiceNo = "INV/20260110/001", date = "2026-01-10", grandTotalPaise = 50_000L, amountPaidPaise = 10_000L)
        seedInvoice(id = "inv-tally", invoiceNo = "INV/20260109/001", date = "2026-01-09", grandTotalPaise = 900_000L, amountPaidPaise = 0L, source = "tally")
        val repository = repository()

        val initial = repository.observeOutstandingForParty(SEED_ID, "cust-1").first()
        assertThat(initial.openingDuePaise).isEqualTo(30_000L)
        assertThat(initial.invoiceDues).containsExactly(
            InvoiceDue(invoiceId = "inv-app", invoiceNo = "INV/20260110/001", dateIso = "2026-01-10", balancePaise = 40_000L),
        ).inOrder()
        assertThat(initial.totalDebtPaise).isEqualTo(70_000L)

        // Subscribe before the create (house pattern): the receipt
        // write must re-emit updated totals. first-with-predicate
        // skips any intermediate combine emissions.
        val updatedDeferred = async {
            repository.observeOutstandingForParty(SEED_ID, "cust-1")
                .first { it.totalDebtPaise == 25_000L }
        }
        delay(500L)
        val created = repository.createReceipt(SEED_ID, Role.ADMIN, receiptInput(amountPaise = 45_000L)).successResult()
        val updated = withTimeout(10_000L) { updatedDeferred.await() }
        assertThat(updated.openingDuePaise).isEqualTo(0L)
        assertThat(updated.invoiceDues).containsExactly(
            InvoiceDue(invoiceId = "inv-app", invoiceNo = "INV/20260110/001", dateIso = "2026-01-10", balancePaise = 25_000L),
        ).inOrder()
        assertThat(updated.totalDebtPaise).isEqualTo(25_000L)

        val restoredDeferred = async {
            repository.observeOutstandingForParty(SEED_ID, "cust-1")
                .first { it.totalDebtPaise == 70_000L }
        }
        delay(500L)
        repository.reverseReceipt(SEED_ID, Role.ADMIN, created.receiptId).successResult()
        val restored = withTimeout(10_000L) { restoredDeferred.await() }
        assertThat(restored.openingDuePaise).isEqualTo(30_000L)
        assertThat(restored.invoiceDues).containsExactly(
            InvoiceDue(invoiceId = "inv-app", invoiceNo = "INV/20260110/001", dateIso = "2026-01-10", balancePaise = 40_000L),
        ).inOrder()
        assertThat(restored.totalDebtPaise).isEqualTo(70_000L)
    }

    @Test
    fun observeOutstandingMissingPartyEmitsZero(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.companyDao().insert(seedCompany().copy(id = OTHER_COMPANY_ID))
        db.partyDao().insert(customer())
        db.partyDao().insert(customer(id = "cust-other", companyId = OTHER_COMPANY_ID, openingBalancePaise = 10_000L))
        val repository = repository()
        val missing = repository.observeOutstandingForParty(SEED_ID, "missing-party").first()
        assertThat(missing.openingDuePaise).isEqualTo(0L)
        assertThat(missing.invoiceDues).isEmpty()
        assertThat(missing.totalDebtPaise).isEqualTo(0L)
        val otherCompany = repository.observeOutstandingForParty(SEED_ID, "cust-other").first()
        assertThat(otherCompany.totalDebtPaise).isEqualTo(0L)
        assertThat(otherCompany.invoiceDues).isEmpty()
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

    private fun ReverseReceiptResult.successResult(): ReverseReceiptResult.Success {
        assertThat(this).isInstanceOf(ReverseReceiptResult.Success::class.java)
        return this as ReverseReceiptResult.Success
    }

    private fun ReverseReceiptResult.errorResult(): ReverseReceiptResult.Error {
        assertThat(this).isInstanceOf(ReverseReceiptResult.Error::class.java)
        return this as ReverseReceiptResult.Error
    }

    private suspend fun loadAllPages(
        source: PagingSource<Int, ReceiptListItem>,
        loadSize: Int,
    ): List<List<ReceiptListItem>> {
        val pages = mutableListOf<List<ReceiptListItem>>()
        var key: Int? = null
        while (true) {
            val result = source.load(
                PagingSource.LoadParams.Refresh(key = key, loadSize = loadSize, placeholdersEnabled = false),
            )
            assertThat(result).isInstanceOf(PagingSource.LoadResult.Page::class.java)
            val page = result as PagingSource.LoadResult.Page<Int, ReceiptListItem>
            pages.add(page.data)
            key = page.nextKey ?: break
        }
        return pages
    }

    private suspend fun loadAll(source: PagingSource<Int, ReceiptListItem>): List<ReceiptListItem> =
        loadAllPages(source, loadSize = 50).flatten()

    private suspend fun seedReceipt(
        id: String,
        receiptNo: String,
        date: String,
        partyName: String,
        partyPhone: String? = null,
        amountPaise: Long = 1_000L,
        paymentMode: String = "Cash",
        companyId: String = SEED_ID,
        partyId: String = "cust-1",
    ) {
        db.receiptDao().insert(
            ReceiptEntity(
                id = id, companyId = companyId, receiptNo = receiptNo, receiptDate = date,
                partyId = partyId, partyName = partyName, partyPhone = partyPhone,
                amountPaise = amountPaise, paymentMode = paymentMode, note = null,
                idempotencyKey = "seed-$id", createdAt = 1L, updatedAt = 1L, rowVersion = 1L,
                deletedAt = null,
            ),
        )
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
        const val LATER = 1_700_000_100_000L
        const val SEED_ID = "seed-company"
        const val OTHER_COMPANY_ID = "other-company"
    }
}
