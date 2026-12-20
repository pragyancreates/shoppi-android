package com.shoppi.data.search

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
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

/**
 * M18 Task 7: GlobalSearchRepository over a real encrypted DB.
 * Pins: name/sku/barcode/model item matching with archived
 * exclusion, literal %/_ matching (escaped LIKE precedent), the
 * 8-row section cap, customer/supplier name+phone matching,
 * invoice by number or party name, PO by number or supplier
 * name, and blank queries returning nothing.
 */
@RunWith(AndroidJUnit4::class)
class GlobalSearchRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var db: ShoppiDatabase
    private lateinit var repository: DefaultGlobalSearchRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_global_search_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_global_search_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        val dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        db = runBlocking { dbProvider.database() }
        repository = DefaultGlobalSearchRepository(db)
        runBlocking { seed() }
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
    fun itemsMatchNameSkuBarcodeAndModel(): Unit = runBlocking {
        assertThat(repository.searchItems(COMPANY, "alpha").map { it.id })
            .containsExactly("item-alpha")
        assertThat(repository.searchItems(COMPANY, "bet_002").map { it.id })
            .containsExactly("item-underscore")
        assertThat(repository.searchItems(COMPANY, "890123").map { it.id })
            .containsExactly("item-alpha")
        assertThat(repository.searchItems(COMPANY, "x-100").map { it.id })
            .containsExactly("item-alpha")
        assertThat(repository.searchItems(COMPANY, "ALPHA").map { it.id })
            .containsExactly("item-alpha")
    }

    @Test
    fun archivedItemIsExcluded(): Unit = runBlocking {
        assertThat(repository.searchItems(COMPANY, "alpha").map { it.id })
            .doesNotContain("item-archived")
        assertThat(repository.searchItems(COMPANY, "alp-arc")).isEmpty()
    }

    @Test
    fun percentAndUnderscoreInQueryMatchLiterally(): Unit = runBlocking {
        // Item "100% Cotton Shirt" vs "100X Cotton": an unescaped
        // % would match both; the escaped pattern matches only the
        // literal-percent item.
        assertThat(repository.searchItems(COMPANY, "100%").map { it.id })
            .containsExactly("item-percent")
        // SKU BET_002 vs BETX002: an unescaped _ would match both.
        assertThat(repository.searchItems(COMPANY, "bet_002").map { it.id })
            .containsExactly("item-underscore")
        assertThat(repository.searchItems(COMPANY, "betx002").map { it.id })
            .containsExactly("item-x")
    }

    @Test
    fun itemsAreCappedAtEight(): Unit = runBlocking {
        val results = repository.searchItems(COMPANY, "cap item")
        assertThat(results).hasSize(8)
    }

    @Test
    fun customersMatchNameAndPhone(): Unit = runBlocking {
        assertThat(repository.searchCustomers(COMPANY, "asha").map { it.id })
            .containsExactly("customer-asha")
        assertThat(repository.searchCustomers(COMPANY, "98765").map { it.id })
            .containsExactly("customer-asha")
        // Supplier names never leak into the customer section.
        assertThat(repository.searchCustomers(COMPANY, "beta supp")).isEmpty()
    }

    @Test
    fun suppliersMatchNameAndPhone(): Unit = runBlocking {
        assertThat(repository.searchSuppliers(COMPANY, "beta supp").map { it.id })
            .containsExactly("supplier-beta")
        assertThat(repository.searchSuppliers(COMPANY, "900001").map { it.id })
            .containsExactly("supplier-beta")
        assertThat(repository.searchSuppliers(COMPANY, "asha")).isEmpty()
    }

    @Test
    fun invoiceFoundByNumberAndByPartyName(): Unit = runBlocking {
        assertThat(repository.searchInvoices(COMPANY, "inv/101").map { it.id })
            .containsExactly("invoice-1")
        val byParty = repository.searchInvoices(COMPANY, "asha verma")
        assertThat(byParty.map { it.id }).containsExactly("invoice-1")
        assertThat(byParty.single().partyName).isEqualTo("Asha Verma")
        assertThat(byParty.single().number).isEqualTo("INV/101")
    }

    @Test
    fun purchaseOrderFoundByNumberAndBySupplierName(): Unit = runBlocking {
        assertThat(repository.searchPurchaseOrders(COMPANY, "po/7").map { it.id })
            .containsExactly("po-1")
        val bySupplier = repository.searchPurchaseOrders(COMPANY, "beta supp")
        assertThat(bySupplier.map { it.id }).containsExactly("po-1")
        assertThat(bySupplier.single().supplierName).isEqualTo("Beta Suppliers")
        assertThat(bySupplier.single().poNumber).isEqualTo("PO/7")
    }

    @Test
    fun blankQueryReturnsEmptySections(): Unit = runBlocking {
        assertThat(repository.searchItems(COMPANY, "   ")).isEmpty()
        assertThat(repository.searchCustomers(COMPANY, "")).isEmpty()
        assertThat(repository.searchInvoices(COMPANY, " ")).isEmpty()
        assertThat(repository.searchSuppliers(COMPANY, "")).isEmpty()
        assertThat(repository.searchPurchaseOrders(COMPANY, "  ")).isEmpty()
    }

    @Test
    fun otherCompanyRowsNeverMatch(): Unit = runBlocking {
        // Each company sees only its own rows: company-2 has its
        // own Alpha Widget, and the company-1 invoice is invisible.
        assertThat(repository.searchItems("company-2", "alpha").map { it.id })
            .containsExactly("item-other-company")
        assertThat(repository.searchItems(COMPANY, "alpha").map { it.id })
            .doesNotContain("item-other-company")
        assertThat(repository.searchInvoices("company-2", "asha")).isEmpty()
    }

    private suspend fun seed() {
        db.companyDao().insert(companyEntity("company-1"))
        db.companyDao().insert(companyEntity("company-2"))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-1", companyId = COMPANY, name = "General", slug = "general",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-2", companyId = "company-2", name = "General", slug = "general",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-alpha", companyId = COMPANY, name = "Alpha Widget", sku = "ALP-001",
                barcode = "890123", modelNo = "X-100", status = "active",
            ),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-archived", companyId = COMPANY, name = "Alpha Archived", sku = "ALP-ARC",
                barcode = null, modelNo = null, status = "archived",
            ),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-underscore", companyId = COMPANY, name = "Underscore Item", sku = "BET_002",
                barcode = null, modelNo = null, status = "active",
            ),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-x", companyId = COMPANY, name = "Ex Item", sku = "BETX002",
                barcode = null, modelNo = null, status = "active",
            ),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-percent", companyId = COMPANY, name = "100% Cotton Shirt", sku = "COT-1",
                barcode = null, modelNo = null, status = "active",
            ),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-hundred-x", companyId = COMPANY, name = "100X Cotton", sku = "COT-2",
                barcode = null, modelNo = null, status = "active",
            ),
        )
        for (index in 1..10) {
            val padded = if (index < 10) "0" + index else index.toString()
            db.stockItemDao().insert(
                stockItem(
                    id = "item-cap-" + padded, companyId = COMPANY,
                    name = "Cap Item " + padded, sku = "CAP-" + padded,
                    barcode = null, modelNo = null, status = "active",
                ),
            )
        }
        db.stockItemDao().insert(
            stockItem(
                id = "item-other-company", companyId = "company-2", name = "Alpha Widget",
                sku = "ALP-001", barcode = null, modelNo = null, status = "active",
            ),
        )
        db.partyDao().insert(
            party(
                id = "customer-asha", companyId = COMPANY, name = "Asha Verma",
                partyType = "customer", phone = "9876543210",
            ),
        )
        db.partyDao().insert(
            party(
                id = "customer-rahul", companyId = COMPANY, name = "Rahul Mehta",
                partyType = "customer", phone = "9123456780",
            ),
        )
        db.partyDao().insert(
            party(
                id = "supplier-beta", companyId = COMPANY, name = "Beta Suppliers",
                partyType = "supplier", phone = "9000011111",
            ),
        )
        db.invoiceDao().insert(
            invoice(id = "invoice-1", companyId = COMPANY, partyId = "customer-asha"),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(id = "po-1", companyId = COMPANY, supplierId = "supplier-beta"),
        )
    }

    private fun companyEntity(id: String) = CompanyEntity(
        id = id, name = "Test Store", gstin = "19ABCDE1234F1Z5", phone = null, email = null,
        addressLine1 = "1 Main St", addressLine2 = null, city = "Kolkata",
        state = "West Bengal", stateCode = "19", pincode = "700001", invoicePrefix = "INV",
        bankName = null, bankAccountHolder = null, bankAccountNumber = null,
        bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 1L, cloudCompanyId = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun stockItem(
        id: String,
        companyId: String,
        name: String,
        sku: String,
        barcode: String?,
        modelNo: String?,
        status: String,
    ) = StockItemEntity(
        id = id, companyId = companyId, sku = sku, barcode = barcode,
        barcodeKey = barcode?.trim()?.lowercase(), name = name, brand = null, modelNo = modelNo,
        categoryId = if (companyId == COMPANY) "cat-1" else "cat-2", sourceName = name,
        hsnSac = null, gstRateBp = 1800L, unit = "Nos", currentStockMilli = 10_000L,
        reorderPointMilli = 0L, costPricePaise = 0L, sellingPricePaise = 0L, supplierId = null,
        status = status, isStockTracked = true, attributesJson = "{}", presetKey = null,
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun party(
        id: String,
        companyId: String,
        name: String,
        partyType: String,
        phone: String,
    ) = PartyEntity(
        id = id, companyId = companyId, name = name, nameKey = name.lowercase(),
        partyType = partyType,
        parentGroup = if (partyType == "customer") "Sundry Debtors" else "Sundry Creditors",
        balanceType = if (partyType == "customer") "Dr" else "Cr",
        phone = phone, phoneNormalized = phone.takeLast(10), email = null, address = null,
        city = null, state = null, stateCode = null, gstin = null, openingBalancePaise = 0L,
        openingBalanceDate = null, openingBalanceNote = null, currentBalancePaise = 0L,
        contactPerson = null, notes = null, leadTimeDays = null, paymentTerms = null,
        minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun invoice(id: String, companyId: String, partyId: String) = InvoiceEntity(
        id = id, companyId = companyId, invoiceNo = "INV/101", invoiceDate = "2026-01-02",
        buyerName = "Asha Verma", buyerNameKey = "asha verma", buyerContact = null,
        buyerAddress = null, buyerGstin = null, buyerState = null, buyerStateCode = null,
        placeOfSupply = null, placeOfSupplyCode = null, paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100_000L, cgstTotalPaise = 9_000L, sgstTotalPaise = 9_000L,
        igstTotalPaise = 0L, grandTotalPaise = 118_000L, roundOffPaise = 0L,
        amountPaidPaise = 0L, partyId = partyId, sellerName = "Test Store", sellerGstin = null,
        sellerAddressLine1 = null, sellerAddressLine2 = null, sellerCity = null,
        sellerState = null, sellerStateCode = null, sellerPincode = null, sellerPhone = null,
        sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
        sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
        voucherId = null, idempotencyKey = "idem-" + id, payloadFingerprint = "fp-" + id,
        source = "app", createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun purchaseOrder(id: String, companyId: String, supplierId: String) =
        PurchaseOrderEntity(
            id = id, companyId = companyId, poNumber = "PO/7", idempotencyKey = "seed-" + id,
            supplierId = supplierId, supplierName = "Beta Suppliers", status = "submitted",
            expectedDeliveryDate = null, notes = null, totalCostPaise = 10_000L,
            receivedAt = null, cancelledAt = null, createdAt = 1L, updatedAt = 1L,
            rowVersion = 1L, deletedAt = null,
        )

    private companion object {
        const val COMPANY = "company-1"
    }
}