package com.shoppi.app.catalog

import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CatalogFailure
import com.shoppi.data.catalog.CatalogResult
import com.shoppi.data.catalog.CustomPresetResult
import com.shoppi.data.catalog.ItemFailure
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.WallClock
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.catalog.CatalogAccess
import com.shoppi.feature.catalog.CatalogRowUi
import com.shoppi.feature.catalog.CatalogScreen
import com.shoppi.feature.catalog.CatalogUiState
import com.shoppi.feature.catalog.form.ItemFormMode
import com.shoppi.feature.catalog.form.ItemFormRoute
import com.shoppi.feature.catalog.form.ItemFormViewModel
import com.shoppi.feature.catalog.toCatalogRowUi
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Catalog Roborazzi baselines (M8 Task 12): list, item detail and
 * item form (preset preselected, preset fields visible) on phone
 * and tablet (1280dp true-width Robolectric per the M6/M7
 * precedent), light and dark. List/detail render the public
 * stateless CatalogScreen with fake state (SettingsScreen
 * precedent); the form renders the real ItemFormRoute over the
 * seam-constructed ViewModel (no database in Robolectric).
 * Tablet detail captures the two-pane layout.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class CatalogScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun listPhoneLight() {
        captureList(darkTheme = false, file = "catalog-list-phone-light.png")
    }

    @Test
    fun listPhoneDark() {
        captureList(darkTheme = true, file = "catalog-list-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun listTabletLight() {
        captureList(darkTheme = false, file = "catalog-list-tablet-light.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun listTabletDark() {
        captureList(darkTheme = true, file = "catalog-list-tablet-dark.png")
    }

    @Test
    fun detailPhoneLight() {
        captureDetail(darkTheme = false, file = "catalog-detail-phone-light.png")
    }

    @Test
    fun detailPhoneDark() {
        captureDetail(darkTheme = true, file = "catalog-detail-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun detailTabletLight() {
        captureDetail(darkTheme = false, file = "catalog-detail-tablet-light.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun detailTabletDark() {
        captureDetail(darkTheme = true, file = "catalog-detail-tablet-dark.png")
    }

    @Test
    fun formPhoneLight() {
        captureForm(darkTheme = false, file = "catalog-form-phone-light.png")
    }

    @Test
    fun formPhoneDark() {
        captureForm(darkTheme = true, file = "catalog-form-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun formTabletLight() {
        captureForm(darkTheme = false, file = "catalog-form-tablet-light.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun formTabletDark() {
        captureForm(darkTheme = true, file = "catalog-form-tablet-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun listTabletBulkLight() {
        // M21 T4: bulk-action bar over the tablet list (selection
        // active) — a dense tablet state with no prior baseline.
        compose.setContent {
            ListContent(
                darkTheme = false,
                state = listState().copy(selectedItemIds = setOf("item-1", "item-2")),
            )
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("bulkActionBar").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("bulkActionBar").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/catalog-list-tablet-bulk-light.png")
    }

    private fun captureList(darkTheme: Boolean, file: String) {
        compose.setContent { ListContent(darkTheme = darkTheme, state = listState()) }
        settle()
        compose.onNodeWithTag("catalogTitle").assertIsDisplayed()
        compose.onNodeWithTag("catalogRow-item-1").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun captureDetail(darkTheme: Boolean, file: String) {
        compose.setContent { ListContent(darkTheme = darkTheme, state = detailState()) }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("detailItemName-item-1").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("detailItemName-item-1").assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun captureForm(darkTheme: Boolean, file: String) {
        compose.setContent {
            ShoppiTheme(darkTheme = darkTheme) {
                ItemFormRoute(
                    viewModel = formViewModel(),
                    onDismiss = {},
                    onSaved = { _, _ -> },
                )
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("nameField").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("nameField").assertIsDisplayed()
        compose.onNodeWithTag("presetField-screen_size").assertExists()
        compose.onNodeWithText("Add Television").assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    @Composable
    private fun ListContent(darkTheme: Boolean, state: CatalogUiState) {
        ShoppiTheme(darkTheme = darkTheme) {
            val items = flowOf(PagingData.from(rows())).collectAsLazyPagingItems()
            CatalogScreen(
                state = state,
                pagingItems = items,
                onEvent = {},
                onNewItem = {},
                onOpenItem = {},
            )
        }
    }

    private fun settle() {
        // ViewModel/state loading runs on the main dispatcher; flush
        // it (and enter animations) before asserting/capturing
        // (ShellScreenshotTest precedent).
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun listState(): CatalogUiState = CatalogUiState(
        access = CatalogAccess.READY,
        canCreateItem = true,
        canEditItem = true,
        brands = listOf("LG", "Sony", "Voltas", "boAt"),
        categories = categories(),
        visibleCount = 4,
        needsDetailsCount = 1,
        totalItemCount = 4,
    )

    private fun detailState(): CatalogUiState = listState().copy(
        detailItemId = "item-1",
        detailItem = items().first(),
        detailMovements = listOf(
            movement(id = "move-1", itemId = "item-1", type = "opening", deltaMilli = 5_000L),
            movement(id = "move-2", itemId = "item-1", type = "adjustment", deltaMilli = -1_000L),
        ),
    )

    private fun rows(): List<CatalogRowUi> {
        val resolver = PresetResolver(listOf(tvPreset()))
        val customs = listOf(archivedCustom())
        val nameById = categories().associate { it.id to it.name }
        return items().map { it.toCatalogRowUi(nameById[it.categoryId], customs, resolver) }
    }

    private fun formViewModel(): ItemFormViewModel {
        val sessionManager = SessionManager(WallClock)
        sessionManager.unlock("user-1")
        return ItemFormViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            loadSystemPresets = { listOf(tvPreset()) },
            ensureSeededEnabledKeys = { setOf("television") },
            observeEnabledKeys = { flowOf(setOf("television")) },
            observeCustoms = { flowOf(emptyList()) },
            observeCategories = { flowOf(categories()) },
            getItem = { _, _ -> null },
            loadReorderPointRaw = { "10" },
            createItem = { _, _, _ -> ItemResult.Failure(ItemFailure.STORAGE, "unused") },
            updateItem = { _, _, id, _, _ -> ItemResult.Success(id) },
            archiveItem = { _, _, id -> ItemResult.Success(id) },
            enableSystemPreset = { _, _, _ -> CatalogResult.Success() },
            enableCustomPreset = { _, _, _ -> CatalogResult.Success() },
            createCustomPreset = { _, _, _ -> CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
            cloneFromSystem = { _, _, _, _, _ -> CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
            updateCustomPreset = { _, _, _, _ -> CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
            archiveCustomPreset = { _, _, _ -> CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
            restoreCustomPreset = { _, _, _ -> CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
            nowMillis = { 1_700_000_000_000L },
            mode = ItemFormMode.Create(initialPresetKey = "television"),
        )
    }

    private fun tvPreset(): PresetDefinition = PresetDefinition(
        key = "television",
        label = "Television",
        displayNoun = "TV",
        shopType = "electronics",
        group = "home_appliances",
        categorySlug = "televisions",
        aliases = listOf("tv"),
        keywords = emptyList(),
        fields = listOf(
            PresetFieldDef(key = "screen_size", label = "Screen size", type = PresetFieldType.NUMBER, unit = "inch"),
            PresetFieldDef(key = "panel_type", label = "Panel type", type = PresetFieldType.SELECT, options = listOf("LED", "OLED", "QLED")),
        ),
        hasBrand = true,
        hasModelNo = true,
        modelNoRequired = false,
        defaultHsn = "8528",
        defaultGstPercent = 18,
        defaultUnit = "Nos",
        defaultIsStockTracked = true,
        keyFields = listOf("screen_size"),
    )

    private fun archivedCustom(): CompanyCustomPresetEntity = CompanyCustomPresetEntity(
        id = "row-custom_ac",
        companyId = "company-1",
        key = "custom_ac",
        label = "My AC",
        basePresetKey = null,
        fieldsJson = "[]",
        defaultHsn = null,
        defaultGstPercent = 18,
        defaultUnit = "Nos",
        defaultIsStockTracked = true,
        hasModelNo = true,
        categoryId = "cat-ac",
        isActive = false,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun categories(): List<CategoryEntity> = listOf(
        category(id = "cat-tv", name = "Televisions", slug = "televisions"),
        category(id = "cat-audio", name = "Audio & Video", slug = "audio-video"),
        category(id = "cat-ac", name = "Air Conditioners", slug = "air-conditioners"),
    )

    private fun category(id: String, name: String, slug: String): CategoryEntity = CategoryEntity(
        id = id,
        companyId = "company-1",
        name = name,
        slug = slug,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun items(): List<StockItemEntity> = listOf(
        item(id = "item-1", name = "LG TV X100", brand = "LG", modelNo = "X100", categoryId = "cat-tv", presetKey = "television", stockMilli = 5_000L, sellingPaise = 2_199_900L, costPaise = 1_800_000L, hsnSac = "8528"),
        item(id = "item-2", name = "Sony Speaker S9", brand = "Sony", modelNo = "S9", categoryId = "cat-audio", presetKey = null, stockMilli = 0L, sellingPaise = 0L, costPaise = 0L, hsnSac = null, needsReview = true),
        item(id = "item-3", name = "Voltas AC V1", brand = "Voltas", modelNo = "V1", categoryId = "cat-ac", presetKey = "custom_ac", stockMilli = 500L, sellingPaise = 4_599_900L, costPaise = 0L, hsnSac = "8415"),
        item(id = "item-4", name = "boAt Earbuds Airdopes", brand = "boAt", modelNo = "Airdopes", categoryId = "cat-audio", presetKey = null, stockMilli = -2_000L, sellingPaise = 149_900L, costPaise = 0L, hsnSac = null),
    )

    private fun item(
        id: String,
        name: String,
        brand: String,
        modelNo: String,
        categoryId: String,
        presetKey: String?,
        stockMilli: Long,
        sellingPaise: Long,
        costPaise: Long,
        hsnSac: String?,
        needsReview: Boolean = false,
    ): StockItemEntity = StockItemEntity(
        id = id,
        companyId = "company-1",
        sku = "SKU-" + id,
        barcode = null,
        barcodeKey = null,
        name = name,
        brand = brand,
        modelNo = modelNo,
        categoryId = categoryId,
        sourceName = name,
        hsnSac = hsnSac,
        gstRateBp = 1800L,
        unit = "Nos",
        currentStockMilli = stockMilli,
        reorderPointMilli = 1_000L,
        costPricePaise = costPaise,
        sellingPricePaise = sellingPaise,
        supplierId = null,
        status = "active",
        isStockTracked = true,
        attributesJson = "{}",
        presetKey = presetKey,
        modelNoNotApplicable = false,
        needsReview = needsReview,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun movement(id: String, itemId: String, type: String, deltaMilli: Long): StockMovementEntity =
        StockMovementEntity(
            id = id,
            companyId = "company-1",
            itemId = itemId,
            movementType = type,
            quantityDeltaMilli = deltaMilli,
            referenceType = "manual",
            referenceId = null,
            referenceNo = "Item created",
            notes = null,
            performedBy = null,
            createdAt = 1L,
            updatedAt = 1L,
            rowVersion = 1L,
            deletedAt = null,
        )
}
