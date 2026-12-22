package com.shoppi.feature.catalog

import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CatalogCounts
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.clock.Clock
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.designsystem.theme.LocalShoppiReducedMotion
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogItemRef
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CatalogSortKey
import com.shoppi.model.catalog.CategoryRef
import com.shoppi.model.catalog.parseCatalogQuery
import com.shoppi.model.catalog.scoreCatalogItem
import com.shoppi.model.preset.CategoryDefinitions
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.needsDetails
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.CameraAccessState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Catalog list screen tests (M8 Task 7). Fixtures/fakes mirror the
 * JVM test seams (real :core:model parser/scorer/predicate over
 * in-memory entities); rendering runs through the real ViewModel so
 * debounce, chips, filters, sort and permission gating are exercised
 * end to end. Phone width is the device default; the tablet table is
 * forced by wrapping content in an oversized box.
 */
@RunWith(AndroidJUnit4::class)
class CatalogScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    // -- fixtures ----------------------------------------------------

    private fun category(id: String, name: String, slug: String) = CategoryEntity(
        id = id, companyId = "company-1", name = name, slug = slug,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private val catTv = category("cat-tv", "Televisions", "televisions")
    private val catAudio = category("cat-audio", "Audio & Video", "audio-video")
    private val catAc = category("cat-ac", "Air Conditioners", "air-conditioners")
    private val categories = listOf(catTv, catAudio, catAc)
    private val brands = listOf("LG", "Sony", "Voltas", "boAt")

    private val tvPreset = PresetDefinition(
        key = "tv", label = "Television", displayNoun = "TV",
        shopType = "electronics", group = "home_appliances",
        categorySlug = "televisions", aliases = listOf("tv"), keywords = emptyList(),
        fields = emptyList(), hasBrand = true, hasModelNo = true,
        modelNoRequired = false, defaultHsn = "8528", defaultGstPercent = 18,
        defaultUnit = "Nos", defaultIsStockTracked = true, keyFields = emptyList(),
    )
    private val resolver = PresetResolver(listOf(tvPreset))

    private fun custom(key: String, label: String, isActive: Boolean) =
        CompanyCustomPresetEntity(
            id = "row-$key", companyId = "company-1", key = key, label = label,
            basePresetKey = null, fieldsJson = "[]", defaultHsn = null,
            defaultGstPercent = 18, defaultUnit = "Nos", defaultIsStockTracked = true,
            hasModelNo = true, categoryId = catAc.id, isActive = isActive,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )

    private val customs = listOf(
        custom("custom_gadget", "Gadget", isActive = true),
        custom("custom_ac", "My AC", isActive = false),
    )

    private fun item(
        id: String,
        name: String,
        brand: String? = null,
        modelNo: String? = null,
        categoryId: String = catTv.id,
        presetKey: String? = null,
        stockMilli: Long = 0L,
        reorderMilli: Long = 1000L,
        sellingPaise: Long = 0L,
        costPaise: Long = 0L,
        hsnSac: String? = null,
        needsReview: Boolean = false,
    ) = StockItemEntity(
        id = id, companyId = "company-1", sku = "SKU-$id", barcode = null,
        barcodeKey = null, name = name, brand = brand, modelNo = modelNo,
        categoryId = categoryId, sourceName = name, hsnSac = hsnSac,
        gstRateBp = 1800L, unit = "Nos", currentStockMilli = stockMilli,
        reorderPointMilli = reorderMilli, costPricePaise = costPaise,
        sellingPricePaise = sellingPaise, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = presetKey,
        modelNoNotApplicable = false, needsReview = needsReview, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private val items: List<StockItemEntity> = listOf(
        item(
            "item-1", "LG TV X100", brand = "LG", modelNo = "X100",
            presetKey = "tv", stockMilli = 5000L, sellingPaise = 2199900L,
            costPaise = 1800000L, hsnSac = "8528",
        ),
        item(
            "item-2", "Sony Speaker S9", brand = "Sony", categoryId = catAudio.id,
            stockMilli = 0L, needsReview = true,
        ),
        item(
            "item-3", "Voltas AC V1", brand = "Voltas", modelNo = "V1",
            categoryId = catAc.id, presetKey = "custom_ac", stockMilli = 500L,
            sellingPaise = 4599900L, hsnSac = "8415",
        ),
        item(
            "item-4", "boAt Earbuds Airdopes", brand = "boAt",
            categoryId = catAudio.id, stockMilli = -2000L, sellingPaise = 149900L,
        ),
    )

    // -- fake pipeline (mirrors CatalogRepository order) -------------

    private fun categoryRefs(): List<CategoryRef> = categories.map { c ->
        CategoryRef(
            id = c.id, name = c.name, slug = c.slug,
            aliases = CategoryDefinitions.definitionForSlug(c.slug ?: "")?.aliases
                ?: emptyList(),
        )
    }

    private fun needsOf(entity: StockItemEntity): Boolean {
        val attrs = PresetAttributeCodec.decodeTolerant(entity.attributesJson)
        val preset = entity.presetKey?.let { resolver.presetFor(it, customs) }
        return needsDetails(
            preset, attrs, entity.modelNo, entity.modelNoNotApplicable, entity.needsReview,
        )
    }

    private data class Scored(val entity: StockItemEntity, val score: Int, val needs: Boolean)

    private fun pipeline(
        source: List<StockItemEntity>,
        search: String,
        filters: CatalogFilters,
        sort: CatalogSort,
    ): List<Scored> {
        val parsed = parseCatalogQuery(search, categoryRefs(), brands)
        val nameById = categories.associate { it.id to it.name }
        val scored = source.mapNotNull { entity ->
            if (filters.categoryId != null && entity.categoryId != filters.categoryId) {
                return@mapNotNull null
            }
            if (filters.supplierId != null && entity.supplierId != filters.supplierId) {
                return@mapNotNull null
            }
            if (filters.brand != null &&
                !(entity.brand?.equals(filters.brand, ignoreCase = true) ?: false)
            ) {
                return@mapNotNull null
            }
            if (!filters.stockStatus.matches(
                entity.currentStockMilli, entity.reorderPointMilli, entity.isStockTracked,
            )) {
                return@mapNotNull null
            }
            val attrs = PresetAttributeCodec.decodeTolerant(entity.attributesJson)
            val preset = entity.presetKey?.let { resolver.presetFor(it, customs) }
            val ref = CatalogItemRef(
                name = entity.name, brand = entity.brand, modelNo = entity.modelNo,
                sku = entity.sku, barcode = entity.barcode,
                categoryId = entity.categoryId,
                categoryName = nameById[entity.categoryId],
                attributes = attrs, presetKey = entity.presetKey,
            )
            val score = scoreCatalogItem(parsed, ref, preset) ?: return@mapNotNull null
            val needs = needsOf(entity)
            if (filters.needsDetailsOnly && !needs) return@mapNotNull null
            Scored(entity, score, needs)
        }
        val key = sort.key ?: return if (search.isNotBlank()) {
            scored.sortedByDescending { it.score }
        } else {
            scored
        }
        val comparator: Comparator<Scored> = when (key) {
            CatalogSortKey.NAME -> compareBy { it.entity.name.lowercase(Locale.ROOT) }
            CatalogSortKey.MODEL_NO -> compareBy { (it.entity.modelNo ?: "").lowercase(Locale.ROOT) }
            CatalogSortKey.BRAND -> compareBy { (it.entity.brand ?: "").lowercase(Locale.ROOT) }
            CatalogSortKey.CURRENT_STOCK -> compareBy { it.entity.currentStockMilli }
            CatalogSortKey.SELLING_PRICE -> compareBy { it.entity.sellingPricePaise }
            CatalogSortKey.HSN_SAC -> compareBy { (it.entity.hsnSac ?: "").lowercase(Locale.ROOT) }
        }
        return if (sort.ascending) {
            scored.sortedWith(comparator)
        } else {
            scored.sortedWith(comparator.reversed())
        }
    }

    private fun counts(
        source: List<StockItemEntity>,
        search: String,
        filters: CatalogFilters,
        sort: CatalogSort,
    ): CatalogCounts {
        val base = pipeline(source, search, filters.copy(needsDetailsOnly = false), sort)
        val needs = base.count { it.needs }
        return CatalogCounts(
            visibleCount = if (filters.needsDetailsOnly) needs else base.size,
            needsDetailsCount = needs,
            totalItemCount = source.size,
        )
    }

    private fun newViewModel(
        source: List<StockItemEntity> = items,
        allowsCreate: (Role) -> Boolean = { RolePermissions.allows(it, Permission.CREATE_ITEM) },
    ): CatalogViewModel {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        }).apply { unlock("user-1") }
        return CatalogViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            observeCategories = { flowOf(categories) },
            observeBrands = { flowOf(brands) },
            observeCustomPresets = { flowOf(customs) },
            parsedQuery = { _, raw -> parseCatalogQuery(raw, categoryRefs(), brands) },
            catalogCounts = { _, search, filters, sort -> counts(source, search, filters, sort) },
            pagingFlow = { _, search, filters, sort ->
                flowOf(
                    PagingData.from(
                        pipeline(source, search, filters, sort).map { it.entity },
                    ),
                )
            },
            presetResolver = resolver,
            allowsCreateItem = allowsCreate,
            updateItem = { _, _, itemId, _, _ -> ItemResult.Success(itemId) },
            archiveItem = { _, _, itemId -> ItemResult.Success(itemId) },
            observeItemFlow = { _, itemId -> flowOf(source.firstOrNull { it.id == itemId }) },
            observeMovementsFlow = { _, _ -> flowOf(emptyList()) },
            // Scan resolution universe (M17 Task 4): the unfiltered
            // visible snapshot, mirroring CatalogRepository.visibleItems.
            visibleItemsSnapshot = { _, _, _, _ -> source },
        )
    }

    private fun setContent(
        viewModel: CatalogViewModel,
        onNewItem: () -> Unit = {},
        onOpenItem: (String) -> Unit = {},
        wide: Boolean = false,
        barcodeDetector: BarcodeDetector? = null,
        cameraAccessProvider: CameraAccessProvider? = null,
    ) {
        composeRule.setContent {
            ShoppiTheme {
                if (wide) {
                    Box(Modifier.requiredSize(width = 900.dp, height = 1000.dp)) {
                        CatalogRoute(
                            viewModel = viewModel,
                            onNewItem = onNewItem,
                            onOpenItem = onOpenItem,
                            barcodeDetector = barcodeDetector,
                            cameraAccessProvider = cameraAccessProvider,
                        )
                    }
                } else {
                    CatalogRoute(
                        viewModel = viewModel,
                        onNewItem = onNewItem,
                        onOpenItem = onOpenItem,
                        barcodeDetector = barcodeDetector,
                        cameraAccessProvider = cameraAccessProvider,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    // -- scan fixtures (M17 Task 4) ------------------------------------

    private class FakeBarcodeDetector : BarcodeDetector {
        val flow = MutableSharedFlow<List<String>>(
            replay = 0,
            extraBufferCapacity = 8,
        )
        override val detections: Flow<List<String>> = flow

        override suspend fun detectBitmap(bitmap: Bitmap): List<String> = emptyList()

        fun emit(code: String) {
            flow.tryEmit(listOf(code))
        }
    }

    private fun grantedCameraProvider() = CameraAccessProvider { CameraAccessState.GRANTED }

    private fun scanItems(): List<StockItemEntity> = listOf(
        item("scan-1", "Scan Barcode TV", modelNo = "SCANBC-MODEL", presetKey = "tv", stockMilli = 5000L)
            .copy(sku = "SKU-SCAN1", barcode = "BC-900", barcodeKey = "bc-900"),
        item("scan-2", "Shared Model Alpha", modelNo = "SHARED-9", stockMilli = 5000L),
        item("scan-3", "Shared Model Beta", modelNo = "SHARED-9", stockMilli = 5000L),
    )

    private fun emitScannedCode(fake: FakeBarcodeDetector, code: String) {
        // The sheet's collector subscribes only once the granted
        // fake-preview surface is composed; emitting earlier with
        // replay 0 would drop the code (scanner-sheet test pattern).
        waitForNode("scannerPreviewPlaceholder")
        composeRule.runOnIdle { fake.emit(code) }
    }

    private fun waitForNode(tag: String, timeoutMillis: Long = 8_000) {
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < timeoutMillis) {
            composeRule.waitForIdle()
            val found = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            if (found) return
            Thread.sleep(50)
        }
        fail("Timed out waiting for tag $tag")
    }

    private fun waitForText(text: String, timeoutMillis: Long = 8_000) {
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < timeoutMillis) {
            composeRule.waitForIdle()
            val found = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            if (found) return
            Thread.sleep(50)
        }
        fail("Timed out waiting for text $text")
    }

    private fun waitForTextGone(text: String, timeoutMillis: Long = 8_000) {
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < timeoutMillis) {
            composeRule.waitForIdle()
            val found = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            if (!found) return
            Thread.sleep(50)
        }
        fail("Timed out waiting for text to disappear: $text")
    }

    private fun displayedRowIds(): List<String> {
        // This BOM has no substring tag search; probe the fixture ids
        // exactly and order the hits by their laid-out position.
        val tops = mutableListOf<Pair<Float, String>>()
        for (id in listOf("item-1", "item-2", "item-3", "item-4")) {
            val nodes = composeRule
                .onAllNodesWithTag("catalogRow-$id")
                .fetchSemanticsNodes()
            nodes.firstOrNull()?.let { tops += it.boundsInRoot.top to id }
        }
        return tops.sortedBy { it.first }.map { it.second }
    }

    private fun selectDropdownOption(fieldTag: String, currentFieldText: String, option: String) {
        composeRule.onNodeWithText(currentFieldText).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(option).fetchSemanticsNodes()
        val options = composeRule.onAllNodesWithText(option)
        options[options.fetchSemanticsNodes().size - 1].performClick()
        composeRule.waitForIdle()
    }

    // -- tests ---------------------------------------------------------

    @Test
    fun rendersPhoneRowsWithBadgesTagsAndCounts() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("catalogTitle").assertIsDisplayed()
        composeRule.onNodeWithTag("catalogCountsText")
            .assertIsDisplayed()
        assertEquals(
            "4 items \u00b7 1 need details",
            composeRule.onNodeWithTag("catalogCountsText")
                .fetchSemanticsNode().config[SemanticsProperties.Text].first().text,
        )
        composeRule.onNodeWithText("LG TV X100").assertIsDisplayed()
        composeRule.onNodeWithText("Television").assertIsDisplayed()
        composeRule.onNodeWithText("In Stock").assertIsDisplayed()
        composeRule.onNodeWithText("Out of Stock").assertIsDisplayed()
        composeRule.onNodeWithText("Low Stock").assertIsDisplayed()
        // Below the fold now that the select-all header row (Task 9)
        // takes vertical space above the list; scroll it into view.
        composeRule.onNodeWithText("Low Stock").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Negative Stock").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Negative Stock").performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Negative Stock").assertIsDisplayed()
        composeRule.onNodeWithText("Custom (archived)").assertIsDisplayed()
        // Two fixture rows are unclassified; LazyColumn may only
        // compose the visible ones, so assert at least one renders.
        assertTrue(
            composeRule.onAllNodesWithText("Unclassified").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText("Needs details").fetchSemanticsNodes().size >= 2,
        )
    }

    @Test
    fun searchFiltersRowsAndChipsAppear() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("catalogSearchField").performTextInput("LG TV")
        waitForText("Televisions")
        waitForTagExists("parsedChip-BRAND")

        composeRule.onNodeWithText("LG TV X100").assertIsDisplayed()
        waitForTextGone("Sony Speaker S9")
        composeRule.onNodeWithTag("parsedChipsRow").assertIsDisplayed()
    }

    private fun waitForTagExists(tag: String) {
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < 8_000) {
            composeRule.waitForIdle()
            if (composeRule.onAllNodesWithTag(tag)
                    .fetchSemanticsNodes().isNotEmpty()
            ) {
                return
            }
            Thread.sleep(50)
        }
        fail("Timed out waiting for tag $tag")
    }

    @Test
    fun brandFilterInSheetChangesResultSet() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("catalogFiltersButton").performClick()
        composeRule.waitForIdle()
        selectDropdownOption("brandFilterField", "All Brands", "Sony")
        composeRule.onNodeWithTag("closeFiltersButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sony Speaker S9").assertIsDisplayed()
        composeRule.onNodeWithText("LG TV X100").assertDoesNotExist()
    }

    @Test
    fun categoryFilterInSheetChangesResultSet() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("catalogFiltersButton").performClick()
        composeRule.waitForIdle()
        selectDropdownOption("categoryFilterField", "All Groups / Categories", "Audio & Video")
        composeRule.onNodeWithTag("closeFiltersButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sony Speaker S9").assertIsDisplayed()
        composeRule.onNodeWithText("Voltas AC V1").assertDoesNotExist()
    }

    @Test
    fun statusFilterInSheetChangesResultSet() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("catalogFiltersButton").performClick()
        composeRule.waitForIdle()
        selectDropdownOption("statusFilterField", "All Status", "Out of Stock")
        composeRule.onNodeWithTag("closeFiltersButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sony Speaker S9").assertIsDisplayed()
        composeRule.onNodeWithText("LG TV X100").assertDoesNotExist()
    }

    @Test
    fun needsDetailsChipFiltersToNeedsItemsOnly() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("needsDetailsChip").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sony Speaker S9").assertIsDisplayed()
        composeRule.onNodeWithText("LG TV X100").assertDoesNotExist()
        assertEquals(
            "1 items",
            composeRule.onNodeWithTag("catalogCountsText")
                .fetchSemanticsNode().config[SemanticsProperties.Text].first().text,
        )
    }

    @Test
    fun phoneSortChipsCycleStockOrder() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("sortChipStock").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf("item-4", "item-2", "item-3", "item-1"),
            displayedRowIds(),
        )
        composeRule.onNodeWithText("Stock \u2191").assertExists()

        composeRule.onNodeWithTag("sortChipStock").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf("item-1", "item-3", "item-2", "item-4"),
            displayedRowIds(),
        )
        composeRule.onNodeWithText("Stock \u2193").assertExists()

        composeRule.onNodeWithTag("sortChipStock").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf("item-1", "item-2", "item-3", "item-4"),
            displayedRowIds(),
        )
    }

    @Test
    fun newItemFabVisibleAndInvokesCallbackByDefault() {
        var calls = 0
        setContent(newViewModel(), onNewItem = { calls++ })

        composeRule.onNodeWithTag("newItemFab").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("New Item").assertExists()
        composeRule.onNodeWithTag("newItemFab").performClick()
        assertEquals(1, calls)
    }

    @Test
    fun newItemHiddenWhenCreatePermissionDenied() {
        setContent(newViewModel(allowsCreate = { false }))

        composeRule.onNodeWithTag("newItemFab").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("New Item").assertDoesNotExist()
        composeRule.onNodeWithText("New Item").assertDoesNotExist()
    }

    @Test
    fun noItemsAtAllShowsDistinctEmptyStateWithAddAction() {
        var calls = 0
        setContent(newViewModel(source = emptyList()), onNewItem = { calls++ })

        waitForText("No items in your inventory yet")
        composeRule.onNodeWithText("No items in your inventory yet").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Start building your catalog by adding your first product or item.",
        ).assertExists()
        composeRule.onNodeWithText("No items in catalog").assertDoesNotExist()
        composeRule.onNodeWithText("Add First Item").performClick()
        assertEquals(1, calls)
    }

    @Test
    fun noMatchesShowsDistinctEmptyState() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("catalogSearchField").performTextInput("zzzzqq")
        waitForText("No items in catalog")

        composeRule.onNodeWithText("No items in your inventory yet").assertDoesNotExist()
    }

    @Test
    fun clearAllInSheetResetsSearchAndFilters() {
        setContent(newViewModel())

        composeRule.onNodeWithTag("catalogSearchField").performTextInput("Sony")
        // 300ms debounce: wait until the LG row actually leaves.
        waitForTextGone("LG TV X100")
        composeRule.onNodeWithText("Sony Speaker S9").assertIsDisplayed()

        composeRule.onNodeWithTag("catalogFiltersButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("clearFiltersButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("closeFiltersButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("LG TV X100").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Sony Speaker S9").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun rowClickOpensItem() {
        val opened = mutableListOf<String>()
        setContent(newViewModel(), onOpenItem = { opened += it })

        composeRule.onNodeWithTag("catalogRow-item-1").performClick()
        assertEquals(listOf("item-1"), opened)
    }

    @Test
    fun reducedMotionLocalReflectsSystemAnimatorScale() {
        // Fix round 1 Important 1: ShoppiTheme must PROVIDE
        // LocalShoppiReducedMotion from the system animator scale.
        // Expected value is derived from the device setting itself,
        // so this passes at scale 1.0 and at scale 0 (verified both).
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val expected = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
        var provided: Boolean? = null
        composeRule.setContent {
            ShoppiTheme {
                provided = LocalShoppiReducedMotion.current
                Text(text = "probe")
            }
        }
        composeRule.waitForIdle()
        assertEquals(expected, provided)
    }

    @Test
    fun tabletTableShowsWebColumnsAndSortsByHeader() {
        setContent(newViewModel(), wide = true)

        composeRule.onNodeWithText("Item Name").assertExists()
        composeRule.onNodeWithText("Model Number").assertExists()
        composeRule.onNodeWithText("Brand / Preset").assertExists()
        composeRule.onNodeWithText("Stock Qty").assertExists()
        composeRule.onNodeWithText("Rate / Price (\u20b9)").assertExists()
        composeRule.onNodeWithText("HSN Code").assertExists()
        // Web rate fallbacks: em dash for the priceless item and the
        // legacy 8528 HSN fallback for a preset-less item.
        composeRule.onNodeWithTag("catalogRate-item-2", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("catalogHsn-item-2", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag("newItemButton").assertExists()

        composeRule.onNodeWithTag("sortHeaderStock").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("item-4", "item-2", "item-3", "item-1"), displayedRowIds())
    }

    // -- scan flow (M17 Task 4, exact resolution) -----------------------

    @Test
    fun filteredCatalogKeepsItsAnchorAcrossPhoneDetailAndTabletResize() {
        val source = (0..35).map { index ->
            item("fixture-$index", "Widget $index", categoryId = if (index < 30) catTv.id else catAc.id)
        }
        val viewModel = newViewModel(source = source)
        val wide = mutableStateOf(false)
        composeRule.setContent {
            ShoppiTheme {
                Box(Modifier.requiredSize(width = if (wide.value) 900.dp else 400.dp, height = 640.dp)) {
                    CatalogRoute(viewModel = viewModel, onNewItem = {}, onOpenItem = {})
                }
            }
        }
        waitForNode("catalogPhoneList")
        composeRule.runOnIdle {
            viewModel.onEvent(CatalogEvent.CategorySelected(catTv.id))
            viewModel.onEvent(CatalogEvent.SearchChanged("Widget"))
        }
        composeRule.waitUntil(timeoutMillis = 8_000) {
            viewModel.uiState.value.visibleCount == 30 && viewModel.uiState.value.rawSearch == "Widget"
        }
        composeRule.onNodeWithTag("catalogPhoneList").performScrollToIndex(15)
        composeRule.onNodeWithTag("catalogRow-fixture-15").assertIsDisplayed()

        composeRule.runOnIdle { viewModel.onEvent(CatalogEvent.ItemClicked("fixture-15")) }
        composeRule.onNodeWithTag("catalogPhoneList").assertDoesNotExist()
        composeRule.runOnIdle { viewModel.onEvent(CatalogEvent.DetailClosed) }
        composeRule.onNodeWithTag("catalogRow-fixture-15").assertIsDisplayed()

        composeRule.runOnIdle { wide.value = true }
        composeRule.onNodeWithTag("catalogTable").assertExists()
        composeRule.onNodeWithTag("catalogRow-fixture-15").assertIsDisplayed()
        assertEquals(catTv.id, viewModel.uiState.value.filters.categoryId)
        assertEquals("Widget", viewModel.uiState.value.rawSearch)
    }

    @Test
    fun catalogHiddenDetailLeavesListFullWidth() {
        val viewModel = newViewModel()
        setContent(viewModel, wide = true)
        composeRule.waitForIdle()

        // With no detail selected the second pane is absent from
        // composition, so the list occupies the full width. Opening a
        // detail splits the Row and measurably narrows the list.
        assertTrue(
            composeRule.onAllNodesWithTag("detailPaneEmpty").fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithTag("itemDetailPane").fetchSemanticsNodes().isEmpty(),
        )
        val fullWidth = composeRule.onNodeWithTag("catalogRow-item-1", useUnmergedTree = true)
            .fetchSemanticsNode().size.width

        composeRule.runOnIdle { viewModel.onEvent(CatalogEvent.ItemClicked("item-1")) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("itemDetailPane").assertIsDisplayed()
        val splitWidth = composeRule.onNodeWithTag("catalogRow-item-1", useUnmergedTree = true)
            .fetchSemanticsNode().size.width
        assertTrue("hidden pane stole width ($fullWidth -> $splitWidth)", fullWidth > splitWidth)
    }

    @Test
    fun scanButtonBarcodeOpensDetail() {
        val fake = FakeBarcodeDetector()
        val viewModel = newViewModel(source = scanItems())
        setContent(
            viewModel,
            wide = true,
            barcodeDetector = fake,
            cameraAccessProvider = grantedCameraProvider(),
        )

        composeRule.onNodeWithTag("catalogScanButton").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Scan barcode").assertExists()
        composeRule.onNodeWithTag("catalogScanButton").performClick()
        emitScannedCode(fake, "BC-900")

        composeRule.waitUntil(timeoutMillis = 8_000) {
            viewModel.uiState.value.detailItemId == "scan-1"
        }
        composeRule.onNodeWithTag("itemDetailPane").assertExists()
        assertTrue(viewModel.uiState.value.scanCandidates.isEmpty())
        // Scanner sheet closed after the single-shot code.
        assertTrue(
            composeRule.onAllNodesWithTag("scannerSheet").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun scanMultipleShowsCandidatesAndPickOpensDetail() {
        val fake = FakeBarcodeDetector()
        // Many same-model candidates (model multiples are the realistic
        // multiple case; barcode/SKU are DB-unique): 20 rows overflow
        // the sheet, so the last row is reachable only via scroll.
        val manyItems = scanItems() + (4..21).map { n ->
            item("scan-$n", "Shared Model $n", modelNo = "SHARED-9", stockMilli = 5000L)
        }
        val viewModel = newViewModel(source = manyItems)
        setContent(
            viewModel,
            wide = true,
            barcodeDetector = fake,
            cameraAccessProvider = grantedCameraProvider(),
        )

        composeRule.onNodeWithTag("catalogScanButton").performClick()
        emitScannedCode(fake, "SHARED-9")

        waitForNode("scanCandidate-scan-2")
        composeRule.onNodeWithTag("scanCandidate-scan-3").assertExists()
        // Candidate subline (sku · model mono) is unique to the sheet;
        // the item name also appears on its catalog list row.
        composeRule.onNodeWithText("SKU-scan-3 · SHARED-9").assertIsDisplayed()
        assertEquals(
            (2..21).map { "scan-$it" },
            viewModel.uiState.value.scanCandidates.map { it.id },
        )
        assertEquals(null, viewModel.uiState.value.detailItemId)

        // Last candidate sits below the sheet fold: reachable only
        // when the candidates column scrolls (RED before the fix:
        // no scrollable ancestor, row clipped unreachable).
        composeRule.onNodeWithTag("scanCandidate-scan-21")
            .performScrollTo()
            .assertIsDisplayed()

        // Touch click (not semantics performClick): pins the real
        // tablet side-sheet touch path - the DS panel previously
        // swallowed child taps in the side-sheet form (fixed in
        // Dialogs.kt by bounding the scrim beside the panel).
        composeRule.onNodeWithTag("scanCandidate-scan-21").performTouchInput { click() }
        composeRule.waitUntil(timeoutMillis = 8_000) {
            viewModel.uiState.value.detailItemId == "scan-21"
        }
        assertTrue(viewModel.uiState.value.scanCandidates.isEmpty())
        assertTrue(
            composeRule.onAllNodesWithTag("scanCandidate-scan-21").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun scanUnknownShowsNoMatchSnackbar() {
        val fake = FakeBarcodeDetector()
        val viewModel = newViewModel(source = scanItems())
        setContent(
            viewModel,
            barcodeDetector = fake,
            cameraAccessProvider = grantedCameraProvider(),
        )

        composeRule.onNodeWithTag("catalogScanButton").performClick()
        emitScannedCode(fake, "NOPE-404")

        waitForText("No item found for code \"NOPE-404\".")
        composeRule.onNodeWithText("No item found for code \"NOPE-404\".").assertIsDisplayed()
        assertEquals(null, viewModel.uiState.value.detailItemId)
        assertTrue(viewModel.uiState.value.scanCandidates.isEmpty())
    }
}
