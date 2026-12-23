package com.shoppi.data.catalog

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.paging.Pager
import androidx.paging.PagingSource
import androidx.paging.PagingConfig
import androidx.paging.testing.asSnapshot
import androidx.room.withTransaction
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeout
import java.lang.ref.WeakReference
import kotlinx.coroutines.delay
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.Quantity
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CatalogSortKey
import com.shoppi.model.catalog.StockStatusFilter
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
class CatalogRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var db: ShoppiDatabase
    private var idCounter = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_catalog_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_catalog_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        db = runBlocking { AppDatabaseProvider(context, keyManager, databaseName).database() }
        runBlocking { db.companyDao().insert(seedCompany(COMPANY)) }
        runBlocking {
            db.categoryDao().insert(
                CategoryEntity(id = "cat-tv", companyId = COMPANY, name = "Televisions", slug = "televisions", createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null)
            )
            db.categoryDao().insert(
                CategoryEntity(id = "cat-wash", companyId = COMPANY, name = "Washing Machines", slug = "washing-machines", createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null)
            )
        }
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

    private fun repository(): CatalogRepository = CatalogRepository(
        itemDao = db.stockItemDao(),
        categoryDao = db.categoryDao(),
        customPresetDao = db.companyCustomPresetDao(),
        presetResolver = PresetResolver(listOf(tvPreset())),
    )

    private fun tvPreset() = PresetDefinition(
        key = "television", label = "Television", displayNoun = "TV",
        shopType = "electronics", group = "home_appliances", categorySlug = "televisions",
        aliases = emptyList(), keywords = emptyList(),
        fields = listOf(
            PresetFieldDef("screen_size", "Screen size", PresetFieldType.NUMBER, unit = "inch"),
        ),
        hasBrand = true, hasModelNo = true, modelNoRequired = true,
        defaultHsn = "8517", defaultGstPercent = 18, defaultUnit = "Nos",
        defaultIsStockTracked = true, keyFields = listOf("screen_size"),
    )

    private fun item(
        name: String,
        brand: String? = null,
        modelNo: String? = null,
        categoryId: String = "cat-tv",
        status: String = "active",
        currentStockMilli: Long = 20_000L,
        reorderPointMilli: Long = 10_000L,
        isStockTracked: Boolean = true,
        sellingPricePaise: Long = 0L,
        hsnSac: String? = null,
        presetKey: String? = null,
        needsReview: Boolean = false,
        attributes: Map<String, PresetAttributeValue> = emptyMap(),
        deletedAt: Long? = null,
    ): StockItemEntity {
        val n = ++idCounter
        return StockItemEntity(
            id = "item-$n", companyId = COMPANY, sku = "SKU-$n", barcode = null, barcodeKey = null,
            name = name, brand = brand, modelNo = modelNo, categoryId = categoryId,
            sourceName = name, hsnSac = hsnSac, gstRateBp = 1800L, unit = "Nos",
            currentStockMilli = currentStockMilli, reorderPointMilli = reorderPointMilli,
            costPricePaise = 0L, sellingPricePaise = sellingPricePaise, supplierId = null,
            status = status, isStockTracked = isStockTracked,
            attributesJson = PresetAttributeCodec.encode(attributes),
            presetKey = presetKey, modelNoNotApplicable = false, needsReview = needsReview,
            tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
        )
    }

    private suspend fun insert(vararg items: StockItemEntity) {
        for (it in items) db.stockItemDao().insert(it)
    }

    private fun names(items: List<StockItemEntity>): List<String> = items.map { it.name }

    @Test fun archivedAndTombstonedExcludedDiscontinuedIncluded() = runBlocking {
        insert(
            item("Alpha Active"),
            item("Beta Discontinued", status = "discontinued"),
            item("Gamma Archived", status = "archived"),
            item("Delta Tombstone", deletedAt = 99L),
        )
        val visible = repository().visibleItems(COMPANY, "", CatalogFilters(), CatalogSort(null, true))
        assertThat(names(visible)).containsExactly("Alpha Active", "Beta Discontinued").inOrder()
        Unit
    }

    @Test fun stockStatusFiltersFollowWebDefinitions() = runBlocking {
        insert(
            item("In Item", currentStockMilli = 20_000L),
            item("Low Item", currentStockMilli = 5_000L),
            item("Out Item", currentStockMilli = 0L),
            item("Neg Item", currentStockMilli = -5_000L),
        )
        val repo = repository()
        suspend fun filtered(f: StockStatusFilter) =
            names(repo.visibleItems(COMPANY, "", CatalogFilters(stockStatus = f), CatalogSort(null, true)))
        assertThat(filtered(StockStatusFilter.ALL)).containsExactly("In Item", "Low Item", "Neg Item", "Out Item").inOrder()
        assertThat(filtered(StockStatusFilter.LOW)).containsExactly("Low Item")
        assertThat(filtered(StockStatusFilter.IN_STOCK)).containsExactly("In Item")
        assertThat(filtered(StockStatusFilter.OUT)).containsExactly("Out Item")
        Unit
    }

    @Test fun untrackedZeroStockMatchesAllButNotOut() = runBlocking {
        insert(item("Untracked Zero", currentStockMilli = 0L, isStockTracked = false))
        val repo = repository()
        suspend fun filtered(f: StockStatusFilter) =
            names(repo.visibleItems(COMPANY, "", CatalogFilters(stockStatus = f), CatalogSort(null, true)))
        assertThat(filtered(StockStatusFilter.ALL)).containsExactly("Untracked Zero")
        assertThat(filtered(StockStatusFilter.OUT)).isEmpty()
        Unit
    }

    @Test fun needsFilterUsesKeyFieldsAndReviewFlag() = runBlocking {
        insert(
            item("Needs Size", presetKey = "television", modelNo = "M1"),
            item(
                "Complete TV", presetKey = "television", modelNo = "M2",
                attributes = mapOf("screen_size" to PresetAttributeValue.Number(Quantity(43_000))),
            ),
            item("Review Flagged", needsReview = true),
            item("Plain Item"),
        )
        val repo = repository()
        val needsOnly = repo.visibleItems(
            COMPANY, "", CatalogFilters(needsDetailsOnly = true), CatalogSort(null, true),
        )
        assertThat(names(needsOnly)).containsExactly("Needs Size", "Review Flagged").inOrder()
        val counts = repo.catalogCounts(COMPANY, "", CatalogFilters(), CatalogSort(null, true))
        assertThat(counts.visibleCount).isEqualTo(4)
        assertThat(counts.needsDetailsCount).isEqualTo(2)
        val toggled = repo.catalogCounts(
            COMPANY, "", CatalogFilters(needsDetailsOnly = true), CatalogSort(null, true),
        )
        assertThat(toggled.visibleCount).isEqualTo(2)
        assertThat(toggled.needsDetailsCount).isEqualTo(2)
        assertThat(repo.needsDetailsCount(COMPANY, "", CatalogFilters())).isEqualTo(2)
        Unit
    }

    @Test fun countsAreComputedOverSearchAndStatusFilteredSet() = runBlocking {
        insert(
            item("Copper Wire", presetKey = "television", modelNo = "M1", currentStockMilli = 0L),
            item("Wire Cutter", currentStockMilli = 20_000L),
            item("Hammer", presetKey = "television", modelNo = "M2"),
        )
        val repo = repository()
        val searched = repo.catalogCounts(COMPANY, "wire", CatalogFilters(), CatalogSort(null, true))
        assertThat(searched.visibleCount).isEqualTo(2)
        assertThat(searched.needsDetailsCount).isEqualTo(1)
        val outNeeds = repo.catalogCounts(
            COMPANY, "wire",
            CatalogFilters(stockStatus = StockStatusFilter.OUT, needsDetailsOnly = true),
            CatalogSort(null, true),
        )
        assertThat(outNeeds.visibleCount).isEqualTo(1)
        assertThat(outNeeds.needsDetailsCount).isEqualTo(1)
        Unit
    }

    @Test fun searchRanksByRelevanceUnlessExplicitSort() = runBlocking {
        insert(
            item("Aardvark Wireless Speaker"),
            item("Zebra Copper Wire"),
        )
        val repo = repository()
        val relevance = repo.visibleItems(COMPANY, "wire", CatalogFilters(), CatalogSort(null, true))
        val picker = repo.pickerSnapshot(COMPANY)
        assertThat(picker("wire")).isEqualTo(relevance)
        assertThat(picker("Zebra")).isEqualTo(repo.visibleItems(COMPANY, "Zebra", CatalogFilters(), CatalogSort()))
        assertThat(names(relevance)).containsExactly("Zebra Copper Wire", "Aardvark Wireless Speaker").inOrder()
        val explicitAsc = repo.visibleItems(
            COMPANY, "wire", CatalogFilters(), CatalogSort(CatalogSortKey.NAME, ascending = true),
        )
        assertThat(names(explicitAsc)).containsExactly("Aardvark Wireless Speaker", "Zebra Copper Wire").inOrder()
        val explicitDesc = repo.visibleItems(
            COMPANY, "wire", CatalogFilters(), CatalogSort(CatalogSortKey.NAME, ascending = false),
        )
        assertThat(names(explicitDesc)).containsExactly("Zebra Copper Wire", "Aardvark Wireless Speaker").inOrder()
        Unit
    }

    @Test fun structuredSearchFiltersBySizeAndCategory() = runBlocking {
        insert(
            // Web size scoring reads the size_in_inches attribute key
            // (the production television preset field, catalog-match.ts).
            item(
                "Alpha TV", brand = "LG",
                attributes = mapOf("size_in_inches" to PresetAttributeValue.Number(Quantity(43_000))),
            ),
            item(
                "Beta TV", brand = "LG",
                attributes = mapOf("size_in_inches" to PresetAttributeValue.Number(Quantity(55_000))),
            ),
            item(
                "Gamma Washer", brand = "LG", categoryId = "cat-wash",
                attributes = mapOf("size_in_inches" to PresetAttributeValue.Number(Quantity(43_000))),
            ),
        )
        val repo = repository()
        val visible = repo.visibleItems(COMPANY, "lg 43 inch tv", CatalogFilters(), CatalogSort(null, true))
        assertThat(names(visible)).containsExactly("Alpha TV")
        val parsed = repo.parsedQuery(COMPANY, "lg 43 inch tv")
        assertThat(parsed.categoryId).isEqualTo("cat-tv")
        assertThat(parsed.brand).isEqualTo("LG")
        assertThat(parsed.sizeInches).isEqualTo(43)
        assertThat(parsed.labels).containsExactly("Televisions", "LG", "43 inch").inOrder()
        Unit
    }

    @Test fun customPresetLabelIsSearchable() = runBlocking {
        db.companyCustomPresetDao().insert(
            CompanyCustomPresetEntity(
                id = "custom-1", companyId = COMPANY, key = "custom_tv", label = "My TV",
                basePresetKey = null, fieldsJson = "[]", defaultHsn = null,
                defaultGstPercent = 18, defaultUnit = "Nos", defaultIsStockTracked = true,
                hasModelNo = true, categoryId = "cat-tv", isActive = true,
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            )
        )
        insert(
            item("Plain Box", presetKey = "custom_tv"),
            item("Other Box"),
        )
        val visible = repository().visibleItems(COMPANY, "my", CatalogFilters(), CatalogSort(null, true))
        assertThat(names(visible)).containsExactly("Plain Box")
        Unit
    }

    @Test fun categoryAndBrandFilters() = runBlocking {
        insert(
            item("Lg Tv", brand = "LG"),
            item("Samsung Tv", brand = "Samsung"),
            item("Lg Washer", brand = "LG", categoryId = "cat-wash"),
        )
        val repo = repository()
        assertThat(
            names(repo.visibleItems(COMPANY, "", CatalogFilters(categoryId = "cat-tv"), CatalogSort(null, true))),
        ).containsExactly("Lg Tv", "Samsung Tv").inOrder()
        assertThat(
            names(repo.visibleItems(COMPANY, "", CatalogFilters(brand = "lg"), CatalogSort(null, true))),
        ).containsExactly("Lg Tv", "Lg Washer").inOrder()
        Unit
    }

    @Test fun explicitSortKeysOrderNumericallyAndLexically() = runBlocking {
        insert(
            item("Bravo", modelNo = "M2", brand = "Samsung", currentStockMilli = 30_000L, sellingPricePaise = 300L, hsnSac = "8528"),
            item("Alpha", modelNo = "M10", brand = "LG", currentStockMilli = 10_000L, sellingPricePaise = 900L, hsnSac = "8517"),
            item("Charlie", modelNo = null, brand = null, currentStockMilli = 20_000L, sellingPricePaise = 100L, hsnSac = null),
        )
        val repo = repository()
        suspend fun sorted(k: CatalogSortKey, asc: Boolean) =
            names(repo.visibleItems(COMPANY, "", CatalogFilters(), CatalogSort(k, asc)))
        assertThat(sorted(CatalogSortKey.CURRENT_STOCK, true)).containsExactly("Alpha", "Charlie", "Bravo").inOrder()
        assertThat(sorted(CatalogSortKey.SELLING_PRICE, false)).containsExactly("Alpha", "Bravo", "Charlie").inOrder()
        assertThat(sorted(CatalogSortKey.MODEL_NO, true)).containsExactly("Charlie", "Alpha", "Bravo").inOrder()
        assertThat(sorted(CatalogSortKey.BRAND, true)).containsExactly("Charlie", "Alpha", "Bravo").inOrder()
        assertThat(sorted(CatalogSortKey.HSN_SAC, true)).containsExactly("Charlie", "Alpha", "Bravo").inOrder()
        Unit
    }

    @Test fun roomSignalsItemBrandCategoryAndPresetWritesEvenWhenCountsStayEqual() = runBlocking {
        val row = item("Widget", brand = "Initial")
        insert(row)
        val changes = repository().observeChanges(COMPANY).produceIn(this)
        try {
            withTimeout(15_000) {
                changes.receive()
                db.stockItemDao().update(row.copy(currentStockMilli = 0))
                changes.receive()
                db.stockItemDao().update(row.copy(brand = "Replacement"))
                changes.receive()
                val category = checkNotNull(db.categoryDao().getById("cat-tv"))
                db.categoryDao().update(category.copy(name = "Displays"))
                changes.receive()
                db.companyCustomPresetDao().insert(
                    CompanyCustomPresetEntity(
                        id = "custom-1", companyId = COMPANY, key = "custom_tv", label = "Display",
                        basePresetKey = null, fieldsJson = "[]", defaultHsn = null,
                        defaultGstPercent = 18, defaultUnit = "Nos", defaultIsStockTracked = true,
                        hasModelNo = true, categoryId = "cat-tv", isActive = true,
                        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
                    ),
                )
                changes.receive()
            }
        } finally {
            changes.cancel()
        }
        Unit
    }

    @Test fun retainedPagesReleaseUnpagedRowsAfterGenerationEnds() {
        val (pages, unpaged) = runBlocking {
            val rows = List(420) { item("Widget ${1000 + it}") }
            db.withTransaction { insert(*rows.toTypedArray()) }
            val source = repository().generation(COMPANY, "", CatalogFilters(), CatalogSort(null, true)).pagingSource()
            suspend fun pageAt(offset: Int) = (source.load(
                PagingSource.LoadParams.Append(offset, 20, false),
            ) as PagingSource.LoadResult.Page).data
            val pages = List(20) { pageAt(it * 20) }
            pages to WeakReference(pageAt(400).last())
        }
        // The coroutine and source have returned. Keep the first 400 rows
        // strongly reachable while checking whether they pin the other 20.
        runBlocking {
            withTimeout(10_000) {
                while (unpaged.get() != null) {
                    Runtime.getRuntime().gc()
                    delay(100)
                }
            }
        }
        assertThat(pages.flatten().map { it.id }.distinct()).hasSize(400)
    }

    @Test fun twentyAppendsReuseRowsFromOneCandidateRead() = runBlocking {
        val rows = List(420) { item("Widget ${1000 + it}") }
        db.withTransaction { insert(*rows.toTypedArray()) }
        val generation = repository().generation(COMPANY, "", CatalogFilters(), CatalogSort(null, true))
        val source = generation.pagingSource()
        val reference = generation.pagingSource().load(
            PagingSource.LoadParams.Refresh(null, 420, false),
        ) as PagingSource.LoadResult.Page
        var params: PagingSource.LoadParams<Int> = PagingSource.LoadParams.Refresh(null, 20, false)
        repeat(21) { index ->
            val page = source.load(params) as PagingSource.LoadResult.Page
            assertThat(page.data).hasSize(20)
            assertThat(page.data).isInstanceOf(ArrayList::class.java)
            page.data.forEachIndexed { offset, entity ->
                val position = index * 20 + offset
                assertThat(entity.id).isEqualTo(rows[position].id)
                assertThat(entity).isSameInstanceAs(reference.data[position])
            }
            if (index < 20) params = PagingSource.LoadParams.Append(page.nextKey!!, 20, false)
        }
    }

    @Test fun countsAndAppendShareOneOrderedSnapshotUntilReplacement() = runBlocking {
        val rows = List(41) { item("Widget ${100 + it}") }
        insert(*rows.toTypedArray())
        val repo = repository()
        fun generation() = repo.generation(COMPANY, "", CatalogFilters(), CatalogSort(null, true))
        val current = generation()
        assertThat(current.counts().visibleCount).isEqualTo(41)
        val source = current.pagingSource()
        val first = source.load(PagingSource.LoadParams.Refresh(null, 20, false)) as PagingSource.LoadResult.Page
        val dao = db.stockItemDao()
        val target = rows[20]
        assertThat(dao.observeLiveItem("other", target.id).first()).isNull()
        assertThat(dao.observeLiveItem(COMPANY, target.id).first()).isEqualTo(target)
        dao.update(target.copy(status = "archived"))
        assertThat(dao.observeLiveItem(COMPANY, target.id).first()).isNull()
        val next = source.load(PagingSource.LoadParams.Append(first.nextKey!!, 20, false)) as PagingSource.LoadResult.Page
        assertThat((first.data + next.data).map { it.id }).containsExactlyElementsIn(rows.take(40).map { it.id }).inOrder()
        assertThat(next.data).isInstanceOf(ArrayList::class.java)
        assertThat(generation().counts().visibleCount).isEqualTo(40)
        dao.update(target.copy(deletedAt = 99L))
        assertThat(dao.observeLiveItem(COMPANY, target.id).first()).isNull()
        val miss = repo.generation(COMPANY, "zzznomatch", CatalogFilters(), CatalogSort(null, true))
        assertThat(miss.counts().totalItemCount).isEqualTo(40)
        assertThat(miss.counts().visibleCount).isEqualTo(0)
        Unit
    }

    @Test fun pagingSnapshotEqualsVisibleItemsWithoutGapsOrOverlap() = runBlocking {
        val inserted = (1..25).map { n -> item("Item %02d".format(n)) }
        insert(*inserted.toTypedArray())
        val repo = repository()
        val visible = repo.visibleItems(COMPANY, "", CatalogFilters(), CatalogSort(null, true))
        assertThat(visible).hasSize(25)
        val paged = Pager(PagingConfig(pageSize = 10)) {
            repo.catalogPagingSource(COMPANY, "", CatalogFilters(), CatalogSort(null, true))
        }.flow.asSnapshot()
        assertThat(paged.map { it.id }).containsExactlyElementsIn(visible.map { it.id }).inOrder()
        assertThat(paged.map { it.id }.distinct()).hasSize(25)
        Unit
    }

    @Test fun pagingPartitionsEachFilteredSetAcrossFilterChange() = runBlocking {
        insert(
            item("A One", currentStockMilli = 20_000L),
            item("A Two", currentStockMilli = 20_000L),
            item("B One", currentStockMilli = 0L),
            item("B Two", currentStockMilli = 0L),
            item("B Three", currentStockMilli = 0L),
        )
        val repo = repository()
        suspend fun snapshot(f: StockStatusFilter): List<String> =
            Pager(PagingConfig(pageSize = 2)) {
                repo.catalogPagingSource(COMPANY, "", CatalogFilters(stockStatus = f), CatalogSort(null, true))
            }.flow.asSnapshot().map { it.name }
        assertThat(snapshot(StockStatusFilter.IN_STOCK)).containsExactly("A One", "A Two").inOrder()
        assertThat(snapshot(StockStatusFilter.OUT)).containsExactly("B One", "B Three", "B Two").inOrder()
        assertThat(snapshot(StockStatusFilter.ALL))
            .containsExactlyElementsIn(
                repo.visibleItems(COMPANY, "", CatalogFilters(), CatalogSort(null, true)).map { it.name },
            ).inOrder()
        Unit
    }

    @Test fun observeBrandsDistinctSortedExcludesBlankArchivedTombstoned() = runBlocking {
        insert(
            item("One", brand = "LG"),
            item("Two", brand = "Samsung"),
            item("Three", brand = "LG"),
            item("Four", brand = null),
            item("Five", brand = "  "),
            item("Six", brand = "ArchivedBrand", status = "archived"),
            item("Seven", brand = "GhostBrand", deletedAt = 7L),
        )
        val brands = repository().observeBrands(COMPANY).first()
        assertThat(brands).containsExactly("LG", "Samsung").inOrder()
        Unit
    }

    @Test fun archivedOnlyBrandStillParsesAsBrandFacet() = runBlocking {
        insert(
            item("Old Sony Television", brand = "Sony", status = "archived"),
            item("Generic Sony Speaker", brand = "Generic"),
        )
        val repo = repository()
        // Web parse sees the full archived-included item list
        // (inventory-selectors.ts:26-54 parseCatalogQuery(search,
        // categories, items); app.catalog.tsx:261-264 labels from
        // unfilteredItems): "Sony" extracts as the brand facet, so the
        // live Generic item fails brandMatches and nothing returns —
        // it must not fall through to free-token scoring.
        val parsed = repo.parsedQuery(COMPANY, "sony")
        assertThat(parsed.brand).isEqualTo("Sony")
        assertThat(parsed.labels).containsExactly("Sony")
        assertThat(parsed.tokens).isEmpty()
        val visible = repo.visibleItems(COMPANY, "sony", CatalogFilters(), CatalogSort(null, true))
        assertThat(visible).isEmpty()
        // The brand dropdown list stays live-only (brief): the
        // archived-only brand is absent there.
        assertThat(repo.observeBrands(COMPANY).first()).containsExactly("Generic")
        Unit
    }

    private fun seedCompany(id: String, deletedAt: Long? = null): CompanyEntity = CompanyEntity(
        id = id, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = deletedAt,
    )

    private companion object {
        const val COMPANY = "seed-company"
    }
}
