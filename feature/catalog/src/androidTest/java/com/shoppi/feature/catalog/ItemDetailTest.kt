package com.shoppi.feature.catalog

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.catalog.HsnInput
import com.shoppi.data.catalog.ItemInput
import com.shoppi.data.catalog.ItemPatch
import com.shoppi.data.catalog.ItemRepository
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.settings.CategoryRepository
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.catalog.detail.ItemDetailPane
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Item detail + movement history + archive (M8 Task 9): real
 * repositories over a real encrypted test database, driven through
 * the catalog list -> detail flow. History here is the ledger by
 * item_id (recorded deviation from the web narration heuristic):
 * opening/adjustment rows only, no synthesized opening entry.
 */
@RunWith(AndroidJUnit4::class)
class ItemDetailTest {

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
    private val viewModels = mutableListOf<CatalogViewModel>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_detail_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_detail_test_" + suffix + ".db"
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
            ),
            hasBrand = true, hasModelNo = true, modelNoRequired = true,
            defaultHsn = "8517", defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = listOf("screen_size"),
        ),
    )

    private fun outbox() = OutboxWriter({ db.syncOutboxDao() }, clock)
    private fun seeder() = CategorySeeder(clock, outbox())
    private fun resolver() = PresetResolver(definitions())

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

    private fun catalogViewModel(): CatalogViewModel {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = NOW
        }).apply { unlock("user-1") }
        val viewModel = CatalogViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { COMPANY },
            loadRole = { Role.ADMIN },
            catalogRepository = CatalogRepository(
                itemDao = db.stockItemDao(),
                categoryDao = db.categoryDao(),
                customPresetDao = db.companyCustomPresetDao(),
                presetResolver = resolver(),
            ),
            categoryRepository = CategoryRepository(
                transactionRunner = TransactionRunner(dbProvider),
                categoryDao = db.categoryDao(),
                outboxWriter = outbox(),
                clock = clock,
                softDelete = SoftDelete(clock),
                categorySeeder = seeder(),
            ),
            customPresetDao = db.companyCustomPresetDao(),
            presetResolver = resolver(),
            itemRepository = itemRepository(),
            partyRepository = PartyRepository(
                transactionRunner = TransactionRunner(dbProvider),
                partyDao = db.partyDao(),
                stockItemDao = db.stockItemDao(),
                invoiceDao = db.invoiceDao(),
                receiptAllocationDao = db.receiptAllocationDao(),
                outboxWriter = outbox(),
                clock = clock,
                softDelete = SoftDelete(clock),
            ),
        )
        viewModels += viewModel
        return viewModel
    }

    private fun seedCompany(): CompanyEntity = CompanyEntity(
        id = COMPANY, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun createItem(input: ItemInput): String {
        val result = runBlocking { itemRepository().createItem(COMPANY, Role.ADMIN, input) }
        assertTrue("create failed: $result", result is ItemResult.Success)
        return (result as ItemResult.Success).itemId
    }

    private fun insertSupplier(id: String, name: String) = runBlocking {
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
                isActive = true, tallyGuid = null,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
    }

    private fun baseInput(
        name: String = "Samsung TV",
        stock: Long = 5_000L,
        barcode: String? = null,
        sku: String = "SKU-1",
        isStockTracked: Boolean = true,
        supplierId: String? = null,
    ): ItemInput = ItemInput(
        name = name, brand = "Samsung", modelNo = "QA55",
        presetKey = "television", attributes = emptyMap(),
        hsn = HsnInput.Omitted, gstRatePercent = 18, unit = "Nos",
        currentStock = Quantity(stock), reorderPoint = Quantity(2_000),
        costPrice = Money(900_000), sellingPrice = Money(1_200_000),
        barcode = barcode, sku = sku, isStockTracked = isStockTracked,
        supplierId = supplierId,
    )

    private fun dbItem(id: String): StockItemEntity = runBlocking { db.stockItemDao().getById(id)!! }

    private fun movements(itemId: String) = runBlocking {
        db.stockMovementDao().observeByItem(COMPANY, itemId).first()
    }

    // ---------- compose helpers ----------

    private class Capture {
        val opened = mutableListOf<String>()
        val edited = mutableListOf<String>()
        val printed = mutableListOf<List<StockItemEntity>>()
    }

    private fun renderCatalog(
        viewModel: CatalogViewModel,
        capture: Capture,
        wide: Boolean = false,
    ) {
        composeRule.setContent {
            ShoppiTheme {
                if (wide) {
                    Box(Modifier.requiredSize(width = 900.dp, height = 1000.dp)) {
                        CatalogRoute(
                            viewModel = viewModel,
                            onNewItem = {},
                            onOpenItem = { capture.opened += it },
                            onPrintLabel = { capture.printed += it },
                            onEditItem = { capture.edited += it },
                        )
                    }
                } else {
                    CatalogRoute(
                        viewModel = viewModel,
                        onNewItem = {},
                        onOpenItem = { capture.opened += it },
                        onPrintLabel = { capture.printed += it },
                        onEditItem = { capture.edited += it },
                    )
                }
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

    private fun tagText(tag: String): String =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            .config[SemanticsProperties.Text].first().text

    private fun openDetail(itemId: String) {
        waitForTag("catalogRow-" + itemId)
        composeRule.onNodeWithTag("catalogRow-" + itemId).performClick()
        waitForTag("detailItemName-" + itemId)
    }

    // ---------- tests ----------

    @Test
    fun detailShowsSupplierNameWhenLinked() {
        insertSupplier("sup-alpha", "Alpha Supplies")
        val itemId = createItem(
            baseInput(name = "Supplied TV", sku = "SKU-SUPD", supplierId = "sup-alpha"),
        )
        val capture = Capture()
        renderCatalog(catalogViewModel(), capture)
        openDetail(itemId)
        waitForTag("detailRowSupplier")
        assertThat(tagText("detailRowSupplier")).isEqualTo("Alpha Supplies")
    }

    @Test
    fun detailShowsDashWhenNoSupplierLinked() {
        val itemId = createItem(baseInput(name = "Lonely TV", sku = "SKU-LONELY"))
        val capture = Capture()
        renderCatalog(catalogViewModel(), capture)
        openDetail(itemId)
        waitForTag("detailRowSupplier")
        assertThat(tagText("detailRowSupplier")).isEqualTo("—")
    }

    @Test
    fun detailRendersWebParityGridBadgesAndLedgerHistory() {
        val itemId = createItem(baseInput())
        // Stock edits write adjustment movements in the same tx.
        clock.now = NOW + 86_400_000L
        val up = runBlocking {
            itemRepository().updateItem(
                COMPANY, Role.ADMIN, itemId,
                ItemPatch(currentStock = Quantity(8_000)), fromFormSave = true,
            )
        }
        assertTrue(up is ItemResult.Success)
        clock.now = NOW + 172_800_000L
        val down = runBlocking {
            itemRepository().updateItem(
                COMPANY, Role.ADMIN, itemId,
                ItemPatch(currentStock = Quantity(6_000)), fromFormSave = true,
            )
        }
        assertTrue(down is ItemResult.Success)
        val moves = movements(itemId)
        assertThat(moves.map { it.movementType })
            .containsExactly("adjustment", "adjustment", "opening").inOrder()

        val capture = Capture()
        renderCatalog(catalogViewModel(), capture)
        openDetail(itemId)

        // Header: name, stock + lifecycle badges, needs-details tag
        // (missing key field screen_size), qty hero via Quantity.
        composeRule.onNodeWithTag("detailStockBadge").assertIsDisplayed()
        assertThat(tagText("detailStockBadge")).contains("In Stock")
        assertThat(tagText("detailLifecycleBadge")).contains("Active")
        composeRule.onNodeWithTag("detailNeedsBadge").assertIsDisplayed()
        assertThat(tagText("detailQuantityHero")).isEqualTo("6")
        composeRule.onNodeWithText("Quantity on Hand").assertIsDisplayed()

        // Web-parity grid rows (+ M10 supplier row; dash when unlinked).
        assertThat(tagText("detailRowModel")).isEqualTo("QA55")
        assertThat(tagText("detailRowBrand")).isEqualTo("Samsung")
        assertThat(tagText("detailRowCategory")).isEqualTo("Televisions")
        assertThat(tagText("detailRowSupplier")).isEqualTo("—")
        assertThat(tagText("detailRowHsn")).isEqualTo("8517")
        assertThat(tagText("detailRowSellingPrice")).isEqualTo("\u20b912,000")
        assertThat(tagText("detailRowCostPrice")).isEqualTo("\u20b99,000")
        assertThat(tagText("detailRowUnit")).isEqualTo("Nos")
        assertThat(tagText("detailRowReorder")).isEqualTo("2")
        assertThat(composeRule.onAllNodesWithText("Supplier").fetchSemanticsNodes()).hasSize(1)
        assertThat(composeRule.onAllNodesWithText("Description").fetchSemanticsNodes()).isEmpty()

        // History tab: ledger rows DESC with signed deltas.
        composeRule.onNodeWithText("History").performClick()
        composeRule.waitForIdle()
        for (move in moves) {
            waitForTag("movementRow-" + move.id)
        }
        composeRule.onNodeWithText("+5").assertIsDisplayed()
        composeRule.onNodeWithText("+3").assertIsDisplayed()
        composeRule.onNodeWithText("-2").assertIsDisplayed()
        assertThat(composeRule.onAllNodesWithText("Adjusted").fetchSemanticsNodes()).hasSize(3)
        composeRule.onNodeWithText("Opening stock for Samsung TV").assertIsDisplayed()
    }

    @Test
    fun archiveConfirmHidesItemAndUndoRestores() {
        val itemId = createItem(baseInput(name = "Archive Me TV", stock = 0L, sku = "SKU-ARCH"))
        val capture = Capture()
        renderCatalog(catalogViewModel(), capture)
        openDetail(itemId)

        composeRule.onNodeWithContentDescription("Archive").performClick()
        waitForText("Archive Archive Me TV?")
        composeRule.onNodeWithText(
            "The item will be archived and hidden from the default view.",
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Archive").performClick()

        // Scaffold-level snackbar (outlives the detail pane) with Undo.
        waitForText("Archive Me TV archived")
        assertThat(dbItem(itemId).status).isEqualTo("archived")
        // Back on the list, the row is hidden from the default view.
        composeRule.waitUntil(timeoutMillis = 12_000) {
            composeRule.onAllNodesWithTag("catalogRow-" + itemId).fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 12_000) {
            dbItem(itemId).status == "active"
        }
        waitForTag("catalogRow-" + itemId)
    }

    @Test
    fun barcodeInlineEmptySaveIsNoOpAndSaveUpdatesWithPrint() {
        val itemId = createItem(baseInput(barcode = null, stock = 0L, sku = "SKU-BC"))
        val capture = Capture()
        renderCatalog(catalogViewModel(), capture)
        openDetail(itemId)

        composeRule.onNodeWithText("No barcode assigned").assertIsDisplayed()
        assertThat(composeRule.onAllNodesWithText("Print Label").fetchSemanticsNodes()).isEmpty()

        // Empty trimmed save is ignored (web BarcodeDisplay semantics):
        // editor closes, stored barcode stays null.
        composeRule.onNodeWithText("Add Barcode").performClick()
        waitForTag("barcodeEditField")
        composeRule.onNodeWithTag("barcodeEditField").performTextInput("   ")
        composeRule.onNodeWithContentDescription("Save barcode").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertThat(dbItem(itemId).barcode).isNull()
        waitForText("No barcode assigned")
        composeRule.onNodeWithText("No barcode assigned").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Add Barcode").performClick()
        waitForTag("barcodeEditField")
        composeRule.onNodeWithTag("barcodeEditField").performTextInput("BC123")
        composeRule.onNodeWithContentDescription("Save barcode").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 12_000) {
            dbItem(itemId).barcode == "BC123"
        }
        composeRule.onNodeWithText("BC123").performScrollTo().assertIsDisplayed()

        // Print Label appears only with a barcode; T11 owns printing.
        composeRule.onNodeWithTag("printLabelButton").performScrollTo().performClick()
        assertThat(capture.printed).hasSize(1)
        assertThat(capture.printed.single().map { it.id }).containsExactly(itemId)
    }

    @Test
    fun historyTimelineScrollsToLastRow() {
        // Fix round 1 Important 1: the history list must scroll; rows
        // past the viewport are reachable (last/oldest row asserted).
        val itemId = createItem(baseInput(stock = 5_000L, sku = "SKU-HIST"))
        runBlocking {
            val dao = db.stockMovementDao()
            for (i in 1..11) {
                dao.insert(
                    com.shoppi.database.entity.StockMovementEntity(
                        id = "hist-" + i, companyId = COMPANY, itemId = itemId,
                        movementType = "adjustment",
                        quantityDeltaMilli = if (i % 2 == 0) -1000L else 1000L,
                        referenceType = "manual", referenceId = null,
                        referenceNo = "Stock edited",
                        notes = "Bulk history row " + i, performedBy = null,
                        createdAt = NOW + i * 60_000L, updatedAt = NOW + i * 60_000L,
                        rowVersion = 1L, deletedAt = null,
                    ),
                )
            }
        }
        val moves = movements(itemId)
        assertThat(moves).hasSize(12)
        val oldest = moves.last()

        val capture = Capture()
        renderCatalog(catalogViewModel(), capture)
        openDetail(itemId)
        composeRule.onNodeWithText("History").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("movementRow-" + oldest.id)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Opening stock for Samsung TV").assertIsDisplayed()
    }

    @Test
    fun adjustStockSaveUpdatesHeroAndHistoryBalance() {
        val itemId = createItem(baseInput(name = "Adjustable TV", stock = 5_000L, sku = "SKU-ADJ"))
        val capture = Capture()
        renderCatalog(catalogViewModel(), capture)
        openDetail(itemId)

        // Tracked + editable: the adjust affordance sits between the
        // quantity hero and the web-parity grid.
        composeRule.onNodeWithTag("detailAdjustStockButton-" + itemId)
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detailAdjustStockButton-" + itemId).performClick()
        waitForTag("adjustStockSheet")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Adjustable TV \u2014 current stock 5 Nos").assertIsDisplayed()
        composeRule.onNodeWithTag("adjustNewStockField").assertIsDisplayed()

        // Invalid text: inline field error inside the sheet, no write,
        // sheet stays open, delta preview hidden.
        composeRule.onNodeWithTag("adjustNewStockField").performTextReplacement("abc")
        composeRule.waitForIdle()
        assertThat(composeRule.onAllNodesWithTag("adjustDeltaPreview").fetchSemanticsNodes()).isEmpty()
        composeRule.onNodeWithTag("adjustSaveButton").performClick()
        waitForText("Enter a valid quantity.")
        composeRule.onNodeWithText("Enter a valid quantity.").assertIsDisplayed()
        assertThat(composeRule.onAllNodesWithTag("adjustStockSheet").fetchSemanticsNodes()).isNotEmpty()
        assertThat(dbItem(itemId).currentStockMilli).isEqualTo(5_000L)

        // Valid save: preview shows the signed delta, then the sheet
        // closes, the hero updates, and the scaffold snackbar confirms.
        composeRule.onNodeWithTag("adjustNewStockField").performTextReplacement("8")
        waitForText("\u2192 8 (+3)")
        composeRule.onNodeWithTag("adjustReasonField").performTextInput("recount")
        composeRule.onNodeWithTag("adjustSaveButton").performClick()
        composeRule.waitUntil(timeoutMillis = 12_000) {
            composeRule.onAllNodesWithTag("adjustStockSheet").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 12_000) {
            tagText("detailQuantityHero") == "8"
        }
        assertThat(dbItem(itemId).currentStockMilli).isEqualTo(8_000L)
        waitForText("Stock adjusted for Adjustable TV.")

        // History: the adjustment row carries its running balance.
        composeRule.onNodeWithText("History").performClick()
        composeRule.waitForIdle()
        val newest = movements(itemId).first()
        waitForTag("movementBalance-" + newest.id)
        assertThat(tagText("movementBalance-" + newest.id)).isEqualTo("Balance: 8")
        composeRule.onNodeWithText("recount").assertIsDisplayed()
    }

    @Test
    fun adjustStockButtonHiddenForUntrackedItem() {
        val itemId = createItem(
            baseInput(name = "Service Visit", stock = 0L, sku = "SKU-UNTRACKED", isStockTracked = false),
        )
        assertThat(dbItem(itemId).isStockTracked).isFalse()
        val capture = Capture()
        renderCatalog(catalogViewModel(), capture)
        openDetail(itemId)

        assertThat(
            composeRule.onAllNodesWithTag("detailAdjustStockButton-" + itemId).fetchSemanticsNodes(),
        ).isEmpty()
    }

    @Test
    fun adjustStockButtonHiddenWhenItemCannotBeEdited() {
        // Both production roles carry EDIT_ITEM (RolePermissions), so a
        // canEdit=false pane is unreachable through the public ViewModel
        // constructor; render the pane directly to pin the branch.
        val itemId = createItem(baseInput(stock = 5_000L, sku = "SKU-NOEDIT"))
        val item = dbItem(itemId)
        composeRule.setContent {
            ShoppiTheme {
                Box(Modifier.requiredSize(width = 900.dp, height = 1000.dp)) {
                    ItemDetailPane(
                        item = item,
                        categoryName = "Televisions",
                        movements = emptyList(),
                        canEdit = false,
                        needsDetails = false,
                        isCustom = false,
                        isCustomArchived = false,
                        detailError = null,
                        adjustSheetOpen = false,
                        adjustFieldErrors = emptyMap(),
                        adjustError = null,
                        adjustBusy = false,
                        onClose = null,
                        onEdit = {},
                        onArchiveConfirmed = {},
                        onBarcodeSave = {},
                        onAdjustRequested = {},
                        onAdjustSave = { _, _ -> },
                        onAdjustDismiss = {},
                        onPrintLabel = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        waitForTag("detailItemName-" + itemId)
        assertThat(
            composeRule.onAllNodesWithTag("detailAdjustStockButton-" + itemId).fetchSemanticsNodes(),
        ).isEmpty()
    }

    fun tabletDetailOpensAsSecondPaneBesideList() {
        val itemId = createItem(baseInput(stock = 0L, sku = "SKU-TAB"))
        val capture = Capture()
        renderCatalog(catalogViewModel(), capture, wide = true)
        openDetail(itemId)

        composeRule.onNodeWithTag("itemDetailPane").assertIsDisplayed()
        // Two-pane: the list stays visible beside the detail pane.
        composeRule.onNodeWithTag("catalogRow-" + itemId).assertIsDisplayed()
        assertThat(tagText("detailRowBrand")).isEqualTo("Samsung")
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "seed-company"
    }
}
