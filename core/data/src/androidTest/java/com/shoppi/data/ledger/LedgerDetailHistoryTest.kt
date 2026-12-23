package com.shoppi.data.ledger

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.paging.PagingSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.receipt.ReceiptResult
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Role
import com.shoppi.model.receipt.DebtKind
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

@RunWith(AndroidJUnit4::class)
class LedgerDetailHistoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_ledger_detail_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_ledger_detail_test_" + suffix + ".db"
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
    fun detailMixedFixtureSummaryEqualsCustomerByIdAndOpenInvoicesExact(): Unit = runBlocking {
        // Hand computation (paise):
        // opening gross 500_000. Receipt 200_000 -> opening only.
        //   openingPaid=200_000, openingDue=max(500_000-200_000,0)=300_000.
        // invoices (app, live, party-linked):
        //   inv-zzz-early 2026-01-01 grand 30_000 paid 10_000 due 20_000
        //   inv-paid      2026-01-05 grand 100_000 paid 100_000 due 0 (excluded)
        //   inv-partial   2026-01-10 grand 200_000 paid 50_000 due 150_000
        //   inv-bbb       2026-01-10 grand 80_000 paid 0 due 80_000 (same date, no after partial)
        // tally inv-tally 999_000 unpaid (excluded: source='app'); deleted inv-del 777_000 (excluded).
        // invoiceDebt=20_000+150_000+80_000=250_000. totalDebt=300_000+250_000=550_000.
        // openInvoices order (date, invoiceNo, id) ASC:
        //   inv-zzz-early, inv-partial, inv-bbb.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(customer(id = "cust-1", name = "Mixed Party", openingBalancePaise = 500_000L))
        seedInvoice("inv-zzz-early", "INV/20260101/000", "2026-01-01", 30_000L, 10_000L, partyId = "cust-1", buyerName = "Mixed Party", buyerNameKey = "mixed party")
        seedInvoice("inv-paid", "INV/20260105/001", "2026-01-05", 100_000L, 100_000L, partyId = "cust-1", buyerName = "Mixed Party", buyerNameKey = "mixed party")
        seedInvoice("inv-partial", "INV/20260110/002", "2026-01-10", 200_000L, 50_000L, partyId = "cust-1", buyerName = "Mixed Party", buyerNameKey = "mixed party")
        seedInvoice("inv-bbb", "INV/20260110/003", "2026-01-10", 80_000L, 0L, partyId = "cust-1", buyerName = "Mixed Party", buyerNameKey = "mixed party")
        seedInvoice("inv-tally", "INV/20251201/999", "2025-12-01", 999_000L, 0L, partyId = "cust-1", buyerName = "Mixed Party", buyerNameKey = "mixed party", source = "tally")
        seedInvoice("inv-del", "INV/20260102/004", "2026-01-02", 777_000L, 0L, partyId = "cust-1", buyerName = "Mixed Party", buyerNameKey = "mixed party", deletedAt = 999L)
        receiptRepository().createReceipt(SEED_ID, Role.ADMIN, receiptInput("cust-1", 200_000L, "detail-r1")).successResult()

        val detail = ledgerRepository().ledgerDetail(SEED_ID, "cust-1")
        assertThat(detail).isNotNull()
        // Single derivation truth (spec Dv2): detail summary is customerById's.
        assertThat(detail!!.summary).isEqualTo(partyRepository().customerById(SEED_ID, "cust-1"))
        assertThat(detail.summary.openingPaidPaise).isEqualTo(200_000L)
        assertThat(detail.summary.openingDuePaise).isEqualTo(300_000L)
        assertThat(detail.summary.invoiceDebtPaise).isEqualTo(250_000L)
        assertThat(detail.summary.totalDebtPaise).isEqualTo(550_000L)

        assertThat(detail.openInvoices.map { it.invoiceId })
            .containsExactly("inv-zzz-early", "inv-partial", "inv-bbb").inOrder()
        val early = detail.openInvoices[0]
        assertThat(early.invoiceNo).isEqualTo("INV/20260101/000")
        assertThat(early.dateIso).isEqualTo("2026-01-01")
        assertThat(early.grandTotalPaise).isEqualTo(30_000L)
        assertThat(early.paidPaise).isEqualTo(10_000L)
        assertThat(early.duePaise).isEqualTo(20_000L)
        val partial = detail.openInvoices[1]
        assertThat(partial.invoiceNo).isEqualTo("INV/20260110/002")
        assertThat(partial.dateIso).isEqualTo("2026-01-10")
        assertThat(partial.grandTotalPaise).isEqualTo(200_000L)
        assertThat(partial.paidPaise).isEqualTo(50_000L)
        assertThat(partial.duePaise).isEqualTo(150_000L)
        val bbb = detail.openInvoices[2]
        assertThat(bbb.invoiceNo).isEqualTo("INV/20260110/003")
        assertThat(bbb.grandTotalPaise).isEqualTo(80_000L)
        assertThat(bbb.paidPaise).isEqualTo(0L)
        assertThat(bbb.duePaise).isEqualTo(80_000L)
    }

    @Test
    fun detailAndStatementNullForMissingTombstonedSupplierAndWrongCompany(): Unit = runBlocking {
        // customerById verification pins (PartyRepository.kt:565-568 +
        // PartyDao.getById deleted_at IS NULL): missing -> null, tombstoned -> null
        // (live-only getById), supplier -> null (TYPE_CUSTOMER takeIf), wrong
        // company -> null (companyId takeIf). ledgerDetail/statementData must
        // inherit exactly these nulls via delegation.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(customer(id = "cust-1", name = "Live Customer"))
        db.partyDao().insert(customer(id = "cust-del", name = "Gone Customer", deletedAt = 999L))
        db.partyDao().insert(customer(id = "supp-1", name = "A Supplier", partyType = "supplier"))

        val parties = partyRepository()
        val ledgers = ledgerRepository()

        assertThat(parties.customerById(SEED_ID, "nope")).isNull()
        assertThat(ledgers.ledgerDetail(SEED_ID, "nope")).isNull()
        assertThat(ledgers.statementData(SEED_ID, "nope")).isNull()

        assertThat(parties.customerById(SEED_ID, "cust-del")).isNull()
        assertThat(ledgers.ledgerDetail(SEED_ID, "cust-del")).isNull()
        assertThat(ledgers.statementData(SEED_ID, "cust-del")).isNull()

        assertThat(parties.customerById(SEED_ID, "supp-1")).isNull()
        assertThat(ledgers.ledgerDetail(SEED_ID, "supp-1")).isNull()
        assertThat(ledgers.statementData(SEED_ID, "supp-1")).isNull()

        assertThat(parties.customerById(OTHER_COMPANY_ID, "cust-1")).isNull()
        assertThat(ledgers.ledgerDetail(OTHER_COMPANY_ID, "cust-1")).isNull()
        assertThat(ledgers.statementData(OTHER_COMPANY_ID, "cust-1")).isNull()

        // The live customer itself resolves (guards against always-null).
        assertThat(ledgers.ledgerDetail(SEED_ID, "cust-1")).isNotNull()
        assertThat(ledgers.statementData(SEED_ID, "cust-1")).isNotNull()

        // History empty-pages guard (liveCustomer pre-flight in
        // historyPagingSource). Rows EXIST for the tombstoned party and the
        // supplier below (the party rows remain as FK targets), so without
        // the guard these first-page loads would return them — removing
        // the guard fails here. The missing id has no rows by FK
        // construction and pins the plain empty-pages ruling.
        seedInvoice("inv-del-hist", "INV-DEL-HIST", "2026-02-01", 10_000L, 0L, partyId = "cust-del", buyerName = "Gone Customer", buyerNameKey = "gone customer")
        seedReceipt("rcpt-del-hist", "RCPT-DEL-HIST", "2026-02-02", 5_000L, "cust-del")
        seedInvoice("inv-supp-hist", "INV-SUPP-HIST", "2026-02-01", 20_000L, 0L, partyId = "supp-1", buyerName = "A Supplier", buyerNameKey = "a supplier")

        val missingPage = loadHistoryPage(
            ledgers.historyPagingSource(SEED_ID, "nope"), key = null, loadSize = 25,
        )
        assertThat(missingPage.data).isEmpty()
        assertThat(missingPage.nextKey).isNull()
        assertThat(missingPage.prevKey).isNull()

        val tombstonedPage = loadHistoryPage(
            ledgers.historyPagingSource(SEED_ID, "cust-del"), key = null, loadSize = 25,
        )
        assertThat(tombstonedPage.data).isEmpty()
        assertThat(tombstonedPage.nextKey).isNull()
        assertThat(tombstonedPage.prevKey).isNull()

        val supplierPage = loadHistoryPage(
            ledgers.historyPagingSource(SEED_ID, "supp-1"), key = null, loadSize = 25,
        )
        assertThat(supplierPage.data).isEmpty()
        assertThat(supplierPage.nextKey).isNull()
        assertThat(supplierPage.prevKey).isNull()
    }

    @Test
    fun historyInterleavesSameDateByIdAscAllocationsLabelsAndImportedTally(): Unit = runBlocking {
        // Same date 2026-02-10 rows interleave by id asc across tables:
        //   a-inv-1 (sale), b-rcpt-1 (receipt), c-inv-2 (sale), d-inv-tally (sale, imported)
        // Older: 0-inv-old 2026-02-09 (smallest id, but date desc puts it after
        // all 02-10 rows), e-rcpt-old 2026-02-08.
        // Sale derivation: a-inv-1 grand 60_000 paid 15_000 -> PARTIAL due 45_000;
        // c-inv-2 grand 100_000 paid 100_000 -> PAID due 0; 0-inv-old -> UNPAID due 10_000.
        // Tally d-inv-tally grand 999_000 paid 0 source='tally' -> imported=true,
        // paymentStatus=null, duePaise=0 (web Dv7 rule), and absent from detail
        // openInvoices + statementData invoices.
        // b-rcpt-1 allocations (rowid order): opening 10_000 ("Opening balance"),
        // invoice a-inv-1 snapshot "INV-A" 15_000.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(customer(id = "cust-h", name = "History Party", openingBalancePaise = 100_000L))
        seedInvoice("a-inv-1", "INV-A", "2026-02-10", 60_000L, 15_000L, partyId = "cust-h", buyerName = "History Party", buyerNameKey = "history party")
        seedInvoice("c-inv-2", "INV-C", "2026-02-10", 100_000L, 100_000L, partyId = "cust-h", buyerName = "History Party", buyerNameKey = "history party")
        seedInvoice("0-inv-old", "INV-OLD", "2026-02-09", 10_000L, 0L, partyId = "cust-h", buyerName = "History Party", buyerNameKey = "history party")
        seedInvoice("d-inv-tally", "INV-TALLY", "2026-02-10", 999_000L, 0L, partyId = "cust-h", buyerName = "History Party", buyerNameKey = "history party", source = "tally")
        seedReceipt("b-rcpt-1", "RCPT-1", "2026-02-10", 25_000L, "cust-h", paymentMode = "UPI", note = "part payment")
        seedReceipt("e-rcpt-old", "RCPT-OLD", "2026-02-08", 5_000L, "cust-h", paymentMode = "Cash", note = null)
        seedAllocation("alloc-open", "b-rcpt-1", invoiceId = null, allocationType = "opening", invoiceNo = null, amountPaise = 10_000L)
        seedAllocation("alloc-inv", "b-rcpt-1", invoiceId = "a-inv-1", allocationType = "invoice", invoiceNo = "INV-A", amountPaise = 15_000L)

        val rows = loadAllHistory(ledgerRepository().historyPagingSource(SEED_ID, "cust-h"))
        assertThat(rows.map { it.id }).containsExactly(
            "a-inv-1", "b-rcpt-1", "c-inv-2", "d-inv-tally", "0-inv-old", "e-rcpt-old",
        ).inOrder()

        val saleA = rows[0] as LedgerSaleHistoryRow
        assertThat(saleA.dateIso).isEqualTo("2026-02-10")
        assertThat(saleA.invoiceNo).isEqualTo("INV-A")
        assertThat(saleA.grandTotalPaise).isEqualTo(60_000L)
        assertThat(saleA.paymentStatus).isEqualTo(PaymentStatus.PARTIAL)
        assertThat(saleA.duePaise).isEqualTo(45_000L)
        assertThat(saleA.imported).isFalse()

        val receiptRow = rows[1] as LedgerReceiptHistoryRow
        assertThat(receiptRow.dateIso).isEqualTo("2026-02-10")
        assertThat(receiptRow.receiptNo).isEqualTo("RCPT-1")
        assertThat(receiptRow.amountPaise).isEqualTo(25_000L)
        assertThat(receiptRow.paymentMode).isEqualTo("UPI")
        assertThat(receiptRow.note).isEqualTo("part payment")
        assertThat(receiptRow.imported).isFalse()
        assertThat(receiptRow.allocations).containsExactly(
            LedgerAllocationRef("Opening balance", 10_000L),
            LedgerAllocationRef("INV-A", 15_000L),
        ).inOrder()

        val saleC = rows[2] as LedgerSaleHistoryRow
        assertThat(saleC.invoiceNo).isEqualTo("INV-C")
        assertThat(saleC.paymentStatus).isEqualTo(PaymentStatus.PAID)
        assertThat(saleC.duePaise).isEqualTo(0L)
        assertThat(saleC.imported).isFalse()

        val tally = rows[3] as LedgerSaleHistoryRow
        assertThat(tally.invoiceNo).isEqualTo("INV-TALLY")
        assertThat(tally.grandTotalPaise).isEqualTo(999_000L)
        assertThat(tally.imported).isTrue()
        assertThat(tally.paymentStatus).isNull()
        assertThat(tally.duePaise).isEqualTo(0L)

        val oldSale = rows[4] as LedgerSaleHistoryRow
        assertThat(oldSale.dateIso).isEqualTo("2026-02-09")
        assertThat(oldSale.paymentStatus).isEqualTo(PaymentStatus.UNPAID)
        assertThat(oldSale.duePaise).isEqualTo(10_000L)

        val oldReceipt = rows[5] as LedgerReceiptHistoryRow
        assertThat(oldReceipt.receiptNo).isEqualTo("RCPT-OLD")
        assertThat(oldReceipt.allocations).isEmpty()

        // Imported tally row is reference-only: no open-invoice slot, no statement source.
        // Open-invoice order is (date, invoiceNo, id) ASC, so the 2026-02-09
        // invoice precedes the 2026-02-10 one.
        val detail = ledgerRepository().ledgerDetail(SEED_ID, "cust-h")!!
        assertThat(detail.openInvoices.map { it.invoiceId })
            .containsExactly("0-inv-old", "a-inv-1").inOrder()
        val statement = ledgerRepository().statementData(SEED_ID, "cust-h")!!
        assertThat(statement.invoices.map { it.id })
            .containsExactly("0-inv-old", "a-inv-1", "c-inv-2").inOrder()
    }

    @Test
    fun historyPagingThirtySameDateRowsPage1Page2NoDupNoGap(): Unit = runBlocking {
        // 30 rows, ALL on 2026-03-01, ids row-00..row-29 alternating sale (even)
        // / receipt (odd) so the merged id-asc order is exactly row-00..row-29.
        // Page 1 (loadSize 25) = row-00..row-24 (25 unique), page 2 = row-25..row-29;
        // union == all 30, no duplicates, no gap (Review Focus #3).
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(customer(id = "cust-p", name = "Paging Party"))
        for (n in 0..29) {
            val id = "row-" + "%02d".format(n)
            if (n % 2 == 0) {
                seedInvoice(
                    id, "INV-P%02d".format(n), "2026-03-01", 1_000L + n, 0L,
                    partyId = "cust-p", buyerName = "Paging Party", buyerNameKey = "paging party",
                )
            } else {
                seedReceipt(id, "RCPT-P%02d".format(n), "2026-03-01", 2_000L + n, "cust-p")
            }
        }

        val source = ledgerRepository().historyPagingSource(SEED_ID, "cust-p")
        val page1 = loadHistoryPage(source, key = null, loadSize = 25)
        assertThat(page1.data.map { it.id })
            .containsExactlyElementsIn((0..24).map { "row-" + "%02d".format(it) }).inOrder()
        assertThat(page1.data.map { it.id }).hasSize(25)
        assertThat(page1.prevKey).isNull()
        assertThat(page1.nextKey).isEqualTo(25)

        val page2 = loadHistoryPage(source, key = 25, loadSize = 25)
        assertThat(page2.data.map { it.id })
            .containsExactlyElementsIn((25..29).map { "row-" + "%02d".format(it) }).inOrder()
        assertThat(page2.prevKey).isEqualTo(25)
        assertThat(page2.nextKey).isNull()

        val union = page1.data.map { it.id } + page2.data.map { it.id }
        assertThat(union).containsExactlyElementsIn((0..29).map { "row-" + "%02d".format(it) }).inOrder()
        assertThat(union.toSet()).hasSize(30)

        // The looping reader agrees with the manual two-page walk.
        assertThat(loadAllHistory(source).map { it.id })
            .containsExactlyElementsIn((0..29).map { "row-" + "%02d".format(it) }).inOrder()
    }

    @Test
    fun statementDataAfterReceiptCoversOldestInvoiceKeepsPaidSourceAndTypedAllocations(): Unit = runBlocking {
        // Hand computation (paise):
        // opening gross 300_000. Invoices:
        //   inv-oldest 2026-01-05 grand 100_000 paid 0
        //   inv-newer  2026-01-10 grand 200_000 paid 50_000 due 150_000
        //   inv-tally2 2025-12-01 grand 999_000 paid 0 source='tally' (excluded)
        // Receipt 450_000 allocates oldest-first: opening 300_000 (clears opening),
        //   inv-oldest 100_000 (fully covers it), inv-newer 50_000 -> paid 100_000.
        // Post-receipt: openingDue=0; invoiceDebt = newer due 100_000 (oldest 0);
        //   totalDebtPaise=100_000. Statement sources still carry BOTH app invoices
        //   (fully-paid oldest with paid==grand; builder drops it later) and the
        //   single receipt with typed allocations in rowid order.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(
            customer(
                id = "cust-s", name = "Statement Party", phone = "9111111111",
                openingBalancePaise = 300_000L,
                email = "stmt@example.com", address = "2 Park Street", city = "Kolkata",
                state = "West Bengal", stateCode = "19", gstin = "19AAABB2222C1Z6",
                openingBalanceDate = "2025-12-31", openingBalanceNote = "old balance",
            ),
        )
        seedInvoice("inv-oldest", "INV/20260105/001", "2026-01-05", 100_000L, 0L, partyId = "cust-s", buyerName = "Statement Party", buyerNameKey = "statement party")
        seedInvoice("inv-newer", "INV/20260110/002", "2026-01-10", 200_000L, 50_000L, partyId = "cust-s", buyerName = "Statement Party", buyerNameKey = "statement party")
        seedInvoice("inv-tally2", "INV/20251201/003", "2025-12-01", 999_000L, 0L, partyId = "cust-s", buyerName = "Statement Party", buyerNameKey = "statement party", source = "tally")

        val created = receiptRepository().createReceipt(SEED_ID, Role.ADMIN, receiptInput("cust-s", 450_000L, "stmt-r1")).successResult()
        assertThat(created.totalDebtAfterPaise).isEqualTo(100_000L)

        val data = ledgerRepository().statementData(SEED_ID, "cust-s")
        assertThat(data).isNotNull()
        assertThat(data!!.partyId).isEqualTo("cust-s")
        assertThat(data.name).isEqualTo("Statement Party")
        assertThat(data.phone).isEqualTo("9111111111")
        assertThat(data.email).isEqualTo("stmt@example.com")
        assertThat(data.address).isEqualTo("2 Park Street")
        assertThat(data.city).isEqualTo("Kolkata")
        assertThat(data.state).isEqualTo("West Bengal")
        assertThat(data.stateCode).isEqualTo("19")
        assertThat(data.gstin).isEqualTo("19AAABB2222C1Z6")
        assertThat(data.openingDuePaise).isEqualTo(0L)
        assertThat(data.openingDateIso).isEqualTo("2025-12-31")
        assertThat(data.openingNote).isEqualTo("old balance")
        assertThat(data.totalDebtPaise).isEqualTo(100_000L)
        // Authoritative input agrees with the delegated summary.
        assertThat(data.totalDebtPaise)
            .isEqualTo(partyRepository().customerById(SEED_ID, "cust-s")!!.totalDebtPaise)

        // App invoices only, ALL (incl. fully-paid oldest), tally absent.
        assertThat(data.invoices.map { it.id }).containsExactly("inv-oldest", "inv-newer").inOrder()
        val oldest = data.invoices[0]
        assertThat(oldest.invoiceNo).isEqualTo("INV/20260105/001")
        assertThat(oldest.dateIso).isEqualTo("2026-01-05")
        assertThat(oldest.grandTotalPaise).isEqualTo(100_000L)
        assertThat(oldest.paidPaise).isEqualTo(100_000L)
        val newer = data.invoices[1]
        assertThat(newer.invoiceNo).isEqualTo("INV/20260110/002")
        assertThat(newer.dateIso).isEqualTo("2026-01-10")
        assertThat(newer.grandTotalPaise).isEqualTo(200_000L)
        assertThat(newer.paidPaise).isEqualTo(100_000L)

        // One receipt, allocations grouped in rowid (allocation) order, typed kinds.
        assertThat(data.receipts).hasSize(1)
        val receipt = data.receipts[0]
        assertThat(receipt.id).isEqualTo(created.receiptId)
        assertThat(receipt.receiptNo).isEqualTo(created.receiptNo)
        assertThat(receipt.dateIso).isEqualTo("2026-01-15")
        assertThat(receipt.paymentMode).isEqualTo("Cash")
        assertThat(receipt.allocations).containsExactly(
            StatementAllocationSource(DebtKind.OPENING, null, null, 300_000L),
            StatementAllocationSource(DebtKind.INVOICE, "inv-oldest", "INV/20260105/001", 100_000L),
            StatementAllocationSource(DebtKind.INVOICE, "inv-newer", "INV/20260110/002", 50_000L),
        ).inOrder()

        assertThat(ledgerRepository().statementData(SEED_ID, "nope")).isNull()
    }

    // ---------- helpers ----------

    private fun ledgerRepository(): LedgerRepository = LedgerRepository(
        transactionRunner = TransactionRunner(dbProvider),
        partyDao = db.partyDao(),
        invoiceDao = db.invoiceDao(),
        receiptDao = db.receiptDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        partyRepository = partyRepository(),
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
        permissionAllows = RolePermissions::allows,
    )

    private fun receiptRepository(): ReceiptRepository = ReceiptRepository(
        transactionRunner = TransactionRunner(dbProvider),
        receiptDao = db.receiptDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        invoiceDao = db.invoiceDao(),
        invoiceLineDao = db.invoiceLineDao(),
        invoiceSerialDao = db.invoiceSerialDao(),
        partyDao = db.partyDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
        permissionAllows = RolePermissions::allows,
    )

    private fun receiptInput(partyId: String, amountPaise: Long, key: String): ReceiptCreateInput = ReceiptCreateInput(
        partyId = partyId,
        receiptDateIso = "2026-01-15",
        amountPaise = amountPaise,
        paymentMode = "Cash",
        note = null,
        idempotencyKey = key,
    )

    private fun ReceiptCreateResult.successResult(): ReceiptResult {
        assertThat(this).isInstanceOf(ReceiptCreateResult.Success::class.java)
        return (this as ReceiptCreateResult.Success).result
    }

    private suspend fun loadHistoryPage(
        source: PagingSource<Int, LedgerHistoryRow>,
        key: Int?,
        loadSize: Int,
    ): PagingSource.LoadResult.Page<Int, LedgerHistoryRow> {
        val result = source.load(
            PagingSource.LoadParams.Refresh(key = key, loadSize = loadSize, placeholdersEnabled = false),
        )
        assertThat(result).isInstanceOf(PagingSource.LoadResult.Page::class.java)
        @Suppress("UNCHECKED_CAST")
        return result as PagingSource.LoadResult.Page<Int, LedgerHistoryRow>
    }

    private suspend fun loadAllHistory(source: PagingSource<Int, LedgerHistoryRow>): List<LedgerHistoryRow> {
        val rows = mutableListOf<LedgerHistoryRow>()
        var key: Int? = null
        while (true) {
            val page = loadHistoryPage(source, key, loadSize = 25)
            rows += page.data
            key = page.nextKey ?: break
        }
        return rows
    }

    private suspend fun seedInvoice(
        id: String,
        invoiceNo: String,
        date: String,
        grandTotalPaise: Long,
        amountPaidPaise: Long,
        partyId: String?,
        companyId: String = SEED_ID,
        buyerName: String = "Mixed Party",
        buyerNameKey: String = "mixed party",
        source: String = "app",
        deletedAt: Long? = null,
    ) {
        db.invoiceDao().insert(
            InvoiceEntity(
                id = id, companyId = companyId, invoiceNo = invoiceNo, invoiceDate = date,
                buyerName = buyerName, buyerNameKey = buyerNameKey, buyerContact = null,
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
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
            ),
        )
    }

    private suspend fun seedReceipt(
        id: String,
        receiptNo: String,
        date: String,
        amountPaise: Long,
        partyId: String,
        paymentMode: String = "Cash",
        note: String? = null,
    ) {
        db.receiptDao().insert(
            ReceiptEntity(
                id = id, companyId = SEED_ID, receiptNo = receiptNo, receiptDate = date,
                partyId = partyId, partyName = "Seed Party", partyPhone = null,
                amountPaise = amountPaise, paymentMode = paymentMode, note = note,
                idempotencyKey = "seed-$id", createdAt = 1L, updatedAt = 1L, rowVersion = 1L,
                deletedAt = null,
            ),
        )
    }

    private suspend fun seedAllocation(
        id: String,
        receiptId: String,
        invoiceId: String?,
        allocationType: String,
        invoiceNo: String?,
        amountPaise: Long,
    ) {
        db.receiptAllocationDao().insertAll(
            listOf(
                ReceiptAllocationEntity(
                    id = id, companyId = SEED_ID, receiptId = receiptId, invoiceId = invoiceId,
                    allocationType = allocationType, invoiceNo = invoiceNo, amountPaise = amountPaise,
                    createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
                ),
            ),
        )
    }

    private fun seedCompany(id: String): CompanyEntity = CompanyEntity(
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

    private fun customer(
        id: String = "cust-1",
        companyId: String = SEED_ID,
        name: String = "Jiban Das",
        partyType: String = "customer",
        phone: String? = "9000000001",
        openingBalancePaise: Long = 0L,
        deletedAt: Long? = null,
        email: String? = null,
        address: String? = null,
        city: String? = null,
        state: String? = null,
        stateCode: String? = null,
        gstin: String? = null,
        openingBalanceDate: String? = null,
        openingBalanceNote: String? = null,
    ): PartyEntity = PartyEntity(
        id = id, companyId = companyId, name = name, nameKey = name.trim().lowercase(),
        partyType = partyType,
        parentGroup = if (partyType == "customer") "Sundry Debtors" else "Sundry Creditors",
        balanceType = if (partyType == "customer") "Dr" else "Cr",
        phone = phone, phoneNormalized = phone?.filter { it in '0'..'9' }?.takeLast(10),
        email = email, address = address, city = city, state = state, stateCode = stateCode, gstin = gstin,
        openingBalancePaise = openingBalancePaise, openingBalanceDate = openingBalanceDate,
        openingBalanceNote = openingBalanceNote, currentBalancePaise = 0L, contactPerson = null, notes = null,
        leadTimeDays = null, paymentTerms = null, minOrderQtyMilli = null, isActive = true,
        tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SEED_ID = "seed-company"
        const val OTHER_COMPANY_ID = "other-company"
    }
}
