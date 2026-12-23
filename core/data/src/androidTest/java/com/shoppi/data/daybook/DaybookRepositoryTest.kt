package com.shoppi.data.daybook

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookPreset
import com.shoppi.model.daybook.DaybookQuery
import com.shoppi.model.daybook.DaybookTypeFilter
import com.shoppi.model.daybook.daybookRangeFor
import com.shoppi.model.daybook.daybookTotals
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
import java.time.LocalDate

/**
 * M15 Task 6: DaybookRepository reads over direct VoucherDao.insert
 * fixtures (synthetic rows only). PagingSource is exercised through
 * direct load() calls (ReceiptReverseAndReadsTest loadAllPages
 * pattern); the header Flow uses bounded first()/withTimeout awaits.
 */
@RunWith(AndroidJUnit4::class)
class DaybookRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_daybook_repo_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_daybook_repo_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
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
    fun rangeBoundsAreInclusiveForTodayMonthAllAndCustom(): Unit = runBlocking {
        seedCompaniesAndParties()
        insertVoucher(voucher(id = "v-before", voucherDate = "2025-12-31", voucherNumber = "V/BEFORE"))
        insertVoucher(
            voucher(
                id = "v-month-start", voucherDate = "2026-01-01", voucherNumber = "V/START",
                narration = "Paid via UPI bank", paymentMode = "UPI", source = "tally",
                tallyGuid = "guid-1",
            ),
        )
        insertVoucher(voucher(id = "v-today", voucherDate = "2026-01-15", voucherNumber = "V/TODAY"))
        insertVoucher(voucher(id = "v-after", voucherDate = "2026-01-16", voucherNumber = "V/AFTER"))
        val repository = repository()
        val today = LocalDate.of(2026, 1, 15)

        val todayRange = daybookRangeFor(DaybookPreset.TODAY, today)
        val todayRows = repository.allFiltered(
            SEED_ID, DaybookQuery(fromIso = todayRange.fromIso, toIso = todayRange.toIso),
        )
        assertThat(todayRows.map { it.id }).containsExactly("v-today").inOrder()

        val monthRange = daybookRangeFor(DaybookPreset.MONTH, today)
        val monthRows = repository.allFiltered(
            SEED_ID, DaybookQuery(fromIso = monthRange.fromIso, toIso = monthRange.toIso),
        )
        // Both bounds inclusive; newest first.
        assertThat(monthRows.map { it.id }).containsExactly("v-today", "v-month-start").inOrder()

        val allRange = daybookRangeFor(DaybookPreset.ALL, today)
        val allRows = repository.allFiltered(
            SEED_ID, DaybookQuery(fromIso = allRange.fromIso, toIso = allRange.toIso),
        )
        assertThat(allRows.map { it.id }).containsExactly(
            "v-after", "v-today", "v-month-start", "v-before",
        ).inOrder()

        // Custom preset has no computed range; explicit bounds include both ends.
        val customRows = repository.allFiltered(
            SEED_ID, DaybookQuery(fromIso = "2025-12-31", toIso = "2026-01-01"),
        )
        assertThat(customRows.map { it.id }).containsExactly("v-month-start", "v-before").inOrder()

        // Open-ended bounds.
        val fromOnly = repository.allFiltered(SEED_ID, DaybookQuery(fromIso = "2026-01-16"))
        assertThat(fromOnly.map { it.id }).containsExactly("v-after").inOrder()
        val toOnly = repository.allFiltered(SEED_ID, DaybookQuery(toIso = "2026-01-01"))
        assertThat(toOnly.map { it.id }).containsExactly("v-month-start", "v-before").inOrder()

        // Paging path applies the same bounds (month here).
        val paged = loadAll(
            repository.pagingSource(
                SEED_ID, DaybookQuery(fromIso = monthRange.fromIso, toIso = monthRange.toIso),
            ),
        )
        assertThat(paged.map { it.id }).containsExactly("v-today", "v-month-start").inOrder()

        // Verbatim mapping: date, narration->particulars, payment mode, source/guid.
        val start = allRows.single { it.id == "v-month-start" }
        assertThat(start.dateIso).isEqualTo("2026-01-01")
        assertThat(start.particulars).isEqualTo("Paid via UPI bank")
        assertThat(start.storedPaymentMode).isEqualTo("UPI")
        assertThat(start.source).isEqualTo("tally")
        assertThat(start.tallyGuid).isEqualTo("guid-1")
        assertThat(start.companyId).isEqualTo(SEED_ID)
        assertThat(start.voucherType).isEqualTo("Sales")
        assertThat(start.voucherNumber).isEqualTo("V/START")
        assertThat(start.partyName).isEqualTo("Acme Traders")
        assertThat(start.totalAmountPaise).isEqualTo(118_000L)
    }

    @Test
    fun reversedRangeYieldsEmptyPagingAllFilteredAndZeroHeader(): Unit = runBlocking {
        seedCompaniesAndParties()
        insertVoucher(voucher(id = "v-1", voucherDate = "2026-01-10"))
        insertVoucher(voucher(id = "v-2", voucherDate = "2026-01-20"))
        val repository = repository()
        val query = DaybookQuery(fromIso = "2026-02-01", toIso = "2026-01-01")
        assertThat(query.isReversedRange).isTrue()

        assertThat(repository.allFiltered(SEED_ID, query)).isEmpty()

        val page = loadPage(repository.pagingSource(SEED_ID, query), key = null, loadSize = 50)
        assertThat(page.data).isEmpty()
        assertThat(page.prevKey).isNull()
        assertThat(page.nextKey).isNull()

        val header = withTimeout(10_000L) { repository.observeHeader(SEED_ID, query).first() }
        assertThat(header).isEqualTo(
            DaybookHeader(debitPaise = 0L, creditPaise = 0L, filteredCount = 0, rangeCount = 0),
        )
    }

    @Test
    fun typeChipsFilterCaseInsensitivelyAndUnknownOnlyUnderAll(): Unit = runBlocking {
        seedCompaniesAndParties()
        insertVoucher(voucher(id = "v-sales", voucherType = "sales", voucherDate = "2026-01-10"))
        insertVoucher(voucher(id = "v-purchase", voucherType = "Purchase", voucherDate = "2026-01-11"))
        insertVoucher(voucher(id = "v-payment", voucherType = "Payment", voucherDate = "2026-01-12"))
        insertVoucher(voucher(id = "v-receipt", voucherType = "Receipt", voucherDate = "2026-01-13"))
        insertVoucher(voucher(id = "v-journal", voucherType = "Journal Entry", voucherDate = "2026-01-14"))
        val repository = repository()

        fun ids(type: DaybookTypeFilter): List<String> = runBlocking {
            repository.allFiltered(SEED_ID, DaybookQuery(type = type)).map { it.id }
        }
        // Stored lowercase "sales" matches the Sales chip case-insensitively.
        assertThat(ids(DaybookTypeFilter.SALES)).containsExactly("v-sales").inOrder()
        assertThat(ids(DaybookTypeFilter.PURCHASE)).containsExactly("v-purchase").inOrder()
        assertThat(ids(DaybookTypeFilter.PAYMENT)).containsExactly("v-payment").inOrder()
        assertThat(ids(DaybookTypeFilter.RECEIPT)).containsExactly("v-receipt").inOrder()
        // Unknown type appears under All only (newest first).
        assertThat(ids(DaybookTypeFilter.ALL)).containsExactly(
            "v-journal", "v-receipt", "v-payment", "v-purchase", "v-sales",
        ).inOrder()

        // Paging path applies the same chip.
        val pagedSales = loadAll(
            repository.pagingSource(SEED_ID, DaybookQuery(type = DaybookTypeFilter.SALES)),
        )
        assertThat(pagedSales.map { it.id }).containsExactly("v-sales").inOrder()
    }

    @Test
    fun searchMatchesPartyNumberAndNarrationWithTrimAndLiteralWildcards(): Unit = runBlocking {
        seedCompaniesAndParties()
        insertVoucher(
            voucher(
                id = "v-party", voucherNumber = "S/001", voucherDate = "2026-01-10",
                partyName = "Acme Traders", narration = "Goods sold",
            ),
        )
        insertVoucher(
            voucher(
                id = "v-number", voucherNumber = "INV-ACME-77", voucherDate = "2026-01-09",
                partyName = "Beta Stores", narration = "Services rendered",
            ),
        )
        insertVoucher(
            voucher(
                id = "v-narration", voucherNumber = "P/009", voucherDate = "2026-01-08",
                partyName = "Gamma Stores", narration = "Paid Acme dues",
            ),
        )
        insertVoucher(
            voucher(
                id = "v-pct", voucherNumber = "S/010", voucherDate = "2026-01-07",
                partyName = "100% Traders", narration = "Percent row",
            ),
        )
        insertVoucher(
            voucher(
                id = "v-pct-decoy", voucherNumber = "S/011", voucherDate = "2026-01-06",
                partyName = "1000 Traders", narration = "Decoy row",
            ),
        )
        insertVoucher(
            voucher(
                id = "v-underscore", voucherNumber = "S/012", voucherDate = "2026-01-05",
                partyName = "A_B Stores", narration = "Underscore row",
            ),
        )
        insertVoucher(
            voucher(
                id = "v-underscore-decoy", voucherNumber = "S/013", voucherDate = "2026-01-04",
                partyName = "AXB Stores", narration = "Decoy row",
            ),
        )
        val repository = repository()

        suspend fun searchIds(search: String): List<String> =
            repository.allFiltered(SEED_ID, DaybookQuery(search = search)).map { it.id }

        // Party, number, and narration hits; case-insensitive.
        assertThat(searchIds("acme")).containsExactly("v-party", "v-number", "v-narration").inOrder()
        // Surrounding whitespace is trimmed and does not narrow rows.
        assertThat(searchIds("  ACME  ")).containsExactly("v-party", "v-number", "v-narration").inOrder()
        // % and _ from the user are literal, not LIKE wildcards.
        assertThat(searchIds("100%")).containsExactly("v-pct").inOrder()
        assertThat(searchIds("a_b")).containsExactly("v-underscore").inOrder()
        assertThat(searchIds("zzz-no-match")).isEmpty()
        assertThat(searchIds("")).hasSize(7)

        // Paging path applies the same escaped search.
        val paged = loadAll(repository.pagingSource(SEED_ID, DaybookQuery(search = "acme")))
        assertThat(paged.map { it.id }).containsExactly("v-party", "v-number", "v-narration").inOrder()
    }

    @Test
    fun pagingFiftyOneRowsNoDupGapWithPrevNextKeys(): Unit = runBlocking {
        seedCompaniesAndParties()
        for (i in 1..51) {
            val suffix = i.toString().padStart(3, '0')
            insertVoucher(
                voucher(
                    id = "v-$suffix", voucherNumber = "N/$suffix", voucherDate = "2026-01-15",
                    narration = "Row $suffix",
                ),
            )
        }
        val repository = repository()
        val source = repository.pagingSource(SEED_ID, DaybookQuery())

        // Same date for all rows: order is id DESC.
        val firstPage = loadPage(source, key = null, loadSize = 50)
        assertThat(firstPage.data).hasSize(50)
        assertThat(firstPage.data.map { it.id }.first()).isEqualTo("v-051")
        assertThat(firstPage.data.map { it.id }.last()).isEqualTo("v-002")
        assertThat(firstPage.prevKey).isNull()
        assertThat(firstPage.nextKey).isEqualTo(50)

        val secondPage = loadPage(source, key = 50, loadSize = 50)
        assertThat(secondPage.data.map { it.id }).containsExactly("v-001").inOrder()
        assertThat(secondPage.prevKey).isEqualTo(50)
        assertThat(secondPage.nextKey).isNull()

        val smallLoad = loadPage(source, key = null, loadSize = 10)
        assertThat(smallLoad.data).hasSize(10)
        assertThat(smallLoad.nextKey).isEqualTo(10)

        // Chained loads cover every row exactly once, matching the export order.
        val chained = loadAll(repository.pagingSource(SEED_ID, DaybookQuery()))
        assertThat(chained).hasSize(51)
        assertThat(chained.map { it.id }.distinct()).hasSize(51)
        assertThat(chained.map { it.id }).containsExactlyElementsIn(
            repository.allFiltered(SEED_ID, DaybookQuery()).map { it.id },
        ).inOrder()
    }

    @Test
    fun refreshAfterPageDropsAndShrinkMatchesExport(): Unit = runBlocking {
        seedCompaniesAndParties()
        for (i in 1..123) {
            val suffix = i.toString().padStart(3, '0')
            insertVoucher(voucher(id = "v-$suffix", voucherNumber = "N/$suffix"))
        }
        val repo = repository()
        val query = DaybookQuery()
        val source = repo.pagingSource(SEED_ID, query)
        val ids = repo.allFiltered(SEED_ID, query).map { it.id }
        assertThat(ids.distinct()).hasSize(123)
        suspend fun key(start: Int, initial: Int): Int? {
            val config = PagingConfig(pageSize = 20, initialLoadSize = initial, enablePlaceholders = false)
            return source.getRefreshKey(PagingState(listOf(loadPage(source, start, 20)), 7, config, 0))
        }
        assertThat(key(0, 20)).isEqualTo(0)
        assertThat(key(60, 20)).isEqualTo(60)
        val refreshKey = key(60, 60)
        assertThat(refreshKey).isEqualTo(40)
        val middle = loadPage(source, refreshKey, 60)
        assertThat(middle.data.map { it.id }).containsExactlyElementsIn(ids.subList(40, 100)).inOrder()
        val rows = middle.data.toMutableList()
        var page = middle
        repeat(3) {
            val boundary = requireNotNull(page.prevKey)
            page = source.load(PagingSource.LoadParams.Prepend(boundary, 17, false))
                as PagingSource.LoadResult.Page<Int, DaybookEntry>
            assertThat(page.data).hasSize(minOf(17, boundary))
            assertThat(page.nextKey).isEqualTo(boundary)
            rows.addAll(0, page.data)
        }
        assertThat(page.prevKey).isNull()
        page = middle
        repeat(2) {
            page = source.load(PagingSource.LoadParams.Append(requireNotNull(page.nextKey), 13, false))
                as PagingSource.LoadResult.Page<Int, DaybookEntry>
            assertThat(page.data).hasSize(minOf(13, ids.size - rows.size))
            rows.addAll(page.data)
        }
        assertThat(page.nextKey).isNull()
        assertThat(rows.map { it.id }).containsExactlyElementsIn(ids).inOrder()

        db.openHelper.writableDatabase.execSQL("DELETE FROM vouchers WHERE id > 'v-037'")
        val remaining = repo.allFiltered(SEED_ID, query).map { it.id }
        assertThat(remaining).hasSize(37)
        val tail = loadPage(source, 60, 20)
        assertThat(tail.data.map { it.id }).containsExactlyElementsIn(remaining.takeLast(20)).inOrder()
        assertThat(tail.prevKey).isEqualTo(17)
        assertThat(tail.nextKey).isNull()
        db.openHelper.writableDatabase.execSQL("DELETE FROM vouchers")
        val empty = loadPage(source, 60, 20)
        assertThat(empty.data).isEmpty()
        assertThat(empty.prevKey).isNull()
        assertThat(empty.nextKey).isNull()
    }

    @Test
    fun totalsShrinkWithFiltersWhileRangeCountStaysRangeOnly(): Unit = runBlocking {
        seedCompaniesAndParties()
        insertVoucher(
            voucher(
                id = "t-sales", voucherType = "Sales", voucherDate = "2026-01-10",
                partyName = "Acme Traders", totalAmountPaise = 10_000L,
            ),
        )
        insertVoucher(
            voucher(
                id = "t-payment", voucherType = "Payment", voucherDate = "2026-01-11",
                partyName = "Beta Stores", totalAmountPaise = 5_000L,
            ),
        )
        insertVoucher(
            voucher(
                id = "t-purchase", voucherType = "Purchase", voucherDate = "2026-01-12",
                partyName = "Beta Stores", totalAmountPaise = 3_000L,
            ),
        )
        insertVoucher(
            voucher(
                id = "t-receipt", voucherType = "Receipt", voucherDate = "2026-01-13",
                partyName = "Beta Stores", totalAmountPaise = 2_000L,
            ),
        )
        insertVoucher(
            voucher(
                id = "t-sales-neg", voucherType = "Sales", voucherDate = "2026-01-14",
                partyName = "Beta Stores", totalAmountPaise = -4_000L,
            ),
        )
        insertVoucher(
            voucher(
                id = "t-receipt-zero", voucherType = "Receipt", voucherDate = "2026-01-15",
                partyName = "Beta Stores", totalAmountPaise = 0L,
            ),
        )
        insertVoucher(
            voucher(
                id = "t-journal", voucherType = "Journal Entry", voucherDate = "2026-01-16",
                partyName = "Beta Stores", totalAmountPaise = 700L,
            ),
        )
        insertVoucher(
            voucher(
                id = "t-feb-sales", voucherType = "Sales", voucherDate = "2026-02-01",
                partyName = "Acme Traders", totalAmountPaise = 99_999L,
            ),
        )
        val repository = repository()
        val january = DaybookQuery(fromIso = "2026-01-01", toIso = "2026-01-31")

        // Dr = Sales/Payment positive (10_000 + 5_000); Cr = others positive
        // (3_000 + 2_000 + 700); <=0 rows contribute 0 but still count.
        val header = withTimeout(10_000L) { repository.observeHeader(SEED_ID, january).first() }
        assertThat(header).isEqualTo(
            DaybookHeader(debitPaise = 15_000L, creditPaise = 5_700L, filteredCount = 7, rangeCount = 7),
        )

        // SQL totals agree with the pure-model totals over the same rows.
        val modelTotals = daybookTotals(repository.allFiltered(SEED_ID, january))
        assertThat(header.debitPaise).isEqualTo(modelTotals.debitPaise)
        assertThat(header.creditPaise).isEqualTo(modelTotals.creditPaise)
        assertThat(header.filteredCount).isEqualTo(modelTotals.voucherCount)

        // Type chip shrinks the filtered totals/count; rangeCount is untouched.
        val salesHeader = withTimeout(10_000L) {
            repository.observeHeader(
                SEED_ID, january.copy(type = DaybookTypeFilter.SALES),
            ).first()
        }
        assertThat(salesHeader).isEqualTo(
            DaybookHeader(debitPaise = 10_000L, creditPaise = 0L, filteredCount = 2, rangeCount = 7),
        )

        // Search likewise shrinks filtered totals/count only.
        val searchHeader = withTimeout(10_000L) {
            repository.observeHeader(SEED_ID, january.copy(search = "acme")).first()
        }
        assertThat(searchHeader).isEqualTo(
            DaybookHeader(debitPaise = 10_000L, creditPaise = 0L, filteredCount = 1, rangeCount = 7),
        )

        val noMatchHeader = withTimeout(10_000L) {
            repository.observeHeader(SEED_ID, january.copy(search = "zzz-no-match")).first()
        }
        assertThat(noMatchHeader).isEqualTo(
            DaybookHeader(debitPaise = 0L, creditPaise = 0L, filteredCount = 0, rangeCount = 7),
        )
    }

    @Test
    fun backlinksCarryInvoiceAndReceiptIdsAndNullWhenMissing(): Unit = runBlocking {
        seedCompaniesAndParties()
        insertVoucher(voucher(id = "bv-sales", voucherType = "Sales", voucherDate = "2026-01-10"))
        insertVoucher(voucher(id = "bv-receipt", voucherType = "Receipt", voucherDate = "2026-01-11"))
        insertVoucher(voucher(id = "bv-purchase", voucherType = "Purchase", voucherDate = "2026-01-12"))
        db.invoiceDao().insert(
            invoice(id = "inv-1", companyId = SEED_ID, partyId = "party-1", voucherId = "bv-sales"),
        )
        db.receiptDao().insert(
            receipt(id = "rec-1", partyId = "party-1", voucherId = "bv-receipt"),
        )
        // Cross-company decoy pointing at bv-purchase must not join.
        db.invoiceDao().insert(
            invoice(id = "inv-other", companyId = OTHER_ID, partyId = "party-2", voucherId = "bv-purchase"),
        )
        val repository = repository()

        val entries = repository.allFiltered(SEED_ID, DaybookQuery()).associateBy { it.id }
        assertThat(entries.getValue("bv-sales").invoiceId).isEqualTo("inv-1")
        assertThat(entries.getValue("bv-sales").receiptId).isNull()
        assertThat(entries.getValue("bv-receipt").receiptId).isEqualTo("rec-1")
        assertThat(entries.getValue("bv-receipt").invoiceId).isNull()
        assertThat(entries.getValue("bv-purchase").invoiceId).isNull()
        assertThat(entries.getValue("bv-purchase").receiptId).isNull()
    }

    @Test
    fun companyIsolationExcludesOtherCompanyRowsEverywhere(): Unit = runBlocking {
        seedCompaniesAndParties()
        insertVoucher(
            voucher(id = "c1-voucher", voucherNumber = "C1/001", voucherDate = "2026-01-10"),
        )
        insertVoucher(
            voucher(
                id = "c2-voucher", companyId = OTHER_ID, partyId = "party-2",
                partyName = "Other Stores", voucherNumber = "C2/001", voucherDate = "2026-01-11",
            ),
        )
        val repository = repository()

        assertThat(repository.allFiltered(SEED_ID, DaybookQuery()).map { it.id })
            .containsExactly("c1-voucher").inOrder()
        assertThat(repository.allFiltered(OTHER_ID, DaybookQuery()).map { it.id })
            .containsExactly("c2-voucher").inOrder()

        val paged = loadAll(repository.pagingSource(SEED_ID, DaybookQuery()))
        assertThat(paged.map { it.id }).containsExactly("c1-voucher").inOrder()

        val header = withTimeout(10_000L) {
            repository.observeHeader(SEED_ID, DaybookQuery()).first()
        }
        assertThat(header.filteredCount).isEqualTo(1)
        assertThat(header.rangeCount).isEqualTo(1)
    }

    @Test
    fun headerFlowReEmitsAfterEachInsert(): Unit = runBlocking {
        seedCompaniesAndParties()
        val repository = repository()
        val query = DaybookQuery()

        val initial = withTimeout(10_000L) { repository.observeHeader(SEED_ID, query).first() }
        assertThat(initial).isEqualTo(
            DaybookHeader(debitPaise = 0L, creditPaise = 0L, filteredCount = 0, rangeCount = 0),
        )

        // Subscribe before the insert (house pattern): the write must
        // re-emit updated totals. first-with-predicate skips any
        // intermediate combine emissions.
        val afterSales = async {
            repository.observeHeader(SEED_ID, query)
                .first { it.filteredCount == 1 && it.debitPaise == 10_000L && it.rangeCount == 1 }
        }
        delay(500L)
        insertVoucher(
            voucher(id = "h-sales", voucherType = "Sales", voucherNumber = "H/001", totalAmountPaise = 10_000L),
        )
        val salesHeader = withTimeout(10_000L) { afterSales.await() }
        assertThat(salesHeader.creditPaise).isEqualTo(0L)
        assertThat(salesHeader.rangeCount).isEqualTo(1)

        val afterPurchase = async {
            repository.observeHeader(SEED_ID, query)
                .first {
                    it.filteredCount == 2 && it.creditPaise == 3_000L &&
                        it.debitPaise == 10_000L && it.rangeCount == 2
                }
        }
        delay(500L)
        insertVoucher(
            voucher(
                id = "h-purchase", voucherType = "Purchase", voucherNumber = "H/002",
                voucherDate = "2026-01-16", totalAmountPaise = 3_000L,
            ),
        )
        val purchaseHeader = withTimeout(10_000L) { afterPurchase.await() }
        assertThat(purchaseHeader.debitPaise).isEqualTo(10_000L)
        assertThat(purchaseHeader.rangeCount).isEqualTo(2)
    }

    @Test
    fun previewCrossesBatchBoundaryWithoutLosingSameDateRows(): Unit = runBlocking {
        seedCompaniesAndParties()
        for (i in 1..257) {
            insertVoucher(voucher(id = "v-$i", voucherNumber = "N/$i", voucherDate = "2026-01-15"))
        }
        val repository = repository()
        val query = DaybookQuery(fromIso = "2026-01-15", search = "N/")
        val preview = repository.previewEntries(SEED_ID, query)
        assertThat(preview).hasSize(257)
        assertThat(preview).containsExactlyElementsIn(repository.allFiltered(SEED_ID, query)).inOrder()
    }

    private fun repository(): DaybookRepository = DaybookRepository(db.voucherDao(), TransactionRunner(dbProvider))

    private suspend fun insertVoucher(voucher: VoucherEntity) {
        db.voucherDao().insert(voucher)
    }

    private suspend fun loadPage(
        source: PagingSource<Int, DaybookEntry>,
        key: Int?,
        loadSize: Int,
    ): PagingSource.LoadResult.Page<Int, DaybookEntry> {
        val result = source.load(
            PagingSource.LoadParams.Refresh(key = key, loadSize = loadSize, placeholdersEnabled = false),
        )
        assertThat(result).isInstanceOf(PagingSource.LoadResult.Page::class.java)
        @Suppress("UNCHECKED_CAST")
        return result as PagingSource.LoadResult.Page<Int, DaybookEntry>
    }

    private suspend fun loadAll(
        source: PagingSource<Int, DaybookEntry>,
    ): List<DaybookEntry> {
        val all = mutableListOf<DaybookEntry>()
        var key: Int? = null
        var guard = 0
        while (true) {
            val page = loadPage(source, key = key, loadSize = 50)
            all += page.data
            key = page.nextKey ?: break
            guard += 1
            assertThat(guard).isLessThan(100)
        }
        return all
    }

    private suspend fun seedCompaniesAndParties() {
        db.companyDao().insert(company(id = SEED_ID))
        db.companyDao().insert(company(id = OTHER_ID))
        db.partyDao().insert(party(id = "party-1", companyId = SEED_ID, name = "Acme Traders"))
        db.partyDao().insert(party(id = "party-2", companyId = OTHER_ID, name = "Other Stores"))
    }

    private fun voucher(
        id: String,
        companyId: String = SEED_ID,
        voucherNumber: String = "V/0001",
        voucherType: String = "Sales",
        voucherDate: String = "2026-01-02",
        partyId: String? = "party-1",
        partyName: String = "Acme Traders",
        totalAmountPaise: Long = 118_000L,
        narration: String = "Daybook voucher",
        stateName: String? = null,
        paymentMode: String? = null,
        source: String = "app",
        tallyGuid: String? = null,
        deletedAt: Long? = null,
    ): VoucherEntity = VoucherEntity(
        id = id,
        companyId = companyId,
        voucherNumber = voucherNumber,
        voucherType = voucherType,
        voucherDate = voucherDate,
        partyId = partyId,
        partyName = partyName,
        totalAmountPaise = totalAmountPaise,
        narration = narration,
        stateName = stateName,
        paymentMode = paymentMode,
        source = source,
        tallyGuid = tallyGuid,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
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

    private fun party(id: String, companyId: String, name: String): PartyEntity = PartyEntity(
        id = id, companyId = companyId, name = name,
        nameKey = name.trim().lowercase(),
        partyType = "customer",
        parentGroup = "Sundry Debtors",
        balanceType = "Dr",
        phone = null,
        phoneNormalized = null,
        email = null, address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L,
        openingBalanceDate = null,
        openingBalanceNote = null,
        currentBalancePaise = 0L,
        contactPerson = null,
        notes = null,
        leadTimeDays = null,
        paymentTerms = null,
        minOrderQtyMilli = null,
        isActive = true,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun invoice(
        id: String,
        companyId: String,
        partyId: String,
        voucherId: String?,
    ): InvoiceEntity = InvoiceEntity(
        id = id,
        companyId = companyId,
        invoiceNo = "A/" + id,
        invoiceDate = "2026-01-02",
        buyerName = "Acme Stores",
        buyerNameKey = "acme stores",
        buyerContact = null,
        buyerAddress = null,
        buyerGstin = null,
        buyerState = null,
        buyerStateCode = null,
        placeOfSupply = null,
        placeOfSupplyCode = null,
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100_000L,
        cgstTotalPaise = 9_000L,
        sgstTotalPaise = 9_000L,
        igstTotalPaise = 0L,
        grandTotalPaise = 118_000L,
        roundOffPaise = 0L,
        amountPaidPaise = 18_000L,
        partyId = partyId,
        sellerName = "Acme Traders",
        sellerGstin = null,
        sellerAddressLine1 = null,
        sellerAddressLine2 = null,
        sellerCity = null,
        sellerState = null,
        sellerStateCode = null,
        sellerPincode = null,
        sellerPhone = null,
        sellerEmail = null,
        sellerBankName = null,
        sellerBankAccountHolder = null,
        sellerBankAccountNumber = null,
        sellerBankBranch = null,
        sellerBankIfsc = null,
        voucherId = voucherId,
        idempotencyKey = "idem-" + id,
        payloadFingerprint = "fp-" + id,
        source = "app",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun receipt(
        id: String,
        partyId: String,
        voucherId: String?,
    ): ReceiptEntity = ReceiptEntity(
        id = id,
        companyId = SEED_ID,
        receiptNo = "RCPT/20260105/" + id,
        receiptDate = "2026-01-05",
        partyId = partyId,
        partyName = "Acme Stores",
        partyPhone = null,
        amountPaise = 80_000L,
        paymentMode = "Cash",
        note = null,
        idempotencyKey = "idem-" + id,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
        voucherId = voucherId,
    )

    private companion object {
        const val SEED_ID = "company-1"
        const val OTHER_ID = "company-2"
    }
}
