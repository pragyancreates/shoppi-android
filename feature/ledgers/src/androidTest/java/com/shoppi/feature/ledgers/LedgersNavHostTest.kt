package com.shoppi.feature.ledgers

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.shoppi.data.clock.WallClock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.ledger.LedgerRepository
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * LedgersNavHost test (M14 Task 9): cold list renders the header
 * totals box; a [LedgersOpenRequest] navigates to detail
 * (openStatement=false) or straight to the statement preview
 * (openStatement=true) BEFORE onConsumedOpenRequest fires, and a
 * warm redelivery of the same request inside one host lifetime is
 * applied exactly once (remembered consumed-key guard, receipts
 * precedent). Detail actions thread to the shell callbacks, the
 * Statement button navigates internally, and the import banner
 * shows for a seeded tally invoice (T5 carry-in, spec Dv7).
 * Repositories are real instances over an in-memory database; the
 * transaction runner is never invoked on these read paths
 * (InvoicesNavHostTest precedent).
 */
@RunWith(AndroidJUnit4::class)
class LedgersNavHostTest {

    // AndroidComposeRule (not createComposeRule) so the back test
    // can dispatch through the activity's onBackPressedDispatcher;
    // all other tests use the same compose-test API either way.
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: ShoppiDatabase
    private lateinit var ledgerRepository: LedgerRepository
    private lateinit var partyRepository: PartyRepository
    private lateinit var companySettingsRepository: CompanySettingsRepository

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            produceFile = { File(context.cacheDir, "ledger-navhost-test.preferences_pb") },
        )
        val txProvider = AppDatabaseProvider(context, DatabaseKeyManager(dataStore))
        val transactionRunner = TransactionRunner(txProvider)
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, WallClock)
        partyRepository = PartyRepository(
            transactionRunner = transactionRunner,
            partyDao = db.partyDao(),
            stockItemDao = db.stockItemDao(),
            invoiceDao = db.invoiceDao(),
            receiptAllocationDao = db.receiptAllocationDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
            softDelete = SoftDelete(WallClock),
        )
        ledgerRepository = LedgerRepository(
            partyDao = db.partyDao(),
            invoiceDao = db.invoiceDao(),
            receiptDao = db.receiptDao(),
            receiptAllocationDao = db.receiptAllocationDao(),
            partyRepository = partyRepository,
        )
        companySettingsRepository = CompanySettingsRepository(
            transactionRunner = transactionRunner,
            companyDao = db.companyDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
        )
        runBlocking {
            db.companyDao().insert(companyEntity())
            db.partyDao().insert(customerEntity())
            db.invoiceDao().insert(
                invoiceEntity(
                    id = "inv-app",
                    invoiceNo = "INV/2026/001",
                    date = "2026-01-10",
                    source = "app",
                ),
            )
            db.invoiceDao().insert(
                invoiceEntity(
                    id = "inv-tally",
                    invoiceNo = "INV/20251201/999",
                    date = "2025-12-01",
                    source = "tally",
                ),
            )
            db.receiptDao().insert(receiptEntity())
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun companyEntity() = CompanyEntity(
        id = "company-1",
        name = "Test Store",
        gstin = "19ABCDE1234F1Z5",
        phone = null,
        email = null,
        addressLine1 = "1 Main St",
        addressLine2 = null,
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        pincode = "700001",
        invoicePrefix = "INV",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = null,
        onboardingCompletedAt = 1L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun customerEntity() = PartyEntity(
        id = "cust-1",
        companyId = "company-1",
        name = "Asha Traders",
        nameKey = "asha traders",
        partyType = "customer",
        parentGroup = "Sundry Debtors",
        balanceType = "Dr",
        phone = "9800000001",
        phoneNormalized = "9800000001",
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        openingBalancePaise = 500_000L,
        openingBalanceDate = "2026-04-01",
        openingBalanceNote = "Opening from notebook",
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
        date: String,
        source: String,
    ) = InvoiceEntity(
        id = id,
        companyId = "company-1",
        invoiceNo = invoiceNo,
        invoiceDate = date,
        buyerName = "Asha Traders",
        buyerNameKey = "asha traders",
        buyerContact = null,
        buyerAddress = null,
        buyerGstin = null,
        buyerState = null,
        buyerStateCode = null,
        placeOfSupply = null,
        placeOfSupplyCode = null,
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100_000L,
        cgstTotalPaise = 0L,
        sgstTotalPaise = 0L,
        igstTotalPaise = 0L,
        grandTotalPaise = 100_000L,
        roundOffPaise = 0L,
        amountPaidPaise = 0L,
        partyId = "cust-1",
        sellerName = "Test Store",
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
        idempotencyKey = "seed-$id",
        payloadFingerprint = "seed-$id",
        source = source,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun receiptEntity() = ReceiptEntity(
        id = "rcpt-1",
        companyId = "company-1",
        receiptNo = "RCPT/2026/001",
        receiptDate = "2026-01-12",
        partyId = "cust-1",
        partyName = "Asha Traders",
        partyPhone = null,
        amountPaise = 50_000L,
        paymentMode = "Cash",
        note = null,
        idempotencyKey = "seed-rcpt-1",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun setLedgersContent(
        request: MutableState<LedgersOpenRequest?>,
        onConsumed: () -> Unit,
        onOpenReceivePayment: (String) -> Unit = {},
        onEditOpeningDebt: (String) -> Unit = {},
        onOpenInvoice: (String) -> Unit = {},
        onOpenReceipt: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            ShoppiTheme {
                LedgersNavHost(
                    companyId = "company-1",
                    role = Role.ADMIN,
                    ledgerRepository = ledgerRepository,
                    companySettingsRepository = companySettingsRepository,
                    openRequest = request.value,
                    onConsumedOpenRequest = onConsumed,
                    onOpenInvoice = onOpenInvoice,
                    onOpenReceipt = onOpenReceipt,
                    onOpenReceivePayment = onOpenReceivePayment,
                    onEditOpeningDebt = onEditOpeningDebt,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    @Test
    fun searchAndClearRestoreLedgerRow() {
        setLedgersContent(mutableStateOf<LedgersOpenRequest?>(null), onConsumed = {})
        fun awaitTag(tag: String) = composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        awaitTag("ledgerRow-cust-1")
        composeRule.onNodeWithTag("ledgerSearchField").performTextReplacement("zzzznope")
        awaitTag("ledgerEmptyState")
        composeRule.onNodeWithTag("ledgerSearchField").performTextReplacement("")
        awaitTag("ledgerRow-cust-1")
    }

    @Test
    fun coldListRendersHeaderTotals() {
        val request = mutableStateOf<LedgersOpenRequest?>(null)
        setLedgersContent(request, onConsumed = {})
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerHeaderTotals")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("ledgersTitle").assertExists()
        composeRule.onNodeWithTag("ledgerHeaderTotals").assertExists()
    }

    @Test
    fun detailOpenRequestNavigatesExactlyOnce() {
        val request = mutableStateOf<LedgersOpenRequest?>(null)
        var consumed = 0
        var requestAtConsume: String? = null
        setLedgersContent(request, onConsumed = {
            consumed++
            requestAtConsume = request.value?.partyId
            // Shell behaviour: clear the seed on consumption.
            request.value = null
        })
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerHeaderTotals")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.runOnIdle {
            request.value = LedgersOpenRequest(
                partyId = "cust-1",
                openStatement = false,
                nonce = 1L,
            )
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerDetailName")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(1, consumed)
        // Navigate-before-consume: the request was still present
        // when the consume callback fired (receipts precedent).
        assertEquals("cust-1", requestAtConsume)

        // Warm redelivery of the same request never re-applies.
        composeRule.runOnIdle {
            request.value = LedgersOpenRequest(
                partyId = "cust-1",
                openStatement = false,
                nonce = 1L,
            )
        }
        composeRule.waitForIdle()
        assertEquals(1, consumed)
        composeRule.onNodeWithTag("ledgerDetailName").assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("ledgersTitle").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun statementOpenRequestNavigatesStraightToPreview() {
        val request = mutableStateOf<LedgersOpenRequest?>(null)
        var consumed = 0
        setLedgersContent(request, onConsumed = {
            consumed++
            request.value = null
        })
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerHeaderTotals")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.runOnIdle {
            request.value = LedgersOpenRequest(
                partyId = "cust-1",
                openStatement = true,
                nonce = 1L,
            )
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("statementDocumentPage-1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(1, consumed)
        composeRule.onNodeWithTag("statementDocumentBackButton").assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("ledgerDetailName").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun detailStatementButtonNavigatesToPreviewAndBackReturnsToDetail() {
        val request = mutableStateOf<LedgersOpenRequest?>(null)
        setLedgersContent(request, onConsumed = { request.value = null })
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerHeaderTotals")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle {
            request.value = LedgersOpenRequest(
                partyId = "cust-1",
                openStatement = false,
                nonce = 1L,
            )
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerStatementButton")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ledgerStatementButton").performClick()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("statementDocumentPage-1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("statementDocumentBackButton").performClick()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerStatementButton")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("ledgerDetailName").assertExists()
    }

    @Test
    fun detailReceiveAndEditCallbacksFirePartyId() {
        val request = mutableStateOf<LedgersOpenRequest?>(null)
        val received = mutableListOf<String>()
        val edited = mutableListOf<String>()
        setLedgersContent(
            request,
            onConsumed = { request.value = null },
            onOpenReceivePayment = { received += it },
            onEditOpeningDebt = { edited += it },
        )
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerHeaderTotals")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle {
            request.value = LedgersOpenRequest(
                partyId = "cust-1",
                openStatement = false,
                nonce = 1L,
            )
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerReceiveButton")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ledgerReceiveButton").performClick()
        assertEquals(listOf("cust-1"), received)

        composeRule.onNodeWithTag("ledgerEditOpeningDebtButton").performClick()
        assertEquals(listOf("cust-1"), edited)
    }

    @Test
    fun detailImportBannerVisibleWithSeededTallyInvoice() {
        val request = mutableStateOf<LedgersOpenRequest?>(null)
        setLedgersContent(request, onConsumed = { request.value = null })
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerHeaderTotals")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle {
            request.value = LedgersOpenRequest(
                partyId = "cust-1",
                openStatement = false,
                nonce = 1L,
            )
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerDetailName")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        // The banner sits in the history header below the fold:
        // scroll the lazy column until it composes (T5 carry-in).
        composeRule.waitUntil(timeoutMillis = 10_000) {
            try {
                composeRule.onRoot().performScrollToNode(hasTestTag("ledgerImportBanner"))
            } catch (_: Exception) {
                // Not composed yet: keep polling until it scrolls in.
            }
            composeRule.onAllNodesWithTag("ledgerImportBanner")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("ledgerImportBanner").assertExists()
    }

    @Test
    fun detailHistoryRowTapsFireInvoiceAndReceiptCallbacks() {
        // Fix round 1 pin: sale history rows fire onOpenInvoice and
        // receipt history rows fire onOpenReceipt with the row id
        // (spec section 6 history taps through the shell mediators).
        val request = mutableStateOf<LedgersOpenRequest?>(null)
        val invoices = mutableListOf<String>()
        val receipts = mutableListOf<String>()
        setLedgersContent(
            request,
            onConsumed = { request.value = null },
            onOpenInvoice = { invoices += it },
            onOpenReceipt = { receipts += it },
        )
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerHeaderTotals")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle {
            request.value = LedgersOpenRequest(
                partyId = "cust-1",
                openStatement = false,
                nonce = 1L,
            )
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerDetailName")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onRoot().performScrollToNode(hasTestTag("historyRow-inv-app"))
        composeRule.onNodeWithTag("historyRow-inv-app").performClick()
        assertEquals(listOf("inv-app"), invoices)

        composeRule.onRoot().performScrollToNode(hasTestTag("historyRow-rcpt-1"))
        composeRule.onNodeWithTag("historyRow-rcpt-1").performClick()
        assertEquals(listOf("rcpt-1"), receipts)
    }

    @Test
    fun backFromDetailReturnsToList() {
        val request = mutableStateOf<LedgersOpenRequest?>(null)
        setLedgersContent(request, onConsumed = { request.value = null })
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerHeaderTotals")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle {
            request.value = LedgersOpenRequest(
                partyId = "cust-1",
                openStatement = false,
                nonce = 1L,
            )
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgerDetailName")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        // System back through the activity dispatcher (the
        // internal NavHost registers there); espresso is not on
        // this module's androidTest classpath.
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ledgersTitle")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("ledgerHeaderTotals").assertExists()
    }
}
