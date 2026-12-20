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
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.preset.PresetDefinition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CategorySeederTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock
    private lateinit var seeder: CategorySeeder
    private lateinit var transactionRunner: TransactionRunner

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_seeder_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_seeder_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        db = runBlocking { dbProvider.database() }
        transactionRunner = TransactionRunner(dbProvider)
        seeder = CategorySeeder(clock, OutboxWriter({ db.syncOutboxDao() }, clock))
        runBlocking { db.companyDao().insert(seedCompany(SEED_ID)) }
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

    @Test
    fun ensureCategoryForSlugCreatesFromDefinitionOnceInsideCallerTx() = runBlocking {
        val created = transactionRunner.inTransaction { database ->
            seeder.ensureCategoryForSlug(database, SEED_ID, "televisions")
        }
        assertThat(created?.name).isEqualTo("Televisions")
        assertThat(created?.slug).isEqualTo("televisions")
        assertThat(created?.rowVersion).isEqualTo(1L)

        val again = transactionRunner.inTransaction { database ->
            seeder.ensureCategoryForSlug(database, SEED_ID, "televisions")
        }
        assertThat(again?.id).isEqualTo(created?.id)
        assertThat(db.categoryDao().getLiveByCompany(SEED_ID)).hasSize(1)
        val pending = db.syncOutboxDao().pending(limit = 100)
        assertThat(pending).hasSize(1)
        assertThat(pending.single().entityType).isEqualTo("category")
        assertThat(pending.single().opType).isEqualTo("UPSERT")
        assertThat(pending.single().baseRowVersion).isNull()
    }

    @Test
    fun ensureCategoryForSlugAdoptsLiveManualCategory() = runBlocking {
        db.categoryDao().insert(category(id = "cat-manual", name = "My TVs", slug = "televisions"))
        val adopted = transactionRunner.inTransaction { database ->
            seeder.ensureCategoryForSlug(database, SEED_ID, "televisions")
        }
        assertThat(adopted?.id).isEqualTo("cat-manual")
        assertThat(adopted?.name).isEqualTo("My TVs")
        assertThat(db.categoryDao().getLiveByCompany(SEED_ID)).hasSize(1)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun ensureCategoryForSlugUnknownOrBlankReturnsNullWithoutWrites() = runBlocking {
        val unknown = transactionRunner.inTransaction { database ->
            seeder.ensureCategoryForSlug(database, SEED_ID, "no-such-slug")
        }
        val blank = transactionRunner.inTransaction { database ->
            seeder.ensureCategoryForSlug(database, SEED_ID, "  ")
        }
        assertThat(unknown).isNull()
        assertThat(blank).isNull()
        assertThat(db.categoryDao().getLiveByCompany(SEED_ID)).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun ensureUncategorizedCreatesThenFindsSameRow() = runBlocking {
        val first = transactionRunner.inTransaction { database ->
            seeder.ensureUncategorized(database, SEED_ID)
        }
        val second = transactionRunner.inTransaction { database ->
            seeder.ensureUncategorized(database, SEED_ID)
        }
        assertThat(first.name).isEqualTo("Uncategorized")
        assertThat(first.slug).isEqualTo("uncategorized")
        assertThat(second.id).isEqualTo(first.id)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(1)
    }

    @Test
    fun ensurePresetCategorySystemUsesCategorySlug() = runBlocking {
        val preset = PresetDefinition(
            key = "television", label = "Television", displayNoun = "TV", shopType = "electronics",
            group = "home_appliances", categorySlug = "televisions", aliases = emptyList(),
            keywords = emptyList(), fields = emptyList(), hasBrand = true, hasModelNo = true,
            modelNoRequired = false, defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = emptyList(),
        )
        val ensured = transactionRunner.inTransaction { database ->
            seeder.ensurePresetCategory(database, SEED_ID, preset)
        }
        assertThat(ensured?.slug).isEqualTo("televisions")
    }

    @Test
    fun ensurePresetCategoryCustomValidatesLiveCategoryOnly() = runBlocking {
        db.categoryDao().insert(category(id = "cat-live", name = "Televisions", slug = "televisions"))
        db.categoryDao().insert(
            category(id = "cat-gone", name = "Gone", slug = "gone", deletedAt = 5L),
        )
        val live = transactionRunner.inTransaction { database ->
            seeder.ensurePresetCategory(database, SEED_ID, custom(categoryId = "cat-live"))
        }
        val gone = transactionRunner.inTransaction { database ->
            seeder.ensurePresetCategory(database, SEED_ID, custom(categoryId = "cat-gone"))
        }
        assertThat(live?.id).isEqualTo("cat-live")
        assertThat(gone).isNull()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    private fun seedCompany(id: String): CompanyEntity = CompanyEntity(
        id = id, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = "electronics",
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun category(id: String, name: String, slug: String?, deletedAt: Long? = null) = CategoryEntity(
        id = id, companyId = SEED_ID, name = name, slug = slug,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun custom(categoryId: String) = CompanyCustomPresetEntity(
        id = "custom-1", companyId = SEED_ID, key = "custom_x_abc123", label = "X", basePresetKey = null,
        fieldsJson = "[]", defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
        defaultIsStockTracked = true, hasModelNo = false, categoryId = categoryId, isActive = true,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SEED_ID = "seed-company"
    }
}
