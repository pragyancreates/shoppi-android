package com.shoppi.data.catalog

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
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
 * Item supplier validation pins (M10 Task 9, spec section 7.1 / D8):
 * create and update require a non-null supplierId to be a live supplier
 * of the same company (active not required); anything else is a
 * VALIDATION failure on field "supplierId" with nothing written.
 * Presence-tracked patch merge: Omitted keeps the stored supplier,
 * Explicit(null) clears, Explicit(id) sets after validation.
 */
@RunWith(AndroidJUnit4::class)
class ItemSupplierValidationTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock
    private var idCounter = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_item_supplier_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_item_supplier_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        idCounter = 0
        db = runBlocking { dbProvider.database() }
        runBlocking {
            db.companyDao().insert(seedCompany(COMPANY))
            db.companyDao().insert(seedCompany(OTHER_COMPANY))
            db.categoryDao().insert(
                CategoryEntity(
                    id = "cat-1", companyId = COMPANY, name = "Widgets", slug = "widgets",
                    createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
                ),
            )
        }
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
        File(dbPath).delete(); File(dbPath + "-journal").delete(); File(dbPath + "-wal").delete(); File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) dataStoreFile.delete()
    }

    // ---------- create ----------

    @Test
    fun createStoresValidActiveSupplier() = runBlocking {
        insertParty(party(id = "sup-1", companyId = COMPANY, name = "Alpha Supplies"))
        val result = repository().createItem(
            COMPANY, Role.ADMIN, baseInput(sku = "SKU-OK", supplierId = "sup-1"),
        )
        assertThat(db.stockItemDao().getById(successId(result))!!.supplierId).isEqualTo("sup-1")
    }

    @Test
    fun createStoresInactiveSupplier() = runBlocking {
        insertParty(party(id = "sup-1", companyId = COMPANY, name = "Old Partner", isActive = false))
        val result = repository().createItem(
            COMPANY, Role.ADMIN, baseInput(sku = "SKU-INACTIVE", supplierId = "sup-1"),
        )
        assertThat(db.stockItemDao().getById(successId(result))!!.supplierId).isEqualTo("sup-1")
    }

    @Test
    fun createWithoutSupplierStoresNull() = runBlocking {
        val result = repository().createItem(
            COMPANY, Role.ADMIN, baseInput(sku = "SKU-NONE", supplierId = null),
        )
        assertThat(db.stockItemDao().getById(successId(result))!!.supplierId).isNull()
    }

    @Test
    fun createRejectsUnknownSupplierAndWritesNothing() = runBlocking {
        val failure = assertSupplierValidation(
            repository().createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-BAD", supplierId = "sup-missing")),
        )
        assertThat(failure.reason).isEqualTo(ItemFailure.VALIDATION)
        assertThat(db.stockItemDao().getBySku(COMPANY, "SKU-BAD")).isNull()
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
    }

    @Test
    fun createRejectsOtherCompanySupplier() = runBlocking {
        insertParty(party(id = "sup-other", companyId = OTHER_COMPANY, name = "Other Co Supplies"))
        assertSupplierValidation(
            repository().createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-XCO", supplierId = "sup-other")),
        )
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
    }

    @Test
    fun createRejectsCustomerPartyAsSupplier() = runBlocking {
        insertParty(
            party(id = "cust-1", companyId = COMPANY, name = "Buyer One", partyType = "customer"),
        )
        assertSupplierValidation(
            repository().createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-CUST", supplierId = "cust-1")),
        )
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
    }

    @Test
    fun createRejectsTombstonedSupplier() = runBlocking {
        insertParty(
            party(id = "sup-gone", companyId = COMPANY, name = "Gone Supplies").copy(deletedAt = 9L),
        )
        assertSupplierValidation(
            repository().createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-GONE", supplierId = "sup-gone")),
        )
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
    }

    // ---------- update merge matrix ----------

    @Test
    fun updateOmittedKeepsStoredSupplier() = runBlocking {
        insertParty(party(id = "sup-1", companyId = COMPANY, name = "Alpha Supplies"))
        insertStoredItem(storedItem(id = "item-1", supplierId = "sup-1"))
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-1", ItemPatch(name = "Renamed Widget"), fromFormSave = true,
        )
        successId(result)
        val stored = db.stockItemDao().getById("item-1")!!
        assertThat(stored.name).isEqualTo("Renamed Widget")
        assertThat(stored.supplierId).isEqualTo("sup-1")
    }

    @Test
    fun updateStatusOnlyPatchLeavesSupplierUntouched() = runBlocking {
        insertParty(party(id = "sup-1", companyId = COMPANY, name = "Alpha Supplies"))
        insertStoredItem(storedItem(id = "item-1", supplierId = "sup-1"))
        val repo = repository()
        successId(
            repo.updateItem(
                COMPANY, Role.ADMIN, "item-1",
                ItemPatch(status = "discontinued"), fromFormSave = false,
            ),
        )
        assertThat(db.stockItemDao().getById("item-1")!!.supplierId).isEqualTo("sup-1")
    }

    @Test
    fun updateExplicitNullClearsSupplier() = runBlocking {
        insertParty(party(id = "sup-1", companyId = COMPANY, name = "Alpha Supplies"))
        insertStoredItem(storedItem(id = "item-1", supplierId = "sup-1"))
        val repo = repository()
        successId(
            repo.updateItem(
                COMPANY, Role.ADMIN, "item-1",
                ItemPatch(supplier = SupplierInput.Explicit(null)), fromFormSave = true,
            ),
        )
        assertThat(db.stockItemDao().getById("item-1")!!.supplierId).isNull()
    }

    @Test
    fun updateExplicitValidAndInactiveSuppliersSet() = runBlocking {
        insertParty(party(id = "sup-1", companyId = COMPANY, name = "Alpha Supplies"))
        insertParty(party(id = "sup-2", companyId = COMPANY, name = "Old Partner", isActive = false))
        insertStoredItem(storedItem(id = "item-1", supplierId = null))
        val repo = repository()
        successId(
            repo.updateItem(
                COMPANY, Role.ADMIN, "item-1",
                ItemPatch(supplier = SupplierInput.Explicit("sup-1")), fromFormSave = true,
            ),
        )
        assertThat(db.stockItemDao().getById("item-1")!!.supplierId).isEqualTo("sup-1")
        // Keeping/setting an inactive supplier is allowed (web behaviour).
        successId(
            repo.updateItem(
                COMPANY, Role.ADMIN, "item-1",
                ItemPatch(supplier = SupplierInput.Explicit("sup-2")), fromFormSave = true,
            ),
        )
        assertThat(db.stockItemDao().getById("item-1")!!.supplierId).isEqualTo("sup-2")
    }

    @Test
    fun updateExplicitUnknownRejectedAndNothingWritten() = runBlocking {
        insertParty(party(id = "sup-1", companyId = COMPANY, name = "Alpha Supplies"))
        insertStoredItem(storedItem(id = "item-1", supplierId = "sup-1"))
        val before = db.stockItemDao().getById("item-1")!!
        assertSupplierValidation(
            repository().updateItem(
                COMPANY, Role.ADMIN, "item-1",
                ItemPatch(name = "Should Not Stick", supplier = SupplierInput.Explicit("sup-missing")),
                fromFormSave = true,
            ),
        )
        val after = db.stockItemDao().getById("item-1")!!
        assertThat(after).isEqualTo(before)
    }

    @Test
    fun updateExplicitOtherCompanyAndCustomerRejected() = runBlocking {
        insertParty(party(id = "sup-other", companyId = OTHER_COMPANY, name = "Other Co Supplies"))
        insertParty(
            party(id = "cust-1", companyId = COMPANY, name = "Buyer One", partyType = "customer"),
        )
        insertStoredItem(storedItem(id = "item-1", supplierId = null))
        val repo = repository()
        for (badId in listOf("sup-other", "cust-1")) {
            assertSupplierValidation(
                repo.updateItem(
                    COMPANY, Role.ADMIN, "item-1",
                    ItemPatch(supplier = SupplierInput.Explicit(badId)), fromFormSave = true,
                ),
            )
            assertThat(db.stockItemDao().getById("item-1")!!.supplierId).isNull()
        }
    }

    // ---------- fixtures ----------

    private fun repository(): ItemRepository {
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)
        return ItemRepository(
            transactionRunner = TransactionRunner(dbProvider),
            itemDao = db.stockItemDao(),
            movementDao = db.stockMovementDao(),
            categoryDao = db.categoryDao(),
            companyDao = db.companyDao(),
            customPresetDao = db.companyCustomPresetDao(),
            presetResolver = PresetResolver(emptyList()),
            categorySeeder = CategorySeeder(clock, outboxWriter),
            reorderDefaultsRepository = ReorderDefaultsRepository(db.appSettingDao(), clock),
            outboxWriter = outboxWriter,
            clock = clock,
            idProvider = { "item-" + (++idCounter) },
        )
    }

    private fun baseInput(sku: String, supplierId: String?) = ItemInput(
        name = "Widget",
        categoryId = "cat-1",
        gstRatePercent = 18,
        unit = "Nos",
        currentStock = Quantity(0),
        sku = sku,
        supplierId = supplierId,
    )

    private fun insertParty(entity: PartyEntity) = runBlocking { db.partyDao().insert(entity) }

    private fun insertStoredItem(item: StockItemEntity) = runBlocking { db.stockItemDao().insert(item) }

    private fun storedItem(id: String, supplierId: String?): StockItemEntity = StockItemEntity(
        id = id, companyId = COMPANY, sku = "SKU-$id", barcode = null, barcodeKey = null,
        name = "Widget", brand = null, modelNo = null, categoryId = "cat-1",
        sourceName = "Widget", hsnSac = null, gstRateBp = 1800L, unit = "Nos",
        currentStockMilli = 0L, reorderPointMilli = 2_000L,
        costPricePaise = 0L, sellingPricePaise = 0L, supplierId = supplierId,
        status = "active", isStockTracked = true, attributesJson = "{}",
        presetKey = null, modelNoNotApplicable = false, needsReview = false,
        tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun party(
        id: String,
        companyId: String,
        name: String,
        partyType: String = "supplier",
        isActive: Boolean = true,
    ): PartyEntity = PartyEntity(
        id = id, companyId = companyId, name = name,
        nameKey = name.trim().lowercase(),
        partyType = partyType,
        parentGroup = if (partyType == "supplier") "Sundry Creditors" else "Sundry Debtors",
        balanceType = if (partyType == "supplier") "Cr" else "Dr",
        phone = null, phoneNormalized = null, email = null, address = null,
        city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null,
        leadTimeDays = null, paymentTerms = null, minOrderQtyMilli = null,
        isActive = isActive, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun seedCompany(id: String): CompanyEntity = CompanyEntity(
        id = id, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun successId(result: ItemResult): String {
        assertThat(result).isInstanceOf(ItemResult.Success::class.java)
        return (result as ItemResult.Success).itemId
    }

    private fun assertSupplierValidation(result: ItemResult): ItemResult.Failure {
        assertThat(result).isInstanceOf(ItemResult.Failure::class.java)
        val failure = result as ItemResult.Failure
        assertThat(failure.reason).isEqualTo(ItemFailure.VALIDATION)
        assertThat(failure.fieldErrors["supplierId"])
            .isEqualTo("Selected supplier is not available.")
        return failure
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "company-1"
        const val OTHER_COMPANY = "company-2"
    }
}
