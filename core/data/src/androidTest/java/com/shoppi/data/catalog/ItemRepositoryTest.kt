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
import com.shoppi.data.settings.ReorderDefaults
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetAttributeCodec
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

@RunWith(AndroidJUnit4::class)
class ItemRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_item_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_item_test_" + suffix + ".db"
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

    // ---------- create: defaults, HSN, movements ----------

    @Test
    fun createWithPresetAppliesOmittedHsnAndStoresPresetDefaults() = runBlocking {
        val repo = repository()
        val result = repo.createItem(COMPANY, Role.ADMIN, baseInput(presetKey = "television", gstRatePercent = 18, unit = "Nos"))
        val itemId = successId(result)
        val item = db.stockItemDao().getById(itemId)!!
        assertThat(item.hsnSac).isEqualTo("8517")
        assertThat(item.gstRateBp).isEqualTo(1800L)
        assertThat(item.unit).isEqualTo("Nos")
        assertThat(item.presetKey).isEqualTo("television")
        assertThat(item.sourceName).isEqualTo("Samsung TV")
        assertThat(item.needsReview).isFalse()
        assertThat(item.status).isEqualTo("active")
        assertThat(item.tallyGuid).isNull()
        // television slug seeded in same tx
        val categories = db.categoryDao().getLiveByCompany(COMPANY)
        assertThat(categories.map { it.slug }).containsExactly("televisions")
        assertThat(item.categoryId).isEqualTo(categories.single().id)
    }

    @Test
    fun createHsnExplicitBlankAndNullStayNullNeverPresetDefault() = runBlocking {
        val repo = repository()
        val blank = repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-BLANK", hsn = HsnInput.Explicit("   ")))
        assertThat(db.stockItemDao().getById(successId(blank))!!.hsnSac).isNull()
        val nul = repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-NULL", hsn = HsnInput.Explicit(null)))
        assertThat(db.stockItemDao().getById(successId(nul))!!.hsnSac).isNull()
        val explicit = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-EXP", hsn = HsnInput.Explicit(" 1234 "))
        )
        assertThat(db.stockItemDao().getById(successId(explicit))!!.hsnSac).isEqualTo("1234")
    }

    @Test
    fun createHsnOmittedNoPresetUsesLegacy8528AndPresetWithoutDefaultStaysNull() = runBlocking {
        val repo = repository()
        val legacy = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(
                sku = "SKU-LEGACY", presetKey = null, modelNo = "QA55",
                attributes = emptyMap(), categoryId = "cat-uncat",
            )
        )
        // categoryId cat-uncat does not exist yet -> falls through to Uncategorized seeded
        val legacyItem = db.stockItemDao().getById(successId(legacy))!!
        assertThat(legacyItem.hsnSac).isEqualTo("8528")
        assertThat(legacyItem.presetKey).isNull()
        val uncat = db.categoryDao().getLiveBySlug(COMPANY, "uncategorized")!!
        assertThat(legacyItem.categoryId).isEqualTo(uncat.id)

        val fridge = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(
                sku = "SKU-FRIDGE", presetKey = "refrigerator", modelNo = "RF1",
                attributes = emptyMap(), gstRatePercent = 12, unit = "Nos",
            )
        )
        // refrigerator preset has no default HSN -> null, never 8528
        assertThat(db.stockItemDao().getById(successId(fridge))!!.hsnSac).isNull()
    }

    @Test
    fun createHsnExplicitBlankNoPresetUsesLegacy8528() = runBlocking {
        // Web item-row.ts:115,127: explicit blank ("") with no preset and
        // no tally guid yields "" || "8528" -> "8528" (controller ruling:
        // web wins over the brief pin). Preset case stays null (covered above).
        val repo = repository()
        val blank = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-NP", presetKey = null, attributes = emptyMap(), hsn = HsnInput.Explicit(""))
        )
        assertThat(db.stockItemDao().getById(successId(blank))!!.hsnSac).isEqualTo("8528")
        val nul = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-NP2", presetKey = null, attributes = emptyMap(), hsn = HsnInput.Explicit(null))
        )
        assertThat(db.stockItemDao().getById(successId(nul))!!.hsnSac).isEqualTo("8528")
    }

    @Test
    fun createUnitBlankFallsBackToPresetDefaultThenNos() = runBlocking {
        val repo = repository()
        val fridge = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(
                sku = "SKU-U1", presetKey = "refrigerator", modelNo = "RF1",
                attributes = emptyMap(), unit = "  ",
            )
        )
        assertThat(db.stockItemDao().getById(successId(fridge))!!.unit).isEqualTo("Nos")
        // service preset default unit is Job
        val service = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(
                sku = "SKU-U2", presetKey = "installation_service", modelNo = null,
                modelNoNotApplicable = true, attributes = emptyMap(), unit = "",
                isStockTracked = false, currentStock = Quantity(0),
            )
        )
        assertThat(db.stockItemDao().getById(successId(service))!!.unit).isEqualTo("Job")
    }

    @Test
    fun createReorderPointDefaultsToSettingsFactoryThenUserSetValue() = runBlocking {
        val repo = repository()
        val factory = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-R1", reorderPoint = null)
        )
        assertThat(db.stockItemDao().getById(successId(factory))!!.reorderPointMilli).isEqualTo(10_000L)

        val defaultsRepo = ReorderDefaultsRepository(db.appSettingDao(), clock)
        assertThat(
            defaultsRepo.save(
                ReorderDefaults(reorderPoint = 3.0, leadTimeDays = 7, safetyMultiplier = 1.5, orderQuantity = 25.0)
            )
        ).isTrue()
        val userSet = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-R2", reorderPoint = null)
        )
        assertThat(db.stockItemDao().getById(successId(userSet))!!.reorderPointMilli).isEqualTo(3_000L)

        val explicit = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-R3", reorderPoint = Quantity(7_500))
        )
        assertThat(db.stockItemDao().getById(successId(explicit))!!.reorderPointMilli).isEqualTo(7_500L)
    }

    @Test
    fun createTrackedOpeningStockWritesOpeningMovementAndOutbox() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-OPEN", currentStock = Quantity(5_000), categoryId = "cat-tv")
        )
        val itemId = successId(result)
        val item = db.stockItemDao().getById(itemId)!!
        assertThat(item.currentStockMilli).isEqualTo(5_000L)
        val movements = db.stockMovementDao().observeByItem(COMPANY, itemId).first()
        assertThat(movements).hasSize(1)
        assertThat(movements.single().movementType).isEqualTo("opening")
        assertThat(movements.single().quantityDeltaMilli).isEqualTo(5_000L)
        assertThat(movements.single().referenceType).isEqualTo("manual")
        assertThat(movements.single().referenceNo).isEqualTo("Item created")
        assertThat(movements.single().notes).isEqualTo("Opening stock for Samsung TV")
        assertThat(movements.single().referenceId).isNull()
        val pending = db.syncOutboxDao().pending(limit = 100)
        assertThat(pending.filter { it.entityType == "stock_item" && it.entityId == itemId }.map { it.opType })
            .containsExactly("UPSERT")
        assertThat(pending.filter { it.entityType == "stock_movement" }.map { it.opType })
            .containsExactly("UPSERT")
        assertThat(pending).hasSize(2)
        repeat(26) { db.stockMovementDao().upsert(movements.single().copy(id = "tie-$it")) }
        val preview = repo.observeMovementPreview(COMPANY, itemId).first()
        assertThat(preview).hasSize(25)
        assertThat(preview.first().movement.id).isEqualTo("tie-25")
        assertThat(preview.last().closingMilli).isEqualTo(135_000L)
        assertThat(preview.last().totalCount).isEqualTo(27)
        assertThat(repo.observeMovements(COMPANY, itemId).first()).hasSize(27)
    }

    @Test
    fun createZeroOpeningStockWritesNoMovement() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-ZERO", currentStock = Quantity(0), categoryId = "cat-tv")
        )
        val itemId = successId(result)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, itemId).first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100).map { it.entityType })
            .containsExactly("stock_item")
        Unit
    }

    @Test
    fun createServicePresetClampsStockToZeroAndWritesNoMovement() = runBlocking {
        insertCategory(id = "cat-svc", name = "Services", slug = "services-consumables")
        val repo = repository()
        // Caller passes tracked=true + stock 5, service preset forces untracked (form AND rule)
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(
                sku = "SKU-SVC", presetKey = "installation_service", modelNo = "X1",
                attributes = emptyMap(), categoryId = "cat-svc",
                isStockTracked = true, currentStock = Quantity(5_000),
            )
        )
        val item = db.stockItemDao().getById(successId(result))!!
        assertThat(item.isStockTracked).isFalse()
        assertThat(item.currentStockMilli).isEqualTo(0L)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, item.id).first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100).filter { it.entityType == "stock_movement" }).isEmpty()
    }

    @Test
    fun createBlankSkuGeneratesStkBase36FromClock() = runBlocking {
        clock.now = NOW
        val repo = repository()
        val result = repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "  "))
        val expected = "STK-" + java.lang.Long.toString(NOW, 36).uppercase()
        assertThat(db.stockItemDao().getById(successId(result))!!.sku).isEqualTo(expected)
        assertThat(expected).startsWith("STK-")
    }

    @Test
    fun createMissingCompanyFailsNotFoundWithoutWrites() = runBlocking {
        val repo = repository()
        val result = repo.createItem("no-such-company", Role.ADMIN, baseInput())
        assertFailure(result, ItemFailure.NOT_FOUND, "Company not found.")
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    // ---------- create: validation / model rules ----------

    @Test
    fun createModelRequiredBlankRejectedWithoutAnyWrites() = runBlocking {
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(modelNo = "  ", modelNoNotApplicable = false)
        )
        val failure = assertFailure(result, ItemFailure.VALIDATION, "Model number is required")
        assertThat(failure.fieldErrors["modelNo"]).isEqualTo("Model number is required")
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
        assertThat(db.categoryDao().getLiveByCompany(COMPANY)).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun createModelRequiredWaivedByNotApplicablePasses() = runBlocking {
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(modelNo = "", modelNoNotApplicable = true)
        )
        val item = db.stockItemDao().getById(successId(result))!!
        assertThat(item.modelNo).isNull()
        assertThat(item.modelNoNotApplicable).isTrue()
    }

    @Test
    fun createNoModelPresetForcesModelNullAndNotApplicable() = runBlocking {
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(
                presetKey = "installation_service", modelNo = "XYZ9",
                modelNoNotApplicable = false, attributes = emptyMap(),
                isStockTracked = false, currentStock = Quantity(0),
            )
        )
        val item = db.stockItemDao().getById(successId(result))!!
        assertThat(item.modelNo).isNull()
        assertThat(item.modelNoNotApplicable).isTrue()
    }

    @Test
    fun createCleanNameViolationRejectedForPresetButExemptWithoutPreset() = runBlocking {
        val repo = repository()
        val rejected = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(name = "Samsung QA55 TV", modelNo = "QA55")
        )
        assertFailure(rejected, ItemFailure.VALIDATION, "Name must not contain the model number")
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()

        val legacy = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(
                sku = "SKU-LEGACY2", name = "Samsung QA55 TV", modelNo = "QA55",
                presetKey = null, attributes = emptyMap(),
            )
        )
        assertThat(db.stockItemDao().getById(successId(legacy))!!.name).isEqualTo("Samsung QA55 TV")
    }

    @Test
    fun createBlankNameAndNegativeNumericsRejected() = runBlocking {
        val repo = repository()
        assertFailure(
            repo.createItem(COMPANY, Role.ADMIN, baseInput(name = "  ")),
            ItemFailure.VALIDATION, "Name is required"
        )
        val negCost = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-NEG1", costPrice = Money(-1))
        )
        assertFailure(negCost, ItemFailure.VALIDATION, "Cost price cannot be negative")
        assertFailure(
            repo.createItem(COMPANY, Role.ADMIN, baseInput(costPrice = Money(1_000_000_000_000_000L))),
            ItemFailure.VALIDATION, "Cost price is too large"
        )
        val negStock = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-NEG2", currentStock = Quantity(-5))
        )
        assertFailure(negStock, ItemFailure.VALIDATION, "Current stock cannot be negative")
        val negGst = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-NEG3", gstRatePercent = -1)
        )
        assertFailure(negGst, ItemFailure.VALIDATION, "GST rate cannot be negative")
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun createNonPrintableBarcodeRejected() = runBlocking {
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(barcode = "ABC\u00e9\tDEF")
        )
        assertFailure(result, ItemFailure.VALIDATION, "Barcode must contain only printable ASCII characters.")
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
    }

    // ---------- create: uniqueness ----------

    @Test
    fun createDuplicateSkuAndBarcodeVariantsAreFriendlyFailures() = runBlocking {
        val repo = repository()
        val first = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "DUP-1", barcode = "AbC-123")
        )
        successId(first)
        val dupSku = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "DUP-1", barcode = "OTHER-1")
        )
        assertFailure(dupSku, ItemFailure.DUPLICATE_SKU, "SKU already exists")
        // case / whitespace barcode variant collides on normalized key
        val dupBarcode = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "DUP-2", barcode = "  abc-123 ")
        )
        assertFailure(dupBarcode, ItemFailure.DUPLICATE_BARCODE, "This barcode is already used by another item.")
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).hasSize(1)
    }

    @Test
    fun createSkuCollidingWithArchivedItemStillDuplicate() = runBlocking {
        val repo = repository()
        val firstId = successId(repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "ARCH-1")))
        assertThat(repo.archiveItem(COMPANY, Role.ADMIN, firstId)).isInstanceOf(ItemResult.Success::class.java)
        val dup = repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "ARCH-1"))
        assertFailure(dup, ItemFailure.DUPLICATE_SKU, "SKU already exists")
        Unit
    }

    @Test
    fun createSkuAndBarcodeCollidingOnlyWithTombstoneMapConstraintToFriendly() = runBlocking {
        // T2 review pointer: non-partial unique indexes include tombstones,
        // live pre-checks miss them, insert throws raw constraint -> friendly.
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(
            storedItem(
                id = "tomb-1", sku = "TOMB-1", barcode = "TombCode",
                deletedAt = 5L,
            )
        )
        val repo = repository()
        val dupSku = repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "TOMB-1"))
        assertFailure(dupSku, ItemFailure.DUPLICATE_SKU, "SKU already exists")
        val dupBarcode = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "FRESH-9", barcode = " tombcode ")
        )
        assertFailure(dupBarcode, ItemFailure.DUPLICATE_BARCODE, "This barcode is already used by another item.")
        // nothing new persisted (the tombstone itself is not a live row)
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun createWithArchivedCustomPresetResolvesAndFilesUnderCustomCategory() = runBlocking {
        insertCategory(id = "cat-custom", name = "Custom Cat", slug = "custom-cat")
        val custom = customPreset(
            key = "custom_finish_abc123", categoryId = "cat-custom", isActive = false,
            defaultHsn = "1111",
        )
        db.companyCustomPresetDao().insert(custom)
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(
                presetKey = "custom_finish_abc123", sku = "SKU-CUST",
                attributes = mapOf("finish" to PresetAttributeValue.Text("Matte")),
                modelNo = "M1",
            )
        )
        val item = db.stockItemDao().getById(successId(result))!!
        assertThat(item.presetKey).isEqualTo("custom_finish_abc123")
        assertThat(item.categoryId).isEqualTo("cat-custom")
        assertThat(item.hsnSac).isEqualTo("1111")
        assertThat(PresetAttributeCodec.decode(item.attributesJson))
            .isEqualTo(mapOf("finish" to PresetAttributeValue.Text("Matte")))
    }

    @Test
    fun createWithInvalidRequestedCategoryFallsThroughToPresetSlug() = runBlocking {
        insertCategory(id = "cat-dead", name = "Dead", slug = "dead", deletedAt = 5L)
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(categoryId = "cat-dead")
        )
        val item = db.stockItemDao().getById(successId(result))!!
        val seeded = db.categoryDao().getLiveBySlug(COMPANY, "televisions")!!
        assertThat(item.categoryId).isEqualTo(seeded.id)
    }

    @Test
    fun createUnknownPresetKeyTreatedAsNoPreset() = runBlocking {
        val repo = repository()
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(presetKey = "no_such_preset", sku = "SKU-UNK", attributes = emptyMap())
        )
        val item = db.stockItemDao().getById(successId(result))!!
        assertThat(item.presetKey).isNull()
        assertThat(item.hsnSac).isEqualTo("8528")
    }

    @Test
    fun createRollbackWhenOutboxFailsLeavesNoItemMovementOrOutbox() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        val failingWriter = OutboxWriter({ throw RuntimeException("outbox boom") }, clock)
        val repo = repository(outboxWriter = failingWriter)
        val result = repo.createItem(
            COMPANY, Role.ADMIN,
            baseInput(sku = "SKU-ROLL", categoryId = "cat-tv", currentStock = Quantity(5_000))
        )
        assertFailure(result, ItemFailure.STORAGE, "Could not save item. Please try again.")
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "anything").first()).isEmpty()
        // no movement rows at all: item id was item-1 from provider
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "item-1").first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    // ---------- update ----------

    @Test
    fun updateMergesAttributesDeclaredClearedLegacyPreserved() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(
            storedItem(
                attributes = mapOf(
                    "screen_size" to PresetAttributeValue.Number(Quantity(55_000)),
                    "panel_type" to PresetAttributeValue.Text("OLED"),
                    "legacy_key" to PresetAttributeValue.Text("keep-me"),
                )
            )
        )
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(attributes = mapOf("panel_type" to PresetAttributeValue.Text("LCD"))),
            fromFormSave = true,
        )
        successId(result)
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(PresetAttributeCodec.decode(item.attributesJson)).isEqualTo(
            mapOf(
                "panel_type" to PresetAttributeValue.Text("LCD"),
                "legacy_key" to PresetAttributeValue.Text("keep-me"),
            )
        )
        assertThat(item.rowVersion).isEqualTo(2L)
        val outbox = db.syncOutboxDao().pending(limit = 100)
            .filter { it.entityType == "stock_item" && it.entityId == "item-stored" }
        assertThat(outbox.map { it.opType to it.baseRowVersion }).containsExactly("UPSERT" to 1L)
        Unit
    }

    @Test
    fun updatePresetSwitchReplacesAttributesWholesaleAndMovesCategory() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertCategory(id = "cat-fridge", name = "Refrigeration", slug = "refrigeration")
        insertStoredItem(storedItem(categoryId = "cat-tv"))
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(
                presetKey = "refrigerator",
                attributes = mapOf(
                    "capacity_liters" to PresetAttributeValue.Number(Quantity(300_000)),
                    "finish" to PresetAttributeValue.Text("Matte"),
                    "panel_type" to PresetAttributeValue.Text("OLED"),
                ),
                modelNo = "RF9",
            ),
            fromFormSave = true,
        )
        successId(result)
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.presetKey).isEqualTo("refrigerator")
        assertThat(item.categoryId).isEqualTo("cat-fridge")
        assertThat(PresetAttributeCodec.decode(item.attributesJson)).isEqualTo(
            mapOf(
                "capacity_liters" to PresetAttributeValue.Number(Quantity(300_000)),
                "finish" to PresetAttributeValue.Text("Matte"),
            )
        )
    }

    @Test
    fun updatePresetSwitchResolvingToUncategorizedKeepsOldCategory() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(categoryId = "cat-tv"))
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(presetKey = "mystery_gadget", attributes = emptyMap()),
            fromFormSave = true,
        )
        successId(result)
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.presetKey).isEqualTo("mystery_gadget")
        assertThat(item.categoryId).isEqualTo("cat-tv")
        // resolution seeded Uncategorized as side effect (web ensure behaviour)
        assertThat(db.categoryDao().getLiveBySlug(COMPANY, "uncategorized")).isNotNull()
    }

    @Test
    fun updateExplicitLiveCategoryWinsOverPresetSwitchMove() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertCategory(id = "cat-fridge", name = "Refrigeration", slug = "refrigeration")
        insertCategory(id = "cat-manual", name = "Manual", slug = "manual")
        insertStoredItem(storedItem(categoryId = "cat-tv"))
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(presetKey = "refrigerator", categoryId = "cat-manual", modelNo = "RF9"),
            fromFormSave = true,
        )
        successId(result)
        assertThat(db.stockItemDao().getById("item-stored")!!.categoryId).isEqualTo("cat-manual")
    }

    @Test
    fun formPreservesInterveningInventoryAndRejectsConflictingEdits() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        val opened = storedItem(currentStockMilli = 10_000)
        insertStoredItem(opened)
        val repo = repository()
        // Exercise the states seen by save after sale, receive, sync and manual adjustment.
        val changes = listOf(
            ItemPatch(currentStock = Quantity(8_000)),
            ItemPatch(currentStock = Quantity(11_000), costPrice = Money(110_000)),
            ItemPatch(sellingPrice = Money(130_000), costPrice = Money(115_000)),
            ItemPatch(currentStock = Quantity(9_000)),
        )
        var baseline = opened
        for ((index, change) in changes.withIndex()) {
            successId(repo.updateItem(COMPANY, Role.ADMIN, opened.id, change, false))
            val latest = repo.getItem(COMPANY, opened.id)!!
            val movements = repo.observeMovements(COMPANY, opened.id).first().size
            val pending = db.syncOutboxDao().pending(limit = 100).size
            val stale = ItemPatch(opened = baseline, name = "Renamed $index")
            val conflicts = buildList {
                if (change.currentStock != null) {
                    add(stale.copy(currentStock = Quantity(12_000)))
                    add(stale.copy(isStockTracked = false))
                }
                if (change.costPrice != null) add(stale.copy(costPrice = Money(125_000)))
            }
            for (patch in conflicts) {
                val rejected = repo.updateItem(COMPANY, Role.ADMIN, opened.id, patch, true)
                assertThat((rejected as ItemResult.Failure).reason).isEqualTo(ItemFailure.CONFLICT)
                assertThat(repo.getItem(COMPANY, opened.id)).isEqualTo(latest)
                assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(pending)
            }
            successId(repo.updateItem(COMPANY, Role.ADMIN, opened.id, stale, true))
            baseline = repo.getItem(COMPANY, opened.id)!!
            assertThat(baseline.name).isEqualTo("Renamed $index")
            assertThat(baseline.currentStockMilli).isEqualTo(latest.currentStockMilli)
            assertThat(baseline.costPricePaise).isEqualTo(latest.costPricePaise)
            assertThat(baseline.sellingPricePaise).isEqualTo(latest.sellingPricePaise)
            assertThat(repo.observeMovements(COMPANY, opened.id).first()).hasSize(movements)
            assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(pending + 1)
        }
        val adjustment = ItemPatch(opened = baseline, currentStock = Quantity(12_000))
        successId(repo.updateItem(COMPANY, Role.ADMIN, opened.id, adjustment, true))
        val movements = repo.observeMovements(COMPANY, opened.id).first()
        assertThat(movements).hasSize(4)
        assertThat(movements.first().quantityDeltaMilli).isEqualTo(3_000L)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(13)
    }

    @Test
    fun updateStockEditWritesAdjustmentDeltaIncludingNegative() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L))
        val repo = repository()
        val down = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(currentStock = Quantity(3_000)),
            fromFormSave = false,
        )
        successId(down)
        var movements = db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()
        assertThat(movements).hasSize(1)
        assertThat(movements.single().movementType).isEqualTo("adjustment")
        assertThat(movements.single().quantityDeltaMilli).isEqualTo(-2_000L)
        assertThat(movements.single().referenceType).isEqualTo("manual")
        assertThat(movements.single().referenceNo).isEqualTo("Stock edited")
        assertThat(movements.single().notes).isEqualTo("Manual stock adjustment for Samsung TV")
        assertThat(db.stockItemDao().getById("item-stored")!!.currentStockMilli).isEqualTo(3_000L)
        assertThat(
            db.syncOutboxDao().pending(limit = 100).map { it.entityType }
        ).containsExactly("stock_item", "stock_movement")

        val up = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(currentStock = Quantity(8_000)),
            fromFormSave = false,
        )
        successId(up)
        movements = db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()
        assertThat(movements).hasSize(2)
        assertThat(movements.first().quantityDeltaMilli).isEqualTo(5_000L)
    }

    @Test
    fun updateUntrackedClampZeroesStockWithSingleAdjustmentMovement() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L))
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(isStockTracked = false),
            fromFormSave = false,
        )
        successId(result)
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.isStockTracked).isFalse()
        assertThat(item.currentStockMilli).isEqualTo(0L)
        val movements = db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()
        assertThat(movements).hasSize(1)
        assertThat(movements.single().movementType).isEqualTo("adjustment")
        assertThat(movements.single().quantityDeltaMilli).isEqualTo(-5_000L)
    }

    @Test
    fun updateNeedsReviewClearedOnlyFromFormSaveAndSourceNameNeverRewritten() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(needsReview = true, sourceName = "Original Name"))
        val repo = repository()
        val stockOnly = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(currentStock = Quantity(9_000)),
            fromFormSave = false,
        )
        successId(stockOnly)
        assertThat(db.stockItemDao().getById("item-stored")!!.needsReview).isTrue()

        val formSave = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(name = "Renamed TV"),
            fromFormSave = true,
        )
        successId(formSave)
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.needsReview).isFalse()
        assertThat(item.name).isEqualTo("Renamed TV")
        assertThat(item.sourceName).isEqualTo("Original Name")
    }

    @Test
    fun updateSkuBarcodeUniquenessExcludingSelfAndClearingBarcode() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(id = "item-a", sku = "SKU-A", barcode = "CodeA"))
        insertStoredItem(
            storedItem(id = "item-b", sku = "SKU-B", barcode = "CodeB", name = "Other TV")
        )
        val repo = repository()
        // own sku re-sent is fine (no-op handled as success, no duplicate)
        assertThat(
            repo.updateItem(COMPANY, Role.ADMIN, "item-a", ItemPatch(sku = "SKU-A"), fromFormSave = false)
        ).isInstanceOf(ItemResult.Success::class.java)
        val dupSku = repo.updateItem(
            COMPANY, Role.ADMIN, "item-a",
            ItemPatch(sku = "SKU-B"), fromFormSave = false
        )
        assertFailure(dupSku, ItemFailure.DUPLICATE_SKU, "SKU already exists")
        assertThat(db.stockItemDao().getById("item-a")!!.sku).isEqualTo("SKU-A")
        assertThat(db.stockItemDao().getById("item-a")!!.rowVersion).isEqualTo(1L)

        val dupBarcode = repo.updateItem(
            COMPANY, Role.ADMIN, "item-a",
            ItemPatch(barcode = " codeb "), fromFormSave = false
        )
        assertFailure(dupBarcode, ItemFailure.DUPLICATE_BARCODE, "This barcode is already used by another item.")

        val cleared = repo.updateItem(
            COMPANY, Role.ADMIN, "item-a",
            ItemPatch(barcode = "   "), fromFormSave = false
        )
        successId(cleared)
        val item = db.stockItemDao().getById("item-a")!!
        assertThat(item.barcode).isNull()
        assertThat(item.barcodeKey).isNull()
    }

    @Test
    fun updateSkuCollidingWithTombstoneMapsConstraintToFriendly() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(id = "item-a", sku = "SKU-A"))
        insertStoredItem(storedItem(id = "tomb-9", sku = "TOMB-9", deletedAt = 5L))
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-a",
            ItemPatch(sku = "TOMB-9"), fromFormSave = false
        )
        assertFailure(result, ItemFailure.DUPLICATE_SKU, "SKU already exists")
        assertThat(db.stockItemDao().getById("item-a")!!.sku).isEqualTo("SKU-A")
    }

    @Test
    fun updateBarcodeCollidingWithTombstoneMapsConstraintToFriendly() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(id = "item-a", sku = "SKU-A", barcode = "CodeA"))
        insertStoredItem(
            storedItem(id = "tomb-bc", sku = "SKU-TOMB-BC", barcode = "TombCode", deletedAt = 5L)
        )
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-a",
            ItemPatch(barcode = " tombcode "), fromFormSave = false
        )
        // Live pre-check excludes the tombstone; the non-partial unique
        // index throws at update and must map to the friendly failure.
        assertFailure(
            result, ItemFailure.DUPLICATE_BARCODE,
            "This barcode is already used by another item."
        )
        val item = db.stockItemDao().getById("item-a")!!
        assertThat(item.barcode).isEqualTo("CodeA")
        assertThat(item.rowVersion).isEqualTo(1L)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
        Unit
    }

    @Test
    fun updateNotFoundForMissingAndOtherCompanyItem() = runBlocking {
        val repo = repository()
        assertFailure(
            repo.updateItem(COMPANY, Role.ADMIN, "missing", ItemPatch(name = "X"), fromFormSave = true),
            ItemFailure.NOT_FOUND, "Item not found for this company."
        )
        db.companyDao().insert(seedCompany("other-company"))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-tv", companyId = "other-company", name = "Televisions", slug = "televisions",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            )
        )
        insertStoredItem(storedItem(id = "item-other", companyId = "other-company"))
        assertFailure(
            repo.updateItem(COMPANY, Role.ADMIN, "item-other", ItemPatch(name = "X"), fromFormSave = true),
            ItemFailure.NOT_FOUND, "Item not found for this company."
        )
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun updateBlankNameRejectedWithoutWrites() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem())
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(name = "  "), fromFormSave = true
        )
        assertFailure(result, ItemFailure.VALIDATION, "Name is required")
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.name).isEqualTo("Samsung TV")
        assertThat(item.rowVersion).isEqualTo(1L)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun updateEmptyPatchIsNoOpSuccessWithoutOutbox() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem())
        val repo = repository()
        val result = repo.updateItem(
            COMPANY, Role.ADMIN, "item-stored",
            ItemPatch(), fromFormSave = false
        )
        successId(result)
        assertThat(db.stockItemDao().getById("item-stored")!!.rowVersion).isEqualTo(1L)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun updateHsnExplicitSetsAndClearsOmittedKeepsStored() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(hsnSac = "8517"))
        val repo = repository()
        successId(
            repo.updateItem(
                COMPANY, Role.ADMIN, "item-stored",
                ItemPatch(hsn = HsnInput.Omitted), fromFormSave = false
            )
        )
        assertThat(db.stockItemDao().getById("item-stored")!!.hsnSac).isEqualTo("8517")
        successId(
            repo.updateItem(
                COMPANY, Role.ADMIN, "item-stored",
                ItemPatch(hsn = HsnInput.Explicit(" 9999 ")), fromFormSave = false
            )
        )
        assertThat(db.stockItemDao().getById("item-stored")!!.hsnSac).isEqualTo("9999")
        successId(
            repo.updateItem(
                COMPANY, Role.ADMIN, "item-stored",
                ItemPatch(hsn = HsnInput.Explicit("")), fromFormSave = false
            )
        )
        assertThat(db.stockItemDao().getById("item-stored")!!.hsnSac).isNull()
    }

    // ---------- archive / reads ----------

    @Test
    fun archiveHidesFromLiveQueriesRetainsRowWithUpsertOutbox() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem())
        val repo = repository()
        val result = repo.archiveItem(COMPANY, Role.ADMIN, "item-stored")
        successId(result)
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.status).isEqualTo("archived")
        assertThat(item.deletedAt).isNull()
        assertThat(item.rowVersion).isEqualTo(2L)
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).isEmpty()
        assertThat(repo.observeItem(COMPANY, "item-stored").first()).isNull()
        assertThat(repo.getItem(COMPANY, "item-stored")?.status).isEqualTo("archived")
        val outbox = db.syncOutboxDao().pending(limit = 100)
            .filter { it.entityType == "stock_item" && it.entityId == "item-stored" }
        assertThat(outbox.map { it.opType to it.baseRowVersion }).containsExactly("UPSERT" to 1L)

        // second archive is idempotent no-op
        successId(repo.archiveItem(COMPANY, Role.ADMIN, "item-stored"))
        assertThat(db.stockItemDao().getById("item-stored")!!.rowVersion).isEqualTo(2L)
        assertThat(
            db.syncOutboxDao().pending(limit = 100).count { it.entityType == "stock_item" }
        ).isEqualTo(1)
    }

    @Test
    fun archiveMissingItemFailsNotFound() = runBlocking {
        val repo = repository()
        assertFailure(
            repo.archiveItem(COMPANY, Role.ADMIN, "missing"),
            ItemFailure.NOT_FOUND, "Item not found for this company."
        )
        Unit
    }

    @Test
    fun observeAndGetItemRespectCompanyScope() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem())
        val repo = repository()
        assertThat(repo.observeItem(COMPANY, "item-stored").first()?.id).isEqualTo("item-stored")
        assertThat(repo.observeItem("other-company", "item-stored").first()).isNull()
        assertThat(repo.getItem(COMPANY, "item-stored")?.id).isEqualTo("item-stored")
        assertThat(repo.getItem("other-company", "item-stored")).isNull()
        assertThat(repo.getItem(COMPANY, "missing")).isNull()
    }

    // ---------- permissions (seam: both real roles allow CREATE/EDIT since T1) ----------

    @Test
    fun permissionDenialsWriteNothing() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem())
        val repo = repository(permissionAllows = { _, _ -> false })
        assertFailure(
            repo.createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-DENY")),
            ItemFailure.PERMISSION_DENIED, "You do not have permission to create items."
        )
        assertFailure(
            repo.updateItem(COMPANY, Role.ADMIN, "item-stored", ItemPatch(name = "Nope"), fromFormSave = true),
            ItemFailure.PERMISSION_DENIED, "You do not have permission to edit items."
        )
        assertFailure(
            repo.archiveItem(COMPANY, Role.ADMIN, "item-stored"),
            ItemFailure.PERMISSION_DENIED, "You do not have permission to edit items."
        )
        assertThat(db.stockItemDao().getById("item-stored")!!.name).isEqualTo("Samsung TV")
        assertThat(db.stockItemDao().getById("item-stored")!!.status).isEqualTo("active")
        assertThat(db.stockItemDao().observeLiveByCompany(COMPANY).first()).hasSize(1)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    // ---------- adjustStock ----------

    @Test
    fun adjustUpWritesMovementAndOutbox() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L))
        val repo = repository()
        val result = repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(12_000), null)
        val success = result as ItemResult.Success
        assertThat(success.itemId).isEqualTo("item-stored")
        assertThat(success.changed).isTrue()
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.currentStockMilli).isEqualTo(12_000L)
        assertThat(item.rowVersion).isEqualTo(2L)
        val movements = db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()
        assertThat(movements).hasSize(1)
        val movement = movements.single()
        assertThat(movement.movementType).isEqualTo("adjustment")
        assertThat(movement.quantityDeltaMilli).isEqualTo(7_000L)
        assertThat(movement.referenceType).isEqualTo("manual")
        assertThat(movement.referenceId).isNull()
        assertThat(movement.referenceNo).isEqualTo("Stock adjusted")
        assertThat(movement.notes).isEqualTo("Manual stock adjustment for Samsung TV")
        assertThat(movement.performedBy).isNull()
        val outbox = db.syncOutboxDao().pending(limit = 100)
        // Order-insensitive: pending orders by (created_at, random op_id).
        assertThat(outbox.map { it.entityType to it.opType }).containsExactlyElementsIn(
            listOf("stock_item" to "UPSERT", "stock_movement" to "UPSERT")
        )
        assertThat(outbox.single { it.entityType == "stock_item" }.baseRowVersion).isEqualTo(1L)
        assertThat(outbox.single { it.entityType == "stock_movement" }.baseRowVersion).isNull()
    }

    @Test
    fun adjustDownWithCustomNote() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 12_000L))
        val repo = repository()
        val result = repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(0), "Found damage")
        successId(result)
        val movements = db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()
        assertThat(movements).hasSize(1)
        assertThat(movements.single().quantityDeltaMilli).isEqualTo(-12_000L)
        assertThat(movements.single().notes).isEqualTo("Found damage")
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.currentStockMilli).isEqualTo(0L)
        assertThat(item.rowVersion).isEqualTo(2L)
    }

    @Test
    fun zeroDeltaIsNoOpSuccessChangedFalse() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L))
        val before = db.stockItemDao().getById("item-stored")!!
        val repo = repository()
        val result = repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(5_000), null)
        val success = result as ItemResult.Success
        assertThat(success.itemId).isEqualTo("item-stored")
        assertThat(success.changed).isFalse()
        val after = db.stockItemDao().getById("item-stored")!!
        assertThat(after.currentStockMilli).isEqualTo(before.currentStockMilli)
        assertThat(after.rowVersion).isEqualTo(before.rowVersion)
        assertThat(after.updatedAt).isEqualTo(before.updatedAt)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun zeroDeltaWithOverlongNoteFails() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L))
        val repo = repository()
        val result = repo.adjustStock(
            COMPANY, Role.ADMIN, "item-stored", Quantity(5_000), "x".repeat(501)
        )
        val failure = assertFailure(result, ItemFailure.VALIDATION, "Note is too long.")
        assertThat(failure.fieldErrors["note"]).isEqualTo("Note is too long.")
        assertThat(db.stockItemDao().getById("item-stored")!!.rowVersion).isEqualTo(1L)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun negativeNewStockFails() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L))
        val repo = repository()
        val result = repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(-1), null)
        val failure = assertFailure(
            result, ItemFailure.VALIDATION, "Current stock cannot be negative"
        )
        assertThat(failure.fieldErrors["currentStock"]).isEqualTo("Current stock cannot be negative")
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.currentStockMilli).isEqualTo(5_000L)
        assertThat(item.rowVersion).isEqualTo(1L)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun untrackedItemFails() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L).copy(isStockTracked = false))
        val repo = repository()
        val result = repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(9_000), null)
        val failure = assertFailure(
            result, ItemFailure.VALIDATION, "Stock is not tracked for this item."
        )
        assertThat(failure.fieldErrors).isEmpty()
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.currentStockMilli).isEqualTo(5_000L)
        assertThat(item.rowVersion).isEqualTo(1L)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun permissionDeniedWritesNothing() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L))
        val repo = repository(permissionAllows = { _, _ -> false })
        assertFailure(
            repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(9_000), null),
            ItemFailure.PERMISSION_DENIED, "You do not have permission to edit items."
        )
        // Zero-delta value is still denied: permission precedes the no-op.
        assertFailure(
            repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(5_000), null),
            ItemFailure.PERMISSION_DENIED, "You do not have permission to edit items."
        )
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.currentStockMilli).isEqualTo(5_000L)
        assertThat(item.rowVersion).isEqualTo(1L)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun notFoundOtherCompanyAndArchived() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(
            storedItem(id = "item-archived", sku = "SKU-ARCHIVED").copy(status = "archived")
        )
        db.companyDao().insert(seedCompany("other-company"))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-tv-other", companyId = "other-company", name = "Televisions",
                slug = "televisions", createdAt = 1L, updatedAt = 1L, rowVersion = 1L,
                deletedAt = null,
            )
        )
        insertStoredItem(
            storedItem(
                id = "item-other", companyId = "other-company",
                categoryId = "cat-tv-other", sku = "SKU-OTHER",
            )
        )
        val repo = repository()
        assertFailure(
            repo.adjustStock(COMPANY, Role.ADMIN, "item-other", Quantity(9_000), null),
            ItemFailure.NOT_FOUND, "Item not found for this company."
        )
        assertFailure(
            repo.adjustStock(COMPANY, Role.ADMIN, "item-archived", Quantity(9_000), null),
            ItemFailure.NOT_FOUND, "Item not found for this company."
        )
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "item-archived").first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun needsReviewPreserved() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L, needsReview = true))
        val repo = repository()
        val result = repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(8_000), null)
        successId(result)
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.needsReview).isTrue()
        assertThat(item.currentStockMilli).isEqualTo(8_000L)
    }

    @Test
    fun rollbackOnMovementFailure() = runBlocking {
        insertCategory(id = "cat-tv", name = "Televisions", slug = "televisions")
        insertStoredItem(storedItem(currentStockMilli = 5_000L))
        // Mirror createRollbackWhenOutboxFailsLeavesNoItemMovementOrOutbox:
        // a throwing OutboxWriter fails the first outbox record inside
        // the transaction, rolling back the item update and movement.
        val failingWriter = OutboxWriter({ throw RuntimeException("outbox boom") }, clock)
        val repo = repository(outboxWriter = failingWriter)
        val result = repo.adjustStock(COMPANY, Role.ADMIN, "item-stored", Quantity(12_000), null)
        assertFailure(result, ItemFailure.STORAGE, "Could not save item. Please try again.")
        val item = db.stockItemDao().getById("item-stored")!!
        assertThat(item.currentStockMilli).isEqualTo(5_000L)
        assertThat(item.rowVersion).isEqualTo(1L)
        assertThat(item.updatedAt).isEqualTo(1L)
        assertThat(db.stockMovementDao().observeByItem(COMPANY, "item-stored").first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    // ---------- fixtures ----------

    private fun repository(
        outboxWriter: OutboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        permissionAllows: (Role, com.shoppi.model.auth.Permission) -> Boolean = { role, perm ->
            com.shoppi.data.user.RolePermissions.allows(role, perm)
        },
    ): ItemRepository = ItemRepository(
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
        permissionAllows = permissionAllows,
    )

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
            key = "refrigerator", label = "Refrigerator", displayNoun = "Fridge",
            shopType = "electronics", group = "home_appliances", categorySlug = "refrigeration",
            aliases = emptyList(), keywords = emptyList(),
            fields = listOf(
                PresetFieldDef("capacity_liters", "Capacity", PresetFieldType.NUMBER, unit = "L"),
                PresetFieldDef("finish", "Finish", PresetFieldType.TEXT),
            ),
            hasBrand = true, hasModelNo = true, modelNoRequired = false,
            defaultHsn = null, defaultGstPercent = 12, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = emptyList(),
        ),
        PresetDefinition(
            key = "installation_service", label = "Installation Service", displayNoun = "Service",
            shopType = "electronics", group = "general_commercial", categorySlug = "services-consumables",
            aliases = emptyList(), keywords = emptyList(), fields = emptyList(),
            hasBrand = false, hasModelNo = false, modelNoRequired = false,
            defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Job",
            defaultIsStockTracked = false, keyFields = emptyList(),
        ),
        PresetDefinition(
            key = "mystery_gadget", label = "Mystery Gadget", displayNoun = "Gadget",
            shopType = "electronics", group = "general_commercial", categorySlug = "unknown-slug-xyz",
            aliases = emptyList(), keywords = emptyList(), fields = emptyList(),
            hasBrand = true, hasModelNo = true, modelNoRequired = false,
            defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = emptyList(),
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
        hsn: HsnInput = HsnInput.Omitted,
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
        presetKey = presetKey, attributes = attributes, hsn = hsn,
        gstRatePercent = gstRatePercent, unit = unit, currentStock = currentStock,
        reorderPoint = reorderPoint, costPrice = costPrice, sellingPrice = sellingPrice,
        isStockTracked = isStockTracked, barcode = barcode, sku = sku,
    )

    private fun seedCompany(id: String, deletedAt: Long? = null): CompanyEntity = CompanyEntity(
        id = id, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun insertCategory(id: String, name: String, slug: String?, deletedAt: Long? = null) = runBlocking {
        db.categoryDao().insert(
            CategoryEntity(
                id = id, companyId = COMPANY, name = name, slug = slug,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
            )
        )
    }

    private fun insertStoredItem(item: StockItemEntity) = runBlocking {
        db.stockItemDao().insert(item)
    }

    private fun storedItem(
        id: String = "item-stored",
        companyId: String = COMPANY,
        sku: String = "SKU-STORED",
        barcode: String? = null,
        name: String = "Samsung TV",
        categoryId: String = "cat-tv",
        sourceName: String = "Samsung TV",
        hsnSac: String? = "8517",
        currentStockMilli: Long = 1_000L,
        presetKey: String? = "television",
        modelNo: String? = "QA55",
        modelNoNotApplicable: Boolean = false,
        needsReview: Boolean = false,
        attributes: Map<String, PresetAttributeValue> = mapOf(
            "screen_size" to PresetAttributeValue.Number(Quantity(55_000)),
            "panel_type" to PresetAttributeValue.Text("OLED"),
        ),
        deletedAt: Long? = null,
    ): StockItemEntity {
        // category must exist for FK when company is COMPANY and row is live insert;
        // callers inserting tombstones still need a category row present.
        return StockItemEntity(
            id = id, companyId = companyId, sku = sku, barcode = barcode,
            barcodeKey = barcode?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
            name = name, brand = "Samsung", modelNo = modelNo, categoryId = categoryId,
            sourceName = sourceName, hsnSac = hsnSac, gstRateBp = 1800L, unit = "Nos",
            currentStockMilli = currentStockMilli, reorderPointMilli = 2_000L,
            costPricePaise = 100_000L, sellingPricePaise = 120_000L, supplierId = null,
            status = "active", isStockTracked = true,
            attributesJson = PresetAttributeCodec.encode(attributes),
            presetKey = presetKey, modelNoNotApplicable = modelNoNotApplicable,
            needsReview = needsReview, tallyGuid = null,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
        )
    }

    private fun customPreset(
        key: String,
        categoryId: String,
        isActive: Boolean = true,
        defaultHsn: String? = null,
    ): CompanyCustomPresetEntity = CompanyCustomPresetEntity(
        id = "id-" + key, companyId = COMPANY, key = key, label = "My Custom",
        basePresetKey = null,
        fieldsJson = PresetFieldCodec.encode(
            listOf(PresetFieldDef("finish", "Finish", PresetFieldType.TEXT))
        ),
        defaultHsn = defaultHsn, defaultGstPercent = 5, defaultUnit = "Nos",
        defaultIsStockTracked = true, hasModelNo = true, categoryId = categoryId,
        isActive = isActive, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun successId(result: ItemResult): String {
        assertThat(result).isInstanceOf(ItemResult.Success::class.java)
        return (result as ItemResult.Success).itemId
    }

    private fun assertFailure(
        result: ItemResult,
        reason: ItemFailure,
        message: String,
    ): ItemResult.Failure {
        assertThat(result).isInstanceOf(ItemResult.Failure::class.java)
        val failure = result as ItemResult.Failure
        assertThat(failure.reason).isEqualTo(reason)
        assertThat(failure.message).isEqualTo(message)
        return failure
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "seed-company"
    }
}
