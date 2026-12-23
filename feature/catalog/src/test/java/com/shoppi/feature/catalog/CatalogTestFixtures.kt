package com.shoppi.feature.catalog

import androidx.paging.PagingData
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CatalogCounts
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.Clock
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.data.catalog.ItemPatch
import com.shoppi.data.catalog.ItemResult
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogItemRef
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CatalogSortKey
import com.shoppi.model.catalog.CategoryRef
import com.shoppi.model.catalog.ParsedCatalogQuery
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.catalog.parseCatalogQuery
import com.shoppi.model.catalog.scoreCatalogItem
import com.shoppi.model.preset.CategoryDefinitions
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.needsDetails
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.util.Locale

/**
 * Shared catalog fixtures/fakes for the feature JVM tests. The fake
 * pipeline mirrors CatalogRepository's documented order (candidate
 * filter -> parsed search scoring -> needs toggle -> explicit sort
 * or relevance) over in-memory entities, using the real :core:model
 * parser/scorer/predicate so VM tests exercise production semantics
 * without Room.
 */
internal const val TEST_COMPANY_ID = "company-1"

internal fun testCategory(id: String, name: String, slug: String): CategoryEntity =
    CategoryEntity(
        id = id,
        companyId = TEST_COMPANY_ID,
        name = name,
        slug = slug,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

internal val catTv = testCategory("cat-tv", "Televisions", "televisions")
internal val catAudio = testCategory("cat-audio", "Audio & Video", "audio-video")
internal val catAc = testCategory("cat-ac", "Air Conditioners", "air-conditioners")
internal val testCategories: List<CategoryEntity> = listOf(catTv, catAudio, catAc)
internal val testBrands: List<String> = listOf("LG", "Sony", "Voltas", "boAt")

internal val tvPreset = PresetDefinition(
    key = "tv",
    label = "Television",
    displayNoun = "TV",
    shopType = "electronics",
    group = "home_appliances",
    categorySlug = "televisions",
    aliases = listOf("tv"),
    keywords = emptyList(),
    fields = emptyList(),
    hasBrand = true,
    hasModelNo = true,
    modelNoRequired = false,
    defaultHsn = "8528",
    defaultGstPercent = 18,
    defaultUnit = "Nos",
    defaultIsStockTracked = true,
    keyFields = emptyList(),
)

internal val testResolver = PresetResolver(listOf(tvPreset))

internal fun testCustom(key: String, label: String, isActive: Boolean): CompanyCustomPresetEntity =
    CompanyCustomPresetEntity(
        id = "row-$key",
        companyId = TEST_COMPANY_ID,
        key = key,
        label = label,
        basePresetKey = null,
        fieldsJson = "[]",
        defaultHsn = null,
        defaultGstPercent = 18,
        defaultUnit = "Nos",
        defaultIsStockTracked = true,
        hasModelNo = true,
        categoryId = catAc.id,
        isActive = isActive,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

internal val customActive = testCustom("custom_gadget", "Gadget", isActive = true)
internal val customArchived = testCustom("custom_ac", "My AC", isActive = false)
internal val testCustoms: List<CompanyCustomPresetEntity> = listOf(customActive, customArchived)

internal fun testItem(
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
    unit: String = "Nos",
    needsReview: Boolean = false,
    status: String = "active",
): StockItemEntity = StockItemEntity(
    id = id,
    companyId = TEST_COMPANY_ID,
    sku = "SKU-$id",
    barcode = null,
    barcodeKey = null,
    name = name,
    brand = brand,
    modelNo = modelNo,
    categoryId = categoryId,
    sourceName = name,
    hsnSac = hsnSac,
    gstRateBp = 1800L,
    unit = unit,
    currentStockMilli = stockMilli,
    reorderPointMilli = reorderMilli,
    costPricePaise = costPaise,
    sellingPricePaise = sellingPaise,
    supplierId = null,
    status = status,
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

internal fun testMovement(
    id: String,
    itemId: String,
    type: String,
    deltaMilli: Long,
    createdAt: Long = 1L,
    referenceNo: String? = null,
    notes: String? = null,
): StockMovementEntity = StockMovementEntity(
    id = id,
    companyId = TEST_COMPANY_ID,
    itemId = itemId,
    movementType = type,
    quantityDeltaMilli = deltaMilli,
    referenceType = "manual",
    referenceId = null,
    referenceNo = referenceNo,
    notes = notes,
    performedBy = null,
    createdAt = createdAt,
    updatedAt = createdAt,
    rowVersion = 1L,
    deletedAt = null,
)

/** One in-stock TV, one out-of-stock needs-review unclassified speaker,
 * one low-stock archived-custom AC, one negative-stock earbuds. */
internal val testItems: List<StockItemEntity> = listOf(
    testItem(
        id = "item-1", name = "LG TV X100", brand = "LG", modelNo = "X100",
        categoryId = catTv.id, presetKey = "tv", stockMilli = 5000L,
        sellingPaise = 2199900L, costPaise = 1800000L, hsnSac = "8528",
    ),
    testItem(
        id = "item-2", name = "Sony Speaker S9", brand = "Sony",
        categoryId = catAudio.id, presetKey = null, stockMilli = 0L,
        needsReview = true,
    ),
    testItem(
        id = "item-3", name = "Voltas AC V1", brand = "Voltas", modelNo = "V1",
        categoryId = catAc.id, presetKey = "custom_ac", stockMilli = 500L,
        sellingPaise = 4599900L, hsnSac = "8415",
    ),
    testItem(
        id = "item-4", name = "boAt Earbuds Airdopes", brand = "boAt",
        categoryId = catAudio.id, presetKey = null, stockMilli = -2000L,
        sellingPaise = 149900L,
    ),
)

internal fun testCategoryRefs(categories: List<CategoryEntity>): List<CategoryRef> =
    categories.map { category ->
        CategoryRef(
            id = category.id,
            name = category.name,
            slug = category.slug,
            aliases = CategoryDefinitions.definitionForSlug(category.slug ?: "")?.aliases
                ?: emptyList(),
        )
    }

internal fun testNeeds(
    entity: StockItemEntity,
    resolver: PresetResolver = testResolver,
    customs: List<CompanyCustomPresetEntity> = testCustoms,
): Boolean {
    val attrs = PresetAttributeCodec.decodeTolerant(entity.attributesJson)
    val preset = entity.presetKey?.let { resolver.presetFor(it, customs) }
    return needsDetails(
        preset, attrs, entity.modelNo, entity.modelNoNotApplicable, entity.needsReview,
    )
}

internal data class ScoredTestItem(val entity: StockItemEntity, val score: Int, val needs: Boolean)

internal fun fakePipelineScored(
    items: List<StockItemEntity>,
    search: String,
    filters: CatalogFilters,
    sort: CatalogSort,
    categories: List<CategoryEntity> = testCategories,
    brands: List<String> = testBrands,
    resolver: PresetResolver = testResolver,
    customs: List<CompanyCustomPresetEntity> = testCustoms,
): List<ScoredTestItem> {
    val parsed: ParsedCatalogQuery = parseCatalogQuery(search, testCategoryRefs(categories), brands)
    val categoryNameById = categories.associate { it.id to it.name }
    val scored = items.mapNotNull { entity ->
        if (filters.categoryId != null && entity.categoryId != filters.categoryId) return@mapNotNull null
        if (filters.supplierId != null && entity.supplierId != filters.supplierId) return@mapNotNull null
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
            name = entity.name,
            brand = entity.brand,
            modelNo = entity.modelNo,
            sku = entity.sku,
            barcode = entity.barcode,
            categoryId = entity.categoryId,
            categoryName = categoryNameById[entity.categoryId],
            attributes = attrs,
            presetKey = entity.presetKey,
        )
        val score = scoreCatalogItem(parsed, ref, preset) ?: return@mapNotNull null
        val needs = testNeeds(entity, resolver, customs)
        if (filters.needsDetailsOnly && !needs) return@mapNotNull null
        ScoredTestItem(entity, score, needs)
    }
    val key = sort.key ?: return if (search.isNotBlank()) {
        scored.sortedByDescending { it.score }
    } else {
        scored
    }
    val comparator: Comparator<ScoredTestItem> = when (key) {
        CatalogSortKey.NAME -> compareBy { it.entity.name.lowercase(Locale.ROOT) }
        CatalogSortKey.MODEL_NO -> compareBy { (it.entity.modelNo ?: "").lowercase(Locale.ROOT) }
        CatalogSortKey.BRAND -> compareBy { (it.entity.brand ?: "").lowercase(Locale.ROOT) }
        CatalogSortKey.CURRENT_STOCK -> compareBy { it.entity.currentStockMilli }
        CatalogSortKey.SELLING_PRICE -> compareBy { it.entity.sellingPricePaise }
        CatalogSortKey.HSN_SAC -> compareBy { (it.entity.hsnSac ?: "").lowercase(Locale.ROOT) }
    }
    return if (sort.ascending) scored.sortedWith(comparator) else scored.sortedWith(comparator.reversed())
}

internal fun fakePipeline(
    items: List<StockItemEntity>,
    search: String,
    filters: CatalogFilters,
    sort: CatalogSort,
): List<StockItemEntity> =
    fakePipelineScored(items, search, filters, sort).map { it.entity }

internal fun fakeCounts(
    items: List<StockItemEntity>,
    search: String,
    filters: CatalogFilters,
    sort: CatalogSort,
): CatalogCounts {
    val base = fakePipelineScored(items, search, filters.copy(needsDetailsOnly = false), sort)
    val needs = base.count { it.needs }
    return CatalogCounts(
        visibleCount = if (filters.needsDetailsOnly) needs else base.size,
        needsDetailsCount = needs,
        totalItemCount = items.size,
    )
}

/** Recording fake seams for [CatalogViewModel]'s internal constructor. */
internal class FakeCatalogSeams(
    var items: List<StockItemEntity> = testItems,
    var role: Role? = Role.ADMIN,
    var companyId: String? = TEST_COMPANY_ID,
    var allowsCreate: (Role) -> Boolean = { role ->
        com.shoppi.data.user.RolePermissions.allows(role, Permission.CREATE_ITEM)
    },
    var allowsEdit: (Role) -> Boolean = { role ->
        com.shoppi.data.user.RolePermissions.allows(role, Permission.EDIT_ITEM)
    },
) {

    data class RecordedUpdate(
        val companyId: String,
        val role: Role,
        val itemId: String,
        val patch: ItemPatch,
        val fromFormSave: Boolean,
    )

    val updateCalls = mutableListOf<RecordedUpdate>()
    var updateHandler: (String, ItemPatch) -> ItemResult = { id, _ -> ItemResult.Success(id) }
    val archiveCalls = mutableListOf<String>()
    var archiveHandler: (String) -> ItemResult = { ItemResult.Success(it) }

    data class RecordedAdjust(
        val companyId: String,
        val role: Role,
        val itemId: String,
        val newStock: Quantity,
        val note: String?,
    )

    val adjustCalls = mutableListOf<RecordedAdjust>()
    var adjustHandler: suspend (String, Quantity, String?) -> ItemResult =
        { itemId, _, _ -> ItemResult.Success(itemId) }
    var fakeMovements: Map<String, List<StockMovementEntity>> = emptyMap()

    val pagingQueries = mutableListOf<Triple<String, CatalogFilters, CatalogSort>>()

    /** Optional CSV export snapshot override (Task 10 fix round 1). */
    var visibleSnapshotOverride: (suspend (String, String, CatalogFilters, CatalogSort) -> List<StockItemEntity>)? = null

    /** Optional counts seam override (race tests suspend inside it). */
    var countsOverride: (suspend (String, String, CatalogFilters, CatalogSort) -> CatalogCounts)? = null

    /** Optional company-load override (cold-delivery pins suspend inside it). */
    var loadCompanyIdOverride: (suspend () -> String?)? = null

    fun newViewModel(sessionManager: SessionManager): CatalogViewModel = CatalogViewModel(
        sessionManager = sessionManager,
        loadCompanyId = {
            val override = loadCompanyIdOverride
            if (override != null) override.invoke() else companyId
        },
        loadRole = { role },
        observeCategories = { flowOf(testCategories) },
        observeBrands = { flowOf(testBrands) },
        observeCustomPresets = { flowOf(testCustoms) },
        parsedQuery = { _, raw -> parseCatalogQuery(raw, testCategoryRefs(testCategories), testBrands) },
        catalogCounts = { companyId, search, filters, sort ->
            countsOverride?.invoke(companyId, search, filters, sort)
                ?: fakeCounts(items, search, filters, sort)
        },
        pagingFlow = { _, search, filters, sort ->
            pagingQueries += Triple(search, filters, sort)
            flowOf(PagingData.from(fakePipeline(items, search, filters, sort)))
        },
        presetResolver = testResolver,
        allowsCreateItem = allowsCreate,
        allowsEditItem = allowsEdit,
        updateItem = { companyId, role, itemId, patch, fromFormSave ->
            updateCalls += RecordedUpdate(companyId, role, itemId, patch, fromFormSave)
            updateHandler(itemId, patch)
        },
        archiveItem = { _, _, itemId ->
            archiveCalls += itemId
            archiveHandler(itemId)
        },
        adjustStockItem = { companyId, role, itemId, newStock, note ->
            adjustCalls += RecordedAdjust(companyId, role, itemId, newStock, note)
            adjustHandler(itemId, newStock, note)
        },
        observeItemFlow = { _, itemId ->
            flowOf(items.firstOrNull { it.id == itemId && it.status != "archived" })
        },
        observeMovementsFlow = { _, itemId ->
            val rows = fakeMovements[itemId].orEmpty()
            val closing = rows.sumOf { it.quantityDeltaMilli }
            flowOf(rows.take(25).map { com.shoppi.database.dao.MovementPreviewRow(it, closing, rows.size) })
        },
        visibleItemsSnapshot = { companyId, search, filters, sort ->
            visibleSnapshotOverride?.invoke(companyId, search, filters, sort)
                ?: fakePipeline(items, search, filters, sort)
        },
    )

    fun newSessionManager(): SessionManager =
        SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        }).apply { unlock("user-1") }
}

internal fun stockStatusLabelForTest(status: StockStatusFilter): String = when (status) {
    StockStatusFilter.ALL -> "All Status"
    StockStatusFilter.IN_STOCK -> "In Stock"
    StockStatusFilter.LOW -> "Low Stock"
    StockStatusFilter.OUT -> "Out of Stock"
}
