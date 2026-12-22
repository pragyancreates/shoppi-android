package com.shoppi.feature.invoices

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.WallClock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.security.DatabaseKeyManager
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * M21 fix-round-2 recreation pin: process/activity recreation while
 * the internal back stack top is detail. The list destination is
 * never composed in the new list-VM lifetime, so the host must seed
 * the VM as visited from the restored back stack; otherwise the
 * first pop-back resume is coalesced with the VM-init snapshot and
 * the list stays stale after a post-restore write.
 *
 * Uses a real ComponentActivity with ActivityScenario.recreate()
 * (fresh ViewModelStore + saved NavController state), which is the
 * closest in-process analogue of process death restoration.
 */
@RunWith(AndroidJUnit4::class)
class InvoicesNavHostRecreationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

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
        val unique = System.nanoTime()
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStoreFile = File(context.cacheDir, "invoice-recreation-test-$unique.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { dataStoreFile },
        )
        txProvider = AppDatabaseProvider(
            context,
            DatabaseKeyManager(dataStore),
            databaseName = "invoice-recreation-test-$unique.db",
        )
        // Paging reads through TransactionRunner. Seed and observe that same database.
        db = runBlocking { txProvider.database() }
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
        // Dispose navigation and its collectors before closing their database.
        composeRule.activityRule.scenario.close()
        runCatching { runBlocking { txProvider.closeForRestore() } }
        dataStoreScope.cancel()
        dataStoreFile.delete()
        File(dataStoreFile.path + ".tmp").delete()
    }

    private fun setHostContent() {
        composeRule.runOnUiThread { attachHost() }
        composeRule.waitForIdle()
    }

    private fun attachHost() {
        composeRule.activity.setContent {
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
    }

    @Test
    fun popBackAfterRecreationAtDetailShowsNewInvoice() {
        setHostContent()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("invoiceRow-inv-1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("invoiceRow-inv-1").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("detailBackButton").fetchSemanticsNodes().isNotEmpty()
        }

        // Recreate the host activity: fresh ViewModelStore, saved
        // NavController back stack restored on top at detail. The
        // list VM-init snapshot runs here (before the write below).
        composeRule.activityRule.scenario.recreate()
        // ComponentActivity keeps its ViewModelStore across
        // recreate() (configuration change). Process death does not:
        // discard it so the list VM is genuinely fresh while the
        // NavController's saved back stack stays restored.
        composeRule.activity.runOnUiThread {
            composeRule.activity.viewModelStore.clear()
        }
        setHostContent()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("detailBackButton").fetchSemanticsNodes().isNotEmpty()
        }
        // Diagnostic: the restored top must be detail, with no list composed.
        org.junit.Assert.assertTrue(
            "list must not be composed while detail is restored on top",
            composeRule.onAllNodesWithTag("invoicesTitle").fetchSemanticsNodes().isEmpty(),
        )

        // Write lands AFTER the new VM's init snapshot, while the
        // restored detail is on top and the list is never composed.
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

    @Test
    fun editingSurvivesActivityRecreation() {
        setHostContent()
        composeRule.onNodeWithTag("newInvoiceButton").performClick()
        composeRule.onNodeWithTag("buyerNameField").performTextInput("Rotation Buyer")
        composeRule.activityRule.scenario.recreate()
        setHostContent()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("Rotation Buyer").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun backWithinDebounceFlushesDraftEdits() {
        setHostContent()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("invoicesTitle").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("newInvoiceButton").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("buyerNameField").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("buyerNameField").performTextInput("Back Debounce Buyer")
        // Tap Back inside the 500ms autosave debounce window.
        composeRule.onNodeWithTag("editorBackButton").performClick()
        // The NavHost back/dismiss flush must have persisted the latest edit.
        // Observe the committed value without repeatedly competing for an
        // encrypted DB connection. Virtual-time tests pin the 500 ms delay.
        runBlocking {
            withTimeout(45_000) {
                invoiceRepository.observeDraft("company-1").first {
                    it?.payloadJson?.contains("Back Debounce Buyer") == true
                }
            }
        }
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
}
