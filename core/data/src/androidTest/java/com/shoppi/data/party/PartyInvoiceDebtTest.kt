package com.shoppi.data.party

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.receipt.ReceiptCreateInput
import com.shoppi.data.receipt.ReceiptCreateResult
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Role
import com.shoppi.model.party.partyNameKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Task 5 (M11 spec section 11): invoice debt, spend/orders and the
 * blank-query directory sorts in [PartyRepository].
 *
 * Web pins (verified against the read-only web tree):
 * - Debt: mig 00030 customer_ledger_summary invoice_debt subquery
 *   (docs/migrations/00030_customer_ledgers_receivables.sql:204-206)
 *   sums balance_due only where party_id is not null and
 *   balance_due > 0, grouped by party_id. Android
 *   InvoiceDao.invoiceDebtPaise is party-linked only - unlinked
 *   name-matched invoices contribute NO debt (pinned below).
 * - Spend/orders: web customer_invoice_stats (mig 00056) groups
 *   ALL invoices by lower(btrim(buyer_name)) regardless of
 *   party_id, and the Customers page joins that map by
 *   lower(trim(name)) (app.customers.tsx buildCustomers;
 *   customer-stats.ts:19-20), with a current_balance fallback
 *   when no stat row exists (app.customers.tsx:160-161, a web
 *   quirk spec section 11 says not to copy). Android implements
 *   the spec section 11 predicate instead (Task 2 InvoiceDao,
 *   shared with Task 4 customerInvoices): party-linked OR
 *   (unlinked AND buyer_name_key = customer name_key). Divergence
 *   from web is deliberate and pinned: an invoice linked to a
 *   DIFFERENT party whose buyer_name matches this customer counts
 *   for the other party here, not for this one (web name grouping
 *   would count it here); a linked invoice counts even when its
 *   buyer snapshot name drifted from the customer name (web would
 *   group it under the snapshot name). Grand total is the spend
 *   amount (web coalesce(nullif(grand,0), taxable) zero-grand
 *   fallback is not copied; Android grand_total is writer-computed
 *   NOT NULL). Neither predicate reads current_balance.
 * - Default sort: web Customers page initial sortKey is
 *   totalPurchasedAmount descending (app.customers.tsx:362-363);
 *   the paging source default here is SPEND descending.
 */
@RunWith(AndroidJUnit4::class)
class PartyInvoiceDebtTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_party_invoice_debt_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_party_invoice_debt_test_" + suffix + ".db"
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
        if (::dataStoreFile.isInitialized) dataStoreFile.delete()
    }

    @Test
    fun debtSpendAndOrdersFollowPinnedPredicates(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(
            party(id = "cust-jiban", name = "Jiban Das", openingBalancePaise = 100_00L),
        )
        db.partyDao().insert(party(id = "cust-meera", name = "Meera Nair"))
        // Linked, fully paid: 0 debt but full spend.
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-linked-paid", invoiceNo = "INV/1", buyerName = "Jiban Das",
                partyId = "cust-jiban", grandTotalPaise = 10_000L, amountPaidPaise = 10_000L,
            ),
        )
        // Linked, partial: balance 15_000 is the whole invoice debt.
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-linked-partial", invoiceNo = "INV/2", buyerName = "JIBAN DAS",
                partyId = "cust-jiban", grandTotalPaise = 20_000L, amountPaidPaise = 5_000L,
            ),
        )
        // Unlinked, name matches modulo case/outer whitespace
        // (buyer_name_key is the writer-computed partyNameKey):
        // spend/orders count it, debt does NOT (mig 00030
        // party-linked-only debt).
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-unlinked-name", invoiceNo = "INV/3", buyerName = "  jiban DAS  ",
                partyId = null, grandTotalPaise = 7_000L, amountPaidPaise = 0L,
            ),
        )
        // Cash walk-in under a different name: excluded everywhere.
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-cash", invoiceNo = "INV/4", buyerName = "Cash Customer",
                partyId = null, grandTotalPaise = 99_000L, amountPaidPaise = 0L,
            ),
        )
        // Linked to Meera but buyer snapshot names Jiban: counts for
        // Meera under the Android predicate, never for Jiban (web
        // name grouping would do the opposite; see class KDoc).
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-meera-named-jiban", invoiceNo = "INV/5", buyerName = "Jiban Das",
                partyId = "cust-meera", grandTotalPaise = 50_000L, amountPaidPaise = 0L,
            ),
        )
        // Another company's unlinked name-match: excluded.
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-other-company", invoiceNo = "INV/6", companyId = OTHER_COMPANY_ID,
                buyerName = "Jiban Das", partyId = null,
                grandTotalPaise = 60_000L, amountPaidPaise = 0L,
            ),
        )
        val repository = repository()

        val jiban = repository.customerById(SEED_ID, "cust-jiban")
        assertThat(jiban).isNotNull()
        assertThat(jiban!!.openingPaidPaise).isEqualTo(0L)
        assertThat(jiban.openingDuePaise).isEqualTo(100_00L)
        assertThat(jiban.invoiceDebtPaise).isEqualTo(15_000L)
        assertThat(jiban.totalDebtPaise).isEqualTo(25_000L)
        assertThat(jiban.spendPaise).isEqualTo(37_000L)
        assertThat(jiban.orderCount).isEqualTo(3)

        val meera = repository.customerById(SEED_ID, "cust-meera")
        assertThat(meera).isNotNull()
        assertThat(meera!!.invoiceDebtPaise).isEqualTo(50_000L)
        assertThat(meera.totalDebtPaise).isEqualTo(50_000L)
        assertThat(meera.spendPaise).isEqualTo(50_000L)
        assertThat(meera.orderCount).isEqualTo(1)

        val observed = repository.observeCustomers(SEED_ID).first()
        val observedJiban = observed.single { it.partyId == "cust-jiban" }
        assertThat(observedJiban.invoiceDebtPaise).isEqualTo(15_000L)
        assertThat(observedJiban.spendPaise).isEqualTo(37_000L)
        assertThat(observedJiban.orderCount).isEqualTo(3)
    }

    @Test
    fun customerWithNoInvoicesHasZeroInvoiceDebtSpendAndOrders(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(
            party(id = "cust-solo", name = "Solo Person", openingBalancePaise = 40_00L),
        )
        val repository = repository()

        val summary = repository.customerById(SEED_ID, "cust-solo")
        assertThat(summary).isNotNull()
        assertThat(summary!!.invoiceDebtPaise).isEqualTo(0L)
        assertThat(summary.totalDebtPaise).isEqualTo(40_00L)
        assertThat(summary.spendPaise).isEqualTo(0L)
        assertThat(summary.orderCount).isEqualTo(0)
    }

    @Test
    fun summaryOpeningPaidAndTotalDebtAfterMixedReceipt(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(
            party(id = "cust-jiban", name = "Jiban Das", openingBalancePaise = 500_000L),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-linked-partial", invoiceNo = "INV/2", buyerName = "Jiban Das",
                partyId = "cust-jiban", grandTotalPaise = 200_000L, amountPaidPaise = 0L,
            ),
        )
        val created = receiptRepository().createReceipt(
            SEED_ID, Role.ADMIN,
            ReceiptCreateInput(
                partyId = "cust-jiban", receiptDateIso = "2026-01-15",
                amountPaise = 600_000L, paymentMode = "Cash", note = null,
                idempotencyKey = "mixed-receipt-1",
            ),
        )
        assertThat(created).isInstanceOf(ReceiptCreateResult.Success::class.java)
        assertThat(db.invoiceDao().getById(SEED_ID, "inv-linked-partial")!!.amountPaidPaise)
            .isEqualTo(100_000L)

        val repository = repository()
        val summary = repository.customerById(SEED_ID, "cust-jiban")
        assertThat(summary).isNotNull()
        assertThat(summary!!.openingBalancePaise).isEqualTo(500_000L)
        assertThat(summary.openingPaidPaise).isEqualTo(500_000L)
        assertThat(summary.openingDuePaise).isEqualTo(0L)
        assertThat(summary.invoiceDebtPaise).isEqualTo(100_000L)
        assertThat(summary.totalDebtPaise).isEqualTo(100_000L)
    }

    @Test
    fun invoiceDebtExcludesTallySeededDue(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "cust-jiban", name = "Jiban Das"))
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-app", invoiceNo = "INV/APP", buyerName = "Jiban Das",
                partyId = "cust-jiban", grandTotalPaise = 20_000L, amountPaidPaise = 5_000L,
                source = "app",
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-tally", invoiceNo = "INV/TALLY", buyerName = "Jiban Das",
                partyId = "cust-jiban", grandTotalPaise = 70_000L, amountPaidPaise = 20_000L,
                source = "tally",
            ),
        )

        assertThat(db.invoiceDao().invoiceDebtPaise(SEED_ID, "cust-jiban")).isEqualTo(15_000L)
        val summary = repository().customerById(SEED_ID, "cust-jiban")
        assertThat(summary).isNotNull()
        assertThat(summary!!.invoiceDebtPaise).isEqualTo(15_000L)
        assertThat(summary.totalDebtPaise).isEqualTo(15_000L)
    }

    /**
     * Step 10 differential pin: the grouped directory paths
     * (observeCustomers, paging, invoice customer search) must
     * reproduce the unchanged per-party customerById oracle
     * exactly for every live customer, across tally rows (spend
     * yes, debt never), supplier-linked and deleted-customer-
     * linked name traps, a reused name key after tombstoning,
     * other-company (incl. cross-company-linked) and deleted
     * invoices, overpaid/zero-grand invoices, and live vs deleted
     * opening allocations under live vs deleted receipts.
     */
    @Test
    fun groupedSummariesAgreeWithCustomerByIdOracleAcrossTraps(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.partyDao().insert(
            party(id = "cust-jiban", name = "Jiban Das", openingBalancePaise = 10_000L),
        )
        db.partyDao().insert(
            party(id = "cust-meera", name = "Meera Nair", openingBalancePaise = 5_000L),
        )
        db.partyDao().insert(
            party(id = "cust-solo", name = "Solo Person", openingBalancePaise = 4_000L),
        )
        // Name reused after tombstoning: the deleted row carries
        // the rewritten deleted:<id> key (SoftDelete precedent),
        // the live holder owns the plain name key again.
        db.partyDao().insert(
            party(
                id = "cust-deleted", name = "Old Das", deletedAt = 99L,
                nameKeyOverride = "deleted:cust-deleted",
            ),
        )
        db.partyDao().insert(party(id = "cust-reuse", name = "Old Das"))
        // Same display name as Jiban, but a supplier: its linked
        // invoices must count for no customer.
        db.partyDao().insert(
            party(id = "sup-jiban", name = "Jiban Das", partyType = "supplier"),
        )
        fun inv(
            id: String,
            buyerName: String,
            partyId: String?,
            grandTotalPaise: Long,
            amountPaidPaise: Long = 0L,
            companyId: String = SEED_ID,
            source: String = "app",
            deletedAt: Long? = null,
        ) = invoiceEntity(
            id = id, invoiceNo = "INV/$id", buyerName = buyerName, partyId = partyId,
            grandTotalPaise = grandTotalPaise, amountPaidPaise = amountPaidPaise,
            companyId = companyId, source = source, deletedAt = deletedAt,
        )
        listOf(
            inv("jiban-paid", "Jiban Das", "cust-jiban", 10_000L, 10_000L),
            inv("jiban-partial", "JIBAN DAS", "cust-jiban", 20_000L, 5_000L),
            // Tally linked: spend/orders count, debt never.
            inv("jiban-tally", "Jiban Das", "cust-jiban", 70_000L, 20_000L, source = "tally"),
            // Unlinked name-key matches (app + tally): spend only.
            inv("jiban-unlinked-app", "  jiban DAS  ", null, 7_000L),
            inv("jiban-unlinked-tally", "Jiban Das", null, 8_000L, source = "tally"),
            // Linked to Meera under Jiban's snapshot name: Meera's.
            inv("meera-named-jiban", "Jiban Das", "cust-meera", 50_000L),
            inv("meera-unlinked", "meera nair", null, 30_000L),
            // Supplier-linked under Jiban's name: no customer counts it.
            inv("supplier-jiban", "Jiban Das", "sup-jiban", 60_000L),
            // Linked to the tombstoned customer under the reused
            // name: the live reuse holder must NOT inherit it.
            inv("deleted-linked", "Old Das", "cust-deleted", 11_000L),
            inv("reuse-unlinked", "Old Das", null, 13_000L),
            // Deleted invoice rows (linked and unlinked): excluded.
            inv("jiban-deleted", "Jiban Das", "cust-jiban", 99_000L, deletedAt = 7L),
            inv("jiban-unlinked-deleted", "Jiban Das", null, 44_000L, deletedAt = 3L),
            inv("other-company", "Jiban Das", null, 60_000L, companyId = OTHER_COMPANY_ID),
            // Linked to Jiban's id but booked in another company:
            // company scoping excludes it from Jiban's seed totals.
            inv(
                "jiban-cross-company-linked", "Jiban Das", "cust-jiban", 66_000L,
                companyId = OTHER_COMPANY_ID,
            ),
            inv("cash-walkin", "Cash Customer", null, 99_000L),
            // Overpaid (paid above grand): spend counts the grand
            // total, debt contributes nothing. Zero-grand: spend
            // adds 0, the order still counts, debt stays 0.
            inv("solo-overpaid", "Solo Person", "cust-solo", 5_000L, 9_000L),
            inv("solo-zero-grand", "Solo Person", "cust-solo", 0L, 0L),
        ).forEach { db.invoiceDao().insert(it) }
        // Opening allocations: Jiban live 4_000; Meera's is
        // deleted (excluded); the supplier's must never leak; a
        // live allocation under a DELETED receipt must not count.
        fun receipt(
            id: String,
            partyId: String,
            partyName: String,
            amountPaise: Long,
            deletedAt: Long? = null,
        ) = ReceiptEntity(
            id = id, companyId = SEED_ID, receiptNo = "RCPT/$id",
            receiptDate = "2026-01-15", partyId = partyId, partyName = partyName,
            partyPhone = null, amountPaise = amountPaise, paymentMode = "Cash",
            note = null, idempotencyKey = "grouped-$id", createdAt = 1L, updatedAt = 1L,
            rowVersion = 1L, deletedAt = deletedAt,
        )
        fun openingAlloc(id: String, receiptId: String, amountPaise: Long, deletedAt: Long? = null) =
            ReceiptAllocationEntity(
                id = id, companyId = SEED_ID, receiptId = receiptId, invoiceId = null,
                allocationType = "opening", invoiceNo = null, amountPaise = amountPaise,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
            )
        db.receiptDao().insert(receipt("rcpt-jiban", "cust-jiban", "Jiban Das", 4_000L))
        db.receiptDao().insert(receipt("rcpt-meera", "cust-meera", "Meera Nair", 9_999L))
        db.receiptDao().insert(receipt("rcpt-supplier", "sup-jiban", "Jiban Das", 777L))
        db.receiptDao().insert(
            receipt("rcpt-jiban-deleted", "cust-jiban", "Jiban Das", 3_000L, deletedAt = 11L),
        )
        db.receiptAllocationDao().insertAll(
            listOf(
                openingAlloc("alloc-jiban", "rcpt-jiban", 4_000L),
                openingAlloc("alloc-meera-deleted", "rcpt-meera", 9_999L, deletedAt = 5L),
                openingAlloc("alloc-supplier", "rcpt-supplier", 777L),
                openingAlloc("alloc-jiban-deleted-receipt", "rcpt-jiban-deleted", 3_000L),
            ),
        )

        val repository = repository()
        val liveIds = listOf("cust-jiban", "cust-meera", "cust-solo", "cust-reuse")
        val oracleById = liveIds.associateWith { id ->
            repository.customerById(SEED_ID, id)
        }
        assertThat(oracleById.values.all { it != null }).isTrue()
        val oracle = oracleById.mapValues { it.value!! }

        // Hand-computed trap expectations on the oracle itself.
        val jiban = oracle.getValue("cust-jiban")
        assertThat(jiban.openingPaidPaise).isEqualTo(4_000L)
        assertThat(jiban.openingDuePaise).isEqualTo(6_000L)
        assertThat(jiban.invoiceDebtPaise).isEqualTo(15_000L)
        assertThat(jiban.totalDebtPaise).isEqualTo(21_000L)
        assertThat(jiban.spendPaise).isEqualTo(115_000L)
        assertThat(jiban.orderCount).isEqualTo(5)
        val meera = oracle.getValue("cust-meera")
        assertThat(meera.openingPaidPaise).isEqualTo(0L)
        assertThat(meera.invoiceDebtPaise).isEqualTo(50_000L)
        assertThat(meera.spendPaise).isEqualTo(80_000L)
        assertThat(meera.orderCount).isEqualTo(2)
        val reuse = oracle.getValue("cust-reuse")
        assertThat(reuse.spendPaise).isEqualTo(13_000L)
        assertThat(reuse.orderCount).isEqualTo(1)
        assertThat(reuse.invoiceDebtPaise).isEqualTo(0L)
        // Overpaid + zero-grand: spend 5_000 over 2 orders, no
        // debt from either, opening due untouched at 4_000.
        val solo = oracle.getValue("cust-solo")
        assertThat(solo.spendPaise).isEqualTo(5_000L)
        assertThat(solo.orderCount).isEqualTo(2)
        assertThat(solo.invoiceDebtPaise).isEqualTo(0L)
        assertThat(solo.totalDebtPaise).isEqualTo(4_000L)
        assertThat(repository.customerById(SEED_ID, "cust-deleted")).isNull()
        assertThat(repository.customerById(SEED_ID, "sup-jiban")).isNull()

        // observeCustomers: full-object agreement per party.
        val observed = repository.observeCustomers(SEED_ID).first()
        assertThat(observed.associateBy { it.partyId }).isEqualTo(oracle)

        // Paging (blank query, all rows): same summaries.
        val paged = loadCustomerPage(repository, SEED_ID, "")
        assertThat(paged.associate { it.summary.partyId to it.summary }).isEqualTo(oracle)

        // Invoice customer search: blank and ranked queries agree.
        val blankSearch = repository.searchCustomersForInvoice(SEED_ID, "")
        assertThat(blankSearch.associate { it.summary.partyId to it.summary }).isEqualTo(oracle)
        val jibanSearch = repository.searchCustomersForInvoice(SEED_ID, "Jiban")
        assertThat(jibanSearch.single { it.summary.partyId == "cust-jiban" }.summary)
            .isEqualTo(jiban)
        val reuseSearch = repository.searchCustomersForInvoice(SEED_ID, "Old Das")
        assertThat(reuseSearch.single { it.summary.partyId == "cust-reuse" }.summary)
            .isEqualTo(reuse)
    }

    /**
     * Step 10 v2: the customer-only grouped opening query joins
     * live customers BEFORE the SUM, so opening allocations of an
     * unrelated supplier whose total overflows Long (which the
     * unscoped grouped sum would surface as a SQLite integer
     * overflow) cannot break the customer read - the per-party
     * oracle never sums them either.
     */
    @Test
    fun groupedOpeningPaidIgnoresUnrelatedSupplierOverflow(): Unit = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(
            party(id = "cust-jiban", name = "Jiban Das", openingBalancePaise = 10_000L),
        )
        db.partyDao().insert(
            party(id = "sup-big", name = "Big Supplier", partyType = "supplier"),
        )
        fun receipt(id: String, partyId: String, partyName: String, amountPaise: Long) =
            ReceiptEntity(
                id = id, companyId = SEED_ID, receiptNo = "RCPT/$id",
                receiptDate = "2026-01-15", partyId = partyId, partyName = partyName,
                partyPhone = null, amountPaise = amountPaise, paymentMode = "Cash",
                note = null, idempotencyKey = "overflow-$id", createdAt = 1L, updatedAt = 1L,
                rowVersion = 1L, deletedAt = null,
            )
        fun openingAlloc(id: String, receiptId: String, amountPaise: Long) =
            ReceiptAllocationEntity(
                id = id, companyId = SEED_ID, receiptId = receiptId, invoiceId = null,
                allocationType = "opening", invoiceNo = null, amountPaise = amountPaise,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            )
        // 2 x 6e18 overflows a Long SUM for the supplier group.
        val huge = 6_000_000_000_000_000_000L
        db.receiptDao().insert(receipt("rcpt-sup-1", "sup-big", "Big Supplier", huge))
        db.receiptDao().insert(receipt("rcpt-sup-2", "sup-big", "Big Supplier", huge))
        db.receiptDao().insert(receipt("rcpt-jiban", "cust-jiban", "Jiban Das", 4_000L))
        db.receiptAllocationDao().insertAll(
            listOf(
                openingAlloc("alloc-sup-1", "rcpt-sup-1", huge),
                openingAlloc("alloc-sup-2", "rcpt-sup-2", huge),
                openingAlloc("alloc-jiban", "rcpt-jiban", 4_000L),
            ),
        )

        val grouped = db.receiptAllocationDao()
            .customerOpeningPaidByParty(SEED_ID, "customer")
            .associate { it.partyId to it.openingPaidPaise }
        assertThat(grouped).isEqualTo(mapOf("cust-jiban" to 4_000L))
        val repository = repository()
        val summary = repository.observeCustomers(SEED_ID).first()
            .single { it.partyId == "cust-jiban" }
        assertThat(summary.openingPaidPaise).isEqualTo(4_000L)
        assertThat(summary).isEqualTo(repository.customerById(SEED_ID, "cust-jiban"))
    }

    /**
     * Step 10 v2/v3 SQL-count pin: one invoice-customer search must
     * execute the same constant real SQL at 10 parties and at
     * 2,000 (4 statements: the party list plus the three grouped
     * aggregates once each; the old per-party probe queries never).
     * Counting uses a test-only Room QueryCallback on a SEPARATE
     * in-memory database built here (the encrypted setUp database
     * and the production factory/provider are untouched), with a
     * direct executor so counts are complete when each operation
     * returns. Counting is enabled only around the measured
     * operation (seeding/opening SQL excluded), bind arguments are
     * ignored, and neither SQL text nor values are logged - the
     * callback only increments internal buckets. A final oracle
     * probe proves the classifier does catch the per-party queries
     * when they actually run. Seeding uses one withTransaction.
     */
    @Test
    fun groupedSqlCountStaysConstantFrom10To2000Parties(): Unit = runBlocking {
        val sqlCounts = ConcurrentHashMap<String, Int>()
        val countingEnabled = AtomicBoolean(false)
        fun bump(bucket: String) {
            synchronized(sqlCounts) { sqlCounts[bucket] = (sqlCounts[bucket] ?: 0) + 1 }
        }
        val callback = object : RoomDatabase.QueryCallback {
            override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
                if (countingEnabled.get()) {
                    // Room may finish invalidation tracking from fixture inserts
                    // during the search. Count application reads only.
                    val statement = sqlQuery.trimStart()
                    if (statement.contains("room_table_modification_log", ignoreCase = true)) return
                    if (!statement.startsWith("SELECT", ignoreCase = true) &&
                        !statement.startsWith("WITH", ignoreCase = true)
                    ) return
                    bump("total")
                    bump(
                        when {
                            sqlQuery.contains("p.id = r.party_id") -> "openingGrouped"
                            sqlQuery.contains("UNION ALL") -> "spendGrouped"
                            sqlQuery.contains("i.grand_total_paise - i.amount_paid_paise") -> "debtGrouped"
                            sqlQuery.contains("ra.allocation_type = 'opening'") -> "openingPerParty"
                            sqlQuery.contains("SUM(grand_total_paise - amount_paid_paise)") -> "debtPerParty"
                            sqlQuery.contains("COALESCE(SUM(grand_total_paise), 0)") -> "spendPerParty"
                            sqlQuery.contains("COUNT(*)") && sqlQuery.contains("buyer_name_key") -> "orderPerParty"
                            sqlQuery.contains("SELECT * FROM parties") && sqlQuery.contains("company_id") -> "list"
                            else -> "other"
                        },
                    )
                }
            }
        }
        val directExecutor = Executor { command -> command.run() }
        val countingDb = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .setQueryCallback(callback, directExecutor)
            .allowMainThreadQueries()
            .build()
        try {
            val countingRepository = PartyRepository(
                transactionRunner = TransactionRunner(dbProvider),
                partyDao = countingDb.partyDao(),
                stockItemDao = countingDb.stockItemDao(),
                invoiceDao = countingDb.invoiceDao(),
                receiptAllocationDao = countingDb.receiptAllocationDao(),
                outboxWriter = OutboxWriter({ countingDb.syncOutboxDao() }, clock),
                clock = clock,
                softDelete = SoftDelete(clock),
            )
            countingDb.companyDao().insert(seedCompany(SEED_ID))
            suspend fun seedCustomers(from: Int, until: Int) {
                countingDb.withTransaction {
                    for (i in from until until) {
                        countingDb.partyDao().insert(party(id = "cust-$i", name = "Cust $i"))
                    }
                }
            }
            fun snapshot(): Map<String, Int> = listOf(
                "total", "list", "openingGrouped", "debtGrouped", "spendGrouped",
                "openingPerParty", "debtPerParty", "spendPerParty", "orderPerParty", "other",
            ).associateWith { bucket ->
                synchronized(sqlCounts) { sqlCounts[bucket] ?: 0 }
            }
            suspend fun countedSearch(): List<CustomerDirectoryRow> {
                synchronized(sqlCounts) { sqlCounts.clear() }
                countingEnabled.set(true)
                try {
                    return countingRepository.searchCustomersForInvoice(SEED_ID, "")
                } finally {
                    countingEnabled.set(false)
                }
            }

            seedCustomers(0, 10)
            val rowsAt10 = countedSearch()
            val at10 = snapshot()

            seedCustomers(10, 2000)
            val rowsAt2000 = countedSearch()
            val at2000 = snapshot()

            android.util.Log.i("CustomerReads", "10=$at10 2000=$at2000")
            assertThat(at2000).isEqualTo(at10)
            assertThat(at10).isEqualTo(
                mapOf(
                    "total" to 4,
                    "openingGrouped" to 1,
                    "debtGrouped" to 1,
                    "spendGrouped" to 1,
                    "openingPerParty" to 0,
                    "debtPerParty" to 0,
                    "spendPerParty" to 0,
                    "orderPerParty" to 0,
                    "list" to 1,
                    "other" to 0,
                ),
            )
            assertThat(rowsAt10).hasSize(10)
            assertThat(rowsAt2000).hasSize(20)
            assertThat(countingDb.partyDao().getLiveByCompany(SEED_ID, "customer")).hasSize(2000)

            // Probe: the old per-party oracle queries ARE counted
            // when they run (one each), so their zero above is real.
            synchronized(sqlCounts) { sqlCounts.clear() }
            countingEnabled.set(true)
            try {
                countingRepository.customerById(SEED_ID, "cust-0")
            } finally {
                countingEnabled.set(false)
            }
            assertThat(snapshot()).isEqualTo(
                mapOf(
                    "total" to 5,
                    "list" to 0,
                    "openingGrouped" to 0,
                    "debtGrouped" to 0,
                    "spendGrouped" to 0,
                    "openingPerParty" to 1,
                    "debtPerParty" to 1,
                    "spendPerParty" to 1,
                    "orderPerParty" to 1,
                    "other" to 1,
                ),
            )
        } finally {
            countingDb.close()
        }
    }

    @Test
    fun spendAndOrdersSortsOrderRowsWithNameTieBreak(): Unit = runBlocking {
        seedSortFixture()
        val repository = repository()

        // SPEND: Aarav 90_000, Zoya 80_000 (2 x 40_000), Meera 60_000.
        val spendDesc = loadCustomerPage(repository, SEED_ID, "", CustomerSort.SPEND, false)
        assertThat(spendDesc.map { it.summary.name })
            .containsExactly("Aarav Shah", "Zoya Khan", "Meera Nair").inOrder()
        val spendAsc = loadCustomerPage(repository, SEED_ID, "", CustomerSort.SPEND, true)
        assertThat(spendAsc.map { it.summary.name })
            .containsExactly("Meera Nair", "Zoya Khan", "Aarav Shah").inOrder()

        // ORDERS: Meera 2, Zoya 2 (name asc breaks the tie), Aarav 1.
        val ordersDesc = loadCustomerPage(repository, SEED_ID, "", CustomerSort.ORDERS, false)
        assertThat(ordersDesc.map { it.summary.name })
            .containsExactly("Meera Nair", "Zoya Khan", "Aarav Shah").inOrder()
        val ordersAsc = loadCustomerPage(repository, SEED_ID, "", CustomerSort.ORDERS, true)
        assertThat(ordersAsc.map { it.summary.name })
            .containsExactly("Aarav Shah", "Meera Nair", "Zoya Khan").inOrder()
    }

    @Test
    fun defaultPagingCallIsSpendDescendingNotNameAscending(): Unit = runBlocking {
        seedSortFixture()
        val repository = repository()

        // No sort arguments: the paging-source default is SPEND
        // descending (web parity, app.customers.tsx:362-363), so
        // Aarav (highest spend) is followed by Zoya then Meera -
        // name-asc would put Meera before Zoya.
        val rows = loadCustomerPage(repository, SEED_ID, "")

        assertThat(rows.map { it.summary.name })
            .containsExactly("Aarav Shah", "Zoya Khan", "Meera Nair").inOrder()
        assertThat(rows.map { it.summary.spendPaise })
            .containsExactly(90_000L, 80_000L, 60_000L).inOrder()

        // Explicit NAME ascending is unchanged.
        val byName = loadCustomerPage(repository, SEED_ID, "", CustomerSort.NAME, true)
        assertThat(byName.map { it.summary.name })
            .containsExactly("Aarav Shah", "Meera Nair", "Zoya Khan").inOrder()
    }

    private suspend fun seedSortFixture() {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.partyDao().insert(party(id = "cust-aarav", name = "Aarav Shah"))
        db.partyDao().insert(party(id = "cust-zoya", name = "Zoya Khan"))
        db.partyDao().insert(party(id = "cust-meera", name = "Meera Nair"))
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-aarav-1", invoiceNo = "INV/A1", buyerName = "Aarav Shah",
                partyId = "cust-aarav", grandTotalPaise = 90_000L, amountPaidPaise = 90_000L,
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-zoya-1", invoiceNo = "INV/Z1", buyerName = "Zoya Khan",
                partyId = "cust-zoya", grandTotalPaise = 40_000L, amountPaidPaise = 40_000L,
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-zoya-2", invoiceNo = "INV/Z2", buyerName = "Zoya Khan",
                partyId = "cust-zoya", grandTotalPaise = 40_000L, amountPaidPaise = 0L,
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-meera-1", invoiceNo = "INV/M1", buyerName = "Meera Nair",
                partyId = "cust-meera", grandTotalPaise = 30_000L, amountPaidPaise = 30_000L,
            ),
        )
        db.invoiceDao().insert(
            invoiceEntity(
                id = "inv-meera-2", invoiceNo = "INV/M2", buyerName = "meera nair",
                partyId = null, grandTotalPaise = 30_000L, amountPaidPaise = 30_000L,
            ),
        )
    }

    private suspend fun loadCustomerPage(
        repository: PartyRepository,
        companyId: String,
        query: String,
        sort: CustomerSort,
        ascending: Boolean,
    ): List<CustomerDirectoryRow> {
        val source = repository.customerPagingSource(companyId, query, sort, ascending)
        val result = source.load(
            androidx.paging.PagingSource.LoadParams.Refresh(
                key = null,
                loadSize = 25,
                placeholdersEnabled = false,
            ),
        )
        assertThat(result).isInstanceOf(androidx.paging.PagingSource.LoadResult.Page::class.java)
        @Suppress("UNCHECKED_CAST")
        return (result as androidx.paging.PagingSource.LoadResult.Page<Int, CustomerDirectoryRow>).data
    }

    private suspend fun loadCustomerPage(
        repository: PartyRepository,
        companyId: String,
        query: String,
    ): List<CustomerDirectoryRow> {
        val source = repository.customerPagingSource(companyId, query)
        val result = source.load(
            androidx.paging.PagingSource.LoadParams.Refresh(
                key = null,
                loadSize = 25,
                placeholdersEnabled = false,
            ),
        )
        assertThat(result).isInstanceOf(androidx.paging.PagingSource.LoadResult.Page::class.java)
        @Suppress("UNCHECKED_CAST")
        return (result as androidx.paging.PagingSource.LoadResult.Page<Int, CustomerDirectoryRow>).data
    }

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
    )

    private fun repository(): PartyRepository = PartyRepository(
        transactionRunner = TransactionRunner(dbProvider),
        partyDao = db.partyDao(),
        stockItemDao = db.stockItemDao(),
        invoiceDao = db.invoiceDao(),
        receiptAllocationDao = db.receiptAllocationDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
        softDelete = SoftDelete(clock),
    )

    private fun party(
        id: String,
        name: String,
        openingBalancePaise: Long = 0L,
        partyType: String = "customer",
        deletedAt: Long? = null,
        nameKeyOverride: String? = null,
    ): PartyEntity = PartyEntity(
        id = id,
        companyId = SEED_ID,
        name = name,
        nameKey = nameKeyOverride ?: partyNameKey(name),
        partyType = partyType,
        parentGroup = "Sundry Debtors",
        balanceType = "Dr",
        phone = null,
        phoneNormalized = null,
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        openingBalancePaise = openingBalancePaise,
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
        deletedAt = deletedAt,
    )

    private fun invoiceEntity(
        id: String,
        invoiceNo: String,
        buyerName: String,
        partyId: String?,
        grandTotalPaise: Long,
        amountPaidPaise: Long,
        companyId: String = SEED_ID,
        source: String = "app",
        deletedAt: Long? = null,
    ): InvoiceEntity = InvoiceEntity(
        id = id,
        companyId = companyId,
        invoiceNo = invoiceNo,
        invoiceDate = "2026-01-15",
        buyerName = buyerName,
        buyerNameKey = partyNameKey(buyerName),
        buyerContact = null,
        buyerAddress = null,
        buyerGstin = null,
        buyerState = null,
        buyerStateCode = null,
        placeOfSupply = null,
        placeOfSupplyCode = null,
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = grandTotalPaise,
        cgstTotalPaise = 0L,
        sgstTotalPaise = 0L,
        igstTotalPaise = 0L,
        grandTotalPaise = grandTotalPaise,
        roundOffPaise = 0L,
        amountPaidPaise = amountPaidPaise,
        partyId = partyId,
        sellerName = "Seed Traders",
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
        voucherId = null,
        idempotencyKey = "fixture-" + id,
        payloadFingerprint = "fp-" + id,
        source = source,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun seedCompany(id: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Seed Traders",
        gstin = null,
        phone = null,
        email = null,
        addressLine1 = null,
        addressLine2 = null,
        city = null,
        state = null,
        stateCode = null,
        pincode = null,
        invoicePrefix = "SEED",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = "grocery",
        onboardingCompletedAt = 555L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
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
