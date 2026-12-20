package com.shoppi.feature.catalog

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.catalog.CompanyPresetRepository
import com.shoppi.data.catalog.CustomPresetInput
import com.shoppi.data.catalog.CustomPresetRepository
import com.shoppi.data.catalog.HsnInput
import com.shoppi.data.catalog.ItemInput
import com.shoppi.data.catalog.ItemRepository
import com.shoppi.data.catalog.PresetFieldCodec
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.catalog.form.CustomPresetEditorSheet
import com.shoppi.feature.catalog.form.ItemFormMode
import com.shoppi.feature.catalog.form.ItemFormRoute
import com.shoppi.feature.catalog.form.ItemFormViewModel
import com.shoppi.model.Quantity
import com.shoppi.model.party.SupplierLookupEntry
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.PresetAttributeValue
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import com.shoppi.model.preset.needsDetails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Item form integration tests (M8 Task 8): real repositories over a real
 * encrypted test database, driven through the picker/form/editor UI.
 * Fixtures mirror ItemRepositoryTest definitions.
 */
@RunWith(AndroidJUnit4::class)
class ItemFormTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock
    private var idCounter = 0
    private var customIdCounter = 0
    private val viewModels = mutableListOf<ItemFormViewModel>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_form_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_form_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        db = runBlocking { dbProvider.database() }
        runBlocking { db.companyDao().insert(seedCompany()) }
    }

    @After
    fun tearDown() {
        viewModels.forEach { it.close() }
        viewModels.clear()
        if (::db.isInitialized) db.close()
        try { runBlocking { keyManager.clearForTests() } } catch (_: Exception) {}
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete(); File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete(); File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) dataStoreFile.delete()
    }

    // ---------- fixtures ----------

    private fun definitions(): List<PresetDefinition> = listOf(
        PresetDefinition(
            key = "television", label = "Television", displayNoun = "TV",
            shopType = "electronics", group = "home_appliances", categorySlug = "televisions",
            aliases = listOf("tv"), keywords = emptyList(),
            fields = listOf(
                PresetFieldDef("screen_size", "Screen size", PresetFieldType.NUMBER, unit = "inch"),
                PresetFieldDef("panel_type", "Panel type", PresetFieldType.SELECT, options = listOf("OLED", "LCD", "LED")),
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
            key = "water_purifier", label = "Water Purifier", displayNoun = "Purifier",
            shopType = "electronics", group = "general_commercial", categorySlug = "water-purifiers",
            aliases = emptyList(), keywords = emptyList(),
            fields = listOf(PresetFieldDef("filter_life", "Filter life", PresetFieldType.NUMBER, unit = "months")),
            hasBrand = true, hasModelNo = true, modelNoRequired = false,
            defaultHsn = "8421", defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = emptyList(),
        ),
    )

    private fun outbox() = OutboxWriter({ db.syncOutboxDao() }, clock)
    private fun seeder() = CategorySeeder(clock, outbox())
    private fun resolver() = PresetResolver(definitions())

    private fun companyPresetRepository(): CompanyPresetRepository = CompanyPresetRepository(
        transactionRunner = TransactionRunner(dbProvider),
        companyPresetDao = db.companyPresetDao(),
        presetResolver = resolver(),
        categorySeeder = seeder(),
        loadLegacyDisabledKeys = { emptySet() },
        clock = clock,
        outboxWriter = outbox(),
    )

    private fun itemRepository(): ItemRepository = ItemRepository(
        transactionRunner = TransactionRunner(dbProvider),
        itemDao = db.stockItemDao(),
        movementDao = db.stockMovementDao(),
        categoryDao = db.categoryDao(),
        companyDao = db.companyDao(),
        customPresetDao = db.companyCustomPresetDao(),
        presetResolver = resolver(),
        categorySeeder = seeder(),
        reorderDefaultsRepository = ReorderDefaultsRepository(db.appSettingDao(), clock),
        outboxWriter = outbox(),
        clock = clock,
        idProvider = { "item-" + (++idCounter) },
    )

    private fun customPresetRepository(): CustomPresetRepository = CustomPresetRepository(
        transactionRunner = TransactionRunner(dbProvider),
        customPresetDao = db.companyCustomPresetDao(),
        companyPresetDao = db.companyPresetDao(),
        companyPresetRepository = companyPresetRepository(),
        presetResolver = resolver(),
        clock = clock,
        outboxWriter = outbox(),
        idProvider = { "custom-id-" + (++customIdCounter) },
        keySuffixProvider = { "abc123" },
    )

    private fun formViewModel(mode: ItemFormMode): ItemFormViewModel {
        val created = formViewModelInternal(mode)
        viewModels += created
        return created
    }

    private fun formViewModelInternal(mode: ItemFormMode): ItemFormViewModel {
        val items = itemRepository()
        val customs = customPresetRepository()
        val companyPresets = companyPresetRepository()
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = NOW
        }).apply { unlock("user-1") }
        return ItemFormViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { COMPANY },
            loadRole = { Role.ADMIN },
            loadSystemPresets = { definitions() },
            ensureSeededEnabledKeys = { companyId ->
                companyPresets.ensureSeeded(companyId)
                companyPresets.enabledKeys(companyId)
            },
            observeEnabledKeys = { companyPresets.observeEnabledKeys(it) },
            observeCustoms = { customs.observeCustomPresets(it, includeArchived = true) },
            observeCategories = { db.categoryDao().observeLiveByCompany(it) },
            observeSuppliers = { companyId ->
                db.partyDao().observeLiveByCompany(companyId, "supplier").map { parties ->
                    parties.map { SupplierLookupEntry(it.id, it.name, it.isActive) }
                }
            },
            getItem = { companyId, itemId -> items.getItem(companyId, itemId) },
            loadReorderPointRaw = { "10" },
            createItem = { companyId, role, input -> items.createItem(companyId, role, input) },
            updateItem = { companyId, role, itemId, patch, fromForm ->
                items.updateItem(companyId, role, itemId, patch, fromForm)
            },
            archiveItem = { companyId, role, itemId -> items.archiveItem(companyId, role, itemId) },
            enableSystemPreset = { companyId, role, key ->
                companyPresets.enableSystemPreset(companyId, role, key)
            },
            enableCustomPreset = { companyId, role, key ->
                companyPresets.enableCustom(companyId, role, key)
            },
            createCustomPreset = { companyId, role, input ->
                customs.createCustomPreset(companyId, role, input)
            },
            cloneFromSystem = { companyId, role, key, label, categoryId ->
                customs.cloneFromSystem(companyId, role, key, label, categoryId)
            },
            updateCustomPreset = { companyId, role, customId, patch ->
                customs.updateCustomPreset(companyId, role, customId, patch)
            },
            archiveCustomPreset = { companyId, role, customId ->
                customs.archiveCustomPreset(companyId, role, customId)
            },
            restoreCustomPreset = { companyId, role, customId ->
                customs.restoreCustomPreset(companyId, role, customId)
            },
            nowMillis = { NOW },
            mode = mode,
        )
    }

    private fun seedCompany(): CompanyEntity = CompanyEntity(
        id = COMPANY, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun insertSupplier(id: String, name: String, isActive: Boolean = true) = runBlocking {
        db.partyDao().insert(
            PartyEntity(
                id = id, companyId = COMPANY, name = name,
                nameKey = name.trim().lowercase(), partyType = "supplier",
                parentGroup = "Sundry Creditors", balanceType = "Cr",
                phone = null, phoneNormalized = null, email = null, address = null,
                city = null, state = null, stateCode = null, gstin = null,
                openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
                currentBalancePaise = 0L, contactPerson = null, notes = null,
                leadTimeDays = null, paymentTerms = null, minOrderQtyMilli = null,
                isActive = isActive, tallyGuid = null,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
    }

    private fun insertCategory(id: String, name: String, slug: String): CategoryEntity = runBlocking {
        val entity = CategoryEntity(
            id = id, companyId = COMPANY, name = name, slug = slug,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        db.categoryDao().insert(entity)
        entity
    }

    private fun baseInput(
        sku: String = "SKU-1",
        barcode: String? = null,
        name: String = "Samsung TV",
        modelNo: String? = "QA55",
        supplierId: String? = null,
        attributes: Map<String, PresetAttributeValue> = mapOf(
            "screen_size" to PresetAttributeValue.Number(Quantity(55_000)),
            "panel_type" to PresetAttributeValue.Text("OLED"),
            "finish" to PresetAttributeValue.Text("Black"),
        ),
    ): ItemInput = ItemInput(
        name = name, brand = "Samsung", modelNo = modelNo,
        presetKey = "television", attributes = attributes,
        hsn = HsnInput.Omitted, gstRatePercent = 18, unit = "Nos",
        currentStock = Quantity(5_000), reorderPoint = Quantity(2_000),
        barcode = barcode, sku = sku, supplierId = supplierId,
    )

    // ---------- compose helpers ----------

    private class Capture {
        val saved = mutableListOf<Pair<String, Boolean>>()
        var refreshes = 0
        var dismissed = false
    }

    private fun renderForm(viewModel: ItemFormViewModel, capture: Capture) {
        composeRule.setContent {
            ShoppiTheme {
                ItemFormRoute(
                    viewModel = viewModel,
                    onDismiss = { capture.dismissed = true },
                    onSaved = { itemId, created -> capture.saved += itemId to created },
                    onRefreshCatalog = { capture.refreshes++ },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = 12_000) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String, timeoutMillis: Long = 12_000) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitSaved(capture: Capture, timeoutMillis: Long = 12_000): String {
        val started = System.currentTimeMillis()
        while (capture.saved.isEmpty() && System.currentTimeMillis() - started < timeoutMillis) {
            composeRule.waitForIdle()
            Thread.sleep(50)
        }
        assertTrue("expected a saved item, got none", capture.saved.isNotEmpty())
        return capture.saved.last().first
    }

    private fun field(tag: String): androidx.compose.ui.test.SemanticsNodeInteraction =
        composeRule.onNodeWithTag(tag)

    private fun clickTag(tag: String) {
        waitForTag(tag)
        composeRule.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun type(tag: String, text: String) {
        waitForTag(tag)
        composeRule.onNodeWithTag(tag).performScrollTo().performTextInput(text)
    }

    private fun replace(tag: String, text: String) {
        waitForTag(tag)
        composeRule.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
    }

    private fun selectDropdownOption(currentText: String, option: String) {
        composeRule.onNodeWithText(currentText).performScrollTo().performClick()
        // The menu animates in and the categories flow may still be
        // emitting when the field is tapped (Task 12 flake hardening:
        // wait for the option instead of asserting after one idle);
        // the not-found failure remains a hard failure after timeout.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(option).fetchSemanticsNodes().isNotEmpty()
        }
        val options = composeRule.onAllNodesWithText(option)
        val count = options.fetchSemanticsNodes().size
        assertTrue("option $option not found", count > 0)
        options[count - 1].performClick()
        composeRule.waitForIdle()
    }

    private fun dbItem(id: String): StockItemEntity = runBlocking { db.stockItemDao().getById(id)!! }

    private fun movements(itemId: String) = runBlocking {
        db.stockMovementDao().observeByItem(COMPANY, itemId).first()
    }

    // ---------- tests ----------

    @Test
    fun createStockedItemViaPickerAndFormWritesOpeningMovementAndRefreshes() {
        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Create()), capture)

        waitForTag("presetPickerSearch")
        composeRule.onNodeWithTag("presetRow-television").performClick()
        waitForTag("nameField")

        replace("nameField", "Samsung TV")
        type("brandField", "Samsung")
        replace("modelField", "QA55")
        type("presetField-screen_size", "55")
        selectDropdownOption("Select panel type", "OLED")
        replace("currentStockField", "5")
        replace("sellingPriceField", "12000")

        clickTag("saveItemButton")
        val itemId = awaitSaved(capture)
        assertThat(capture.saved.last().second).isTrue()
        assertThat(capture.refreshes).isGreaterThan(0)

        val item = dbItem(itemId)
        assertThat(item.name).isEqualTo("Samsung TV")
        assertThat(item.presetKey).isEqualTo("television")
        assertThat(item.gstRateBp).isEqualTo(1800L)
        assertThat(item.hsnSac).isEqualTo("8517")
        assertThat(item.currentStockMilli).isEqualTo(5_000L)
        assertThat(item.isStockTracked).isTrue()
        val moves = movements(itemId)
        assertThat(moves).hasSize(1)
        assertThat(moves.single().movementType).isEqualTo("opening")
        assertThat(moves.single().quantityDeltaMilli).isEqualTo(5_000L)
    }

    @Test
    fun supplierPickerShowsStoredSelectionAndSavesNewSelection() {
        insertSupplier("sup-alpha", "Alpha Supplies")
        insertSupplier("sup-beta", "Beta Traders")
        val created = runBlocking {
            itemRepository().createItem(
                COMPANY, Role.ADMIN, baseInput(sku = "SKU-SUP", supplierId = "sup-alpha"),
            )
        }
        assertTrue(created is com.shoppi.data.catalog.ItemResult.Success)
        val itemId = (created as com.shoppi.data.catalog.ItemResult.Success).itemId

        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Edit(itemId)), capture)
        waitForTag("nameField")
        // Stored supplier is seeded into the picker (never "No supplier").
        waitForText("Alpha Supplies")
        selectDropdownOption("Alpha Supplies", "Beta Traders")
        clickTag("saveItemButton")
        val savedId = awaitSaved(capture)
        assertThat(savedId).isEqualTo(itemId)
        assertThat(dbItem(itemId).supplierId).isEqualTo("sup-beta")
    }

    @Test
    fun supplierPickerClearingStoredSelectionPersistsNull() {
        insertSupplier("sup-beta", "Beta Traders")
        val created = runBlocking {
            itemRepository().createItem(
                COMPANY, Role.ADMIN, baseInput(sku = "SKU-SUP2", supplierId = "sup-beta"),
            )
        }
        assertTrue(created is com.shoppi.data.catalog.ItemResult.Success)
        val itemId = (created as com.shoppi.data.catalog.ItemResult.Success).itemId

        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Edit(itemId)), capture)
        waitForTag("nameField")
        waitForText("Beta Traders")
        selectDropdownOption("Beta Traders", "No supplier")
        clickTag("saveItemButton")
        awaitSaved(capture)
        assertThat(dbItem(itemId).supplierId).isNull()
    }

    @Test
    fun servicePresetHidesStockFieldsAndForcesUntracked() {
        val capture = Capture()
        renderForm(
            formViewModel(ItemFormMode.Create(initialPresetKey = "installation_service")),
            capture,
        )
        waitForTag("nameField")
        assertThat(composeRule.onAllNodesWithTag("currentStockField").fetchSemanticsNodes()).isEmpty()
        assertThat(composeRule.onAllNodesWithTag("reorderPointField").fetchSemanticsNodes()).isEmpty()
        assertThat(composeRule.onAllNodesWithTag("brandField").fetchSemanticsNodes()).isEmpty()
        assertThat(composeRule.onAllNodesWithTag("modelField").fetchSemanticsNodes()).isEmpty()
        composeRule.onNodeWithText(
            "Service item — stock is not tracked, so no stock quantities or opening movement are recorded.",
        ).performScrollTo().assertIsDisplayed()

        replace("nameField", "Fix tap")
        clickTag("saveItemButton")
        val itemId = awaitSaved(capture)
        val item = dbItem(itemId)
        assertThat(item.isStockTracked).isFalse()
        assertThat(item.currentStockMilli).isEqualTo(0L)
        assertThat(item.unit).isEqualTo("Job")
        assertThat(item.presetKey).isEqualTo("installation_service")
        assertThat(movements(itemId)).isEmpty()
    }

    @Test
    fun modelRequiredBlocksSaveUntilModelEnteredOrWaived() {
        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Create(initialPresetKey = "television")), capture)
        waitForTag("nameField")
        replace("nameField", "Samsung TV")
        composeRule.onNodeWithTag("saveItemButton").assertIsNotEnabled()

        clickTag("noModelCheckbox")
        composeRule.onNodeWithTag("saveItemButton").assertIsEnabled()
        clickTag("saveItemButton")
        val itemId = awaitSaved(capture)
        val item = dbItem(itemId)
        assertThat(item.modelNo).isNull()
        assertThat(item.modelNoNotApplicable).isTrue()
    }

    @Test
    fun noModelPresetHidesModelFieldAndCheckbox() {
        val capture = Capture()
        renderForm(
            formViewModel(ItemFormMode.Create(initialPresetKey = "installation_service")),
            capture,
        )
        waitForTag("nameField")
        assertThat(composeRule.onAllNodesWithTag("modelField").fetchSemanticsNodes()).isEmpty()
        assertThat(composeRule.onAllNodesWithTag("noModelCheckbox").fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun unknownPreselectedPresetOpensBlankPicker() {
        // Task 12 deep-link contract: shoppi://stock-catalog?
        // newItem=true&preset=<unknown> opens the blank picker -
        // never details for an unresolved preset, never a crash.
        val capture = Capture()
        renderForm(
            formViewModel(ItemFormMode.Create(initialPresetKey = "no_such_preset_xyz")),
            capture,
        )
        waitForTag("presetPickerSearch")
        composeRule.onNodeWithText("What are you adding?").assertIsDisplayed()
        assertThat(composeRule.onAllNodesWithTag("nameField").fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun presetFieldValidationErrorsSurfaceForNumberAndSelect() {
        val viewModel = formViewModel(ItemFormMode.Create(initialPresetKey = "television"))
        val capture = Capture()
        renderForm(viewModel, capture)
        waitForTag("nameField")
        replace("nameField", "Samsung TV")
        replace("modelField", "QA55")
        type("presetField-screen_size", "-1")
        waitForText("Enter a valid Screen size")

        // A select value outside the declared options (set through the
        // state holder, as a restored draft would arrive) surfaces too.
        viewModel.setAttributeRaw("panel_type", "Plasma")
        composeRule.waitForIdle()
        waitForText("Choose a valid Panel type")
        composeRule.onNodeWithTag("saveItemButton").assertIsNotEnabled()
    }

    @Test
    fun presetSwitchConfirmDropsUndeclaredAttributesWithSnackbar() {
        val created = runBlocking {
            itemRepository().createItem(COMPANY, Role.ADMIN, baseInput())
        }
        assertTrue(created is com.shoppi.data.catalog.ItemResult.Success)
        val itemId = (created as com.shoppi.data.catalog.ItemResult.Success).itemId

        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Edit(itemId)), capture)
        waitForTag("nameField")
        clickTag("changePresetButton")
        waitForTag("presetPickerSearch")
        composeRule.onNodeWithTag("presetRow-refrigerator").performClick()
        waitForText("Switch to Refrigerator?")
        composeRule.onNodeWithText("Switch preset").performClick()
        composeRule.waitForIdle()

        waitForText("Removed 2 fields from the previous preset")
        assertThat(
            composeRule.onAllNodesWithTag("presetField-screen_size").fetchSemanticsNodes(),
        ).isEmpty()
        composeRule.onNodeWithTag("presetField-finish").performScrollTo()
            .assertTextContains("Black")
    }

    @Test
    fun disabledPresetEnablePromptEnablesAndSelects() {
        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Create()), capture)
        waitForTag("presetPickerSearch")
        composeRule.onNodeWithTag("presetRow-water_purifier").performClick()
        waitForText("Add Water Purifier to your store?")
        composeRule.onNodeWithText("Add preset").performClick()
        composeRule.waitForIdle()

        waitForText("Add Water Purifier")
        val enabled = runBlocking { db.companyPresetDao().getByKey(COMPANY, "water_purifier") }
        assertThat(enabled).isNotNull()
        waitForTag("nameField")
    }

    @Test
    fun duplicateSkuAndBarcodeErrorsShownInline() {
        val created = runBlocking {
            itemRepository().createItem(COMPANY, Role.ADMIN, baseInput(sku = "SKU-DUP", barcode = "BC123"))
        }
        assertTrue(created is com.shoppi.data.catalog.ItemResult.Success)

        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Create(initialPresetKey = "television")), capture)
        waitForTag("nameField")
        replace("nameField", "Samsung TV")
        replace("modelField", "QA55")
        clickTag("advancedToggle")
        waitForTag("skuField")
        replace("skuField", "SKU-DUP")
        type("barcodeField", "bc123")

        clickTag("saveItemButton")
        waitForText("SKU already exists")

        replace("skuField", "SKU-OK")
        clickTag("saveItemButton")
        waitForText("This barcode is already used by another item.")
        assertThat(capture.saved).isEmpty()
    }

    @Test
    fun editPrefillAndSaveClearsNeedsReview() {
        insertCategory("cat-tv", "Televisions", "televisions")
        val stored = StockItemEntity(
            id = "item-stored", companyId = COMPANY, sku = "SKU-STORED", barcode = null,
            barcodeKey = null, name = "Samsung TV", brand = "Samsung", modelNo = "QA55",
            categoryId = "cat-tv", sourceName = "Samsung TV", hsnSac = "8517",
            gstRateBp = 1800L, unit = "Nos", currentStockMilli = 1_000L,
            reorderPointMilli = 2_000L, costPricePaise = 100_000L, sellingPricePaise = 120_000L,
            supplierId = null, status = "active", isStockTracked = true,
            attributesJson = PresetAttributeCodec.encode(
                mapOf("screen_size" to PresetAttributeValue.Number(Quantity(55_000))),
            ),
            presetKey = "television", modelNoNotApplicable = false, needsReview = true,
            tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        runBlocking { db.stockItemDao().insert(stored) }
        val preset = definitions().first { it.key == "television" }
        assertThat(
            needsDetails(
                preset,
                PresetAttributeCodec.decodeTolerant(stored.attributesJson),
                stored.modelNo, stored.modelNoNotApplicable, stored.needsReview,
            ),
        ).isTrue()

        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Edit("item-stored")), capture)
        waitForTag("nameField")
        composeRule.onNodeWithTag("nameField").assertTextContains("Samsung TV")
        composeRule.onNodeWithTag("presetField-screen_size").assertTextContains("55")

        clickTag("saveItemButton")
        val itemId = awaitSaved(capture)
        assertThat(itemId).isEqualTo("item-stored")
        assertThat(capture.saved.last().second).isFalse()
        val saved = dbItem(itemId)
        assertThat(saved.needsReview).isFalse()
        assertThat(
            needsDetails(
                preset,
                PresetAttributeCodec.decodeTolerant(saved.attributesJson),
                saved.modelNo, saved.modelNoNotApplicable, saved.needsReview,
            ),
        ).isFalse()
    }

    @Test
    fun customEditorCreateThenSelectableInPicker() {
        insertCategory("cat-general", "General", "general")
        val viewModel = formViewModel(ItemFormMode.Create())
        val capture = Capture()
        renderForm(viewModel, capture)
        waitForTag("presetPickerSearch")
        clickTag("createCustomPresetButton")
        waitForTag("customPresetLabelField")

        replace("customPresetLabelField", "Solar Panel")
        selectDropdownOption("Choose a category", "General")
        clickTag("addFieldButton")
        waitForTag("customFieldLabel-0")
        replace("customFieldLabel-0", "Wattage")
        selectDropdownOption("Text", "Number")
        waitForTag("customFieldUnit-0")
        type("customFieldUnit-0", "W")

        clickTag("customPresetSaveButton")
        waitForText("Add Solar Panel")

        val created = runBlocking {
            db.companyCustomPresetDao().observeLiveByCompany(COMPANY).first()
                .firstOrNull { it.label == "Solar Panel" }
        }
        assertThat(created).isNotNull()
        val solar = created!!
        val enabledRow = runBlocking { db.companyPresetDao().getByKey(COMPANY, solar.key) }
        assertThat(enabledRow).isNotNull()
        val fields = PresetFieldCodec.decode(solar.fieldsJson)
        assertThat(fields.map { it.key }).containsExactly("wattage")
        assertThat(fields.single().unit).isEqualTo("W")

        clickTag("changePresetButton")
        waitForTag("presetRow-" + solar.key)
    }

    @Test
    fun cloneFromPrefillsAndRequiresCategory() {
        insertCategory("cat-general", "General", "general")
        val savedCustoms = mutableListOf<CompanyCustomPresetEntity>()
        renderEditor(initialCustom = null, onSaved = { savedCustoms += it })

        waitForTag("customPresetLabelField")
        selectDropdownOption("None — start from scratch", "Television")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("customPresetLabelField").assertTextContains("Copy of Television")
        composeRule.onNodeWithTag("customPresetGstField").assertTextContains("18")
        composeRule.onNodeWithTag("customFieldLabel-0").assertTextContains("Screen size")

        clickTag("customPresetSaveButton")
        waitForText("Category is required")
        val customsAfterFailedSave = runBlocking {
            db.companyCustomPresetDao().observeLiveByCompany(COMPANY).first()
        }
        assertThat(customsAfterFailedSave).isEmpty()
        assertThat(savedCustoms).isEmpty()

        selectDropdownOption("Choose a category", "General")
        clickTag("customPresetSaveButton")
        composeRule.waitUntil(timeoutMillis = 12_000) { savedCustoms.isNotEmpty() }
        val created = savedCustoms.single()
        assertThat(created.label).isEqualTo("Copy of Television")
        assertThat(created.basePresetKey).isEqualTo("television")
        assertThat(created.categoryId).isEqualTo("cat-general")
        val fields = PresetFieldCodec.decode(created.fieldsJson)
        assertThat(fields.map { it.key })
            .containsExactly("screen_size", "panel_type", "finish").inOrder()
    }

    @Test
    fun customEditorArchiveAndRestoreInEditMode() {
        val category = insertCategory("cat-general", "General", "general")
        val created = runBlocking {
            customPresetRepository().createCustomPreset(
                COMPANY, Role.ADMIN,
                CustomPresetInput(
                    label = "Solar Panel", basePresetKey = null,
                    fields = listOf(
                        PresetFieldDef("wattage", "Wattage", PresetFieldType.NUMBER, unit = "W"),
                    ),
                    defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
                    defaultIsStockTracked = true, hasModelNo = false,
                    categoryId = category.id,
                ),
            )
        }
        assertTrue(created is com.shoppi.data.catalog.CustomPresetResult.Success)
        val entity = (created as com.shoppi.data.catalog.CustomPresetResult.Success).preset

        renderEditor(initialCustom = entity, onSaved = {})
        waitForTag("customPresetArchiveButton")
        clickTag("customPresetArchiveButton")
        waitForText("Archive Solar Panel?")
        composeRule.onNodeWithText("Archive preset").performClick()
        composeRule.waitForIdle()

        val archived = runBlocking { db.companyCustomPresetDao().getById(entity.id)!! }
        assertThat(archived.isActive).isFalse()
        val enabledAfterArchive = runBlocking { db.companyPresetDao().getByKey(COMPANY, entity.key) }
        assertThat(enabledAfterArchive).isNull()

        waitForTag("customPresetRestoreButton")
        clickTag("customPresetRestoreButton")
        composeRule.waitUntil(timeoutMillis = 12_000) {
            runBlocking { db.companyCustomPresetDao().getById(entity.id)?.isActive == true }
        }
        val enabledAfterRestore = runBlocking { db.companyPresetDao().getByKey(COMPANY, entity.key) }
        assertThat(enabledAfterRestore).isNotNull()
    }

    @Test
    fun createUndoArchivesItemViaCallerHost() {
        val viewModel = formViewModel(ItemFormMode.Create(initialPresetKey = "television"))
        val capture = Capture()
        composeRule.setContent {
            ShoppiTheme {
                val undoHost = remember { SnackbarHostState() }
                val callerScope = rememberCoroutineScope()
                var showForm by remember { mutableStateOf(true) }
                Box(modifier = Modifier.fillMaxSize()) {
                    if (showForm) {
                        ItemFormRoute(
                            viewModel = viewModel,
                            onDismiss = { showForm = false },
                            onSaved = { itemId, created -> capture.saved += itemId to created },
                            onRefreshCatalog = { capture.refreshes++ },
                            onItemCreated = { itemId ->
                                callerScope.launch {
                                    val result = undoHost.showSnackbar(
                                        message = "Item created",
                                        actionLabel = "Undo",
                                        duration = SnackbarDuration.Long,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        viewModel.archiveCreated(itemId)
                                        capture.refreshes++
                                    }
                                }
                            },
                        )
                    }
                    SnackbarHost(
                        hostState = undoHost,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) { data ->
                        com.shoppi.designsystem.components.ShoppiSnackbar(
                            text = data.visuals.message,
                            actionLabel = data.visuals.actionLabel,
                            onAction = { data.performAction() },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        waitForTag("nameField")
        replace("nameField", "Samsung TV")
        replace("modelField", "QA55")
        clickTag("saveItemButton")
        val itemId = awaitSaved(capture)
        assertThat(capture.saved.last().second).isTrue()

        // The route dismissed itself; the caller's host (outliving the
        // sheet) shows the Undo snackbar and Undo archives the item.
        waitForText("Item created")
        composeRule.onNodeWithText("Undo").performClick()
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < 12_000) {
            if (runBlocking { db.stockItemDao().getById(itemId) }?.status == "archived") break
            Thread.sleep(100)
        }
        assertThat(dbItem(itemId).status).isEqualTo("archived")
        assertThat(capture.refreshes).isGreaterThan(1)
    }

    private fun fieldText(tag: String): String {
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        return node.config[androidx.compose.ui.semantics.SemanticsProperties.EditableText]
            .text.toString()
    }

    @Test
    fun presetSwitchSeedsBlankHsnFromNewPresetDefault() {
        val created = runBlocking {
            itemRepository().createItem(
                COMPANY, Role.ADMIN,
                ItemInput(
                    name = "Fridge", brand = "LG", modelNo = "RF1",
                    presetKey = "refrigerator", attributes = emptyMap(),
                    hsn = HsnInput.Explicit(""), gstRatePercent = 12, unit = "Nos",
                    currentStock = Quantity(1_000), reorderPoint = Quantity(2_000),
                    sku = "SKU-F1",
                ),
            )
        }
        assertTrue(created is com.shoppi.data.catalog.ItemResult.Success)
        val itemId = (created as com.shoppi.data.catalog.ItemResult.Success).itemId
        assertThat(dbItem(itemId).hsnSac).isNull()

        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Edit(itemId)), capture)
        waitForTag("nameField")
        composeRule.waitUntil(timeoutMillis = 12_000) { fieldText("hsnField").isEmpty() }

        clickTag("changePresetButton")
        waitForTag("presetPickerSearch")
        composeRule.onNodeWithTag("presetRow-television").performClick()
        waitForText("Switch to Television?")
        composeRule.onNodeWithText("Switch preset").performClick()
        composeRule.waitUntil(timeoutMillis = 12_000) { fieldText("hsnField") == "8517" }
    }

    @Test
    fun createRepickReseedsHsnOnlyWhenUnchangedFromPreviousDefault() {
        val capture = Capture()
        renderForm(formViewModel(ItemFormMode.Create(initialPresetKey = "television")), capture)
        waitForTag("nameField")
        composeRule.waitUntil(timeoutMillis = 12_000) { fieldText("hsnField") == "8517" }

        clickTag("changePresetButton")
        waitForTag("presetPickerSearch")
        composeRule.onNodeWithTag("presetRow-refrigerator").performClick()
        // Refrigerator has no default HSN: the stale television suggestion
        // must not carry across a re-pick.
        composeRule.waitUntil(timeoutMillis = 12_000) { fieldText("hsnField").isEmpty() }

        replace("hsnField", "9999")
        clickTag("changePresetButton")
        waitForTag("presetPickerSearch")
        composeRule.onNodeWithTag("presetRow-television").performClick()
        // A user-typed value is never overwritten by re-seeding.
        composeRule.waitUntil(timeoutMillis = 12_000) { fieldText("hsnField") == "9999" }
    }

    @Test
    fun itemFormSecondOpenDoesNotAutoDismiss() {
        // C8: a consumed save marker must not re-fire on a second
        // composition of the same ViewModel (per-open session guard).
        val capture = Capture()
        val viewModel = formViewModel(ItemFormMode.Create())
        renderForm(viewModel, capture)
        waitForTag("itemFormSheet")
        assertTrue("first open must not dismiss", !capture.dismissed)

        composeRule.runOnIdle { viewModel.markSaved("item-1", created = true) }
        composeRule.waitForIdle()
        assertTrue("save must dismiss once", capture.dismissed)

        capture.dismissed = false
        // Re-open the same VM: the marker was consumed, so no auto-dismiss.
        renderForm(viewModel, capture)
        composeRule.waitForIdle()
        assertTrue("second open auto-dismissed from stale marker", !capture.dismissed)
    }

    // ---------- editor direct render ----------

    private fun renderEditor(
        initialCustom: CompanyCustomPresetEntity?,
        onSaved: (CompanyCustomPresetEntity) -> Unit,
    ) {
        val customs = customPresetRepository()
        val categories = runBlocking { db.categoryDao().getLiveByCompany(COMPANY) }
        composeRule.setContent {
            ShoppiTheme {
                CustomPresetEditorSheet(
                    categories = categories,
                    systemPresets = definitions(),
                    initialCustom = initialCustom,
                    onDismiss = {},
                    onSaved = onSaved,
                    createCustom = { input -> customs.createCustomPreset(COMPANY, Role.ADMIN, input) },
                    cloneCustom = { key, label, categoryId ->
                        customs.cloneFromSystem(COMPANY, Role.ADMIN, key, label, categoryId)
                    },
                    updateCustom = { customId, patch ->
                        customs.updateCustomPreset(COMPANY, Role.ADMIN, customId, patch)
                    },
                    archiveCustom = { customId ->
                        customs.archiveCustomPreset(COMPANY, Role.ADMIN, customId)
                    },
                    restoreCustom = { customId ->
                        customs.restoreCustomPreset(COMPANY, Role.ADMIN, customId)
                    },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "seed-company"
    }
}