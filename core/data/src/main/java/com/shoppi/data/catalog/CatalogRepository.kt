package com.shoppi.data.catalog

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.shoppi.database.dao.CategoryDao
import com.shoppi.database.dao.CompanyCustomPresetDao
import com.shoppi.database.dao.StockItemDao
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogItemRef
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CatalogSortKey
import com.shoppi.model.catalog.CategoryRef
import com.shoppi.model.catalog.ParsedCatalogQuery
import com.shoppi.model.catalog.parseCatalogQuery
import com.shoppi.model.catalog.scoreCatalogItem
import com.shoppi.model.preset.CategoryDefinitions
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.needsDetails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/** Header counts (web app.catalog.tsx:419-420): visible N, needs M. */
data class CatalogCounts(
    val visibleCount: Int,
    val needsDetailsCount: Int,
    val totalItemCount: Int,
)

internal class CatalogSnapshot(
    val rows: List<StockItemEntity>,
    val counts: CatalogCounts,
    val needsIds: Set<String>,
)

/** Owned by one applied query. Failed or cancelled computations can be retried. */
class CatalogGeneration internal constructor(private val build: suspend () -> CatalogSnapshot) {
    private val mutex = Mutex()
    private var snapshot: CatalogSnapshot? = null

    private suspend fun read() = mutex.withLock {
        snapshot ?: withContext(Dispatchers.Default) { build() }.also { snapshot = it }
    }

    suspend fun counts() = read().counts
    suspend fun needsDetailsFor(itemId: String) = itemId in read().needsIds
    fun pagingSource(): PagingSource<Int, StockItemEntity> = CandidatePagingSource { read().rows }
}

/**
 * Catalog read pipeline: candidate set -> search parse/score ->
 * dropdown filters -> relevance or explicit sort, over the encrypted
 * Room database. No writes (hence no transactions/outbox here).
 *
 * Step-0 spike outcome (Plan 07 Task 6, recorded before implementing):
 * raw FTS4/FTS5 virtual tables DO work under the production SQLCipher
 * open helper on device (throwaway instrumented probe, 2/2 tests:
 * CREATE VIRTUAL TABLE ... USING fts5/fts4 + MATCH via
 * ShoppiDatabaseFactory's SupportOpenHelperFactory). Candidate-set
 * scoring was still chosen, deliberately:
 *  - a Room @Fts4/@Fts5 entity would need a schema v4 beyond this
 *    task's file list and the Plan-07 schema-v3 pin;
 *  - FTS MATCH cannot reproduce web scoring exactly: whole-token
 *    rules, decimal tokens kept intact ("1.5"), and +1 infix-substring
 *    matches ("wire" in "wireless", "less" queries) have no FTS
 *    equivalent, so a MATCH pre-filter could silently drop items the
 *    web (and the pinned tests) match;
 *  - the web itself loads all items and scores/sorts in memory
 *    (filterCatalogItems, inventory-selectors.ts:26-50). Score once per generation.
 * Semantics are therefore pinned by the same tests either way.
 *
 * Pipeline order mirrors web: archived always excluded at the DAO
 * candidate query (app.catalog.tsx:285; discontinued stays visible);
 * stock-status filter (:286-288); category/brand dropdown filters
 * (inventory-selectors.ts:32-39, brand case-insensitive exact);
 * search parse+score (catalog-search/catalog-match ports in
 * :core:model); needs-details toggle (:297-298, predicate from
 * :core:model needsDetails over the resolved preset incl. archived
 * customs). Ordering: explicit sort wins over relevance
 * (CatalogTable.tsx:120-128 comparator, nulls as ""); relevance
 * (score desc, stable) while searching without an explicit sort
 * (app.catalog.tsx tableSort); otherwise candidate name order.
 * String sort keys compare lowercased, approximating web
 * localeCompare; ties keep candidate order (stable sorts).
 */
class CatalogRepository(
    private val itemDao: StockItemDao,
    private val categoryDao: CategoryDao,
    private val customPresetDao: CompanyCustomPresetDao,
    private val presetResolver: PresetResolver,
) {

    /** Distinct non-blank live brands, sorted (web brands list). */
    fun observeBrands(companyId: String): Flow<List<String>> =
        itemDao.observeCatalogBrands(companyId).distinctUntilChanged().flowOn(Dispatchers.Default)

    /**
     * Parse [rawSearch] against the live category list and the
     * archived-included brand universe (web parse always sees the
     * full item list) without filtering (the "Matching:" chips
     * source for the UI).
     */
    suspend fun parsedQuery(companyId: String, rawSearch: String): ParsedCatalogQuery {
        val categories = categoryDao.getLiveByCompany(companyId).map { it.toCategoryRef() }
        val brands = itemDao.getCatalogBrandsIncludingArchived(companyId)
        return parseCatalogQuery(rawSearch, categories, brands)
    }

    fun observeChanges(companyId: String) = itemDao.observeCatalogChanges(companyId)

    fun generation(companyId: String, rawSearch: String, filters: CatalogFilters, sort: CatalogSort) =
        CatalogGeneration { computePipeline(companyId, rawSearch, filters, sort) }

    fun catalogPagingSource(
        companyId: String,
        rawSearch: String,
        filters: CatalogFilters,
        sort: CatalogSort,
    ): PagingSource<Int, StockItemEntity> = generation(companyId, rawSearch, filters, sort).pagingSource()

    /** Unpaged filtered+ordered snapshot (CSV export consumes this). */
    suspend fun visibleItems(
        companyId: String,
        rawSearch: String,
        filters: CatalogFilters,
        sort: CatalogSort,
    ): List<StockItemEntity> =
        computePipeline(companyId, rawSearch, filters, sort).rows

    /**
     * Header counts in one pipeline pass. Web pin
     * (app.catalog.tsx:292-298,419-420): needsCount is computed over
     * the search/status-filtered set BEFORE the needsOnly toggle, so
     * toggling "Needs details" shrinks [CatalogCounts.visibleCount]
     * but leaves [CatalogCounts.needsDetailsCount] unchanged (the
     * header also hides the needs suffix while toggled; UI concern).
     */
    suspend fun catalogCounts(
        companyId: String,
        rawSearch: String,
        filters: CatalogFilters,
        sort: CatalogSort,
    ): CatalogCounts = computePipeline(companyId, rawSearch, filters, sort, order = false).counts

    /**
     * Needs-details count over the search/filtered set (see
     * [catalogCounts] for the web pin); [CatalogFilters.needsDetailsOnly]
     * is ignored here. Defaults allow the bare
     * needsDetailsCount(companyId) whole-catalog form.
     */
    suspend fun needsDetailsCount(
        companyId: String,
        rawSearch: String = "",
        filters: CatalogFilters = CatalogFilters(),
    ): Int = catalogCounts(companyId, rawSearch, filters, CatalogSort(null, true)).needsDetailsCount

    private data class ScoredItem(
        val entity: StockItemEntity,
        val score: Int,
    )

    /** Capture the parser vocabulary and candidates together for one PO form. */
    suspend fun pickerSnapshot(companyId: String): suspend (String) -> List<StockItemEntity> {
        val candidates = itemDao.getCatalogCandidates(companyId)
        val categories = categoryDao.getLiveByCompany(companyId)
        val refs = categories.map { it.toCategoryRef() }
        val names = categories.associate { it.id to it.name }
        val brands = itemDao.getCatalogBrandsIncludingArchived(companyId)
        val customs = customPresetDao.observeLiveByCompany(companyId).first()
        val index = withContext(Dispatchers.Default) {
            candidates.map { entity ->
                val preset = entity.presetKey?.let { presetResolver.presetFor(it, customs) }
                Triple(entity, entity.searchRef(names), preset)
            }
        }
        return { query ->
            if (query.isBlank()) candidates else withContext(Dispatchers.Default) {
                val parsed = parseCatalogQuery(query, refs, brands)
                index.mapNotNull { (entity, ref, preset) ->
                    scoreCatalogItem(parsed, ref, preset)?.let { ScoredItem(entity, it) }
                }.sortedByDescending { it.score }.map { it.entity }
            }
        }
    }

    private fun StockItemEntity.searchRef(names: Map<String, String>) = CatalogItemRef(
        name = name, brand = brand, modelNo = modelNo, sku = sku, barcode = barcode,
        categoryId = categoryId, categoryName = names[categoryId],
        attributes = PresetAttributeCodec.decodeTolerant(attributesJson), presetKey = presetKey,
    )

    private suspend fun computePipeline(
        companyId: String,
        rawSearch: String,
        filters: CatalogFilters,
        sort: CatalogSort,
        order: Boolean = true,
    ): CatalogSnapshot {
        val candidates = itemDao.getCatalogCandidates(companyId)
        val categories = categoryDao.getLiveByCompany(companyId)
        val categoryRefs = categories.map { it.toCategoryRef() }
        val categoryNameById = categories.associate { it.id to it.name }
        val brands = itemDao.getCatalogBrandsIncludingArchived(companyId)
        // Live customs incl. archived (deleted_at NULL only): labels
        // and needs resolve for items on archived customs (web
        // presetFor, CatalogTable "archived included" note).
        val customs = customPresetDao.observeLiveByCompany(companyId).first()
        val parsed = parseCatalogQuery(rawSearch, categoryRefs, brands)

        var needsCount = 0
        val needsIds = mutableSetOf<String>()
        val scored = candidates.mapNotNull { entity ->
            if (filters.categoryId != null && entity.categoryId != filters.categoryId) {
                return@mapNotNull null
            }
            // Web inventory-selectors.ts: supplierId is an exact match.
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
            val ref = entity.searchRef(categoryNameById)
            val attrs = ref.attributes
            val preset = entity.presetKey?.let { presetResolver.presetFor(it, customs) }
            val score = scoreCatalogItem(parsed, ref, preset) ?: return@mapNotNull null
            val needs = needsDetails(
                preset, attrs, entity.modelNo, entity.modelNoNotApplicable, entity.needsReview,
            )
            if (needs) {
                needsCount++
                if (order) needsIds.add(entity.id)
            }
            if (filters.needsDetailsOnly && !needs) return@mapNotNull null
            ScoredItem(entity, score)
        }

        val sortKey = sort.key
        val ordered = if (!order) {
            emptyList()
        } else if (sortKey != null) {
            val comparator = entityComparator(sortKey)
            if (sort.ascending) scored.sortedWith(comparator) else scored.sortedWith(comparator.reversed())
        } else if (rawSearch.isNotBlank()) {
            // Relevance only while searching (app.catalog.tsx
            // tableSort). Stable: equal scores keep candidate order.
            scored.sortedByDescending { it.score }
        } else {
            scored
        }
        return CatalogSnapshot(ordered.map { it.entity }, CatalogCounts(scored.size, needsCount, candidates.size), needsIds)
    }

    private fun entityComparator(key: CatalogSortKey): Comparator<ScoredItem> = when (key) {
        CatalogSortKey.NAME -> compareBy { it.entity.name.lowercase(Locale.ROOT) }
        CatalogSortKey.MODEL_NO -> compareBy { (it.entity.modelNo ?: "").lowercase(Locale.ROOT) }
        CatalogSortKey.BRAND -> compareBy { (it.entity.brand ?: "").lowercase(Locale.ROOT) }
        CatalogSortKey.CURRENT_STOCK -> compareBy { it.entity.currentStockMilli }
        CatalogSortKey.SELLING_PRICE -> compareBy { it.entity.sellingPricePaise }
        CatalogSortKey.HSN_SAC -> compareBy { (it.entity.hsnSac ?: "").lowercase(Locale.ROOT) }
    }

    private fun com.shoppi.database.entity.CategoryEntity.toCategoryRef(): CategoryRef = CategoryRef(
        id = id,
        name = name,
        slug = slug,
        aliases = CategoryDefinitions.definitionForSlug(slug ?: "")?.aliases ?: emptyList(),
    )
}

/**
 * Offset keys over the shared generation. Pages own their backing arrays.
 * See [CatalogRepository.catalogPagingSource] for the contract.
 */
private class CandidatePagingSource(
    private val loadAll: suspend () -> List<StockItemEntity>,
) : PagingSource<Int, StockItemEntity>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, StockItemEntity> {
        return try {
            val all = loadAll()
            // A prepend key is the exclusive end, so a different load size cannot overlap.
            val boundary = (params.key ?: 0).coerceIn(0, all.size)
            val start: Int
            val end: Int
            if (params is LoadParams.Prepend) {
                end = boundary
                start = (end - params.loadSize).coerceAtLeast(0)
            } else {
                // A previous generation's anchor may now be beyond the last row.
                start = if (params is LoadParams.Refresh && boundary == all.size) {
                    (all.size - params.loadSize).coerceAtLeast(0)
                } else boundary
                end = start + minOf(params.loadSize, all.size - start)
            }
            LoadResult.Page(
                data = List(end - start) { all[start + it] },
                prevKey = start.takeIf { it > 0 },
                nextKey = if (end >= all.size) null else end,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, StockItemEntity>): Int? {
        val anchor = state.anchorPosition ?: return null
        val item = state.closestItemToPosition(anchor) ?: return null
        val page = state.closestPageToPosition(anchor) ?: return null
        val absolute = (page.prevKey ?: 0) + page.data.indexOf(item)
        val size = state.config.pageSize
        val pagesBefore = (state.config.initialLoadSize / size - 1).coerceAtLeast(0) / 2
        return (absolute / size - pagesBefore).coerceAtLeast(0) * size
    }
}
