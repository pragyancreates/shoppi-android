package com.shoppi.feature.dashboard.search

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.search.DefaultGlobalSearchRepository
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 * M18 Task 7 device screen test: sections render from a seeded
 * real DB, taps emit the correct SearchNavigation variants, the
 * blank query shows Pages/Actions only, and a gibberish query
 * shows the whole-screen empty copy.
 */
@RunWith(AndroidJUnit4::class)
class GlobalSearchScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: ShoppiDatabase
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStoreFile: File
    private lateinit var testContext: Context
    private lateinit var databaseName: String

    private val navigations = mutableListOf<SearchNavigation>()
    private var role by mutableStateOf(Role.ADMIN)

    @Before
    fun setUp() {
        testContext = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        databaseName = "shoppi_search_test_" + suffix + ".db"
        dataStoreFile = File(testContext.cacheDir, "search-test-" + suffix + ".preferences_pb")
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val dataStore = PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        val dbProvider = AppDatabaseProvider(testContext, keyManager, databaseName)
        db = runBlocking { dbProvider.database() }
        runBlocking { seedFixture() }
    }

    @After
    fun tearDown() {
        try {
            composeRule.setContent { }
            composeRule.waitForIdle()
        } catch (_: Throwable) {
        }
        Thread.sleep(2_000)
        db.close()
        try {
            runBlocking { keyManager.clearForTests() }
        } catch (_: Exception) {
        }
        dataStoreScope.cancel()
        runBlocking { dataStoreScope.coroutineContext[kotlinx.coroutines.Job]?.join() }
        testContext.deleteDatabase(databaseName)
        val dbPath = testContext.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        dataStoreFile.delete()
    }

    private fun setSearchContent() {
        val viewModel = GlobalSearchViewModel(
            DefaultGlobalSearchRepository(db),
            "company-1",
            role,
        )
        composeRule.setContent {
            ShoppiTheme {
                GlobalSearchScreen(
                    viewModel = viewModel,
                    onNavigate = { navigations += it },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitText(text: String) {
        composeRule.waitUntil(timeoutMillis = 15_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun blankQueryShowsPagesAndActionsOnly() {
        setSearchContent()
        awaitTag("search-page-SETTINGS")
        composeRule.onNodeWithText("Pages").assertIsDisplayed()
        composeRule.onNodeWithText("Actions").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Items").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag("search-page-SETTINGS").performClick()
        assertEquals(
            listOf<SearchNavigation>(SearchNavigation.OpenPage(SearchPageKind.SETTINGS)),
            navigations.toList(),
        )
        composeRule.onNodeWithTag("search-action-NEW_ITEM").performClick()
        assertEquals(SearchNavigation.PerformAction(SearchActionKind.NEW_ITEM), navigations.last())
    }

    @Test
    fun entitySectionsRenderAndTapsEmitNavigation() {
        setSearchContent()
        composeRule.onNodeWithTag("global-search-field").performTextInput("zeta")
        awaitTag("search-item-item-zeta")
        composeRule.onNodeWithText("Items").assertIsDisplayed()
        composeRule.onNodeWithText("Customers").assertIsDisplayed()
        composeRule.onNodeWithText("Invoices").assertIsDisplayed()
        composeRule.onNodeWithText("Suppliers").assertIsDisplayed()
        composeRule.onNodeWithText("Purchase Orders").assertIsDisplayed()

        composeRule.onNodeWithTag("search-item-item-zeta").performClick()
        assertEquals(SearchNavigation.OpenItem("item-zeta"), navigations.last())
        composeRule.onNodeWithTag("search-customer-customer-zeta").performClick()
        assertEquals(SearchNavigation.OpenCustomer("customer-zeta"), navigations.last())
        composeRule.onNodeWithTag("search-invoice-invoice-zeta").performClick()
        assertEquals(SearchNavigation.OpenInvoice("invoice-zeta"), navigations.last())
        composeRule.onNodeWithTag("search-supplier-supplier-zeta").performClick()
        assertEquals(SearchNavigation.OpenSupplier("supplier-zeta"), navigations.last())
        composeRule.onNodeWithTag("search-po-po-zeta").performClick()
        assertEquals(
            SearchNavigation.OpenPurchaseOrder("po-zeta"),
            navigations.last(),
        )
        assertTrue(navigations.size == 5)
    }

    @Test
    fun gibberishQueryShowsWholeScreenEmptyCopy() {
        setSearchContent()
        composeRule.onNodeWithTag("global-search-field").performTextInput("zzzznope")
        awaitText("No items match your query.")
        composeRule.onNodeWithTag("search-no-results").assertIsDisplayed()
    }

    private suspend fun seedFixture() {
        db.companyDao().insert(companyEntity())
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = "company-1", name = "General", slug = "general",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.partyDao().insert(
            party(
                id = "customer-zeta", name = "Zeta Customer", partyType = "customer",
                phone = "9876543210",
            ),
        )
        db.partyDao().insert(
            party(
                id = "supplier-zeta", name = "Zeta Suppliers", partyType = "supplier",
                phone = "9000011111",
            ),
        )
        db.stockItemDao().insert(
            StockItemEntity(
                id = "item-zeta", companyId = "company-1", sku = "ZET-1", barcode = null,
                barcodeKey = null, name = "Zeta Widget", brand = null, modelNo = null,
                categoryId = "cat-1", sourceName = "Zeta Widget", hsnSac = null,
                gstRateBp = 1800L, unit = "Nos", currentStockMilli = 10_000L,
                reorderPointMilli = 0L, costPricePaise = 0L, sellingPricePaise = 0L,
                supplierId = "supplier-zeta", status = "active", isStockTracked = true,
                attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
                needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L,
                rowVersion = 1L, deletedAt = null,
            ),
        )
        db.invoiceDao().insert(
            InvoiceEntity(
                id = "invoice-zeta", companyId = "company-1", invoiceNo = "INV/Z1",
                invoiceDate = "2026-01-02", buyerName = "Zeta Customer",
                buyerNameKey = "zeta customer", buyerContact = null, buyerAddress = null,
                buyerGstin = null, buyerState = null, buyerStateCode = null,
                placeOfSupply = null, placeOfSupplyCode = null, paymentTerms = "Cash / UPI",
                taxableSubtotalPaise = 100_000L, cgstTotalPaise = 9_000L,
                sgstTotalPaise = 9_000L, igstTotalPaise = 0L, grandTotalPaise = 118_000L,
                roundOffPaise = 0L, amountPaidPaise = 0L, partyId = "customer-zeta",
                sellerName = "Test Store", sellerGstin = null, sellerAddressLine1 = null,
                sellerAddressLine2 = null, sellerCity = null, sellerState = null,
                sellerStateCode = null, sellerPincode = null, sellerPhone = null,
                sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
                sellerBankAccountNumber = null, sellerBankBranch = null,
                sellerBankIfsc = null, voucherId = null, idempotencyKey = "idem-invoice-zeta",
                payloadFingerprint = "fp-invoice-zeta", source = "app", createdAt = 1L,
                updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.purchaseOrderDao().insert(
            PurchaseOrderEntity(
                id = "po-zeta", companyId = "company-1", poNumber = "PO/Z9",
                idempotencyKey = "seed-po-zeta", supplierId = "supplier-zeta",
                supplierName = "Zeta Suppliers", status = "submitted",
                expectedDeliveryDate = null, notes = null, totalCostPaise = 10_000L,
                receivedAt = null, cancelledAt = null, createdAt = 1L, updatedAt = 1L,
                rowVersion = 1L, deletedAt = null,
            ),
        )
    }

    private fun companyEntity() = CompanyEntity(
        id = "company-1", name = "Test Store", gstin = "19ABCDE1234F1Z5", phone = null,
        email = null, addressLine1 = "1 Main St", addressLine2 = null, city = "Kolkata",
        state = "West Bengal", stateCode = "19", pincode = "700001", invoicePrefix = "INV",
        bankName = null, bankAccountHolder = null, bankAccountNumber = null,
        bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 1L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun party(id: String, name: String, partyType: String, phone: String) = PartyEntity(
        id = id, companyId = "company-1", name = name, nameKey = name.lowercase(),
        partyType = partyType,
        parentGroup = if (partyType == "customer") "Sundry Debtors" else "Sundry Creditors",
        balanceType = if (partyType == "customer") "Dr" else "Cr",
        phone = phone, phoneNormalized = phone.takeLast(10), email = null, address = null,
        city = null, state = null, stateCode = null, gstin = null, openingBalancePaise = 0L,
        openingBalanceDate = null, openingBalanceNote = null, currentBalancePaise = 0L,
        contactPerson = null, notes = null, leadTimeDays = null, paymentTerms = null,
        minOrderQtyMilli = null, isActive = true, tallyGuid = null, createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
}