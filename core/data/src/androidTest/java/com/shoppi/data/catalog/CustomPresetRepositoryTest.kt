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
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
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
class CustomPresetRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock
    private var idCounter = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_custom_preset_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_custom_preset_test_" + suffix + ".db"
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

    // ---------- create ----------

    @Test
    fun createHappyPathInsertsActiveRowEnabledRowAndOutbox() = runBlocking {
        seedCompanyAndCategory()
        val result = repository().createCustomPreset(COMPANY, Role.ADMIN, validInput())

        val created = successPreset(result)
        assertThat(created.key).isEqualTo("custom_my_tv_abc123")
        assertThat(created.companyId).isEqualTo(COMPANY)
        assertThat(created.label).isEqualTo("My TV")
        assertThat(created.basePresetKey).isNull()
        assertThat(created.isActive).isTrue()
        assertThat(created.defaultHsn).isEqualTo("8517")
        assertThat(created.defaultGstPercent).isEqualTo(18)
        assertThat(created.defaultUnit).isEqualTo("Nos")
        assertThat(created.defaultIsStockTracked).isTrue()
        assertThat(created.hasModelNo).isTrue()
        assertThat(created.categoryId).isEqualTo("cat-1")
        assertThat(created.rowVersion).isEqualTo(1L)
        assertThat(created.createdAt).isEqualTo(NOW)
        assertThat(created.deletedAt).isNull()
        assertThat(PresetFieldCodec.decode(created.fieldsJson)).isEqualTo(validFields())

        val stored = db.companyCustomPresetDao().getByKey(COMPANY, created.key)
        assertThat(stored).isEqualTo(created)
        assertThat(db.companyPresetDao().getByKey(COMPANY, created.key)?.source).isEqualTo("custom")

        val pending = db.syncOutboxDao().pending(limit = 100)
        // Pending order is (created_at, op_id): both rows share the test
        // clock instant, so assert the set, not insertion order.
        assertThat(pending.map { it.entityType to it.opType }).containsExactly(
            "company_custom_preset" to "UPSERT",
            "company_preset" to "UPSERT",
        )
        assertThat(pending.first { it.entityType == "company_custom_preset" }.entityId)
            .isEqualTo(created.id)
        assertThat(pending.first { it.entityType == "company_custom_preset" }.baseRowVersion).isNull()
        assertThat(pending.first { it.entityType == "company_preset" }.entityId).isEqualTo(created.key)

        assertThat(repository().observeCustomPresets(COMPANY, includeArchived = false).first())
            .containsExactly(created)
        assertThat(repository().getCustom(COMPANY, created.id)).isEqualTo(created)
        // Web addresses customs by key (company-preset-writes.ts); dual lookup resolves it too.
        assertThat(repository().getCustom(COMPANY, created.key)).isEqualTo(created)
    }

    @Test
    fun createDuplicateLabelAllowedWithDistinctKeys() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository(suffixes = listOf("aaa111", "bbb222"))
        val first = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput(label = "My TV")))
        val second = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput(label = "My TV")))
        // No label-uniqueness rule exists in web validation
        // (custom-preset-validation.ts validates label presence/length only);
        // the generated key suffix keeps rows distinct.
        assertThat(first.key).isEqualTo("custom_my_tv_aaa111")
        assertThat(second.key).isEqualTo("custom_my_tv_bbb222")
        assertThat(db.companyCustomPresetDao().observeLiveByCompany(COMPANY).first()).hasSize(2)
    }

    @Test
    fun createKeyRetriesOnSuffixCollision() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository(suffixes = listOf("abc123", "abc123", "def456"))
        val first = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        val second = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        assertThat(first.key).isEqualTo("custom_my_tv_abc123")
        assertThat(second.key).isEqualTo("custom_my_tv_def456")
    }

    @Test
    fun createKeySlugFallsBackToPresetForSymbolOnlyLabel() = runBlocking {
        seedCompanyAndCategory()
        val created = successPreset(
            repository().createCustomPreset(COMPANY, Role.ADMIN, validInput(label = "!!!")),
        )
        assertThat(created.key).isEqualTo("custom_preset_abc123")
    }

    @Test
    fun createReservedFieldKeyFailsClean() = runBlocking {
        seedCompanyAndCategory()
        assertCreateFails(
            validInput(fields = listOf(PresetFieldDef("sku", "SKU", PresetFieldType.TEXT))),
            "\"sku\" is reserved for an item column",
        )
    }

    @Test
    fun createThirteenFieldsFailsClean() = runBlocking {
        seedCompanyAndCategory()
        assertCreateFails(
            validInput(fields = (1..13).map { PresetFieldDef("field_$it", "Field $it", PresetFieldType.TEXT) }),
            "Use at most 12 fields",
        )
    }

    @Test
    fun createOneOptionSelectFailsClean() = runBlocking {
        seedCompanyAndCategory()
        assertCreateFails(
            validInput(
                fields = listOf(
                    PresetFieldDef("panel_type", "Panel type", PresetFieldType.SELECT, options = listOf("OLED")),
                ),
            ),
            "Add 2–20 options",
        )
    }

    @Test
    fun createGst29FailsClean() = runBlocking {
        seedCompanyAndCategory()
        assertCreateFails(validInput(defaultGstPercent = 29), "GST must be between 0 and 28")
    }

    @Test
    fun createBlankLabelFailsClean() = runBlocking {
        seedCompanyAndCategory()
        assertCreateFails(validInput(label = "  "), "Label is required")
    }

    @Test
    fun createBlankCategoryFailsClean() = runBlocking {
        seedCompanyAndCategory()
        assertCreateFails(validInput(categoryId = ""), "Category is required")
    }

    @Test
    fun createMissingCategoryFailsClean() = runBlocking {
        seedCompanyAndCategory()
        assertCreateFails(validInput(categoryId = "no-such-cat"), "Category not found.")
    }

    @Test
    fun createTombstonedCategoryFailsClean() = runBlocking {
        seedCompanyAndCategory()
        db.categoryDao().insert(category(id = "cat-gone", name = "Gone", slug = "gone", deletedAt = 5L))
        assertCreateFails(validInput(categoryId = "cat-gone"), "Category not found.")
    }

    @Test
    fun createOtherCompanyCategoryFailsClean() = runBlocking {
        seedCompanyAndCategory()
        db.companyDao().insert(seedCompany(OTHER_COMPANY))
        db.categoryDao().insert(
            CategoryEntity(
                id = "cat-other", companyId = OTHER_COMPANY, name = "Other", slug = "other",
                createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        assertCreateFails(validInput(categoryId = "cat-other"), "Category not found.")
    }

    @Test
    fun createInventorRejectedWritesNothing() = runBlocking {
        seedCompanyAndCategory()
        val result = repository().createCustomPreset(COMPANY, Role.INVENTOR, validInput())
        assertFailure(result, CatalogFailure.PERMISSION_DENIED, "Only an admin can manage presets.")
        assertNoWrites()
    }

    @Test
    fun createRollsBackEverythingWhenOutboxFails() = runBlocking {
        seedCompanyAndCategory()
        val failingWriter = OutboxWriter({ throw RuntimeException("outbox boom") }, clock)
        val result = repository(outboxWriterOverride = failingWriter)
            .createCustomPreset(COMPANY, Role.ADMIN, validInput())
        assertFailure(result, CatalogFailure.STORAGE, "Could not save preset. Please try again.")
        assertNoWrites()
    }

    // ---------- clone ----------

    @Test
    fun cloneCopiesSystemPresetWithDefaultLabelAndCategoryRequired() = runBlocking {
        seedCompanyAndCategory()
        val result = repository()
            .cloneFromSystem(COMPANY, Role.ADMIN, "television", newLabel = null, categoryId = "cat-1")

        val created = successPreset(result)
        assertThat(created.key).isEqualTo("custom_copy_of_television_abc123")
        assertThat(created.label).isEqualTo("Copy of Television")
        assertThat(created.basePresetKey).isEqualTo("television")
        assertThat(PresetFieldCodec.decode(created.fieldsJson)).isEqualTo(tvFields())
        assertThat(created.defaultHsn).isEqualTo("8517")
        assertThat(created.defaultGstPercent).isEqualTo(18)
        assertThat(created.defaultUnit).isEqualTo("Nos")
        assertThat(created.defaultIsStockTracked).isTrue()
        assertThat(created.hasModelNo).isTrue()
        assertThat(created.categoryId).isEqualTo("cat-1")
        assertThat(db.companyPresetDao().getByKey(COMPANY, created.key)?.source).isEqualTo("custom")
    }

    @Test
    fun cloneWithExplicitLabelUsesIt() = runBlocking {
        seedCompanyAndCategory()
        val created = successPreset(
            repository().cloneFromSystem(COMPANY, Role.ADMIN, "television", newLabel = " Living Room TV ", categoryId = "cat-1"),
        )
        assertThat(created.label).isEqualTo("Living Room TV")
        assertThat(created.basePresetKey).isEqualTo("television")
    }

    @Test
    fun cloneBlankCategoryFailsValidationPromptingChoice() = runBlocking {
        seedCompanyAndCategory()
        val result = repository().cloneFromSystem(COMPANY, Role.ADMIN, "television", newLabel = null)
        assertFailure(result, CatalogFailure.VALIDATION, "Category is required")
        assertNoWrites()
    }

    @Test
    fun cloneUnknownSystemPresetFailsNotFound() = runBlocking {
        seedCompanyAndCategory()
        val result = repository()
            .cloneFromSystem(COMPANY, Role.ADMIN, "nope", newLabel = null, categoryId = "cat-1")
        assertFailure(result, CatalogFailure.NOT_FOUND, "Preset not found.")
        assertNoWrites()
    }

    @Test
    fun cloneInventorRejectedWritesNothing() = runBlocking {
        seedCompanyAndCategory()
        val result = repository()
            .cloneFromSystem(COMPANY, Role.INVENTOR, "television", newLabel = null, categoryId = "cat-1")
        assertFailure(result, CatalogFailure.PERMISSION_DENIED, "Only an admin can manage presets.")
        assertNoWrites()
    }

    @Test
    fun cloneIsCopyAtCreateOnlyEditingCloneLeavesSystemUntouched() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(
            repo.cloneFromSystem(COMPANY, Role.ADMIN, "television", newLabel = null, categoryId = "cat-1"),
        )
        successPreset(
            repo.updateCustomPreset(
                COMPANY, Role.ADMIN, created.id,
                CustomPresetPatch(label = "Changed", fields = listOf(PresetFieldDef("only", "Only", PresetFieldType.TEXT))),
            ),
        )
        val system = PresetResolver(fixtureDefinitions()).resolveSystem("television")
        assertThat(system?.label).isEqualTo("Television")
        assertThat(system?.fields).isEqualTo(tvFields())
    }

    // ---------- edit ----------

    @Test
    fun editLabelOnlyLeavesOtherFieldsByteIdentical() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        clock.now = NOW + 5_000L

        val updated = successPreset(
            repo.updateCustomPreset(COMPANY, Role.ADMIN, created.id, CustomPresetPatch(label = " Renamed TV ")),
        )

        assertThat(updated).isEqualTo(
            created.copy(label = "Renamed TV", updatedAt = NOW + 5_000L, rowVersion = created.rowVersion + 1),
        )
        assertThat(updated.fieldsJson).isEqualTo(created.fieldsJson)
        assertThat(updated.key).isEqualTo(created.key)

        val pending = db.syncOutboxDao().pending(limit = 100)
        val customOps = pending.filter { it.entityType == "company_custom_preset" }
        assertThat(customOps.map { it.opType to it.baseRowVersion })
            .containsExactly("UPSERT" to null, "UPSERT" to created.rowVersion).inOrder()
    }

    @Test
    fun editByKeyResolvesLikeWebAddressing() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        val updated = successPreset(
            repo.updateCustomPreset(COMPANY, Role.ADMIN, created.key, CustomPresetPatch(label = "By Key")),
        )
        assertThat(updated.label).isEqualTo("By Key")
        assertThat(updated.key).isEqualTo(created.key)
    }

    @Test
    fun editRevalidatesMergedResultAndWritesNothingOnFailure() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        val outboxBefore = db.syncOutboxDao().pending(limit = 100).size

        assertFailure(
            repo.updateCustomPreset(COMPANY, Role.ADMIN, created.id, CustomPresetPatch(defaultGstPercent = 29)),
            CatalogFailure.VALIDATION, "GST must be between 0 and 28",
        )
        assertFailure(
            repo.updateCustomPreset(
                COMPANY, Role.ADMIN, created.id,
                CustomPresetPatch(fields = listOf(PresetFieldDef("brand", "Brand", PresetFieldType.TEXT))),
            ),
            CatalogFailure.VALIDATION, "\"brand\" is reserved for an item column",
        )
        assertFailure(
            repo.updateCustomPreset(COMPANY, Role.ADMIN, created.id, CustomPresetPatch(categoryId = "nope")),
            CatalogFailure.VALIDATION, "Category not found.",
        )
        assertFailure(
            repo.updateCustomPreset(COMPANY, Role.ADMIN, created.id, CustomPresetPatch(categoryId = " ")),
            CatalogFailure.VALIDATION, "Category is required",
        )

        assertThat(db.companyCustomPresetDao().getById(created.id)).isEqualTo(created)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxBefore)
    }

    @Test
    fun editEmptyPatchIsNoOpSuccess() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        val outboxBefore = db.syncOutboxDao().pending(limit = 100).size

        val updated = successPreset(repo.updateCustomPreset(COMPANY, Role.ADMIN, created.id, CustomPresetPatch()))

        assertThat(updated).isEqualTo(created)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxBefore)
    }

    @Test
    fun editClearsHsnAndBaseKeyWithBlankPatchValues() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(
            repo.createCustomPreset(
                COMPANY, Role.ADMIN,
                validInput().copy(basePresetKey = "television", defaultHsn = "8517"),
            ),
        )
        val cleared = successPreset(
            repo.updateCustomPreset(
                COMPANY, Role.ADMIN, created.id,
                CustomPresetPatch(defaultHsn = "", basePresetKey = ""),
            ),
        )
        assertThat(cleared.defaultHsn).isNull()
        assertThat(cleared.basePresetKey).isNull()
        assertThat(cleared.rowVersion).isEqualTo(created.rowVersion + 1)
    }

    @Test
    fun editMissingPresetFailsNotFound() = runBlocking {
        seedCompanyAndCategory()
        val result = repository().updateCustomPreset(
            COMPANY, Role.ADMIN, "missing-id", CustomPresetPatch(label = "X"),
        )
        assertFailure(result, CatalogFailure.NOT_FOUND, "Custom preset not found.")
        assertThat(repository().getCustom(COMPANY, "missing-id")).isNull()
    }

    @Test
    fun inventorUpdateRejectedWritesNothing() = runBlocking {
        seedCompanyAndCategory()
        val existing = insertStoredCustom()
        val result = repository().updateCustomPreset(
            COMPANY, Role.INVENTOR, existing.id, CustomPresetPatch(label = "Hacked"),
        )
        assertFailure(result, CatalogFailure.PERMISSION_DENIED, "Only an admin can manage presets.")
        assertThat(db.companyCustomPresetDao().getById(existing.id)).isEqualTo(existing)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    // ---------- archive / restore ----------

    @Test
    fun archiveDisablesPresetButResolverStillResolvesForExistingItem() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        insertStoredItem(presetKey = created.key)
        clock.now = NOW + 7_000L

        val archived = successPreset(repo.archiveCustomPreset(COMPANY, Role.ADMIN, created.id))

        assertThat(archived.isActive).isFalse()
        assertThat(archived.rowVersion).isEqualTo(created.rowVersion + 1)
        assertThat(archived.updatedAt).isEqualTo(NOW + 7_000L)
        assertThat(archived.key).isEqualTo(created.key)
        assertThat(db.companyPresetDao().getByKey(COMPANY, created.key)).isNull()

        val pending = db.syncOutboxDao().pending(limit = 100)
        assertThat(pending.filter { it.entityType == "company_custom_preset" }.map { it.opType })
            .containsExactly("UPSERT", "UPSERT").inOrder()
        assertThat(pending.filter { it.entityType == "company_preset" }.map { it.opType })
            .containsExactly("UPSERT", "DELETE").inOrder()

        // Items keep resolving (T3 resolver contract): archived customs included.
        val customs = db.companyCustomPresetDao().observeLiveByCompany(COMPANY).first()
        val resolved = PresetResolver(fixtureDefinitions()).presetFor(created.key, customs)
        assertThat(resolved?.key).isEqualTo(created.key)
        assertThat(resolved?.label).isEqualTo("My TV")

        assertThat(repo.observeCustomPresets(COMPANY, includeArchived = false).first()).isEmpty()
        assertThat(repo.observeCustomPresets(COMPANY, includeArchived = true).first())
            .containsExactly(archived)
        assertThat(repo.getCustom(COMPANY, created.id)).isEqualTo(archived)
    }

    @Test
    fun archiveSecondCallIsIdempotentNoOp() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        val archived = successPreset(repo.archiveCustomPreset(COMPANY, Role.ADMIN, created.id))
        val outboxBefore = db.syncOutboxDao().pending(limit = 100).size

        val again = successPreset(repo.archiveCustomPreset(COMPANY, Role.ADMIN, created.id))

        assertThat(again).isEqualTo(archived)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxBefore)
    }

    @Test
    fun restoreReenablesPresetAndSecondCallIsNoOp() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        val archived = successPreset(repo.archiveCustomPreset(COMPANY, Role.ADMIN, created.id))
        clock.now = NOW + 9_000L

        val restored = successPreset(repo.restoreCustomPreset(COMPANY, Role.ADMIN, created.id))

        assertThat(restored.isActive).isTrue()
        assertThat(restored.rowVersion).isEqualTo(archived.rowVersion + 1)
        assertThat(restored.updatedAt).isEqualTo(NOW + 9_000L)
        assertThat(db.companyPresetDao().getByKey(COMPANY, created.key)?.source).isEqualTo("custom")

        val pending = db.syncOutboxDao().pending(limit = 100)
        // Create+archive share the test clock instant, and pending order
        // is (created_at, op_id): assert multiplicities, not order.
        assertThat(pending.filter { it.entityType == "company_preset" }.map { it.opType })
            .containsExactly("UPSERT", "DELETE", "UPSERT")
        assertThat(pending.filter { it.entityType == "company_custom_preset" }.map { it.opType })
            .containsExactly("UPSERT", "UPSERT", "UPSERT").inOrder()

        val outboxBefore = pending.size
        val again = successPreset(repo.restoreCustomPreset(COMPANY, Role.ADMIN, created.id))
        assertThat(again).isEqualTo(restored)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxBefore)
    }

    @Test
    fun restoreReenablesRowAfterDisableWithoutTouchingCustomRow() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        db.companyPresetDao().delete(COMPANY, created.key)

        val restored = successPreset(repo.restoreCustomPreset(COMPANY, Role.ADMIN, created.id))

        // isActive was already true: only the enablement row (and its outbox) return.
        assertThat(restored).isEqualTo(created)
        assertThat(db.companyPresetDao().getByKey(COMPANY, created.key)?.source).isEqualTo("custom")
    }

    @Test
    fun inventorArchiveAndRestoreRejectedWritesNothing() = runBlocking {
        seedCompanyAndCategory()
        val existing = insertStoredCustom()
        val repo = repository()

        assertFailure(
            repo.archiveCustomPreset(COMPANY, Role.INVENTOR, existing.id),
            CatalogFailure.PERMISSION_DENIED, "Only an admin can manage presets.",
        )
        assertFailure(
            repo.restoreCustomPreset(COMPANY, Role.INVENTOR, existing.id),
            CatalogFailure.PERMISSION_DENIED, "Only an admin can manage presets.",
        )

        assertThat(db.companyCustomPresetDao().getById(existing.id)).isEqualTo(existing)
        assertThat(db.companyPresetDao().getByKey(COMPANY, existing.key)).isNotNull()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    @Test
    fun archiveAndRestoreMissingPresetFailNotFound() = runBlocking {
        seedCompanyAndCategory()
        val repo = repository()
        assertFailure(
            repo.archiveCustomPreset(COMPANY, Role.ADMIN, "missing"),
            CatalogFailure.NOT_FOUND, "Custom preset not found.",
        )
        assertFailure(
            repo.restoreCustomPreset(COMPANY, Role.ADMIN, "missing"),
            CatalogFailure.NOT_FOUND, "Custom preset not found.",
        )
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    // ---------- final-review fix wave: seed-before-enable ----------

    @Test
    fun createCustomOnFreshCompanySeedsDefaultsMinusLegacyBeforeEnabling() = runBlocking {
        seedCompanyAndCategory(shopType = "electronics")
        val created = successPreset(
            repository(legacyDisabled = setOf("refrigerator"))
                .createCustomPreset(COMPANY, Role.ADMIN, validInput()),
        )

        assertThat(db.companyPresetDao().getKeysByCompany(COMPANY)).containsExactly(
            created.key, "television",
        ).inOrder()
        assertThat(db.companyPresetDao().getByKey(COMPANY, "refrigerator")).isNull()
        assertThat(db.companyPresetDao().getByKey(COMPANY, "television")?.source).isEqualTo("system")
        assertThat(db.companyPresetDao().getByKey(COMPANY, created.key)?.source).isEqualTo("custom")
    }

    @Test
    fun cloneFromSystemOnFreshCompanySeedsDefaultsMinusLegacyBeforeEnabling() = runBlocking {
        seedCompanyAndCategory(shopType = "electronics")
        val created = successPreset(
            repository(legacyDisabled = setOf("refrigerator"))
                .cloneFromSystem(COMPANY, Role.ADMIN, "television", newLabel = null, categoryId = "cat-1"),
        )

        assertThat(db.companyPresetDao().getKeysByCompany(COMPANY)).containsExactly(
            created.key, "television",
        ).inOrder()
        assertThat(db.companyPresetDao().getByKey(COMPANY, "refrigerator")).isNull()
        assertThat(db.companyPresetDao().getByKey(COMPANY, created.key)?.source).isEqualTo("custom")
    }

    @Test
    fun createCustomWithThrowingLegacyLoadFailsWithoutWritingAnything() = runBlocking {
        seedCompanyAndCategory(shopType = "electronics")
        val result = repository(loadLegacy = { throw RuntimeException("db locked") })
            .createCustomPreset(COMPANY, Role.ADMIN, validInput())

        assertFailure(result, CatalogFailure.STORAGE, "Could not load preset preferences.")
        assertNoWrites()
    }

    @Test
    fun restoreCustomOnFreshCompanySeedsDefaultsMinusLegacyBeforeEnabling() = runBlocking {
        seedCompanyAndCategory(shopType = "electronics")
        db.companyCustomPresetDao().insert(
            CompanyCustomPresetEntity(
                id = "stored-archived", companyId = COMPANY, key = "custom_stored_xyz789",
                label = "Stored TV", basePresetKey = null,
                fieldsJson = PresetFieldCodec.encode(validFields()),
                defaultHsn = "8517", defaultGstPercent = 18, defaultUnit = "Nos",
                defaultIsStockTracked = true, hasModelNo = true, categoryId = "cat-1",
                isActive = false, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )

        val restored = successPreset(
            repository(legacyDisabled = setOf("refrigerator"))
                .restoreCustomPreset(COMPANY, Role.ADMIN, "stored-archived"),
        )

        assertThat(restored.isActive).isTrue()
        assertThat(db.companyPresetDao().getKeysByCompany(COMPANY)).containsExactly(
            "custom_stored_xyz789", "television",
        ).inOrder()
        assertThat(db.companyPresetDao().getByKey(COMPANY, "refrigerator")).isNull()
        assertThat(db.companyPresetDao().getByKey(COMPANY, "custom_stored_xyz789")?.source)
            .isEqualTo("custom")
    }

    // ---------- C5: marker-gated seeding ----------

    @Test
    fun failedCustomCreateOnFreshCompanyDoesNotSeedDefaults() = runBlocking {
        seedCompanyAndCategory(shopType = "electronics")
        // Onboarding's finish already wrote the marker: a later failed
        // custom create must not re-seed defaults (and must not load legacy
        // preferences or write any outbox row).
        db.appSettingDao().put(
            AppSettingEntity(
                key = presetSeedMarkerKey(COMPANY), value = "1", updatedAt = NOW,
            ),
        )
        var legacyCalls = 0
        val repo = repository(loadLegacy = {
            legacyCalls++
            throw AssertionError("legacy load must not run when marked")
        })

        val failure = repo.createCustomPreset(COMPANY, Role.ADMIN, validInput(categoryId = "missing"))

        assertFailure(failure, CatalogFailure.VALIDATION, "Category not found.")
        assertThat(legacyCalls).isEqualTo(0)
        assertThat(db.companyPresetDao().countByCompany(COMPANY)).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(COMPANY))?.value).isEqualTo("1")
    }

    @Test
    fun createOnMarkedCompanyOnlyEnablesCustomWithoutReseedingDefaults() = runBlocking {
        seedCompanyAndCategory(shopType = "electronics")
        db.appSettingDao().put(
            AppSettingEntity(
                key = presetSeedMarkerKey(COMPANY), value = "1", updatedAt = NOW,
            ),
        )
        val repo = repository(loadLegacy = {
            throw AssertionError("legacy load must not run when marked")
        })

        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))

        assertThat(db.companyPresetDao().getKeysByCompany(COMPANY))
            .containsExactly(created.key)
        assertThat(db.syncOutboxDao().pending(limit = 100).map { it.entityType })
            .containsExactly("company_custom_preset", "company_preset")
        Unit
    }

    // ---------- C11: validation-before-seed ----------

    @Test
    fun failedCreateCustomPresetOnFreshCompanyWritesNoDefaultPresets() = runBlocking {
        // No presets_seeded marker: an invalid create (missing category) must
        // fail BEFORE seeding, so no defaults are written and the marker is
        // not burned — a later valid create still seeds them exactly once.
        seedCompanyAndCategory(shopType = "electronics")
        var legacyCalls = 0
        val repo = repository(loadLegacy = {
            legacyCalls++
            setOf("refrigerator")
        })

        val failure = repo.createCustomPreset(COMPANY, Role.ADMIN, validInput(categoryId = "missing"))

        assertFailure(failure, CatalogFailure.VALIDATION, "Category not found.")
        assertThat(legacyCalls).isEqualTo(0)
        assertThat(db.companyPresetDao().countByCompany(COMPANY)).isEqualTo(0)
        assertThat(db.companyCustomPresetDao().observeLiveByCompany(COMPANY).first()).isEmpty()
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(COMPANY))).isNull()

        val created = successPreset(repo.createCustomPreset(COMPANY, Role.ADMIN, validInput()))
        assertThat(db.companyPresetDao().getKeysByCompany(COMPANY))
            .containsExactly(created.key, "television").inOrder()
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(COMPANY))?.value).isEqualTo("1")
    }

    @Test
    fun failedRestoreCustomPresetOnFreshCompanyWritesNoDefaultPresets() = runBlocking {
        seedCompanyAndCategory(shopType = "electronics")
        db.companyCustomPresetDao().insert(
            CompanyCustomPresetEntity(
                id = "stored-archived", companyId = COMPANY, key = "custom_stored_xyz789",
                label = "Stored TV", basePresetKey = null,
                fieldsJson = PresetFieldCodec.encode(validFields()),
                defaultHsn = "8517", defaultGstPercent = 18, defaultUnit = "Nos",
                defaultIsStockTracked = true, hasModelNo = true, categoryId = "cat-1",
                isActive = false, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
        var legacyCalls = 0
        val repo = repository(loadLegacy = {
            legacyCalls++
            setOf("refrigerator")
        })

        val failure = repo.restoreCustomPreset(COMPANY, Role.ADMIN, "missing-id")

        assertFailure(failure, CatalogFailure.NOT_FOUND, "Custom preset not found.")
        assertThat(legacyCalls).isEqualTo(0)
        assertThat(db.companyPresetDao().countByCompany(COMPANY)).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(COMPANY))).isNull()

        val restored = successPreset(repo.restoreCustomPreset(COMPANY, Role.ADMIN, "stored-archived"))
        assertThat(restored.isActive).isTrue()
        assertThat(db.companyPresetDao().getKeysByCompany(COMPANY))
            .containsExactly("custom_stored_xyz789", "television").inOrder()
    }

    // ---------- fixtures ----------

    private fun repository(
        suffixes: List<String> = listOf("abc123"),
        outboxWriterOverride: OutboxWriter? = null,
        legacyDisabled: Set<String> = emptySet(),
        loadLegacy: suspend () -> Set<String> = { legacyDisabled },
    ): CustomPresetRepository {
        var suffixIndex = 0
        val outboxWriter = outboxWriterOverride ?: OutboxWriter({ db.syncOutboxDao() }, clock)
        // Seeding dependency uses its own (always-working) outbox writer so
        // the outbox-rollback test still exercises the create transaction.
        // Standard fixtures use a "mixed" shop type (no default groups), so
        // seeding is a no-write no-op there; fresh-company tests opt into
        // "electronics" explicitly.
        val companyOutboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)
        val companyPresetRepository = CompanyPresetRepository(
            transactionRunner = TransactionRunner(dbProvider),
            companyPresetDao = db.companyPresetDao(),
            presetResolver = PresetResolver(fixtureDefinitions()),
            categorySeeder = CategorySeeder(clock, companyOutboxWriter),
            loadLegacyDisabledKeys = loadLegacy,
            clock = clock,
            outboxWriter = companyOutboxWriter,
        )
        return CustomPresetRepository(
            transactionRunner = TransactionRunner(dbProvider),
            customPresetDao = db.companyCustomPresetDao(),
            companyPresetDao = db.companyPresetDao(),
            companyPresetRepository = companyPresetRepository,
            presetResolver = PresetResolver(fixtureDefinitions()),
            clock = clock,
            outboxWriter = outboxWriter,
            idProvider = { "custom-id-" + (++idCounter) },
            keySuffixProvider = {
                val suffix = suffixes[suffixIndex.coerceAtMost(suffixes.lastIndex)]
                suffixIndex++
                suffix
            },
        )
    }

    private fun fixtureDefinitions(): List<PresetDefinition> = listOf(
        PresetDefinition(
            key = "television", label = "Television", displayNoun = "TV",
            shopType = "electronics", group = "home_appliances", categorySlug = "televisions",
            aliases = emptyList(), keywords = emptyList(), fields = tvFields(),
            hasBrand = true, hasModelNo = true, modelNoRequired = true,
            defaultHsn = "8517", defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = listOf("screen_size"),
        ),
        PresetDefinition(
            key = "refrigerator", label = "Refrigerator", displayNoun = "Fridge",
            shopType = "electronics", group = "home_appliances", categorySlug = "refrigeration",
            aliases = emptyList(), keywords = emptyList(), fields = emptyList(),
            hasBrand = true, hasModelNo = true, modelNoRequired = false,
            defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = emptyList(),
        ),
    )

    private fun tvFields(): List<PresetFieldDef> = listOf(
        PresetFieldDef("screen_size", "Screen size", PresetFieldType.NUMBER, unit = "inch"),
        PresetFieldDef(
            "panel_type", "Panel type", PresetFieldType.SELECT,
            options = listOf("OLED", "LCD", "LED"),
        ),
        PresetFieldDef("finish", "Finish", PresetFieldType.TEXT),
    )

    private fun validFields(): List<PresetFieldDef> = listOf(
        PresetFieldDef("screen_size", "Screen size", PresetFieldType.NUMBER, unit = "inch"),
        PresetFieldDef("finish", "Finish", PresetFieldType.TEXT),
    )

    private fun validInput(
        label: String = "My TV",
        categoryId: String = "cat-1",
        fields: List<PresetFieldDef> = validFields(),
        defaultGstPercent: Int = 18,
    ) = CustomPresetInput(
        label = label,
        basePresetKey = null,
        fields = fields,
        defaultHsn = " 8517 ",
        defaultGstPercent = defaultGstPercent,
        defaultUnit = "Nos",
        defaultIsStockTracked = true,
        hasModelNo = true,
        categoryId = categoryId,
    )

    private suspend fun assertCreateFails(input: CustomPresetInput, message: String) {
        val failure = assertFailure(
            repository().createCustomPreset(COMPANY, Role.ADMIN, input),
            CatalogFailure.VALIDATION, message,
        )
        assertThat(failure.errors).contains(message)
        assertNoWrites()
    }

    private suspend fun assertNoWrites() {
        assertThat(db.companyCustomPresetDao().observeLiveByCompany(COMPANY).first()).isEmpty()
        assertThat(db.companyPresetDao().countByCompany(COMPANY)).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 100)).isEmpty()
    }

    private fun successPreset(result: CustomPresetResult): CompanyCustomPresetEntity {
        assertThat(result).isInstanceOf(CustomPresetResult.Success::class.java)
        return (result as CustomPresetResult.Success).preset
    }

    private fun assertFailure(
        result: CustomPresetResult,
        reason: CatalogFailure,
        message: String,
    ): CustomPresetResult.Failure {
        assertThat(result).isInstanceOf(CustomPresetResult.Failure::class.java)
        val failure = result as CustomPresetResult.Failure
        assertThat(failure.reason).isEqualTo(reason)
        assertThat(failure.message).isEqualTo(message)
        return failure
    }

    private fun seedCompanyAndCategory(shopType: String = "mixed") {
        runBlocking {
            db.companyDao().insert(seedCompany(COMPANY, shopType = shopType))
            db.categoryDao().insert(category(id = "cat-1", name = "Televisions", slug = "televisions"))
        }
    }

    private fun seedCompany(id: String, shopType: String = "mixed"): CompanyEntity = CompanyEntity(
        id = id, name = "Seed Traders", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "SEED", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = shopType,
        onboardingCompletedAt = 555L, cloudCompanyId = null, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun category(
        id: String,
        name: String,
        slug: String?,
        deletedAt: Long? = null,
    ) = CategoryEntity(
        id = id, companyId = COMPANY, name = name, slug = slug,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = deletedAt,
    )

    private suspend fun insertStoredCustom(): CompanyCustomPresetEntity {
        val existing = CompanyCustomPresetEntity(
            id = "stored-custom", companyId = COMPANY, key = "custom_stored_xyz789",
            label = "Stored TV", basePresetKey = null,
            fieldsJson = PresetFieldCodec.encode(validFields()),
            defaultHsn = "8517", defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, hasModelNo = true, categoryId = "cat-1",
            isActive = true, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        db.companyCustomPresetDao().insert(existing)
        db.companyPresetDao().insertIgnore(
            CompanyPresetEntity(companyId = COMPANY, presetKey = existing.key, source = "custom", createdAt = 1L),
        )
        return existing
    }

    private suspend fun insertStoredItem(presetKey: String) {
        db.stockItemDao().insert(
            StockItemEntity(
                id = "item-1", companyId = COMPANY, sku = "SKU-1", barcode = null, barcodeKey = null,
                name = "Samsung TV", brand = "Samsung", modelNo = "QA55", categoryId = "cat-1",
                sourceName = "Samsung TV", hsnSac = "8517", gstRateBp = 1800L, unit = "Nos",
                currentStockMilli = 1_000L, reorderPointMilli = 2_000L,
                costPricePaise = 100_000L, sellingPricePaise = 120_000L, supplierId = null,
                status = "active", isStockTracked = true, attributesJson = "{}",
                presetKey = presetKey, modelNoNotApplicable = false, needsReview = false,
                tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
            ),
        )
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val COMPANY = "seed-company"
        const val OTHER_COMPANY = "other-company"
    }
}