package com.shoppi.feature.catalog

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.catalog.ItemRepository
import com.shoppi.data.catalog.PresetResolver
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
import com.shoppi.feature.catalog.csv.CATALOG_CSV_IMPORT_FIELDS
import com.shoppi.feature.catalog.csv.autoMapCsvHeaders
import com.shoppi.feature.catalog.csv.buildCatalogCsvText
import com.shoppi.feature.catalog.csv.executeCatalogCsvImport
import com.shoppi.feature.catalog.csv.mapCsvRows
import com.shoppi.feature.catalog.csv.validateCsvRows
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CsvEngine
import com.shoppi.model.party.SupplierLookupEntry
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
 * Catalog CSV instrumented tests (Plan 07 Task 10): real Room +
 * ItemRepository create path. Pins: visible-only export, shuffled
 * column import landing with opening movements, unknown category ->
 * Uncategorized + warning, invalid rows skipped while valid rows
 * land, the documented lossy export->import round-trip
 * (HSN/GST/Barcode/Unit/Preset/Status are not export columns),
 * and the M10 supplier column: export resolves the supplier name
 * and import resolves it back to the live supplier id.
 */
@RunWith(AndroidJUnit4::class)
class CatalogCsvTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private val clock = object : Clock {
        override fun nowMillis(): Long = NOW
    }
    private var idCounter = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_csv_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_csv_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = dataStoreScope, produceFile = { dataStoreFile },
        )
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        db = runBlocking { dbProvider.database() }
        runBlocking { db.companyDao().insert(seedCompany(COMPANY)) }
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
    fun exportContainsVisibleRowsOnlyWithWebHeader() = runBlocking {
        insertCategory("cat-tv", "Televisions", "televisions")
        insertCategory("cat-audio", "Audio & Video", "audio-video")
        db.stockItemDao().insert(
            storedItem(id = "item-lg", sku = "SKU-LG", name = "LG TV", brand = "LG", categoryId = "cat-tv"),
        )
        db.stockItemDao().insert(
            storedItem(id = "item-sony", sku = "SKU-SONY", name = "Sony Speaker", brand = "Sony", categoryId = "cat-audio"),
        )
        val catalogRepository = CatalogRepository(
            db.stockItemDao(), db.categoryDao(), db.companyCustomPresetDao(),
            PresetResolver(emptyList()),
        )
        val visible = catalogRepository.visibleItems(
            COMPANY, "", CatalogFilters(brand = "LG"), CatalogSort(key = null, ascending = true),
        )
        val categoryNames = db.categoryDao().getLiveByCompany(COMPANY).associate { it.id to it.name }
        val text = buildCatalogCsvText(visible, categoryNames, emptyMap())
        val lines = text.lines()
        assertThat(lines[0]).isEqualTo(
            "Name,SKU,Model,Brand,Category,Supplier,Quantity,Reorder Point,Unit Cost,Price,Status",
        )
        assertThat(text).contains("LG TV")
        assertThat(text).doesNotContain("Sony Speaker")
        Unit
    }

    @Test
    fun importLandsItemsWithOpeningMovementsAndUncategorizedFallback() = runBlocking {
        insertCategory("cat-tv", "Televisions", "televisions")
        val csv = listOf(
            "SKU,Name,Quantity,Category,Unit Cost,Price,Reorder Point,Barcode",
            "SKU-OK1,LG TV,5,televisions,18000,21999,2,BC1",
            "SKU-OK2,Widget,3,Widgets,10,20,,",
        ).joinToString("\n")

        val outcome = runImport(csv, COMPANY, listOf(category("cat-tv", "Televisions", COMPANY)))

        assertThat(outcome.created).isEqualTo(2)
        assertThat(outcome.failed).isEqualTo(0)
        assertThat(outcome.reasons).containsExactly("Row 2: Widget: New category: \"Widgets\"")

        val known = db.stockItemDao().getBySku(COMPANY, "SKU-OK1")!!
        assertThat(known.categoryId).isEqualTo("cat-tv")
        assertThat(known.gstRateBp).isEqualTo(1800L)
        assertThat(known.hsnSac).isEqualTo("8528")
        assertThat(known.reorderPointMilli).isEqualTo(2000L)
        assertThat(known.barcode).isEqualTo("BC1")
        assertThat(known.supplierId).isNull()
        assertThat(known.status).isEqualTo("active")
        val knownMovements = db.stockMovementDao().observeByItem(COMPANY, known.id).first()
        assertThat(knownMovements).hasSize(1)
        assertThat(knownMovements.single().movementType).isEqualTo("opening")
        assertThat(knownMovements.single().quantityDeltaMilli).isEqualTo(5000L)

        val unknown = db.stockItemDao().getBySku(COMPANY, "SKU-OK2")!!
        val uncategorized = db.categoryDao().getLiveBySlug(COMPANY, "uncategorized")!!
        assertThat(unknown.categoryId).isEqualTo(uncategorized.id)
        // Blank Reorder Point cell -> settings factory default (10).
        assertThat(unknown.reorderPointMilli).isEqualTo(10_000L)
        val unknownMovements = db.stockMovementDao().observeByItem(COMPANY, unknown.id).first()
        assertThat(unknownMovements.single().quantityDeltaMilli).isEqualTo(3000L)
        Unit
    }

    @Test
    fun invalidRowsAreReportedAndSkippedWhileValidRowsLand() = runBlocking {
        insertCategory("cat-tv", "Televisions", "televisions")
        val csv = listOf(
            "Name,SKU,Quantity",
            ",SKU-BLANK,1",
            "Dup One,SKU-DUP,1",
            "Dup Two,sku-dup,1",
            "Bad Num,SKU-NUM,abc",
            "Good,SKU-GOOD,2",
        ).joinToString("\n")

        val parsed = CsvEngine.parse(csv)
        val mapping = autoMapCsvHeaders(parsed.first())
        val validated = validateCsvRows(
            mapCsvRows(parsed.first(), parsed.drop(1), mapping),
            CATALOG_CSV_IMPORT_FIELDS,
            existingSkus = emptyList(),
            knownCategories = listOf("Televisions"),
        )
        assertThat(validated[0].errors).containsExactly("Missing required field: Name")
        assertThat(validated[2].errors).containsExactly("Duplicate SKU")
        assertThat(validated[3].errors).containsExactly("Quantity must be a number")

        val repo = repository()
        val outcome = executeCatalogCsvImport(validated, listOf(category("cat-tv", "Televisions", COMPANY))) { input ->
            repo.createItem(COMPANY, Role.ADMIN, input)
        }
        assertThat(outcome.created).isEqualTo(2)
        assertThat(outcome.failed).isEqualTo(0)
        assertThat(db.stockItemDao().getBySku(COMPANY, "SKU-GOOD")).isNotNull()
        assertThat(db.stockItemDao().getBySku(COMPANY, "SKU-BLANK")).isNull()
        assertThat(db.stockItemDao().getBySku(COMPANY, "SKU-NUM")).isNull()
        Unit
    }

    @Test
    fun exportImportRoundTripIsLossyAsDocumented() = runBlocking {
        insertCategory("cat-tv", "Televisions", "televisions")
        insertSupplier("sup-1", COMPANY, "Alpha Supplies")
        db.stockItemDao().insert(
            storedItem(
                id = "item-src", sku = "SKU-RT", name = "Round Trip TV", brand = "LG",
                modelNo = "RT1", categoryId = "cat-tv", hsnSac = "9999",
                gstRateBp = 500L, barcode = "BC-9", unit = "Kg",
                currentStockMilli = 7000L, reorderPointMilli = 4000L,
                costPricePaise = 100000L, sellingPricePaise = 120000L,
                status = "discontinued", supplierId = "sup-1",
            ),
        )
        val source = db.stockItemDao().getBySku(COMPANY, "SKU-RT")!!
        val text = buildCatalogCsvText(
            listOf(source), mapOf("cat-tv" to "Televisions"),
            mapOf("sup-1" to "Alpha Supplies"),
        )
        assertThat(text.lines()[0]).contains("Supplier")
        assertThat(text).contains("Alpha Supplies")

        // Wipe: import into a fresh second company (its own supplier
        // row with the same name there so import resolves back;
        // party ids are globally unique, hence sup-2).
        db.companyDao().insert(seedCompany(COMPANY_2))
        insertSupplier("sup-2", COMPANY_2, "Alpha Supplies")
        insertCategory("cat-tv2", "Televisions", "televisions", COMPANY_2)
        // Default auto-map must work end-to-end on export headers:
        // exact claiming gives Unit Cost to costPrice and leaves
        // unit unmapped (fix round 1; no manual override needed).
        val outcome = runImport(
            text, COMPANY_2,
            listOf(category("cat-tv2", "Televisions", COMPANY_2)),
            suppliers = listOf(SupplierLookupEntry("sup-2", "Alpha Supplies", isActive = true)),
        )
        assertThat(outcome.created).isEqualTo(1)
        assertThat(outcome.failed).isEqualTo(0)

        val roundTripped = db.stockItemDao().getBySku(COMPANY_2, "SKU-RT")!!
        // Lossy columns that DO survive.
        assertThat(roundTripped.name).isEqualTo("Round Trip TV")
        assertThat(roundTripped.brand).isEqualTo("LG")
        assertThat(roundTripped.modelNo).isEqualTo("RT1")
        assertThat(roundTripped.currentStockMilli).isEqualTo(7000L)
        assertThat(roundTripped.reorderPointMilli).isEqualTo(4000L)
        assertThat(roundTripped.costPricePaise).isEqualTo(100000L)
        assertThat(roundTripped.sellingPricePaise).isEqualTo(120000L)
        assertThat(roundTripped.categoryId).isEqualTo("cat-tv2")
        // Documented losses: no Barcode/Unit/HSN/GST/Status columns.
        assertThat(roundTripped.barcode).isNull()
        assertThat(roundTripped.unit).isEqualTo("Nos")
        assertThat(roundTripped.hsnSac).isEqualTo("8528")
        assertThat(roundTripped.gstRateBp).isEqualTo(1800L)
        assertThat(roundTripped.status).isEqualTo("active")
        // Supplier survives the round-trip (M10): name exported,
        // name resolved back to the live supplier id on import.
        assertThat(roundTripped.supplierId).isEqualTo("sup-2")
        assertThat(roundTripped.presetKey).isNull()
        Unit
    }

    // ---------- helpers ----------

    private suspend fun runImport(
        csvText: String,
        companyId: String,
        categories: List<CategoryEntity>,
        suppliers: List<SupplierLookupEntry> = emptyList(),
    ) = run {
        val parsed = CsvEngine.parse(csvText)
        val mapping = autoMapCsvHeaders(parsed.first())
        val validated = validateCsvRows(
            mapCsvRows(parsed.first(), parsed.drop(1), mapping),
            CATALOG_CSV_IMPORT_FIELDS,
            existingSkus = emptyList(),
            knownCategories = categories.map { it.name },
            suppliers = suppliers,
        )
        val repo = repository()
        executeCatalogCsvImport(validated, categories, suppliers) { input ->
            repo.createItem(companyId, Role.ADMIN, input)
        }
    }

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

    private fun insertSupplier(id: String, companyId: String, name: String) = runBlocking {
        db.partyDao().insert(
            PartyEntity(
                id = id, companyId = companyId, name = name,
                nameKey = name.trim().lowercase(), partyType = "supplier",
                parentGroup = "Sundry Creditors", balanceType = "Cr",
                phone = null, phoneNormalized = null, email = null, address = null,
                city = null, state = null, stateCode = null, gstin = null,
                openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
                currentBalancePaise = 0L, contactPerson = null, notes = null,
                leadTimeDays = null, paymentTerms = null, minOrderQtyMilli = null,
                isActive = true, tallyGuid = null,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
    }

    private fun seedCompany(id: String): CompanyEntity = CompanyEntity(
        id = id, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun category(id: String, name: String, companyId: String, slug: String? = null) =
        CategoryEntity(
            id = id, companyId = companyId, name = name, slug = slug,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )

    private suspend fun insertCategory(id: String, name: String, slug: String?, companyId: String = COMPANY) {
        db.categoryDao().insert(category(id, name, companyId, slug))
    }

    private fun storedItem(
        id: String,
        sku: String,
        name: String,
        brand: String? = null,
        modelNo: String? = null,
        categoryId: String,
        hsnSac: String? = "8528",
        gstRateBp: Long = 1800L,
        barcode: String? = null,
        unit: String = "Nos",
        currentStockMilli: Long = 1000L,
        reorderPointMilli: Long = 2000L,
        costPricePaise: Long = 100000L,
        sellingPricePaise: Long = 120000L,
        status: String = "active",
        supplierId: String? = null,
    ): StockItemEntity = StockItemEntity(
        id = id, companyId = COMPANY, sku = sku, barcode = barcode,
        barcodeKey = barcode?.lowercase(),
        name = name, brand = brand, modelNo = modelNo, categoryId = categoryId,
        sourceName = name, hsnSac = hsnSac, gstRateBp = gstRateBp, unit = unit,
        currentStockMilli = currentStockMilli, reorderPointMilli = reorderPointMilli,
        costPricePaise = costPricePaise, sellingPricePaise = sellingPricePaise,
        supplierId = supplierId, status = status, isStockTracked = true,
        attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
        needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "seed-company"
        const val COMPANY_2 = "seed-company-2"
    }
}