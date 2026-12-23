package com.shoppi.data.ledger

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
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
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Role
import com.shoppi.model.ledger.LedgerQuery
import com.shoppi.model.ledger.LedgerTypeFilter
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
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LedgerRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_ledger_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_ledger_test_" + suffix + ".db"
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
    fun ledgerListRefreshKeepsEveryPartyInNameOrder(): Unit = runBlocking {
        val repo = ledgerRepository()
        verifyRefresh({ repo.ledgerPagingSource(SEED_ID, LedgerQuery()) }) { it.partyId }
    }

    @Test
    fun ledgerHistoryRefreshKeepsEverySameDayInvoiceInIdOrder(): Unit = runBlocking {
        val repo = ledgerRepository()
        verifyRefresh({ repo.historyPagingSource(SEED_ID, "p100") }) { it.id }
    }

    private suspend fun <T : Any> verifyRefresh(factory: () -> PagingSource<Int, T>, id: (T) -> String) {
        val ids = (100..222).map { "p$it" }
        db.companyDao().insert(seedCompany(SEED_ID))
        db.withTransaction {
            for (key in ids.reversed()) db.partyDao().insert(customer(id = key, name = key, phone = null))
            for (key in ids.reversed()) seedInvoice(key, "INV/$key", "2026-01-01", 100L, 0L, ids.first())
        }
        val old = factory()
        val first = old.load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
        val retained = old.load(PagingSource.LoadParams.Append(first.nextKey!!, 40, false)) as PagingSource.LoadResult.Page
        fun key(page: PagingSource.LoadResult.Page<Int, T>, initial: Int) = old.getRefreshKey(
            PagingState(listOf(page), 7, PagingConfig(20, enablePlaceholders = false, initialLoadSize = initial), 0),
        )
        suspend fun traverse(refresh: Int?, initial: Int, expected: List<String>) {
            val source = factory()
            suspend fun load(params: PagingSource.LoadParams<Int>) =
                source.load(params) as PagingSource.LoadResult.Page
            val center = load(PagingSource.LoadParams.Refresh(refresh, initial, false))
            val result = center.data.map(id).toMutableList()
            var page = center
            while (page.prevKey != null) {
                page = load(PagingSource.LoadParams.Prepend(page.prevKey!!, 17, false))
                check(page.data.isNotEmpty() && result.size < expected.size)
                result.addAll(0, page.data.map(id))
            }
            page = center
            while (page.nextKey != null) {
                page = load(PagingSource.LoadParams.Append(page.nextKey!!, 13, false))
                check(page.data.isNotEmpty() && result.size < expected.size)
                result.addAll(page.data.map(id))
            }
            assertThat(result).containsExactlyElementsIn(expected).inOrder()
        }
        assertThat(key(first, 20)).isEqualTo(0)
        traverse(key(first, 20), 20, ids)
        val deep = key(retained, 20)
        assertThat(deep).isEqualTo(60)
        traverse(deep, 20, ids)
        assertThat(key(retained, 60)).isEqualTo(40)
        traverse(key(retained, 60), 60, ids)
        for (remaining in listOf(37, 0)) {
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                sql.execSQL("DELETE FROM invoices WHERE id >= 'p${100 + remaining}'")
                sql.execSQL("DELETE FROM parties WHERE id >= 'p${100 + remaining}'")
            }
            traverse(deep, 20, ids.take(remaining))
        }
    }

    @Test
    fun twentyAppendsReuseOrderedRowsAndReleaseUnpagedRows() {
        val collected = java.lang.ref.ReferenceQueue<Any>()
        val retained = runBlocking {
            db.companyDao().insert(seedCompany(SEED_ID))
            val ids = (100..539).map { "p$it" }
            db.withTransaction {
                for (id in ids.reversed()) {
                    db.partyDao().insert(customer(id = id, name = id, phone = null))
                }
                for (id in ids.reversed()) {
                    seedInvoice(id, "INV/$id", "2026-01-01", 100L, 0L, ids.first())
                }
            }
            suspend fun <T : Any> checkPages(source: PagingSource<Int, T>, id: (T) -> String):
                Pair<List<List<T>>, java.lang.ref.WeakReference<T>> {
                suspend fun page(n: Int) = (source.load(
                    if (n == 0) PagingSource.LoadParams.Refresh(null, 20, false)
                    else PagingSource.LoadParams.Append(n * 20, 20, false),
                ) as PagingSource.LoadResult.Page).also {
                    assertThat(it.itemsBefore + it.data.size + it.itemsAfter).isEqualTo(ids.size)
                }.data
                val pages = List(21) { page(it) }
                assertThat(pages.flatten().map(id)).containsExactlyElementsIn(ids.take(420)).inOrder()
                assertThat(page(20).last()).isSameInstanceAs(pages.last().last())
                val probe = java.lang.ref.WeakReference<T>(page(21).last(), collected)
                source.invalidate()
                assertThat(source.load(PagingSource.LoadParams.Append(420, 20, false)))
                    .isInstanceOf(PagingSource.LoadResult.Invalid::class.java)
                return pages to probe
            }
            val ledger = ledgerRepository()
            listOf(
                checkPages(partyRepository().customerPagingSource(SEED_ID, "")) { it.summary.partyId },
                checkPages(ledger.ledgerPagingSource(SEED_ID, LedgerQuery())) { it.partyId },
                checkPages(ledger.historyPagingSource(SEED_ID, ids.first())) { it.id },
            )
        }
        runBlocking {
            kotlinx.coroutines.withTimeout(10_000) {
                var count = 0
                while (count < retained.size) {
                    Runtime.getRuntime().gc()
                    kotlinx.coroutines.delay(100)
                    while (collected.poll() != null) count++
                }
            }
        }
        retained.forEach { assertThat(it.first).hasSize(21) }
    }

    @Test
    fun eachInputTableInvalidatesAllThreeSources(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val ledger = ledgerRepository()
        suspend fun verify(write: suspend () -> Unit) {
            val sources = listOf(
                partyRepository().customerPagingSource(SEED_ID, ""),
                ledger.ledgerPagingSource(SEED_ID, LedgerQuery()),
                ledger.historyPagingSource(SEED_ID, "cust-1"),
            )
            sources.forEach {
                assertThat(it.load(PagingSource.LoadParams.Refresh(null, 5, false)))
                    .isInstanceOf(PagingSource.LoadResult.Page::class.java)
            }
            write()
            kotlinx.coroutines.withTimeout(5_000) {
                while (sources.any { !it.invalid }) kotlinx.coroutines.delay(20)
            }
        }
        verify { db.partyDao().insert(customer(openingBalancePaise = 500L)) }
        verify { seedInvoice("inv", "INV/001", "2026-01-01", 200L, 0L, "cust-1") }
        verify {
            receiptRepository().createReceipt(SEED_ID, Role.ADMIN, receiptInput("cust-1", 100L, "payment")).successResult()
        }
        val receipt = db.receiptDao().listForParty(SEED_ID, "cust-1").single()
        verify { db.receiptDao().update(receipt.copy(updatedAt = NOW + 1)) }
        verify { db.receiptAllocationDao().deleteForReceipt(SEED_ID, receipt.id) }
        assertThat(loadAllRows(ledger.ledgerPagingSource(SEED_ID, LedgerQuery())).single().totalDebtPaise)
            .isEqualTo(700L)
    }

    @Test
    fun mixedPartyRowCountsTotalsAndDebtAgreeWithCustomerSummary(): Unit = runBlocking {
        // Hand computation (paise):
        // opening gross 500_000 (Rs 5,000).
        // invoices: Paid grand 100_000/paid 100_000 (due 0, 2026-01-05);
        //   Partial grand 200_000/paid 50_000 (due 150_000, 2026-01-10);
        //   Unpaid grand 75_000/paid 0 (due 75_000, 2026-01-12).
        // salesCount=3, salesTotal=100_000+200_000+75_000=375_000.
        // receipt1 200_000 -> opening only. openingPaid=200_000, openingDue=300_000.
        // receipt2 400_000 -> opening 300_000 (clears it), then oldest due invoice
        //   (Partial) 100_000 -> Partial paid=150_000, due=50_000.
        // receiptCount=2, receiptTotal=200_000+400_000=600_000.
        // openingPaid total=500_000 -> openingDue=max(500_000-500_000,0)=0.
        // invoiceDebt=0+50_000+75_000=125_000. totalDebt=125_000.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(customer(id = "cust-1", name = "Mixed Party", openingBalancePaise = 500_000L))
        seedInvoice("inv-paid", "INV/20260105/001", "2026-01-05", 100_000L, 100_000L, partyId = "cust-1")
        seedInvoice("inv-partial", "INV/20260110/002", "2026-01-10", 200_000L, 50_000L, partyId = "cust-1")
        seedInvoice("inv-unpaid", "INV/20260112/003", "2026-01-12", 75_000L, 0L, partyId = "cust-1")

        receiptRepository().createReceipt(SEED_ID, Role.ADMIN, receiptInput("cust-1", 200_000L, "mix-r1")).successResult()
        val second = receiptRepository().createReceipt(SEED_ID, Role.ADMIN, receiptInput("cust-1", 400_000L, "mix-r2")).successResult()
        assertThat(second.totalDebtAfterPaise).isEqualTo(125_000L)

        val rows = loadAllRows(ledgerRepository().ledgerPagingSource(SEED_ID, LedgerQuery()))
        assertThat(rows).hasSize(1)
        val row = rows[0]
        assertThat(row.partyId).isEqualTo("cust-1")
        assertThat(row.salesCount).isEqualTo(3L)
        assertThat(row.salesTotalPaise).isEqualTo(375_000L)
        assertThat(row.receiptCount).isEqualTo(2L)
        assertThat(row.receiptTotalPaise).isEqualTo(600_000L)
        assertThat(row.totalDebtPaise).isEqualTo(125_000L)

        // Agreement pin (spec Dv2): ledger row debt == customerById summary debt.
        val summary = partyRepository().customerById(SEED_ID, "cust-1")
        assertThat(summary).isNotNull()
        assertThat(summary!!.openingPaidPaise).isEqualTo(500_000L)
        assertThat(summary.openingDuePaise).isEqualTo(0L)
        assertThat(summary.invoiceDebtPaise).isEqualTo(125_000L)
        assertThat(row.totalDebtPaise).isEqualTo(summary.totalDebtPaise)
        assertThat(row.totalDebtPaise).isEqualTo(summary.openingDuePaise + summary.invoiceDebtPaise)
    }

    @Test
    fun unlinkedInvoiceExcludedAndRenamedPartyStillCountedByIdentity(): Unit = runBlocking {
        // Linked invoice grand 100_000 unpaid -> counted.
        // Unlinked invoice (partyId=null, buyer_name_key = party nameKey) grand 555_000
        //   -> excluded from counts/totals/debt (Review Focus #1).
        // After renaming the party (new nameKey), the linked sale still counts by party_id.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(customer(id = "cust-1", name = "Jiban Das", openingBalancePaise = 0L))
        seedInvoice("inv-linked", "INV/20260105/001", "2026-01-05", 100_000L, 0L, partyId = "cust-1", buyerName = "Jiban Das", buyerNameKey = "jiban das")
        seedInvoice("inv-unlinked", "INV/20260106/002", "2026-01-06", 555_000L, 0L, partyId = null, buyerName = "Jiban Das", buyerNameKey = "jiban das")

        val original = ledgerRepository().ledgerPagingSource(SEED_ID, LedgerQuery())
        val before = loadAllRows(original).single()
        assertThat(before.salesCount).isEqualTo(1L)
        assertThat(before.salesTotalPaise).isEqualTo(100_000L)
        assertThat(before.totalDebtPaise).isEqualTo(100_000L)

        val stored = db.partyDao().getById("cust-1")!!
        db.partyDao().update(stored.copy(name = "Jiban Kumar", nameKey = "jiban kumar"))
        // Like Pager, replace the source after Room delivers the rename.
        kotlinx.coroutines.withTimeout(5_000) {
            while (!original.invalid) kotlinx.coroutines.delay(20)
        }

        val after = loadAllRows(ledgerRepository().ledgerPagingSource(SEED_ID, LedgerQuery())).single()
        assertThat(after.name).isEqualTo("Jiban Kumar")
        assertThat(after.salesCount).isEqualTo(1L)
        assertThat(after.salesTotalPaise).isEqualTo(100_000L)
        assertThat(after.totalDebtPaise).isEqualTo(100_000L)
        assertThat(partyRepository().customerById(SEED_ID, "cust-1")!!.totalDebtPaise).isEqualTo(100_000L)
    }

    @Test
    fun tallyAndDeletedInvoicesExcludedFromLedgerRow(): Unit = runBlocking {
        // cust-1: live app invoice 100_000 unpaid (counted); party-linked tally invoice
        //   555_000 unpaid source="tally" (excluded per Dv3 source='app'); party-linked
        //   app invoice 777_000 unpaid with deletedAt set (excluded, live-only).
        //   -> salesCount=1, salesTotalPaise=100_000, totalDebtPaise=100_000.
        // cust-2: only a tally invoice 222_000 unpaid -> salesCount=0, salesTotal=0, debt=0.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(customer(id = "cust-1", name = "Tally Party", openingBalancePaise = 0L))
        db.partyDao().insert(customer(id = "cust-2", name = "Only Tally", openingBalancePaise = 0L))
        seedInvoice("inv-app", "INV/20260105/001", "2026-01-05", 100_000L, 0L, partyId = "cust-1")
        seedInvoice("inv-tally", "INV/20260106/002", "2026-01-06", 555_000L, 0L, partyId = "cust-1", source = "tally")
        seedInvoice("inv-deleted", "INV/20260107/003", "2026-01-07", 777_000L, 0L, partyId = "cust-1", deletedAt = 999L)
        seedInvoice("inv-only-tally", "INV/20260108/004", "2026-01-08", 222_000L, 0L, partyId = "cust-2", source = "tally")

        val rowsById = loadAllRows(ledgerRepository().ledgerPagingSource(SEED_ID, LedgerQuery()))
            .associateBy { it.partyId }
        assertThat(rowsById.keys).containsExactly("cust-1", "cust-2")

        val row1 = rowsById.getValue("cust-1")
        assertThat(row1.salesCount).isEqualTo(1L)
        assertThat(row1.salesTotalPaise).isEqualTo(100_000L)
        assertThat(row1.receiptCount).isEqualTo(0L)
        assertThat(row1.totalDebtPaise).isEqualTo(100_000L)
        assertThat(partyRepository().customerById(SEED_ID, "cust-1")!!.totalDebtPaise).isEqualTo(100_000L)

        val row2 = rowsById.getValue("cust-2")
        assertThat(row2.salesCount).isEqualTo(0L)
        assertThat(row2.salesTotalPaise).isEqualTo(0L)
        assertThat(row2.totalDebtPaise).isEqualTo(0L)
        assertThat(partyRepository().customerById(SEED_ID, "cust-2")!!.totalDebtPaise).isEqualTo(0L)
    }

    @Test
    fun headerTotalsCompanyScopedAndDebtorCountOnlyPositive(): Unit = runBlocking {
        // Company A: cust-a1 opening 100_000 (debt 100_000); cust-a2 unpaid invoice 50_000
        //   (debt 50_000); cust-a3 fully-paid invoice 20_000/20_000 (debt 0).
        //   A supplier (opening 99_999_999) and a tombstoned customer (888_888) are excluded.
        //   -> customerCount=3, totalDebt=150_000, debtorCount=2.
        // Company B: cust-b1 opening 777_000; cust-b2 zero -> (2, 777_000, 1).
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(customer(id = "cust-a1", companyId = SEED_ID, name = "A One", openingBalancePaise = 100_000L))
        db.partyDao().insert(customer(id = "cust-a2", companyId = SEED_ID, name = "A Two", openingBalancePaise = 0L))
        db.partyDao().insert(customer(id = "cust-a3", companyId = SEED_ID, name = "A Three", openingBalancePaise = 0L))
        db.partyDao().insert(customer(id = "supp-1", companyId = SEED_ID, name = "A Supplier", partyType = "supplier", openingBalancePaise = 99_999_999L))
        db.partyDao().insert(customer(id = "cust-del", companyId = SEED_ID, name = "A Deleted", openingBalancePaise = 888_888L, deletedAt = 999L))
        seedInvoice("inv-a2", "INV/20260105/001", "2026-01-05", 50_000L, 0L, partyId = "cust-a2", companyId = SEED_ID)
        seedInvoice("inv-a3", "INV/20260105/002", "2026-01-05", 20_000L, 20_000L, partyId = "cust-a3", companyId = SEED_ID)
        db.partyDao().insert(customer(id = "cust-b1", companyId = OTHER_COMPANY_ID, name = "B One", openingBalancePaise = 777_000L))
        db.partyDao().insert(customer(id = "cust-b2", companyId = OTHER_COMPANY_ID, name = "B Two", openingBalancePaise = 0L))

        val ledger = ledgerRepository()
        val parties = partyRepository()
        for (company in listOf(SEED_ID, OTHER_COMPANY_ID)) {
            val expected = if (company == SEED_ID) listOf("cust-a1", "cust-a3", "cust-a2")
                else listOf("cust-b1", "cust-b2")
            assertThat(loadAllRows(ledger.ledgerPagingSource(company, LedgerQuery())).map { it.partyId })
                .containsExactlyElementsIn(expected).inOrder()
            val customers = parties.customerPagingSource(company, "").load(
                PagingSource.LoadParams.Refresh(null, 10, false),
            ) as PagingSource.LoadResult.Page
            assertThat(customers.data.map { it.summary.partyId }).containsExactlyElementsIn(expected)
            val history = ledger.historyPagingSource(company, "cust-a2").load(
                PagingSource.LoadParams.Refresh(null, 10, false),
            ) as PagingSource.LoadResult.Page
            assertThat(history.data.map { it.id }).isEqualTo(if (company == SEED_ID) listOf("inv-a2") else emptyList())
        }
        val totalsA = ledger.observeHeaderTotals(SEED_ID).first()
        assertThat(totalsA.customerCount).isEqualTo(3)
        assertThat(totalsA.totalDebtPaise).isEqualTo(150_000L)
        assertThat(totalsA.debtorCount).isEqualTo(2)

        val totalsB = ledgerRepository().observeHeaderTotals(OTHER_COMPANY_ID).first()
        assertThat(totalsB.customerCount).isEqualTo(2)
        assertThat(totalsB.totalDebtPaise).isEqualTo(777_000L)
        assertThat(totalsB.debtorCount).isEqualTo(1)
    }

    @Test
    fun pagingChipsDebtOnlyAndDirtySearch(): Unit = runBlocking {
        // 30 customers Cust01..Cust30 (name-asc = numeric order).
        // cust-01: Paid invoice 30_000/30_000 -> sales 1, receipts 0, debt 0.
        // cust-02: opening 100_000, receipt 40_000 -> sales 0, receipts 1, debt 60_000.
        // cust-03: opening 100_000, unpaid invoice 80_000, receipt 100_000 (to opening)
        //   -> sales 1, receipts 1, debt 80_000.
        // cust-04..30: no activity, debt 0.
        db.companyDao().insert(seedCompany(SEED_ID))
        for (n in 1..30) {
            val opening = if (n == 2 || n == 3) 100_000L else 0L
            db.partyDao().insert(
                customer(
                    id = "cust-%02d".format(n),
                    name = "Cust" + "%02d".format(n),
                    phone = "90000000" + "%02d".format(n),
                    openingBalancePaise = opening,
                ),
            )
        }
        seedInvoice("inv-c01", "INV/20260102/001", "2026-01-02", 30_000L, 30_000L, partyId = "cust-01")
        seedInvoice("inv-c03", "INV/20260103/002", "2026-01-03", 80_000L, 0L, partyId = "cust-03")
        receiptRepository().createReceipt(SEED_ID, Role.ADMIN, receiptInput("cust-02", 40_000L, "pg-r2")).successResult()
        receiptRepository().createReceipt(SEED_ID, Role.ADMIN, receiptInput("cust-03", 100_000L, "pg-r3")).successResult()

        val repo = ledgerRepository()
        val source = repo.ledgerPagingSource(SEED_ID, LedgerQuery())
        val page1 = loadPage(source, key = null, loadSize = 25)
        assertThat(page1.data.map { it.name }).containsExactlyElementsIn((1..25).map { "Cust" + "%02d".format(it) }).inOrder()
        assertThat(page1.prevKey).isNull()
        assertThat(page1.nextKey).isEqualTo(25)
        val page2 = loadPage(source, key = 25, loadSize = 25)
        assertThat(page2.data.map { it.name }).containsExactlyElementsIn((26..30).map { "Cust" + "%02d".format(it) }).inOrder()
        assertThat(page2.prevKey).isEqualTo(25)
        assertThat(page2.nextKey).isNull()

        val salesOnly = loadAllRows(repo.ledgerPagingSource(SEED_ID, LedgerQuery(filter = LedgerTypeFilter.SALES_ONLY)))
        assertThat(salesOnly.map { it.partyId }).containsExactly("cust-01")

        val receiptOnly = loadAllRows(repo.ledgerPagingSource(SEED_ID, LedgerQuery(filter = LedgerTypeFilter.RECEIPT_ONLY)))
        assertThat(receiptOnly.map { it.partyId }).containsExactly("cust-02")

        val both = loadAllRows(repo.ledgerPagingSource(SEED_ID, LedgerQuery(filter = LedgerTypeFilter.BOTH)))
        assertThat(both.map { it.partyId }).containsExactly("cust-03")

        val debtOnly = loadAllRows(repo.ledgerPagingSource(SEED_ID, LedgerQuery(debtOnly = true)))
        assertThat(debtOnly.map { it.partyId }).containsExactly("cust-02", "cust-03").inOrder()

        // Dirty search: "(" and "," sanitise to empty -> match the whole live universe,
        // no crash, no widening beyond the 30 live customers.
        assertThat(loadAllRows(repo.ledgerPagingSource(SEED_ID, LedgerQuery(search = "(")))).hasSize(30)
        assertThat(loadAllRows(repo.ledgerPagingSource(SEED_ID, LedgerQuery(search = ",")))).hasSize(30)
        assertThat(loadAllRows(repo.ledgerPagingSource(SEED_ID, LedgerQuery(search = "cust01"))).map { it.partyId })
            .containsExactly("cust-01")
        // Comma becomes a space (not removal): "Cust 01" matches no name.
        assertThat(loadAllRows(repo.ledgerPagingSource(SEED_ID, LedgerQuery(search = "Cust,01")))).isEmpty()
    }

    @Test
    fun headerTotalsReEmitAfterReceiptRecorded(): Unit = runBlocking {
        // opening 100_000 + unpaid invoice 50_000 -> initial total 150_000.
        // receipt 50_000 -> opening only -> total 100_000.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(customer(id = "cust-1", name = "Reactive Party", openingBalancePaise = 100_000L))
        seedInvoice("inv-1", "INV/20260105/001", "2026-01-05", 50_000L, 0L, partyId = "cust-1")

        val initial = ledgerRepository().observeHeaderTotals(SEED_ID).first()
        assertThat(initial.totalDebtPaise).isEqualTo(150_000L)
        assertThat(initial.debtorCount).isEqualTo(1)

        val updatedDeferred = async {
            ledgerRepository().observeHeaderTotals(SEED_ID).first { it.totalDebtPaise == 100_000L }
        }
        delay(500L)
        receiptRepository().createReceipt(SEED_ID, Role.ADMIN, receiptInput("cust-1", 50_000L, "react-r1")).successResult()
        val updated = withTimeout(10_000L) { updatedDeferred.await() }
        assertThat(updated.customerCount).isEqualTo(1)
        assertThat(updated.totalDebtPaise).isEqualTo(100_000L)
        assertThat(updated.debtorCount).isEqualTo(1)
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

    private suspend fun loadPage(
        source: PagingSource<Int, LedgerListRow>,
        key: Int?,
        loadSize: Int,
    ): PagingSource.LoadResult.Page<Int, LedgerListRow> {
        val result = source.load(
            PagingSource.LoadParams.Refresh(key = key, loadSize = loadSize, placeholdersEnabled = false),
        )
        assertThat(result).isInstanceOf(PagingSource.LoadResult.Page::class.java)
        @Suppress("UNCHECKED_CAST")
        return result as PagingSource.LoadResult.Page<Int, LedgerListRow>
    }

    private suspend fun loadAllRows(source: PagingSource<Int, LedgerListRow>): List<LedgerListRow> {
        val rows = mutableListOf<LedgerListRow>()
        var key: Int? = null
        while (true) {
            val page = loadPage(source, key, loadSize = 25)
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
    ): PartyEntity = PartyEntity(
        id = id, companyId = companyId, name = name, nameKey = name.trim().lowercase(),
        partyType = partyType,
        parentGroup = if (partyType == "customer") "Sundry Debtors" else "Sundry Creditors",
        balanceType = if (partyType == "customer") "Dr" else "Cr",
        phone = phone, phoneNormalized = phone?.filter { it in '0'..'9' }?.takeLast(10),
        email = null, address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = openingBalancePaise, openingBalanceDate = null,
        openingBalanceNote = null, currentBalancePaise = 0L, contactPerson = null, notes = null,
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
