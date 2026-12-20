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
import com.shoppi.data.settings.PresetPreferencesRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.presetSeedMarkerKey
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
class CompanyPresetRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_preset_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_preset_test_" + suffix + ".db"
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
    fun ensureSeededMixedShopTypeSeedsNothing() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        repository(legacyDisabled = emptySet()).ensureSeeded(SEED_ID)
        assertThat(db.companyPresetDao().countByCompany(SEED_ID)).isEqualTo(0)
        assertThat(db.categoryDao().getLiveByCompany(SEED_ID)).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun ensureSeededElectronicsSeedsDefaultsMinusLegacyDisabledAndKeepsLegacyKey() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val legacy = PresetPreferencesRepository(db.appSettingDao(), clock)
        legacy.setEnabled("refrigerator", enabled = false)
        repository(loadLegacy = legacy::loadDisabledKeys).ensureSeeded(SEED_ID)

        val keys = db.companyPresetDao().getKeysByCompany(SEED_ID)
        assertThat(keys).containsExactly("inverter", "smartphone", "television").inOrder()
        val categories = db.categoryDao().getLiveByCompany(SEED_ID)
        assertThat(categories.map { it.slug }).containsExactly(
            "mobile-computing", "power-electrical", "televisions",
        ).inOrder()
        val pending = db.syncOutboxDao().pending(limit = 100)
        assertThat(pending.filter { it.entityType == "company_preset" && it.opType == "UPSERT" }).hasSize(3)
        assertThat(pending.filter { it.entityType == "category" && it.opType == "UPSERT" }).hasSize(3)
        // Do NOT clear the legacy M7 key: company_presets rows are truth now,
        // the legacy value remains for audit/rollback only.
        assertThat(legacy.loadDisabledKeys()).containsExactly("refrigerator").inOrder()
    }

    @Test
    fun ensureSeededSecondCallIsNoOp() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val repo = repository(legacyDisabled = emptySet())
        repo.ensureSeeded(SEED_ID)
        val presetCount = db.companyPresetDao().countByCompany(SEED_ID)
        val outboxCount = db.syncOutboxDao().pending(limit = 100).size
        repo.ensureSeeded(SEED_ID)
        assertThat(db.companyPresetDao().countByCompany(SEED_ID)).isEqualTo(presetCount)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxCount)
    }

    @Test
    fun observeDoesNotSeedButEnabledKeysDoes() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val repo = repository(legacyDisabled = emptySet())
        assertThat(repo.observeEnabledKeys(SEED_ID).first()).isEmpty()
        assertThat(db.companyPresetDao().countByCompany(SEED_ID)).isEqualTo(0)
        val keys = repo.enabledKeys(SEED_ID)
        assertThat(keys).containsExactly("inverter", "refrigerator", "smartphone", "television")
        assertThat(repo.observeEnabledKeys(SEED_ID).first()).isEqualTo(keys)
    }

    @Test
    fun enableSystemPresetSeedsMissingCategoryForInventor() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        val result = repository(emptySet()).enableSystemPreset(SEED_ID, Role.INVENTOR, "television")
        assertThat(result).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "television")?.source).isEqualTo("system")
        val category = db.categoryDao().getLiveBySlug(SEED_ID, "televisions")
        assertThat(category?.name).isEqualTo("Televisions")
        val pending = db.syncOutboxDao().pending(limit = 100)
        assertThat(pending.map { it.entityType to it.opType }).containsExactly(
            "company_preset" to "UPSERT", "category" to "UPSERT",
        )
        assertThat(pending).hasSize(2)
    }

    @Test
    fun enableSystemPresetAdoptsSameSlugManualCategoryWithoutDuplicate() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        db.categoryDao().insert(category(id = "cat-manual", name = "My TVs", slug = "televisions"))
        val result = repository(emptySet()).enableSystemPreset(SEED_ID, Role.ADMIN, "television")
        assertThat(result).isEqualTo(CatalogResult.Success(emptyList()))
        val live = db.categoryDao().getLiveByCompany(SEED_ID)
        assertThat(live).hasSize(1)
        assertThat(live.single().id).isEqualTo("cat-manual")
        assertThat(live.single().name).isEqualTo("My TVs")
        assertThat(db.syncOutboxDao().pending(limit = 100).map { it.entityType })
            .containsExactly("company_preset").inOrder()
    }

    @Test
    fun enableSystemPresetUnknownSlugReportsMissingButStillEnables() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        val result = repository(emptySet()).enableSystemPreset(SEED_ID, Role.ADMIN, "mystery_gadget")
        assertThat(result).isEqualTo(CatalogResult.Success(listOf("unknown-slug-xyz")))
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "mystery_gadget")).isNotNull()
        assertThat(db.categoryDao().getLiveBySlug(SEED_ID, "unknown-slug-xyz")).isNull()
    }

    @Test
    fun enableSystemPresetUnknownKeyFailsWithoutWrites() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        val result = repository(emptySet()).enableSystemPreset(SEED_ID, Role.ADMIN, "nope")
        assertThat(result).isInstanceOf(CatalogResult.Failure::class.java)
        assertThat((result as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.NOT_FOUND)
        assertThat(db.companyPresetDao().countByCompany(SEED_ID)).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun disablePresetInventorRejectedWithoutWritesAdminDeletesWithOutbox() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        val repo = repository(emptySet())
        repo.enableSystemPreset(SEED_ID, Role.ADMIN, "television")
        val outboxBefore = db.syncOutboxDao().pending(limit = 100).size

        val rejected = repo.disablePreset(SEED_ID, Role.INVENTOR, "television")
        assertThat(rejected).isInstanceOf(CatalogResult.Failure::class.java)
        assertThat((rejected as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.PERMISSION_DENIED)
        assertThat(rejected.message).isEqualTo("Only an admin can manage presets.")
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "television")).isNotNull()
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxBefore)

        val disabled = repo.disablePreset(SEED_ID, Role.ADMIN, "television")
        assertThat(disabled).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "television")).isNull()
        val deletes = db.syncOutboxDao().pending(limit = 100)
            .filter { it.entityType == "company_preset" && it.entityId == "television" }
        assertThat(deletes.map { it.opType }).containsExactly("UPSERT", "DELETE")

        val again = repo.disablePreset(SEED_ID, Role.ADMIN, "television")
        assertThat(again).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.syncOutboxDao().pending(limit = 100)
            .count { it.entityType == "company_preset" && it.opType == "DELETE" }).isEqualTo(1)
    }

    @Test
    fun enableCustomInventorRejectedAdminAllowed() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        db.categoryDao().insert(category(id = "cat-1", name = "Televisions", slug = "televisions"))
        db.companyCustomPresetDao().insert(custom(key = "custom_my_tv_abc123", categoryId = "cat-1"))
        val repo = repository(emptySet())

        val rejected = repo.enableCustom(SEED_ID, Role.INVENTOR, "custom_my_tv_abc123")
        assertThat((rejected as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.PERMISSION_DENIED)
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "custom_my_tv_abc123")).isNull()

        val enabled = repo.enableCustom(SEED_ID, Role.ADMIN, "custom_my_tv_abc123")
        assertThat(enabled).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "custom_my_tv_abc123")?.source).isEqualTo("custom")
    }

    @Test
    fun disableCustomInventorRejectedAdminAllowed() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        db.categoryDao().insert(category(id = "cat-1", name = "Televisions", slug = "televisions"))
        db.companyCustomPresetDao().insert(custom(key = "custom_my_tv_abc123", categoryId = "cat-1"))
        val repo = repository(emptySet())
        repo.enableCustom(SEED_ID, Role.ADMIN, "custom_my_tv_abc123")

        val rejected = repo.disableCustom(SEED_ID, Role.INVENTOR, "custom_my_tv_abc123")
        assertThat((rejected as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.PERMISSION_DENIED)
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "custom_my_tv_abc123")).isNotNull()

        assertThat(repo.disableCustom(SEED_ID, Role.ADMIN, "custom_my_tv_abc123"))
            .isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "custom_my_tv_abc123")).isNull()
    }

    @Test
    fun ensureSeededLegacyLoadFailureWritesNothingThenRetrySeedsCorrectly() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        var legacyShouldFail = true
        val repo = repository(loadLegacy = {
            if (legacyShouldFail) throw RuntimeException("db locked")
            setOf("refrigerator")
        })

        val failed = repo.ensureSeeded(SEED_ID)

        assertThat(failed).isInstanceOf(CatalogResult.Failure::class.java)
        assertThat((failed as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.STORAGE)
        assertThat(db.companyPresetDao().countByCompany(SEED_ID)).isEqualTo(0)
        assertThat(db.categoryDao().getLiveByCompany(SEED_ID)).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()

        legacyShouldFail = false
        val retried = repo.ensureSeeded(SEED_ID)

        assertThat(retried).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getKeysByCompany(SEED_ID))
            .containsExactly("inverter", "smartphone", "television").inOrder()
    }

    @Test
    fun disableMissingOrTombstonedCompanyFailsNotFoundWithoutWrites() = runBlocking {
        val repo = repository(emptySet())

        val missing = repo.disablePreset("no-such-company", Role.ADMIN, "television")
        assertThat((missing as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.NOT_FOUND)
        val missingCustom = repo.disableCustom("no-such-company", Role.ADMIN, "custom_my_tv_abc123")
        assertThat((missingCustom as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.NOT_FOUND)

        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed", deletedAt = 5L))
        val tombstoned = repo.disablePreset(SEED_ID, Role.ADMIN, "television")
        assertThat((tombstoned as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.NOT_FOUND)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun enableCustomArchivedCustomCanBeEnabledAndMissingCategoryReported() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "mixed"))
        db.categoryDao().insert(category(id = "cat-live", name = "Televisions", slug = "televisions"))
        db.companyCustomPresetDao().insert(
            custom(key = "custom_archived_abc123", categoryId = "cat-live", isActive = false),
        )
        db.categoryDao().insert(
            category(id = "cat-gone", name = "Gone", slug = "gone", deletedAt = 5L),
        )
        db.companyCustomPresetDao().insert(custom(key = "custom_gone_abc123", categoryId = "cat-gone"))
        val repo = repository(emptySet())

        // Web parity (fix round 1): the custom-enable branch upserts with
        // no isActive check (usePresetMutations.ts:95-110), so an archived
        // custom can be enabled; isActive/archive semantics stay separate.
        val archived = repo.enableCustom(SEED_ID, Role.ADMIN, "custom_archived_abc123")
        assertThat(archived).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "custom_archived_abc123")?.source)
            .isEqualTo("custom")

        val missing = repo.enableCustom(SEED_ID, Role.ADMIN, "custom_gone_abc123")
        assertThat(missing).isEqualTo(CatalogResult.Success(listOf("cat-gone")))
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "custom_gone_abc123")).isNotNull()
    }

    // ---------- final-review fix wave: seed-before-enable + no legacy load when seeded ----------

    @Test
    fun enableSystemPresetOnFreshCompanySeedsDefaultsMinusLegacyFirst() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val result = repository(legacyDisabled = setOf("refrigerator"))
            .enableSystemPreset(SEED_ID, Role.ADMIN, "commercial_machine")

        assertThat(result).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getKeysByCompany(SEED_ID)).containsExactly(
            "commercial_machine", "inverter", "smartphone", "television",
        ).inOrder()
        assertThat(db.categoryDao().getLiveByCompany(SEED_ID).map { it.slug }).containsExactly(
            "commercial-equipment", "mobile-computing", "power-electrical", "televisions",
        )
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "refrigerator")).isNull()
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "commercial_machine")?.source)
            .isEqualTo("system")
    }

    @Test
    fun enableSystemPresetOnFreshCompanyOverridesLegacyDisabledAfterSeeding() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val result = repository(legacyDisabled = setOf("refrigerator"))
            .enableSystemPreset(SEED_ID, Role.ADMIN, "refrigerator")

        assertThat(result).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getKeysByCompany(SEED_ID)).containsExactly(
            "inverter", "refrigerator", "smartphone", "television",
        ).inOrder()
    }

    @Test
    fun enableSystemPresetWithThrowingLegacyLoadFailsWithoutWritingEnableRow() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val result = repository(loadLegacy = { throw RuntimeException("db locked") })
            .enableSystemPreset(SEED_ID, Role.ADMIN, "television")

        assertThat(result).isInstanceOf(CatalogResult.Failure::class.java)
        assertThat((result as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.STORAGE)
        assertThat(result.message).isEqualTo("Could not load preset preferences.")
        assertThat(db.companyPresetDao().countByCompany(SEED_ID)).isEqualTo(0)
        assertThat(db.categoryDao().getLiveByCompany(SEED_ID)).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun enableCustomOnFreshCompanySeedsDefaultsMinusLegacyFirst() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        db.categoryDao().insert(category(id = "cat-1", name = "Televisions", slug = "televisions"))
        db.companyCustomPresetDao().insert(custom(key = "custom_my_tv_abc123", categoryId = "cat-1"))
        val result = repository(legacyDisabled = setOf("refrigerator"))
            .enableCustom(SEED_ID, Role.ADMIN, "custom_my_tv_abc123")

        assertThat(result).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getKeysByCompany(SEED_ID)).containsExactly(
            "custom_my_tv_abc123", "inverter", "smartphone", "television",
        ).inOrder()
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "refrigerator")).isNull()
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "custom_my_tv_abc123")?.source)
            .isEqualTo("custom")
    }

    @Test
    fun enableCustomWithThrowingLegacyLoadFailsWithoutWritingEnableRow() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        db.categoryDao().insert(category(id = "cat-1", name = "Televisions", slug = "televisions"))
        db.companyCustomPresetDao().insert(custom(key = "custom_my_tv_abc123", categoryId = "cat-1"))
        val result = repository(loadLegacy = { throw RuntimeException("db locked") })
            .enableCustom(SEED_ID, Role.ADMIN, "custom_my_tv_abc123")

        assertThat(result).isInstanceOf(CatalogResult.Failure::class.java)
        assertThat((result as CatalogResult.Failure).reason).isEqualTo(CatalogFailure.STORAGE)
        assertThat(result.message).isEqualTo("Could not load preset preferences.")
        assertThat(db.companyPresetDao().getByKey(SEED_ID, "custom_my_tv_abc123")).isNull()
        assertThat(db.companyPresetDao().countByCompany(SEED_ID)).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    // ---------- fix round: validate before seeding on enable ----------

    @Test
    fun enableCustomMissingKeyOnFreshCompanyWritesNoDefaultsOrMarker() = runBlocking {
        // No presets_seeded marker: a missing custom key must fail BEFORE
        // seeding, so defaults and the marker stay unwritten and a later
        // valid enable can still seed them exactly once.
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        var legacyCalls = 0
        val repo = repository(loadLegacy = {
            legacyCalls++
            emptySet()
        })

        val result = repo.enableCustom(SEED_ID, Role.ADMIN, "custom_missing_abc123")

        assertThat(result).isInstanceOf(CatalogResult.Failure::class.java)
        val failure = result as CatalogResult.Failure
        assertThat(failure.reason).isEqualTo(CatalogFailure.NOT_FOUND)
        assertThat(failure.message).isEqualTo("Preset not found.")
        assertThat(legacyCalls).isEqualTo(0)
        assertThat(db.companyPresetDao().countByCompany(SEED_ID)).isEqualTo(0)
        assertThat(db.categoryDao().getLiveByCompany(SEED_ID)).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(SEED_ID))).isNull()

        db.categoryDao().insert(category(id = "cat-1", name = "Televisions", slug = "televisions"))
        db.companyCustomPresetDao().insert(custom(key = "custom_my_tv_abc123", categoryId = "cat-1"))
        val enabled = repo.enableCustom(SEED_ID, Role.ADMIN, "custom_my_tv_abc123")

        assertThat(enabled).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.companyPresetDao().getKeysByCompany(SEED_ID)).containsExactly(
            "custom_my_tv_abc123", "inverter", "refrigerator", "smartphone", "television",
        ).inOrder()
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(SEED_ID))?.value).isEqualTo("1")
    }

    @Test
    fun enableSystemPresetMissingCompanyFailsWithoutWritingDefaultsOrMarker() = runBlocking {
        // The system key resolves, but the company does not exist: company
        // validation must precede seeding and return the same NOT_FOUND.
        var legacyCalls = 0
        val repo = repository(loadLegacy = {
            legacyCalls++
            throw AssertionError("legacy load must not run for an invalid enable")
        })

        val result = repo.enableSystemPreset("no-such-company", Role.ADMIN, "television")

        assertThat(result).isInstanceOf(CatalogResult.Failure::class.java)
        val failure = result as CatalogResult.Failure
        assertThat(failure.reason).isEqualTo(CatalogFailure.NOT_FOUND)
        assertThat(failure.message).isEqualTo("Company not found.")
        assertThat(legacyCalls).isEqualTo(0)
        assertThat(db.companyPresetDao().countByCompany("no-such-company")).isEqualTo(0)
        assertThat(db.categoryDao().getLiveByCompany("no-such-company")).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey("no-such-company"))).isNull()
    }

    @Test
    fun ensureSeededMarkedCompanyWithThrowingLegacyLoadIsSuccessNoOp() = runBlocking {
        // C5: the persisted marker (not a row count) is the one-time guard,
        // so a company with zero preset rows but a marker never loads legacy
        // state even when that load would fail.
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        db.appSettingDao().put(
            AppSettingEntity(
                key = presetSeedMarkerKey(SEED_ID), value = "1", updatedAt = NOW,
            ),
        )
        var legacyCalls = 0
        val repo = repository(loadLegacy = {
            legacyCalls++
            throw RuntimeException("db locked")
        })

        val result = repo.ensureSeeded(SEED_ID)

        assertThat(result).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(legacyCalls).isEqualTo(0)
        assertThat(db.companyPresetDao().getKeysByCompany(SEED_ID)).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    // ---------- C5: persisted one-time seeding marker ----------

    @Test
    fun ensureSeededWritesMarkerAndMissingCompanyIsNoOp() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val repo = repository(legacyDisabled = emptySet())

        val result = repo.ensureSeeded(SEED_ID)

        assertThat(result).isEqualTo(CatalogResult.Success(emptyList()))
        val marker = db.appSettingDao().getByKey(presetSeedMarkerKey(SEED_ID))
        assertThat(marker).isNotNull()
        assertThat(marker!!.value).isEqualTo("1")
        assertThat(marker.updatedAt).isEqualTo(NOW)
        assertThat(db.companyPresetDao().getKeysByCompany(SEED_ID)).hasSize(4)

        // A missing company seeds nothing and leaves no marker behind.
        assertThat(repo.ensureSeeded("missing-company"))
            .isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey("missing-company"))).isNull()
    }

    @Test
    fun seedDisableAll_seededMarkerPreventsReseed() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val repo = repository(legacyDisabled = emptySet())
        assertThat(repo.ensureSeeded(SEED_ID)).isEqualTo(CatalogResult.Success(emptyList()))

        val seededKeys = db.companyPresetDao().getKeysByCompany(SEED_ID)
        assertThat(seededKeys).containsExactly(
            "inverter", "refrigerator", "smartphone", "television",
        ).inOrder()
        for (key in seededKeys) {
            assertThat(repo.disablePreset(SEED_ID, Role.ADMIN, key))
                .isEqualTo(CatalogResult.Success(emptyList()))
        }
        assertThat(repo.enabledKeys(SEED_ID)).isEmpty()

        val outboxAfterDisable = db.syncOutboxDao().pending(limit = 100).size
        // Dashboard / catalog / settings all reach enabledKeys -> ensureSeeded.
        // The marker (not the row count) must keep every preset disabled.
        assertThat(repo.ensureSeeded(SEED_ID)).isEqualTo(CatalogResult.Success(emptyList()))
        assertThat(repo.enabledKeys(SEED_ID)).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxAfterDisable)
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(SEED_ID))?.value).isEqualTo("1")
    }

    @Test
    fun seedDefaultsInTransactionSeesMarkerAndIsIdempotent() = runBlocking {
        db.companyDao().insert(seedCompany(SEED_ID, shopType = "electronics"))
        val repo = repository(legacyDisabled = emptySet())

        TransactionRunner(dbProvider).inTransaction { db ->
            assertThat(
                repo.seedDefaultsInTransaction(db, SEED_ID),
            ).isEqualTo(CatalogResult.Success(emptyList()))
        }
        val outboxAfterSeed = db.syncOutboxDao().pending(limit = 100).size
        val keysAfterSeed = db.companyPresetDao().getKeysByCompany(SEED_ID)

        // Second call in a fresh transaction: marker short-circuits before
        // defaults, categories and outbox, and never calls legacy load.
        var legacyCalls = 0
        val markedRepo = repository(loadLegacy = {
            legacyCalls++
            throw AssertionError("legacy load must not run when marked")
        })
        TransactionRunner(dbProvider).inTransaction { db ->
            assertThat(
                markedRepo.seedDefaultsInTransaction(db, SEED_ID),
            ).isEqualTo(CatalogResult.Success(emptyList()))
        }

        assertThat(legacyCalls).isEqualTo(0)
        assertThat(db.companyPresetDao().getKeysByCompany(SEED_ID)).isEqualTo(keysAfterSeed)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxAfterSeed)
    }

    private fun repository(
        legacyDisabled: Set<String> = emptySet(),
        loadLegacy: suspend () -> Set<String> = { legacyDisabled },
    ): CompanyPresetRepository {
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)
        return CompanyPresetRepository(
            transactionRunner = TransactionRunner(dbProvider),
            companyPresetDao = db.companyPresetDao(),
            presetResolver = PresetResolver(fixtureDefinitions()),
            categorySeeder = CategorySeeder(clock, outboxWriter),
            loadLegacyDisabledKeys = loadLegacy,
            clock = clock,
            outboxWriter = outboxWriter,
        )
    }

    private fun fixtureDefinitions(): List<PresetDefinition> = listOf(
        definition("television", "home_appliances", "electronics", "televisions"),
        definition("refrigerator", "home_appliances", "electronics", "refrigeration"),
        definition("smartphone", "mobile_accessories", "electronics", "mobile-computing"),
        definition("inverter", "electrical_hardware", "electronics", "power-electrical"),
        definition("commercial_machine", "general_commercial", "electronics", "commercial-equipment"),
        definition("mystery_gadget", "general_commercial", "electronics", "unknown-slug-xyz"),
    )

    private fun definition(key: String, group: String, shopType: String, slug: String) = PresetDefinition(
        key = key, label = key, displayNoun = key, shopType = shopType, group = group,
        categorySlug = slug, aliases = emptyList(), keywords = emptyList(), fields = emptyList(),
        hasBrand = true, hasModelNo = true, modelNoRequired = false, defaultHsn = null,
        defaultGstPercent = 18, defaultUnit = "Nos", defaultIsStockTracked = true, keyFields = emptyList(),
    )

    private fun seedCompany(id: String, shopType: String, deletedAt: Long? = null): CompanyEntity = CompanyEntity(
        id = id, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = shopType,
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun category(id: String, name: String, slug: String?, deletedAt: Long? = null) = CategoryEntity(
        id = id, companyId = SEED_ID, name = name, slug = slug,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
    )

    private fun custom(key: String, categoryId: String, isActive: Boolean = true) = CompanyCustomPresetEntity(
        id = "id-" + key, companyId = SEED_ID, key = key, label = "My TV", basePresetKey = null,
        fieldsJson = "[]", defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
        defaultIsStockTracked = true, hasModelNo = false, categoryId = categoryId, isActive = isActive,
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