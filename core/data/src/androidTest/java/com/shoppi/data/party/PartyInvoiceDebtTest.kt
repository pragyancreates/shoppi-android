package com.shoppi.data.party

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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
    ): PartyEntity = PartyEntity(
        id = id,
        companyId = SEED_ID,
        name = name,
        nameKey = partyNameKey(name),
        partyType = "customer",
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
        deletedAt = null,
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
        deletedAt = null,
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
