package com.shoppi.feature.catalog

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.paging.PagingData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CatalogCounts
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.catalog.ItemFailure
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
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.CatalogItemRef
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CategoryRef
import com.shoppi.model.catalog.parseCatalogQuery
import com.shoppi.model.catalog.scoreCatalogItem
import com.shoppi.model.preset.CategoryDefinitions
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.needsDetails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Bulk actions (M8 Task 9): real-DB tests drive the catalog list
 * selection + bulk bar; fake-seam tests pin the partial-failure
 * toast counts and the edit-permission gate (checkboxes/bar hidden
 * entirely without EDIT_ITEM, web PermissionGate edit_item).
 */
@RunWith(AndroidJUnit4::class)
class BulkActionsTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_bulk_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_bulk_test_" + suffix + ".db"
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

    private fun outbox() = OutboxWriter({ db.syncOutboxDao() }, clock)
    private fun seeder() = CategorySeeder(clock, outbox())
    private fun resolver() = PresetResolver(emptyList())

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

    private fun catalogViewModelReal(): CatalogViewModel {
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

    private val catTv = CategoryEntity(
        id = "cat-tv", companyId = COMPANY, name = "Televisions", slug = "televisions",
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private val catAudio = CategoryEntity(
        id = "cat-audio", companyId = COMPANY, name = "Audio & Video", slug = "audio-video",
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private val categories = listOf(catTv, catAudio)

    private fun seedAndCreateThreeItems(): Triple<String, String, String> {
        runBlocking {
            categories.forEach { db.categoryDao().insert(it) }
        }
        fun create(name: String, sku: String): String {
            val result = runBlocking {
                itemRepository().createItem(
                    COMPANY, Role.ADMIN,
                    ItemInput(
                        name = name, brand = "Sony", modelNo = "M1",
                        categoryId = catTv.id, gstRatePercent = 18, unit = "Nos",
                        currentStock = Quantity(0), sku = sku,
                    ),
                )
            }
            assertTrue("create failed: $result", result is ItemResult.Success)
            return (result as ItemResult.Success).itemId
        }
        val a = create("Alpha Speaker", "SKU-A")
        val b = create("Beta Speaker", "SKU-B")
        val c = create("Gamma Speaker", "SKU-C")
        return Triple(a, b, c)
    }

    private fun dbItem(id: String): StockItemEntity = runBlocking { db.stockItemDao().getById(id)!! }

    // ---------- fake-seam fixtures (partial failure / permission) ----------

    private fun fakeItem(id: String, name: String): StockItemEntity = StockItemEntity(
        id = id, companyId = COMPANY, sku = "SKU-$id", barcode = null, barcodeKey = null,
        name = name, brand = "Sony", modelNo = "M1", categoryId = catTv.id,
        sourceName = name, hsnSac = null, gstRateBp = 1800L, unit = "Nos",
        currentStockMilli = 5000L, reorderPointMilli = 1000L,
        costPricePaise = 0L, sellingPricePaise = 0L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = null,
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private val fakeItems = listOf(
        fakeItem("item-1", "Alpha Speaker"),
        fakeItem("item-2", "Beta Speaker"),
        fakeItem("item-3", "Gamma Speaker"),
    )

    private fun catalogViewModelFake(
        allowsEdit: (Role) -> Boolean,
        updateHandler: (String, ItemPatch) -> ItemResult,
    ): CatalogViewModel {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = NOW
        }).apply { unlock("user-1") }
        fun categoryRefs(): List<CategoryRef> = categories.map { c ->
            CategoryRef(
                id = c.id, name = c.name, slug = c.slug,
                aliases = CategoryDefinitions.definitionForSlug(c.slug ?: "")?.aliases
                    ?: emptyList(),
            )
        }
        fun pipeline(
            search: String,
            filters: com.shoppi.model.catalog.CatalogFilters,
            sort: CatalogSort,
        ): List<StockItemEntity> {
            val parsed = parseCatalogQuery(search, categoryRefs(), listOf("Sony"))
            val nameById = categories.associate { it.id to it.name }
            val scored = fakeItems.mapNotNull { entity ->
                if (filters.categoryId != null && entity.categoryId != filters.categoryId) {
                    return@mapNotNull null
                }
                val attrs = PresetAttributeCodec.decodeTolerant(entity.attributesJson)
                val ref = CatalogItemRef(
                    name = entity.name, brand = entity.brand, modelNo = entity.modelNo,
                    sku = entity.sku, barcode = entity.barcode,
                    categoryId = entity.categoryId, categoryName = nameById[entity.categoryId],
                    attributes = attrs, presetKey = entity.presetKey,
                )
                val score = scoreCatalogItem(parsed, ref, null) ?: return@mapNotNull null
                val needs = needsDetails(null, attrs, entity.modelNo, false, entity.needsReview)
                if (filters.needsDetailsOnly && !needs) return@mapNotNull null
                entity to score
            }
            val key = sort.key ?: return if (search.isNotBlank()) {
                scored.sortedByDescending { it.second }.map { it.first }
            } else {
                scored.map { it.first }
            }
            val byName = scored.sortedBy { it.first.name.lowercase(Locale.ROOT) }.map { it.first }
            return if (sort.ascending) byName else byName.reversed()
        }
        fun counts(
            search: String,
            filters: com.shoppi.model.catalog.CatalogFilters,
            sort: CatalogSort,
        ): CatalogCounts {
            val base = pipeline(search, filters.copy(needsDetailsOnly = false), sort)
            val needs = base.count { entity ->
                val attrs = PresetAttributeCodec.decodeTolerant(entity.attributesJson)
                needsDetails(null, attrs, entity.modelNo, false, entity.needsReview)
            }
            return CatalogCounts(
                visibleCount = if (filters.needsDetailsOnly) needs else base.size,
                needsDetailsCount = needs,
                totalItemCount = fakeItems.size,
            )
        }
        val viewModel = CatalogViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { COMPANY },
            loadRole = { Role.ADMIN },
            observeCategories = { flowOf(categories) },
            observeBrands = { flowOf(listOf("Sony")) },
            observeCustomPresets = { flowOf(emptyList()) },
            parsedQuery = { _, raw -> parseCatalogQuery(raw, categoryRefs(), listOf("Sony")) },
            catalogCounts = { _, search, filters, sort -> counts(search, filters, sort) },
            pagingFlow = { _, search, filters, sort ->
                flowOf(PagingData.from(pipeline(search, filters, sort)))
            },
            presetResolver = PresetResolver(emptyList()),
            allowsEditItem = allowsEdit,
            updateItem = { _, _, itemId, patch, _ -> updateHandler(itemId, patch) },
            archiveItem = { _, _, itemId -> ItemResult.Success(itemId) },
            observeItemFlow = { _, itemId -> flowOf(fakeItems.firstOrNull { it.id == itemId }) },
            observeMovementsFlow = { _, _ -> flowOf(emptyList()) },
        )
        viewModels += viewModel
        return viewModel
    }

    // ---------- compose helpers ----------

    private fun renderCatalog(
        viewModel: CatalogViewModel,
        printed: MutableList<List<StockItemEntity>>,
        wide: Boolean = false,
    ) {
        composeRule.setContent {
            ShoppiTheme {
                if (wide) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.requiredSize(width = 900.dp, height = 1000.dp),
                    ) {
                        CatalogRoute(
                            viewModel = viewModel,
                            onNewItem = {},
                            onOpenItem = {},
                            onPrintLabel = { printed += it },
                            onEditItem = {},
                        )
                    }
                } else {
                    CatalogRoute(
                        viewModel = viewModel,
                        onNewItem = {},
                        onOpenItem = {},
                        onPrintLabel = { printed += it },
                        onEditItem = {},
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

    private fun waitForTextGone(text: String, timeoutMillis: Long = 12_000) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun toggleCheckbox(itemId: String) {
        waitForTag("itemCheckbox-" + itemId)
        // Semantics OnClick, not touch injection: coordinates here can
        // land under the bulk-bar overlay layer in the test input path
        // (verified on device, Task 9 diag), while the toggleable
        // checkbox exposes OnClick semantics directly.
        composeRule.onNodeWithTag("itemCheckbox-" + itemId)
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    // ---------- real-DB tests ----------

    @Test
    fun bulkCategoryAppliesToSelectedOnlyAndClearsSelection() {
        val (a, b, c) = seedAndCreateThreeItems()
        val printed = mutableListOf<List<StockItemEntity>>()
        renderCatalog(catalogViewModelReal(), printed)
        waitForTag("catalogRow-" + a)

        toggleCheckbox(a)
        toggleCheckbox(b)
        waitForText("2 items selected")
        composeRule.onNodeWithTag("bulkCategoryButton").assertIsDisplayed()

        composeRule.onNodeWithTag("bulkCategoryButton").performClick()
        waitForTag("bulkCategory-" + catAudio.id)
        composeRule.onNodeWithTag("bulkCategory-" + catAudio.id).performClick()

        waitForText("Updated 2 of 2 items; 0 failed")
        assertThat(dbItem(a).categoryId).isEqualTo(catAudio.id)
        assertThat(dbItem(b).categoryId).isEqualTo(catAudio.id)
        assertThat(dbItem(c).categoryId).isEqualTo(catTv.id)
        waitForTextGone("2 items selected")
    }

    @Test
    fun bulkStatusArchiveHidesRows() {
        val (a, _, _) = seedAndCreateThreeItems()
        val printed = mutableListOf<List<StockItemEntity>>()
        renderCatalog(catalogViewModelReal(), printed)
        waitForTag("catalogRow-" + a)

        toggleCheckbox(a)
        waitForText("1 item selected")
        composeRule.onNodeWithTag("bulkStatusButton").performClick()
        waitForTag("bulkStatus-archived")
        composeRule.onNodeWithTag("bulkStatus-archived").performClick()

        waitForText("Updated 1 of 1 item; 0 failed")
        assertThat(dbItem(a).status).isEqualTo("archived")
        composeRule.waitUntil(timeoutMillis = 12_000) {
            composeRule.onAllNodesWithTag("catalogRow-" + a).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun bulkPrintLabelsPreservesSelection() {
        val (a, b, _) = seedAndCreateThreeItems()
        val printed = mutableListOf<List<StockItemEntity>>()
        renderCatalog(catalogViewModelReal(), printed)
        waitForTag("catalogRow-" + a)

        toggleCheckbox(a)
        toggleCheckbox(b)
        waitForText("2 items selected")
        composeRule.onNodeWithTag("bulkPrintButton").performClick()
        composeRule.waitForIdle()

        // T11 owns printing; T9 hands the selected items over and the
        // selection is preserved (web print handler does not clear).
        assertThat(printed).hasSize(1)
        assertThat(printed.single().map { it.id }).containsExactly(a, b)
        composeRule.onNodeWithText("2 items selected").assertIsDisplayed()
    }

    @Test
    fun selectionClearedOnSearchChange() {
        val (a, _, _) = seedAndCreateThreeItems()
        val printed = mutableListOf<List<StockItemEntity>>()
        renderCatalog(catalogViewModelReal(), printed)
        waitForTag("catalogRow-" + a)

        toggleCheckbox(a)
        waitForText("1 item selected")

        composeRule.onNodeWithTag("catalogSearchField").performTextInput("Alpha")
        // 300ms debounce publishes a new query; selection clears.
        waitForTextGone("1 item selected")
        assertThat(dbItem(a).categoryId).isEqualTo(catTv.id)
    }

    // ---------- fake-seam tests ----------

    @Test
    fun partialFailureToastReportsUpdatedOfTotalCounts() {
        val printed = mutableListOf<List<StockItemEntity>>()
        val viewModel = catalogViewModelFake(
            allowsEdit = { true },
            updateHandler = { id, _ ->
                if (id == "item-1") {
                    ItemResult.Success(id)
                } else {
                    ItemResult.Failure(
                        ItemFailure.NOT_FOUND,
                        "Item not found for this company.",
                    )
                }
            },
        )
        renderCatalog(viewModel, printed)
        waitForTag("catalogRow-item-1")

        toggleCheckbox("item-1")
        toggleCheckbox("item-2")
        waitForText("2 items selected")
        composeRule.onNodeWithTag("bulkCategoryButton").performClick()
        waitForTag("bulkCategory-cat-audio")
        composeRule.onNodeWithTag("bulkCategory-cat-audio").performClick()

        waitForText("Updated 1 of 2 items; 1 failed. Item not found for this company.")
    }

    @Test
    fun bulkControlsAbsentWithoutEditPermission() {
        val printed = mutableListOf<List<StockItemEntity>>()
        val denied = catalogViewModelFake(
            allowsEdit = { false },
            updateHandler = { id, _ -> ItemResult.Success(id) },
        )
        renderCatalog(denied, printed)
        waitForTag("catalogRow-item-1")
        composeRule.waitForIdle()

        assertThat(
            composeRule.onAllNodesWithTag("itemCheckbox-item-1").fetchSemanticsNodes(),
        ).isEmpty()
        assertThat(
            composeRule.onAllNodesWithTag("selectAllCheckbox").fetchSemanticsNodes(),
        ).isEmpty()
        assertThat(
            composeRule.onAllNodesWithText("1 item selected").fetchSemanticsNodes(),
        ).isEmpty()
        assertThat(denied.uiState.value.canEditItem).isFalse()
    }

    @Test
    fun tabletBulkArchiveClosesDetailPane() {
        // Fix round 1 Important 2: bulk-archiving the item open in the
        // tablet pane closes it to the empty pane (no stranded Loading).
        val (a, b, _) = seedAndCreateThreeItems()
        val printed = mutableListOf<List<StockItemEntity>>()
        renderCatalog(catalogViewModelReal(), printed, wide = true)
        waitForTag("catalogRow-" + a)

        composeRule.onNodeWithTag("catalogRow-" + a).performClick()
        waitForTag("itemDetailPane-" + a)

        toggleCheckbox(a)
        toggleCheckbox(b)
        waitForText("2 items selected")
        composeRule.onNodeWithTag("bulkStatusButton").performClick()
        waitForTag("bulkStatus-archived")
        composeRule.onNodeWithTag("bulkStatus-archived").performClick()

        composeRule.waitUntil(timeoutMillis = 12_000) {
            dbItem(a).status == "archived" &&
                composeRule.onAllNodesWithTag("detailPaneEmpty")
                    .fetchSemanticsNodes().isNotEmpty()
        }
        assertThat(
            composeRule.onAllNodesWithTag("detailLoading").fetchSemanticsNodes(),
        ).isEmpty()
        composeRule.onNodeWithText("Select an item to see details").assertIsDisplayed()
    }

    @Test
    fun selectAllSelectsOnlyFirstPageOfTwenty() {
        // Fix round 1 Important 3: select-all scope is the first page
        // slice (web PER_PAGE=20), even after append loads more rows.
        runBlocking { categories.forEach { db.categoryDao().insert(it) } }
        val ids = mutableListOf<String>()
        for (n in 1..25) {
            val result = runBlocking {
                itemRepository().createItem(
                    COMPANY, Role.ADMIN,
                    ItemInput(
                        name = "Page Item " + n.toString().padStart(2, '0'),
                        brand = "Sony", modelNo = "M1",
                        categoryId = catTv.id, gstRatePercent = 18, unit = "Nos",
                        currentStock = Quantity(0), sku = "SKU-P" + n,
                    ),
                )
            }
            assertTrue(result is ItemResult.Success)
            ids += (result as ItemResult.Success).itemId
        }
        val vm = catalogViewModelReal()
        val printed = mutableListOf<List<StockItemEntity>>()
        renderCatalog(vm, printed)
        waitForTag("catalogRow-" + ids.first())

        // Scroll to the end so paging appends the second page (25 loaded).
        var attempts = 0
        while (composeRule.onAllNodesWithTag("catalogRow-" + ids.last())
            .fetchSemanticsNodes().isEmpty() && attempts < 12) {
            composeRule.onNode(hasScrollAction())
                .performTouchInput { swipeUp() }
            composeRule.waitForIdle()
            attempts++
        }
        waitForTag("catalogRow-" + ids.last())

        composeRule.onNodeWithTag("selectAllCheckbox")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitForText("20 items selected")
        assertThat(vm.uiState.value.selectedItemIds).hasSize(20)
        assertThat(vm.uiState.value.selectedItemIds).contains(ids.first())
        assertThat(vm.uiState.value.selectedItemIds).doesNotContain(ids.last())
    }

    @Test
    fun bulkBarSuppressedWhilePhoneDetailOpen() {
        // Fix round 1 Minor 1: on phone the detail overlay covers the
        // list, so the bulk bar must not draw on top of it.
        val (a, _, _) = seedAndCreateThreeItems()
        val printed = mutableListOf<List<StockItemEntity>>()
        renderCatalog(catalogViewModelReal(), printed)
        waitForTag("catalogRow-" + a)

        toggleCheckbox(a)
        waitForText("1 item selected")
        composeRule.onNodeWithTag("catalogRow-" + a).performClick()
        waitForTag("itemDetailPane-" + a)
        composeRule.waitForIdle()
        assertThat(
            composeRule.onAllNodesWithText("1 item selected").fetchSemanticsNodes(),
        ).isEmpty()

        composeRule.onNodeWithTag("detailCloseButton").performClick()
        waitForText("1 item selected")
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "seed-company"
    }
}
