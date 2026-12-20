package com.shoppi.feature.invoices

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.room.Room
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.WallClock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.party.PartyRepository
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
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
 * InvoicesNavHost open-request test (M11 Task 8, carried contract):
 * a shoppi://invoices deep-link request navigates to detail
 * BEFORE onConsumedOpenRequest fires, and a warm redelivery of
 * the same id inside one host lifetime is applied exactly once
 * (remembered consumed-id guard, suppliers precedent).
 * Repositories are real instances over an in-memory database;
 * the transaction runner is never invoked on these read paths.
 */
@RunWith(AndroidJUnit4::class)
class InvoicesNavHostTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: ShoppiDatabase
    private lateinit var invoiceRepository: InvoiceRepository
    private lateinit var catalogRepository: CatalogRepository
    private lateinit var partyRepository: PartyRepository
    private lateinit var txProvider: AppDatabaseProvider
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var context: Context
    private lateinit var dataStoreFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ShoppiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // C6 commitAndLeave now writes drafts through txProvider on editor
        // exit, so every test gets its own DataStore file + database name:
        // DataStore refuses two active instances on one file across tests
        // whose scopes were never cancelled.
        val unique = System.nanoTime()
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStoreFile = File(context.cacheDir, "invoice-navhost-test-$unique.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { dataStoreFile },
        )
        txProvider = AppDatabaseProvider(
            context,
            DatabaseKeyManager(dataStore),
            databaseName = "invoice-navhost-test-$unique.db",
        )
        val transactionRunner = TransactionRunner(txProvider)
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, WallClock)
        invoiceRepository = InvoiceRepository(
            transactionRunner,
            db.invoiceDao(),
            db.invoiceLineDao(),
            db.invoiceSerialDao(),
            db.invoiceDraftDao(),
            db.partyDao(),
            outboxWriter,
            WallClock,
        )
        catalogRepository = CatalogRepository(
            itemDao = db.stockItemDao(),
            categoryDao = db.categoryDao(),
            customPresetDao = db.companyCustomPresetDao(),
            presetResolver = PresetResolver(emptyList()),
        )
        partyRepository = PartyRepository(
            transactionRunner,
            db.partyDao(),
            db.stockItemDao(),
            db.invoiceDao(),
            db.receiptAllocationDao(),
            outboxWriter,
            WallClock,
            SoftDelete(WallClock),
        )
        runBlocking {
            db.companyDao().insert(companyEntity())
            db.invoiceDao().insert(invoiceEntity())
        }
    }

    @After
    fun tearDown() {
        runCatching { runBlocking { txProvider.closeForRestore() } }
        dataStoreScope.cancel()
        db.close()
        dataStoreFile.delete()
        File(dataStoreFile.path + ".tmp").delete()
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

    private fun invoiceEntity() = InvoiceEntity(
        id = "inv-1",
        companyId = "company-1",
        invoiceNo = "INV-2026-001",
        invoiceDate = "2026-12-10",
        buyerName = "Asha Traders",
        buyerNameKey = "asha traders",
        buyerContact = "9800000001",
        buyerAddress = "12 MG Road",
        buyerGstin = null,
        buyerState = "West Bengal",
        buyerStateCode = "19",
        placeOfSupply = "West Bengal",
        placeOfSupplyCode = "19",
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100000L,
        cgstTotalPaise = 9000L,
        sgstTotalPaise = 9000L,
        igstTotalPaise = 0L,
        grandTotalPaise = 118000L,
        roundOffPaise = 0L,
        amountPaidPaise = 59000L,
        partyId = null,
        sellerName = "Test Store",
        sellerGstin = "19ABCDE1234F1Z5",
        sellerAddressLine1 = "1 Main St",
        sellerAddressLine2 = null,
        sellerCity = "Kolkata",
        sellerState = "West Bengal",
        sellerStateCode = "19",
        sellerPincode = "700001",
        sellerPhone = null,
        sellerEmail = null,
        sellerBankName = null,
        sellerBankAccountHolder = null,
        sellerBankAccountNumber = null,
        sellerBankBranch = null,
        sellerBankIfsc = null,
        voucherId = null,
        idempotencyKey = "key-inv-1",
        payloadFingerprint = "fp-inv-1",
        source = "app",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    @Test
    fun openRequestNavigatesToDetailExactlyOnce() {
        val request = mutableStateOf<InvoiceOpenRequest?>(null)
        var consumed = 0
        // Fold-in (a): event log — consume fires with the request
        // still present (navigate already issued in the same
        // effect), and the shell clear inside consume must not
        // cancel the already-issued navigation to detail.
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        var requestAtConsume: String? = null
        composeRule.setContent {
            ShoppiTheme {
                InvoicesNavHost(
                    companyId = "company-1",
                    role = Role.ADMIN,
                    invoiceRepository = invoiceRepository,
                    catalogRepository = catalogRepository,
                    partyRepository = partyRepository,
                    sellerContext = flowOf(
                        InvoiceSellerContext(stateCode = "19", stateName = "West Bengal"),
                    ),
                    openRequest = request.value,
                    onOpenCustomer = { },
                    onConsumedOpenRequest = {
                        consumed++
                        requestAtConsume = request.value?.invoiceId
                        events += "consumed"
                        // Shell behaviour: clear the seed on consumption.
                        request.value = null
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("invoicesTitle").assertExists()

        composeRule.runOnIdle { request.value = InvoiceOpenRequest("inv-1") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("INV-2026-001", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(1, consumed)
        events += "detail-visible"
        assertEquals("inv-1", requestAtConsume)
        assertEquals(listOf("consumed", "detail-visible"), ArrayList(events))

        // Warm redelivery of the same id: guard must not re-apply.
        composeRule.runOnIdle { request.value = InvoiceOpenRequest("inv-1") }
        composeRule.waitForIdle()

        assertEquals(1, consumed)
        assertTrue(
            composeRule.onAllNodesWithTag("invoicesTitle").fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag("detailBackButton").assertExists()
    }
    @Test
    fun openRequestWithSpecialCharsInIdNavigatesToDetail() {
        // Route-encoding pin: an id containing '/', '?' and '#'
        // must reach detail (Uri.encode on the route segment;
        // NavType decodes the argument back to the raw id).
        val specialId = "inv/1?x#y"
        runBlocking {
            db.invoiceDao().insert(
                invoiceEntity().copy(
                    id = specialId,
                    invoiceNo = "INV-2026-002",
                    idempotencyKey = "key-special",
                    payloadFingerprint = "fp-special",
                ),
            )
        }
        val request = mutableStateOf<InvoiceOpenRequest?>(null)
        var consumed = 0
        composeRule.setContent {
            ShoppiTheme {
                InvoicesNavHost(
                    companyId = "company-1",
                    role = Role.ADMIN,
                    invoiceRepository = invoiceRepository,
                    catalogRepository = catalogRepository,
                    partyRepository = partyRepository,
                    sellerContext = flowOf(
                        InvoiceSellerContext(stateCode = "19", stateName = "West Bengal"),
                    ),
                    openRequest = request.value,
                    onOpenCustomer = { },
                    onConsumedOpenRequest = {
                        consumed++
                        request.value = null
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("invoicesTitle").assertExists()

        composeRule.runOnIdle { request.value = InvoiceOpenRequest(specialId) }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("INV-2026-002", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(1, consumed)
        composeRule.onNodeWithTag("detailBackButton").assertExists()
    }

    @Test
    fun newEditorRequestNavigatesToNewEditorExactlyOnce() {
        // shoppi://create-invoice seed (M11 Task 10): the new-editor
        // variant navigates straight to editor/resume=false BEFORE
        // the consume callback clears the shell seed, and a warm
        // redelivery of the same request never re-applies.
        val request = mutableStateOf<InvoiceOpenRequest?>(null)
        var consumed = 0
        composeRule.setContent {
            ShoppiTheme {
                InvoicesNavHost(
                    companyId = "company-1",
                    role = Role.ADMIN,
                    invoiceRepository = invoiceRepository,
                    catalogRepository = catalogRepository,
                    partyRepository = partyRepository,
                    sellerContext = flowOf(
                        InvoiceSellerContext(stateCode = "19", stateName = "West Bengal"),
                    ),
                    openRequest = request.value,
                    onOpenCustomer = { },
                    onConsumedOpenRequest = {
                        consumed++
                        request.value = null
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("invoicesTitle").assertExists()

        composeRule.runOnIdle { request.value = InvoiceOpenRequest(openNewEditor = true) }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("editorTitle").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(1, consumed)
        assertTrue(
            composeRule.onAllNodesWithTag("invoicesTitle").fetchSemanticsNodes().isEmpty(),
        )

        composeRule.runOnIdle { request.value = InvoiceOpenRequest(openNewEditor = true) }
        composeRule.waitForIdle()
        assertEquals(1, consumed)
        composeRule.onNodeWithTag("editorTitle").assertExists()
    }

    @Test
    fun detailPrintButtonNavigatesToPreviewAndBackReturnsToDetail() {
        // M12 Task 9: detail entry reaches the preview/{invoiceId}
        // destination, which renders the document, and Back pops
        // to detail.
        val request = mutableStateOf<InvoiceOpenRequest?>(null)
        composeRule.setContent {
            ShoppiTheme {
                InvoicesNavHost(
                    companyId = "company-1",
                    role = Role.ADMIN,
                    invoiceRepository = invoiceRepository,
                    catalogRepository = catalogRepository,
                    partyRepository = partyRepository,
                    sellerContext = flowOf(
                        InvoiceSellerContext(stateCode = "19", stateName = "West Bengal"),
                    ),
                    openRequest = request.value,
                    onOpenCustomer = { },
                    onConsumedOpenRequest = {
                        request.value = null
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("invoicesTitle").assertExists()

        composeRule.runOnIdle { request.value = InvoiceOpenRequest("inv-1") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("detailPrintButton").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detailPrintButton").performClick()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("documentPage-1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("documentPrintButton").assertExists()
        composeRule.onNodeWithTag("documentShareButton").assertExists()
        composeRule.onNodeWithTag("documentSaveButton").assertExists()
        assertTrue(
            composeRule.onAllNodesWithText("Tax Invoice - INV-2026-001")
                .fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithTag("invoicesTitle").fetchSemanticsNodes().isEmpty(),
        )

        composeRule.onNodeWithTag("documentBackButton").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("detailBackButton").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detailPrintButton").assertExists()
    }

    private fun editableTextOf(tag: String): String =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text.toString()

    @Test
    fun sellerTransitionAfterEditsKeepsLinesAndIdempotencyKey() {
        // Autosave writes through TransactionRunner -> the provider
        // file DB (not the in-memory read DB). Seed its company row
        // (draft FK) and clear any stale draft from earlier runs.
        val txDb = runBlocking { txProvider.database() }
        runCatching { runBlocking { txDb.companyDao().insert(companyEntity()) } }
        assertTrue(
            "tx company seeded",
            runBlocking { txDb.companyDao().getById("company-1") } != null,
        )
        runBlocking { txDb.invoiceDraftDao().deleteForCompany("company-1") }
        val sellerFlow = kotlinx.coroutines.flow.MutableStateFlow(InvoiceSellerContext())
        composeRule.setContent {
            ShoppiTheme {
                InvoicesNavHost(
                    companyId = "company-1",
                    role = Role.ADMIN,
                    invoiceRepository = invoiceRepository,
                    catalogRepository = catalogRepository,
                    partyRepository = partyRepository,
                    sellerContext = sellerFlow,
                    openRequest = null,
                    onOpenCustomer = { },
                    onConsumedOpenRequest = { },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("newInvoiceButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editorTitle").assertExists()

        // Type edits while the seller is still blank.
        composeRule.onNodeWithTag("buyerNameField").performTextReplacement("Walk Buyer")
        composeRule.onNodeWithTag("lineDescription-line-1")
            .performTextReplacement("Manual Widget")
        composeRule.onNodeWithTag("lineRate-line-1").performTextReplacement("100")
        composeRule.waitForIdle()
        assertEquals("Walk Buyer", editableTextOf("buyerNameField"))
        assertEquals("Manual Widget", editableTextOf("lineDescription-line-1"))

        // Autosave (500ms debounce) must land a draft under key K1.
        fun draftNow() = runBlocking { txDb.invoiceDraftDao().getForCompany("company-1") }
        val deadline1 = System.currentTimeMillis() + 10_000
        var draft = draftNow()
        while ((draft == null || !draft.payloadJson.contains("Walk Buyer")) &&
            System.currentTimeMillis() < deadline1
        ) {
            Thread.sleep(200)
            draft = draftNow()
        }
        assertTrue("draft autosaved, lastSeen=" + draft?.payloadJson, draft != null && draft.payloadJson.contains("Walk Buyer"))
        val key1 = draft!!.idempotencyKey
        assertTrue(key1.isNotBlank())

        // Seller loads (blank -> real company row). The SAME editor
        // VM must stay alive: lines and idempotency key survive.
        sellerFlow.value = InvoiceSellerContext(
            stateCode = "19", stateName = "West Bengal", gstin = "",
        )
        composeRule.waitForIdle()

        assertEquals("Walk Buyer", editableTextOf("buyerNameField"))
        assertEquals("Manual Widget", editableTextOf("lineDescription-line-1"))

        // A post-transition edit autosaves under the SAME key with
        // the pre-transition edits intact in the payload.
        composeRule.onNodeWithTag("lineRate-line-1").performTextReplacement("150")
        val deadline2 = System.currentTimeMillis() + 10_000
        var draft2 = draftNow()
        while ((draft2 == null || !draft2.payloadJson.contains("\"150\"")) &&
            System.currentTimeMillis() < deadline2
        ) {
            Thread.sleep(200)
            draft2 = draftNow()
        }
        assertTrue("post-seller autosave", draft2 != null)
        assertEquals(key1, draft2!!.idempotencyKey)
        assertTrue(draft2.payloadJson.contains("Walk Buyer"))
        assertTrue(draft2.payloadJson.contains("Manual Widget"))
    }

    @Test
    fun returningToListAfterInSessionWriteShowsNewInvoice() {
        // M21 final-review regression pin: the list VM outlives
        // editor/detail navigation and cachedIn never re-queries
        // the snapshot PagingSource on its own, so returning to the
        // list must republish the query and show the new row
        // without a cold relaunch. The new row is inserted while
        // detail is on top (same post-save Room state).
        composeRule.setContent {
            ShoppiTheme {
                InvoicesNavHost(
                    companyId = "company-1",
                    role = Role.ADMIN,
                    invoiceRepository = invoiceRepository,
                    catalogRepository = catalogRepository,
                    partyRepository = partyRepository,
                    sellerContext = flowOf(
                        InvoiceSellerContext(stateCode = "19", stateName = "West Bengal"),
                    ),
                    openRequest = null,
                    onOpenCustomer = { },
                    onConsumedOpenRequest = { },
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("invoiceRow-inv-1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("invoiceRow-inv-1").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("detailBackButton").fetchSemanticsNodes().isNotEmpty()
        }

        runBlocking {
            db.invoiceDao().insert(
                invoiceEntity().copy(
                    id = "inv-2",
                    invoiceNo = "INV-2026-002",
                    idempotencyKey = "key-inv-2",
                    payloadFingerprint = "fp-inv-2",
                ),
            )
        }

        composeRule.onNodeWithTag("detailBackButton").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("INV-2026-002", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("invoicesTitle").assertExists()
    }
}