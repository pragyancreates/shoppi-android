package com.shoppi.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.IterableSubject
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CategoryRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_category_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_category_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        db = runBlocking { dbProvider.database() }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        try {
            runBlocking { keyManager.clearForTests() }
        } catch (_: Exception) {
        }
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) {
            dataStoreFile.delete()
        }
    }

    @Test
    fun createHappyPathTrimsInsertsAndEnqueuesOneUpsertOutboxRow() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()

        val result = repository.createCategory(SEED_ID, "  Grocery & Staples  ")

        assertThat(result).isInstanceOf(CategoryResult.Success::class.java)
        val categoryId = (result as CategoryResult.Success).categoryId
        val stored = db.categoryDao().getById(categoryId)
        assertThat(stored).isNotNull()
        assertThat(stored!!.companyId).isEqualTo(SEED_ID)
        assertThat(stored.name).isEqualTo("Grocery & Staples")
        assertThat(stored.createdAt).isEqualTo(NOW)
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(stored.rowVersion).isEqualTo(1L)
        assertThat(stored.slug).isEqualTo("grocery-and-staples")
        assertThat(stored.deletedAt).isNull()

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        val row = pending.single()
        assertThat(row.entityType).isEqualTo("category")
        assertThat(row.entityId).isEqualTo(categoryId)
        assertThat(row.opType).isEqualTo("UPSERT")
        assertThat(row.baseRowVersion).isNull()
        assertThat(row.createdAt).isEqualTo(NOW)

        val payload = JSONObject(row.payloadJson)
        assertThat(payload.getString("id")).isEqualTo(categoryId)
        assertThat(payload.getString("companyId")).isEqualTo(SEED_ID)
        assertThat(payload.getString("name")).isEqualTo("Grocery & Staples")
        assertThat(payload.optLong("createdAt")).isEqualTo(NOW)
        assertThat(payload.optLong("updatedAt")).isEqualTo(NOW)
        assertThat(payload.optLong("rowVersion")).isEqualTo(1L)
        assertThat(payload.getString("slug")).isEqualTo("grocery-and-staples")
        assertThat(payload.isNull("deletedAt")).isTrue()

        val withCounts = repository.observeCategoriesWithCounts(SEED_ID).first()
        assertThat(withCounts).hasSize(1)
        assertThat(withCounts.single().category).isEqualTo(stored)
        assertThat(withCounts.single().itemCount).isEqualTo(0)
    }

    @Test
    fun createBlankNameRejectedWithWebMessageAndNothingWritten() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()

        val result = repository.createCategory(SEED_ID, "   ")

        assertThat(result).isInstanceOf(CategoryResult.Failure::class.java)
        val failure = result as CategoryResult.Failure
        assertThat(failure.reason).isEqualTo(CategoryFailure.VALIDATION)
        assertThat(failure.message).isEqualTo("Name is required")
        assertThat(countRows("categories")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun createDuplicateNameCaseInsensitiveRejectedWithWebMessage() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery"))
        val repository = repository()

        val result = repository.createCategory(SEED_ID, "  grocery  ")

        assertThat(result).isInstanceOf(CategoryResult.Failure::class.java)
        val failure = result as CategoryResult.Failure
        assertThat(failure.reason).isEqualTo(CategoryFailure.DUPLICATE_NAME)
        assertThat(failure.message).isEqualTo("Category already exists")
        assertThat(countRows("categories")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun createSameNameInDifferentCompanyAllowed() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery"))
        val repository = repository()

        val result = repository.createCategory(OTHER_COMPANY_ID, "Grocery")

        assertThat(result).isInstanceOf(CategoryResult.Success::class.java)
        assertThat(repository.observeCategories(OTHER_COMPANY_ID).first()).hasSize(1)
    }

    @Test
    fun createForMissingCompanyFailsNotFoundWithoutWrites() = runBlocking {
        val repository = repository()

        val result = repository.createCategory("no-such-company", "Grocery")

        assertThat(result).isInstanceOf(CategoryResult.Failure::class.java)
        val failure = result as CategoryResult.Failure
        assertThat(failure.reason).isEqualTo(CategoryFailure.NOT_FOUND)
        assertThat(failure.message).isEqualTo("Company not found.")
        assertThat(countRows("categories")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun renameHappyPathTrimsBumpsVersionAndEnqueuesUpsert() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Old Name", slug = "old-name"))
        val repository = repository()

        val result = repository.renameCategory(SEED_ID, "cat-1", "  New Name  ")

        assertThat(result).isInstanceOf(CategoryResult.Success::class.java)
        val stored = db.categoryDao().getById("cat-1")
        assertThat(stored!!.name).isEqualTo("New Name")
        assertThat(stored.createdAt).isEqualTo(1L)
        assertThat(stored.updatedAt).isEqualTo(NOW)
        assertThat(stored.rowVersion).isEqualTo(2L)
        assertThat(stored.slug).isEqualTo("old-name")
        assertThat(stored.deletedAt).isNull()

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(1)
        val row = pending.single()
        assertThat(row.entityType).isEqualTo("category")
        assertThat(row.entityId).isEqualTo("cat-1")
        assertThat(row.opType).isEqualTo("UPSERT")
        assertThat(row.baseRowVersion).isEqualTo(1L)
        val payload = JSONObject(row.payloadJson)
        assertThat(payload.getString("name")).isEqualTo("New Name")
        assertThat(payload.optLong("rowVersion")).isEqualTo(2L)
    }

    @Test
    fun renameToOwnNameDifferentCaseAllowedPerWebExcludeRule() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery"))
        val repository = repository()

        val result = repository.renameCategory(SEED_ID, "cat-1", "GROCERY")

        assertThat(result).isInstanceOf(CategoryResult.Success::class.java)
        assertThat(db.categoryDao().getById("cat-1")!!.name).isEqualTo("GROCERY")
    }

    @Test
    fun renameBlankAndDuplicateRejectedAndLeaveRowUntouched() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery"))
        db.categoryDao().insert(category(id = "cat-2", companyId = SEED_ID, name = "Pharmacy"))
        val repository = repository()

        val blank = repository.renameCategory(SEED_ID, "cat-1", "  ")
        assertThat(blank).isInstanceOf(CategoryResult.Failure::class.java)
        assertThat((blank as CategoryResult.Failure).message).isEqualTo("Name is required")

        val duplicate = repository.renameCategory(SEED_ID, "cat-1", "pharmacy")
        assertThat(duplicate).isInstanceOf(CategoryResult.Failure::class.java)
        val dupFailure = duplicate as CategoryResult.Failure
        assertThat(dupFailure.reason).isEqualTo(CategoryFailure.DUPLICATE_NAME)
        assertThat(dupFailure.message).isEqualTo("Category already exists")

        val stored = db.categoryDao().getById("cat-1")
        assertThat(stored!!.name).isEqualTo("Grocery")
        assertThat(stored.rowVersion).isEqualTo(1L)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun renameMissingDeletedOrOtherCompanyCategoryFailsNotFound() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.categoryDao().insert(
            category(id = "cat-deleted", companyId = SEED_ID, name = "Gone", deletedAt = 5L),
        )
        db.categoryDao().insert(category(id = "cat-other", companyId = OTHER_COMPANY_ID, name = "Other"))
        val repository = repository()

        for (id in listOf("no-such", "cat-deleted", "cat-other")) {
            val result = repository.renameCategory(SEED_ID, id, "Fresh")
            assertThat(result).isInstanceOf(CategoryResult.Failure::class.java)
            assertThat((result as CategoryResult.Failure).reason)
                .isEqualTo(CategoryFailure.NOT_FOUND)
            assertThat(result.message).isEqualTo("Category not found.")
        }
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun deleteSoftDeletesTombstoneExcludedFromReadsAndEnqueuesDelete() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery"))
        val repository = repository()

        val result = repository.deleteCategory(SEED_ID, "cat-1")

        assertThat(result).isInstanceOf(CategoryResult.Success::class.java)
        assertThat(db.categoryDao().getById("cat-1")).isNull()
        // Grocery tombstone excluded; seeded Uncategorized remains live.
        assertThat(repository.observeCategories(SEED_ID).first().map { it.name })
            .containsExactly("Uncategorized").inOrder()
        // Tombstone row retained + seeded Uncategorized row.
        assertThat(countRows("categories")).isEqualTo(2)
        db.query("SELECT deleted_at, updated_at, row_version, name FROM categories WHERE id = 'cat-1'", null)
            .use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getLong(0)).isEqualTo(NOW)
                assertThat(cursor.getLong(1)).isEqualTo(NOW)
                assertThat(cursor.getLong(2)).isEqualTo(2L)
                assertThat(cursor.getString(3)).isEqualTo("Grocery")
            }

        val pending = db.syncOutboxDao().pending(limit = 10)
        // M8: delete seeds Uncategorized in the same tx (UPSERT) before the
        // category DELETE, so two rows are pending when it was absent.
        assertThat(pending).hasSize(2)
        val fallbackRow = pending.first { it.entityId != "cat-1" }
        assertThat(fallbackRow.entityType).isEqualTo("category")
        assertThat(fallbackRow.opType).isEqualTo("UPSERT")
        assertThat(fallbackRow.baseRowVersion).isNull()
        val fallback = db.categoryDao().getLiveBySlug(SEED_ID, "uncategorized")
        assertThat(fallback?.id).isEqualTo(fallbackRow.entityId)
        val row = pending.single { it.entityId == "cat-1" }
        assertThat(row.entityType).isEqualTo("category")
        assertThat(row.opType).isEqualTo("DELETE")
        assertThat(row.baseRowVersion).isEqualTo(1L)
        val payload = JSONObject(row.payloadJson)
        assertThat(payload.getString("name")).isEqualTo("Grocery")
        assertThat(payload.optLong("deletedAt")).isEqualTo(NOW)
        assertThat(payload.optLong("rowVersion")).isEqualTo(2L)

        val second = repository.deleteCategory(SEED_ID, "cat-1")
        assertThat(second).isInstanceOf(CategoryResult.Failure::class.java)
        assertThat((second as CategoryResult.Failure).reason).isEqualTo(CategoryFailure.NOT_FOUND)
        assertThat(db.syncOutboxDao().pending(limit = 10)).hasSize(2)
    }

    @Test
    fun deleteMissingOrOtherCompanyCategoryFailsNotFoundWithoutOutbox() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.categoryDao().insert(category(id = "cat-other", companyId = OTHER_COMPANY_ID, name = "Other"))
        val repository = repository()

        for (id in listOf("no-such", "cat-other")) {
            val result = repository.deleteCategory(SEED_ID, id)
            assertThat(result).isInstanceOf(CategoryResult.Failure::class.java)
            assertThat((result as CategoryResult.Failure).reason)
                .isEqualTo(CategoryFailure.NOT_FOUND)
        }
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(db.categoryDao().getById("cat-other")).isNotNull()
    }

    @Test
    fun nameCanBeRecreatedAfterTombstonePerWebHardDeleteSemantics() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()
        val created = repository.createCategory(SEED_ID, "Grocery") as CategoryResult.Success
        val deleted = repository.deleteCategory(SEED_ID, created.categoryId)
        assertThat(deleted).isInstanceOf(CategoryResult.Success::class.java)

        val recreated = repository.createCategory(SEED_ID, "grocery")

        assertThat(recreated).isInstanceOf(CategoryResult.Success::class.java)
        val live = repository.observeCategories(SEED_ID).first()
        // M8 delete seeds Uncategorized in the same tx, so it stays live here.
        assertThat(live.map { it.name }).containsExactly("grocery", "Uncategorized").inOrder()
        assertThat(countRows("categories")).isEqualTo(3)
    }

    @Test
    fun observeOrdersByNameCaseInsensitivelyExcludesTombstonesAndOtherCompanies() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.categoryDao().insert(category(id = "cat-b", companyId = SEED_ID, name = "banana"))
        db.categoryDao().insert(category(id = "cat-a", companyId = SEED_ID, name = "Apple"))
        db.categoryDao().insert(category(id = "cat-c", companyId = SEED_ID, name = "cherry"))
        db.categoryDao().insert(
            category(id = "cat-gone", companyId = SEED_ID, name = "aardvark", deletedAt = 5L),
        )
        db.categoryDao().insert(category(id = "cat-other", companyId = OTHER_COMPANY_ID, name = "avocado"))
        val repository = repository()

        val observed = repository.observeCategories(SEED_ID).first()
        assertThat(observed.map { it.name })
            .containsExactly("Apple", "banana", "cherry")
            .inOrder()
        val withCounts = repository.observeCategoriesWithCounts(SEED_ID).first()
        assertThat(withCounts.map { it.itemCount }).containsExactly(0, 0, 0).inOrder()
    }


    @Test
    fun createSetsSlugFromNameAndRenameLeavesItUnchanged() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        val repository = repository()
        val created = repository.createCategory(SEED_ID, "TV & Audio") as CategoryResult.Success
        assertThat(db.categoryDao().getById(created.categoryId)?.slug).isEqualTo("tv-and-audio")

        val renamed = repository.renameCategory(SEED_ID, created.categoryId, "Televisions & More")
        assertThat(renamed).isInstanceOf(CategoryResult.Success::class.java)
        val stored = db.categoryDao().getById(created.categoryId)
        assertThat(stored?.name).isEqualTo("Televisions & More")
        assertThat(stored?.slug).isEqualTo("tv-and-audio")
    }

    @Test
    fun countsAreRealAfterItemInsertsTombstonesExcludedArchivedIncludedPerWebPin() = runBlocking {
        // Web pin: CategoryManager.tsx:41-42 counts items from useItems();
        // useCompanyItems.ts:57-66 fetches every company item with no status
        // filter, so archived rows count (tombstones do not exist on web;
        // Android deleted_at IS NULL is the live equivalent).
        db.companyDao().insert(seedCompany(SEED_ID))
        db.companyDao().insert(seedCompany(OTHER_COMPANY_ID))
        db.categoryDao().insert(category(id = "cat-a", companyId = SEED_ID, name = "Alpha", slug = "alpha"))
        db.categoryDao().insert(category(id = "cat-b", companyId = SEED_ID, name = "Beta", slug = "beta"))
        db.stockItemDao().insert(stockItem(id = "item-1", companyId = SEED_ID, categoryId = "cat-a", sku = "SKU-1"))
        db.stockItemDao().insert(stockItem(id = "item-2", companyId = SEED_ID, categoryId = "cat-a", sku = "SKU-2"))
        db.stockItemDao().insert(
            stockItem(id = "item-3", companyId = SEED_ID, categoryId = "cat-a", sku = "SKU-3", status = "archived"),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-4", companyId = SEED_ID, categoryId = "cat-a", sku = "SKU-4", deletedAt = 5L),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-5", companyId = SEED_ID, categoryId = "cat-b", sku = "SKU-5", status = "discontinued"),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-6", companyId = OTHER_COMPANY_ID, categoryId = "cat-a", sku = "SKU-6"),
        )
        val repository = repository()

        val withCounts = repository.observeCategoriesWithCounts(SEED_ID).first()

        assertThat(withCounts.map { it.category.id to it.itemCount })
            .containsExactly("cat-a" to 3, "cat-b" to 1).inOrder()
    }

    @Test
    fun deleteUncategorizedIsProtectedWithWebMessageAndNoWrites() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(
            category(id = "cat-unc", companyId = SEED_ID, name = "Uncategorized", slug = "uncategorized"),
        )
        val repository = repository()

        val result = repository.deleteCategory(SEED_ID, "cat-unc")

        assertThat(result).isInstanceOf(CategoryResult.Failure::class.java)
        val failure = result as CategoryResult.Failure
        assertThat(failure.reason).isEqualTo(CategoryFailure.PROTECTED)
        assertThat(failure.message).isEqualTo("The Uncategorized category cannot be deleted.")
        assertThat(db.categoryDao().getById("cat-unc")).isNotNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    @Test
    fun deleteReassignsLiveAndArchivedItemsAutoSeedsUncategorizedAndTombstones() = runBlocking {
        // Web useDeleteCategory (useInventoryMutations.ts:368-372) updates every
        // item in the category with no status filter: archived rows move too.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery"))
        db.stockItemDao().insert(stockItem(id = "item-active", companyId = SEED_ID, categoryId = "cat-1", sku = "SKU-A"))
        db.stockItemDao().insert(
            stockItem(id = "item-archived", companyId = SEED_ID, categoryId = "cat-1", sku = "SKU-B", status = "archived"),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-gone", companyId = SEED_ID, categoryId = "cat-1", sku = "SKU-C", deletedAt = 5L),
        )
        val repository = repository()

        val result = repository.deleteCategory(SEED_ID, "cat-1")

        assertThat(result).isInstanceOf(CategoryResult.Success::class.java)
        val fallback = db.categoryDao().getLiveBySlug(SEED_ID, "uncategorized")
        assertThat(fallback).isNotNull()
        val active = db.stockItemDao().getById("item-active")
        assertThat(active?.categoryId).isEqualTo(fallback?.id)
        assertThat(active?.rowVersion).isEqualTo(2L)
        assertThat(active?.updatedAt).isEqualTo(NOW)
        val archived = db.stockItemDao().getById("item-archived")
        assertThat(archived?.categoryId).isEqualTo(fallback?.id)
        assertThat(archived?.rowVersion).isEqualTo(2L)
        assertThat(db.categoryDao().getById("cat-1")).isNull()
        assertThat(repository.observeCategories(SEED_ID).first().map { it.slug })
            .containsExactly("uncategorized")

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending.filter { it.entityType == "stock_item" && it.opType == "UPSERT" })
            .hasSize(2)
        assertThat(pending.filter { it.entityType == "stock_item" }.map { it.baseRowVersion })
            .containsExactly(1L, 1L)
        assertThat(pending.filter { it.entityType == "category" && it.opType == "DELETE" })
            .hasSize(1)
        assertThat(pending.filter { it.entityType == "category" && it.opType == "UPSERT" })
            .hasSize(1)
        assertThat(pending).hasSize(4)
    }

    @Test
    fun deleteReusesExistingUncategorizedWithoutSeedingOutbox() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(
            category(id = "cat-unc", companyId = SEED_ID, name = "Uncategorized", slug = "uncategorized"),
        )
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery"))
        db.stockItemDao().insert(stockItem(id = "item-1", companyId = SEED_ID, categoryId = "cat-1", sku = "SKU-1"))
        val repository = repository()

        val result = repository.deleteCategory(SEED_ID, "cat-1")

        assertThat(result).isInstanceOf(CategoryResult.Success::class.java)
        assertThat(db.stockItemDao().getById("item-1")?.categoryId).isEqualTo("cat-unc")
        val pending = db.syncOutboxDao().pending(limit = 10)
        // pending() orders by (created_at, op_id); same-timestamp order is
        // not insertion order, so compare contents unordered.
        assertThat(pending.map { it.entityType to it.opType }).containsExactly(
            "stock_item" to "UPSERT", "category" to "DELETE",
        )
        assertThat(pending).hasSize(2)
    }

    // ---------- C11: category delete reassigns linked custom presets ----------

    @Test
    fun deleteCategoryReassignsLinkedCustomPresetsAndWritesOutbox() = runBlocking {
        // Web useDeleteCategory reassigns stock_items then hard-deletes the
        // category; company_custom_presets.category_id is `on delete set null`
        // (mig 00038:95). Android's categoryId is NOT NULL, so the null is
        // mirrored as a same-transaction reassign to Uncategorized instead.
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery"))
        db.categoryDao().insert(category(id = "cat-other", companyId = SEED_ID, name = "Other", slug = "other"))
        db.companyCustomPresetDao().insert(customPreset(id = "cp-live", key = "custom_live_aaa111", categoryId = "cat-1"))
        db.companyCustomPresetDao().insert(
            customPreset(id = "cp-archived", key = "custom_arch_bbb222", categoryId = "cat-1", isActive = false),
        )
        db.companyCustomPresetDao().insert(
            customPreset(id = "cp-gone", key = "custom_gone_ccc333", categoryId = "cat-1", deletedAt = 5L),
        )
        db.companyCustomPresetDao().insert(customPreset(id = "cp-other", key = "custom_other_ddd444", categoryId = "cat-other"))
        val repository = repository()

        val result = repository.deleteCategory(SEED_ID, "cat-1")

        assertThat(result).isInstanceOf(CategoryResult.Success::class.java)
        val fallback = db.categoryDao().getLiveBySlug(SEED_ID, "uncategorized")
        assertThat(fallback).isNotNull()
        val live = db.companyCustomPresetDao().getById("cp-live")
        assertThat(live?.categoryId).isEqualTo(fallback!!.id)
        assertThat(live?.rowVersion).isEqualTo(2L)
        assertThat(live?.updatedAt).isEqualTo(NOW)
        // Archived-but-live customs keep resolving for existing items, so
        // they move too; tombstoned and other-category rows are untouched.
        assertThat(db.companyCustomPresetDao().getById("cp-archived")?.categoryId).isEqualTo(fallback.id)
        assertThat(db.companyCustomPresetDao().getById("cp-other")?.categoryId).isEqualTo("cat-other")
        db.query(
            "SELECT category_id, row_version FROM company_custom_presets WHERE id = 'cp-gone'",
            null,
        ).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getString(0)).isEqualTo("cat-1")
            assertThat(cursor.getLong(1)).isEqualTo(1L)
        }
        assertThat(db.companyCustomPresetDao().getLiveByCategory(SEED_ID, "cat-1")).isEmpty()
        assertThat(db.categoryDao().getById("cat-1")).isNull()

        val pending = db.syncOutboxDao().pending(limit = 50)
        val customOps = pending.filter { it.entityType == "company_custom_preset" }
        assertThat(customOps.map { it.opType }).containsExactly("UPSERT", "UPSERT")
        assertThat(customOps.map { it.baseRowVersion }).containsExactly(1L, 1L)
        // pending() orders by (created_at, op_id); op_ids are random UUIDs at
        // this fixed clock instant, so outbox order is not insertion order.
        assertThat(customOps.map { it.entityId })
            .containsExactlyInAnyOrder("cp-live", "cp-archived")
        val payload = JSONObject(customOps.first { it.entityId == "cp-live" }.payloadJson)
        assertThat(payload.getString("categoryId")).isEqualTo(fallback.id)
        assertThat(payload.getLong("rowVersion")).isEqualTo(2L)
        assertThat(pending.filter { it.entityType == "category" && it.opType == "DELETE" }).hasSize(1)
        // Fallback Uncategorized seeded in the same tx (it was absent).
        assertThat(pending.filter { it.entityType == "category" && it.opType == "UPSERT" }).hasSize(1)
    }

    @Test
    fun deleteCategoryRollsBackCustomPresetReassignWhenOutboxFails() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID))
        db.categoryDao().insert(category(id = "cat-1", companyId = SEED_ID, name = "Grocery", slug = "grocery"))
        db.companyCustomPresetDao().insert(customPreset(id = "cp-1", key = "custom_one_aaa111", categoryId = "cat-1"))
        val repository = repository(customOutboxFails = true)

        val result = repository.deleteCategory(SEED_ID, "cat-1")

        assertThat(result).isInstanceOf(CategoryResult.Failure::class.java)
        assertThat((result as CategoryResult.Failure).reason).isEqualTo(CategoryFailure.STORAGE)
        assertThat(db.categoryDao().getById("cat-1")).isNotNull()
        assertThat(db.companyCustomPresetDao().getById("cp-1")?.categoryId).isEqualTo("cat-1")
        assertThat(db.companyCustomPresetDao().getById("cp-1")?.rowVersion).isEqualTo(1L)
        assertThat(db.categoryDao().getLiveBySlug(SEED_ID, "uncategorized")).isNull()
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
    }

    private fun customPreset(
        id: String,
        key: String,
        categoryId: String,
        isActive: Boolean = true,
        deletedAt: Long? = null,
    ) = CompanyCustomPresetEntity(
        id = id, companyId = SEED_ID, key = key, label = "Custom $id", basePresetKey = null,
        fieldsJson = "[]", defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
        defaultIsStockTracked = true, hasModelNo = false, categoryId = categoryId,
        isActive = isActive, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun stockItem(
        id: String,
        companyId: String,
        categoryId: String,
        sku: String,
        status: String = "active",
        deletedAt: Long? = null,
    ): StockItemEntity = StockItemEntity(
        id = id, companyId = companyId, sku = sku, barcode = null, barcodeKey = null,
        name = "Widget", brand = null, modelNo = null, categoryId = categoryId,
        sourceName = "Widget", hsnSac = null, gstRateBp = 1800L, unit = "Nos",
        currentStockMilli = 0L, reorderPointMilli = 10000L, costPricePaise = 0L,
        sellingPricePaise = 0L, supplierId = null, status = status, isStockTracked = true,
        attributesJson = "{}", presetKey = null, modelNoNotApplicable = false,
        needsReview = false, tallyGuid = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun repository(customOutboxFails: Boolean = false): CategoryRepository {
        val delegate = db.syncOutboxDao()
        val syncOutboxDao: SyncOutboxDao =
            if (customOutboxFails) ThrowingCustomOutboxDao(delegate) else delegate
        val outboxWriter = OutboxWriter({ syncOutboxDao }, clock)
        return CategoryRepository(
            transactionRunner = TransactionRunner(dbProvider),
            categoryDao = db.categoryDao(),
            outboxWriter = outboxWriter,
            clock = clock,
            softDelete = SoftDelete(clock),
            categorySeeder = CategorySeeder(clock, outboxWriter),
        )
    }

    private fun seedCompany(id: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Seed Traders",
        gstin = null,
        phone = null,
        email = null,
        addressLine1 = null,
        addressLine2 = null,
        city = null,
        state = null,
        stateCode = null,
        pincode = null,
        invoicePrefix = "SEED",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = "grocery",
        onboardingCompletedAt = 555L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun category(
        id: String,
        companyId: String,
        name: String,
        slug: String? = null,
        deletedAt: Long? = null,
    ): CategoryEntity = CategoryEntity(
        id = id,
        companyId = companyId,
        name = name,
        slug = slug,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    private fun countRows(table: String): Int {
        db.query("SELECT COUNT(*) FROM " + table, null).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            return cursor.getInt(0)
        }
    }

    private class ThrowingCustomOutboxDao(
        private val delegate: SyncOutboxDao,
    ) : SyncOutboxDao by delegate {
        override suspend fun insertAll(rows: List<SyncOutboxEntity>) { rows.forEach { insert(it) } }

        override suspend fun insert(entry: SyncOutboxEntity) {
            if (entry.entityType == "company_custom_preset") {
                throw RuntimeException("custom preset outbox boom")
            }
            delegate.insert(entry)
        }

        override suspend fun pending(limit: Int): List<SyncOutboxEntity> = delegate.pending(limit)

        override suspend fun updateStatus(opId: String, status: String, error: String?) =
            delegate.updateStatus(opId, status, error)

        // M23 outbox protocol additions on SyncOutboxDao: delegate so the
        // throwing override stays the only behavior difference.
        override suspend fun due(nowMillis: Long, limit: Int): List<SyncOutboxEntity> =
            delegate.due(nowMillis, limit)

        override suspend fun ack(opIds: List<String>) = delegate.ack(opIds)

        override suspend fun markFailed(opId: String, attempt: Int, nextAttemptAt: Long, error: String) =
            delegate.markFailed(opId, attempt, nextAttemptAt, error)

        override suspend fun markConflict(opId: String, error: String) =
            delegate.markConflict(opId, error)

        override suspend fun pendingForEntity(entityType: String, entityId: String): List<SyncOutboxEntity> =
            delegate.pendingForEntity(entityType, entityId)

        override suspend fun allNonTerminalForType(entityType: String, limit: Int): List<SyncOutboxEntity> =
            delegate.allNonTerminalForType(entityType, limit)

        override suspend fun countPending(): Int = delegate.countPending()

        override suspend fun conflicts(): List<SyncOutboxEntity> = delegate.conflicts()

        override suspend fun stampNullCompany(companyId: String): Int =
            delegate.stampNullCompany(companyId)
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SEED_ID = "seed-company"
        const val OTHER_COMPANY_ID = "other-company"
    }
}

/**
 * Truth 1.4.5 has no `containsExactlyInAnyOrder` (that is an AssertJ API):
 * its `containsExactly` is unordered unless `.inOrder()` is appended. This
 * typed alias makes "order is irrelevant" explicit at call sites comparing
 * outbox rows whose `pending()` order is driven by random op_ids at a fixed
 * test clock. Keeps the assertion honest if someone later adds `.inOrder()`.
 */
private fun IterableSubject.containsExactlyInAnyOrder(vararg expected: Any?) {
    containsExactly(*expected)
}
