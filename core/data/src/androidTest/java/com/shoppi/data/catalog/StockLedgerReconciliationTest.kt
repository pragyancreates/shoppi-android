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
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetAttributeValue
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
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
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Ledger reconciliation invariant (M9 Task 7, roadmap 9.6 proof): after
 * every manual stock flow, the stored currentStockMilli column must equal
 * SUM(quantityDeltaMilli) over that item's live movements — the ledger
 * fully explains the stored column, with no phantom stock from partial
 * writes. Untracked items are the degenerate case: no movements, stored 0.
 *
 * Fixture style mirrors ItemRepositoryTest with its own minimal harness;
 * ItemRepositoryTest itself is intentionally untouched.
 */
@RunWith(AndroidJUnit4::class)
class StockLedgerReconciliationTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_ledger_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_ledger_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        idCounter = 0
        db = runBlocking { dbProvider.database() }
        runBlocking { db.companyDao().insert(seedCompany(COMPANY)) }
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

    // ---------- flows (one fresh item each) ----------

    @Test
    fun createWithOpening() = runBlocking {
        val repo = repository()
        val itemId = successId(
            repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-OPEN", currentStock = Quantity(4_000)))
        )
        assertReconciled(itemId)
        assertThat(db.stockItemDao().getById(itemId)!!.currentStockMilli).isEqualTo(4_000L)
        val movements = db.stockMovementDao().observeByItem(COMPANY, itemId).first()
        assertThat(movements).hasSize(1)
        assertThat(movements.single().quantityDeltaMilli).isEqualTo(4_000L)
        Unit
    }

    @Test
    fun createZeroStock() = runBlocking {
        val repo = repository()
        val itemId = successId(
            repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-ZERO", currentStock = Quantity(0)))
        )
        assertReconciled(itemId)
        assertThat(db.stockItemDao().getById(itemId)!!.currentStockMilli).isEqualTo(0L)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, itemId).first()).isEmpty()
        Unit
    }

    @Test
    fun formEditAdjust() = runBlocking {
        val repo = repository()
        val itemId = successId(
            repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-FORM", currentStock = Quantity(4_000)))
        )
        assertReconciled(itemId)
        successId(
            repo.updateItem(
                COMPANY, Role.ADMIN, itemId,
                ItemPatch(currentStock = Quantity(2_500)),
                fromFormSave = true,
            )
        )
        assertReconciled(itemId)
        assertThat(db.stockItemDao().getById(itemId)!!.currentStockMilli).isEqualTo(2_500L)
        val movements = db.stockMovementDao().observeByItem(COMPANY, itemId).first()
        assertThat(movements.map { it.quantityDeltaMilli })
            .containsExactlyElementsIn(listOf(4_000L, -1_500L))
        Unit
    }

    @Test
    fun detailAdjustUpDown() = runBlocking {
        val repo = repository()
        val itemId = successId(
            repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-DETAIL", currentStock = Quantity(0)))
        )
        assertReconciled(itemId)

        successId(repo.adjustStock(COMPANY, Role.ADMIN, itemId, Quantity(10_000), null))
        assertReconciled(itemId)
        assertThat(db.stockItemDao().getById(itemId)!!.currentStockMilli).isEqualTo(10_000L)

        successId(repo.adjustStock(COMPANY, Role.ADMIN, itemId, Quantity(0), null))
        assertReconciled(itemId)
        assertThat(db.stockItemDao().getById(itemId)!!.currentStockMilli).isEqualTo(0L)
        val movements = db.stockMovementDao().observeByItem(COMPANY, itemId).first()
        assertThat(movements.map { it.quantityDeltaMilli })
            .containsExactlyElementsIn(listOf(10_000L, -10_000L))
        Unit
    }

    @Test
    fun untrackedService() = runBlocking {
        val repo = repository()
        // Installation-service preset is untracked by definition
        // (defaultIsStockTracked = false), mirroring ItemRepositoryTest's
        // service-create coverage.
        val itemId = successId(
            repo.createItem(
                COMPANY, Role.ADMIN,
                baseInput(
                    sku = "SKU-SVC",
                    presetKey = "installation_service",
                    modelNo = null,
                    modelNoNotApplicable = true,
                    attributes = emptyMap(),
                    unit = "",
                    isStockTracked = false,
                    currentStock = Quantity(0),
                )
            )
        )
        val item = db.stockItemDao().getById(itemId)!!
        assertThat(item.isStockTracked).isFalse()
        assertThat(item.currentStockMilli).isEqualTo(0L)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, itemId).first()).isEmpty()
        // Untracked branch of the helper: movements empty && stored == 0.
        assertReconciled(itemId)
        Unit
    }

    @Test
    fun csvCreatePath() = runBlocking {
        // CSV create path: feature/catalog CatalogCsvImportScreen.kt
        // buildCatalogImportInput builds a preset-less ItemInput with
        // currentStock = Quantity(csvQuantityMilli(row["quantity"],
        // "Quantity")), gstRatePercent = 18, unit = "Nos", and a null
        // reorderPoint when the cell is blank; executeCatalogCsvImport
        // then calls ItemRepository.createItem per row. :core:data cannot
        // depend on :feature:catalog, so this replicates that exact
        // input shape (including the BigDecimal milli conversion) at
        // repository level.
        val repo = repository()
        val quantityMilli = BigDecimal("7.5").movePointRight(3)
            .setScale(0, RoundingMode.HALF_UP).longValueExact()
        val input = ItemInput(
            name = "Csv Widget",
            brand = "Acme",
            modelNo = "CW1",
            categoryId = null,
            gstRatePercent = 18,
            unit = "Nos",
            currentStock = Quantity(quantityMilli),
            reorderPoint = null,
            costPrice = Money(10_000L),
            sellingPrice = Money(12_000L),
            barcode = null,
            sku = "SKU-CSV-1",
        )
        val itemId = successId(repo.createItem(COMPANY, Role.ADMIN, input))
        assertReconciled(itemId)
        assertThat(db.stockItemDao().getById(itemId)!!.currentStockMilli).isEqualTo(7_500L)
        val movements = db.stockMovementDao().observeByItem(COMPANY, itemId).first()
        assertThat(movements).hasSize(1)
        assertThat(movements.single().quantityDeltaMilli).isEqualTo(7_500L)
        Unit
    }

    @Test
    fun companyWideThreeItemsEachReconcileIndividually() = runBlocking {
        val repo = repository()
        // Item A: create with opening stock only.
        val itemA = successId(
            repo.createItem(
                COMPANY, Role.ADMIN,
                baseInput(name = "Samsung TV", sku = "SKU-A", currentStock = Quantity(4_000))
            )
        )
        // Item B: create at zero, then detail-adjust up and down.
        val itemB = successId(
            repo.createItem(
                COMPANY, Role.ADMIN,
                baseInput(name = "Sony TV", brand = "Sony", sku = "SKU-B", currentStock = Quantity(0))
            )
        )
        successId(repo.adjustStock(COMPANY, Role.ADMIN, itemB, Quantity(10_000), null))
        successId(repo.adjustStock(COMPANY, Role.ADMIN, itemB, Quantity(6_000), null))
        // Item C: untracked service, no movements ever.
        val itemC = successId(
            repo.createItem(
                COMPANY, Role.ADMIN,
                baseInput(
                    name = "Install Service",
                    sku = "SKU-C",
                    presetKey = "installation_service",
                    modelNo = null,
                    modelNoNotApplicable = true,
                    attributes = emptyMap(),
                    unit = "",
                    isStockTracked = false,
                    currentStock = Quantity(0),
                )
            )
        )

        // Each item reconciles individually — no cross-item leakage.
        assertReconciled(itemA)
        assertReconciled(itemB)
        assertReconciled(itemC)

        assertThat(db.stockItemDao().getById(itemA)!!.currentStockMilli).isEqualTo(4_000L)
        assertThat(db.stockItemDao().getById(itemB)!!.currentStockMilli).isEqualTo(6_000L)
        assertThat(db.stockItemDao().getById(itemC)!!.currentStockMilli).isEqualTo(0L)

        val movementsA = db.stockMovementDao().observeByItem(COMPANY, itemA).first()
        val movementsB = db.stockMovementDao().observeByItem(COMPANY, itemB).first()
        val movementsC = db.stockMovementDao().observeByItem(COMPANY, itemC).first()
        assertThat(movementsA.map { it.quantityDeltaMilli }).containsExactly(4_000L)
        assertThat(movementsB.map { it.quantityDeltaMilli })
            .containsExactlyElementsIn(listOf(10_000L, -4_000L))
        assertThat(movementsC).isEmpty()
        // Every movement row belongs to the item it explains.
        assertThat(movementsA.all { it.itemId == itemA && it.companyId == COMPANY }).isTrue()
        assertThat(movementsB.all { it.itemId == itemB && it.companyId == COMPANY }).isTrue()
        Unit
    }

    // ---------- invariant helper ----------

    /**
     * Stored currentStockMilli == SUM(quantityDeltaMilli) over the item's
     * live movements; untracked items additionally require an empty
     * ledger and stored 0.
     */
    private suspend fun assertReconciled(itemId: String) {
        val item = db.stockItemDao().getById(itemId)
        assertThat(item).isNotNull()
        val movements = db.stockMovementDao().observeByItem(COMPANY, itemId).first()
        if (!item!!.isStockTracked) {
            assertThat(movements).isEmpty()
            assertThat(item.currentStockMilli).isEqualTo(0L)
        } else {
            assertThat(item.currentStockMilli)
                .isEqualTo(movements.sumOf { it.quantityDeltaMilli })
        }
    }

    // ---------- fixtures (mirrors ItemRepositoryTest, trimmed) ----------

    private fun repository(): ItemRepository {
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)
        return ItemRepository(
            transactionRunner = TransactionRunner(dbProvider),
            itemDao = db.stockItemDao(),
            movementDao = db.stockMovementDao(),
            categoryDao = db.categoryDao(),
            companyDao = db.companyDao(),
            customPresetDao = db.companyCustomPresetDao(),
            presetResolver = PresetResolver(fixtureDefinitions()),
            categorySeeder = CategorySeeder(clock, outboxWriter),
            reorderDefaultsRepository = ReorderDefaultsRepository(db.appSettingDao(), clock),
            outboxWriter = outboxWriter,
            clock = clock,
            idProvider = { "item-" + (++idCounter) },
        )
    }

    private fun fixtureDefinitions(): List<PresetDefinition> = listOf(
        PresetDefinition(
            key = "television", label = "Television", displayNoun = "TV",
            shopType = "electronics", group = "home_appliances", categorySlug = "televisions",
            aliases = emptyList(), keywords = emptyList(),
            fields = listOf(
                PresetFieldDef("screen_size", "Screen size", PresetFieldType.NUMBER, unit = "inch"),
                PresetFieldDef(
                    "panel_type", "Panel type", PresetFieldType.SELECT,
                    options = listOf("OLED", "LCD", "LED")
                ),
                PresetFieldDef("finish", "Finish", PresetFieldType.TEXT),
            ),
            hasBrand = true, hasModelNo = true, modelNoRequired = true,
            defaultHsn = "8517", defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = listOf("screen_size"),
        ),
        PresetDefinition(
            key = "installation_service", label = "Installation Service", displayNoun = "Service",
            shopType = "electronics", group = "general_commercial", categorySlug = "services-consumables",
            aliases = emptyList(), keywords = emptyList(), fields = emptyList(),
            hasBrand = false, hasModelNo = false, modelNoRequired = false,
            defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Job",
            defaultIsStockTracked = false, keyFields = emptyList(),
        ),
    )

    private fun baseInput(
        name: String = "Samsung TV",
        brand: String? = "Samsung",
        modelNo: String? = "QA55",
        modelNoNotApplicable: Boolean = false,
        categoryId: String? = null,
        presetKey: String? = "television",
        attributes: Map<String, PresetAttributeValue> = mapOf(
            "screen_size" to PresetAttributeValue.Number(Quantity(55_000)),
            "panel_type" to PresetAttributeValue.Text("OLED"),
        ),
        gstRatePercent: Int = 18,
        unit: String = "Nos",
        currentStock: Quantity = Quantity(1_000),
        reorderPoint: Quantity? = Quantity(2_000),
        costPrice: Money = Money(100_000),
        sellingPrice: Money = Money(120_000),
        isStockTracked: Boolean = true,
        barcode: String? = null,
        sku: String? = "SKU-1",
    ) = ItemInput(
        name = name, brand = brand, modelNo = modelNo,
        modelNoNotApplicable = modelNoNotApplicable, categoryId = categoryId,
        presetKey = presetKey, attributes = attributes,
        gstRatePercent = gstRatePercent, unit = unit, currentStock = currentStock,
        reorderPoint = reorderPoint, costPrice = costPrice, sellingPrice = sellingPrice,
        isStockTracked = isStockTracked, barcode = barcode, sku = sku,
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

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "seed-company"
    }
}
