package com.shoppi.data.onboarding

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.account.AccountRepository
import com.shoppi.data.account.CreateAccountFailure
import com.shoppi.data.auth.PasswordHash
import com.shoppi.data.auth.PasswordHasher
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.catalog.CompanyPresetRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.gst.ShopType
import com.shoppi.model.preset.CategoryDefinitions
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.presetSeedMarkerKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OnboardingRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock
    private lateinit var fakeHasher: FakePasswordHasher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_onboarding_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_onboarding_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        fakeHasher = FakePasswordHasher()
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
    fun loadDraftReturnsNullWhenNoDraftSaved() = runBlocking {
        assertThat(repository().loadDraft()).isNull()
        assertThat(repository().hasCompletedOnboarding()).isFalse()
    }

    @Test
    fun saveDraftThenLoadDraftReturnsEqualDraftAndClearRemovesIt() = runBlocking {
        val repo = repository()
        val draft = draft(addressLine2 = null, phone = null, shopType = ShopType.PHARMACY)

        repo.saveDraft(draft)

        assertThat(repo.loadDraft()).isEqualTo(draft)
        assertThat(db.appSettingDao().getByKey(DRAFT_KEY)).isNotNull()

        repo.clearDraft()

        assertThat(repo.loadDraft()).isNull()
        assertThat(db.appSettingDao().getByKey(DRAFT_KEY)).isNull()
    }

    @Test
    fun corruptDraftJsonReturnsNullAndDeletesKey() = runBlocking {
        db.appSettingDao().put(
            AppSettingEntity(key = DRAFT_KEY, value = "{not-json", updatedAt = NOW),
        )

        assertThat(repository().loadDraft()).isNull()
        assertThat(db.appSettingDao().getByKey(DRAFT_KEY)).isNull()
    }

    @Test
    fun missingRequiredDraftFieldReturnsNullAndDeletesKey() = runBlocking {
        db.appSettingDao().put(
            AppSettingEntity(key = DRAFT_KEY, value = "{}", updatedAt = NOW),
        )

        assertThat(repository().loadDraft()).isNull()
        assertThat(db.appSettingDao().getByKey(DRAFT_KEY)).isNull()
    }

    @Test
    fun finishCreatesCompanyWithShopTypeCompletedAtAdminTwoOutboxRowsAndClearsDraft() = runBlocking {
        val repo = repository()
        val draft = draft()
        repo.saveDraft(draft)
        assertThat(repo.hasCompletedOnboarding()).isFalse()

        val result = repo.finish(draft, RAW_PASSWORD.toCharArray())

        assertThat(result).isInstanceOf(FinishOnboardingResult.Success::class.java)
        val success = result as FinishOnboardingResult.Success
        assertThat(UUID.fromString(success.companyId).toString()).isEqualTo(success.companyId)
        assertThat(UUID.fromString(success.userId).toString()).isEqualTo(success.userId)

        val company = db.companyDao().getById(success.companyId)
        assertThat(company).isNotNull()
        assertThat(company!!.name).isEqualTo("Acme Traders")
        assertThat(company.gstin).isEqualTo("18ABCDE1234F1Z5")
        assertThat(company.shopType).isEqualTo(ShopType.GROCERY.storageValue)
        assertThat(company.onboardingCompletedAt).isEqualTo(NOW)
        assertThat(company.invoicePrefix).isEqualTo("ACME")
        assertThat(company.state).isEqualTo("Gujarat")
        assertThat(company.stateCode).isEqualTo("24")

        val admin = db.localUserDao().getById(success.userId)
        assertThat(admin).isNotNull()
        assertThat(admin!!.companyId).isEqualTo(success.companyId)
        assertThat(admin.role).isEqualTo("admin")
        assertThat(admin.username).isEqualTo("alice")
        assertThat(admin.email).isEqualTo("alice@example.com")
        assertThat(admin.displayName).isEqualTo("Alice Admin")

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(2)
        assertThat(pending.map { it.entityType }).containsExactly("company", "user")
        val byType = pending.associateBy { it.entityType }
        val companyPayload = JSONObject(byType.getValue("company").payloadJson)
        assertThat(companyPayload.getString("shopType")).isEqualTo("grocery")
        assertThat(companyPayload.optLong("onboardingCompletedAt")).isEqualTo(NOW)
        for (row in pending) {
            assertThat(row.payloadJson.lowercase()).doesNotContain("password")
            assertThat(row.payloadJson).doesNotContain(RAW_PASSWORD)
        }

        assertThat(repo.loadDraft()).isNull()
        assertThat(db.appSettingDao().getByKey(DRAFT_KEY)).isNull()
        assertThat(repo.hasCompletedOnboarding()).isTrue()
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("local_users")).isEqualTo(1)
    }

    @Test
    fun finishWithDuplicateAdminIdentifierFailsAndRollsBackCompany() = runBlocking {
        seedCompanyWithAlice()
        val repo = repository()
        val draft = draft()
        repo.saveDraft(draft)

        val result = repo.finish(draft, RAW_PASSWORD.toCharArray())

        assertThat(result).isInstanceOf(FinishOnboardingResult.Failure::class.java)
        val failure = result as FinishOnboardingResult.Failure
        assertThat(failure.reason).isEqualTo(CreateAccountFailure.DUPLICATE_USERNAME)
        assertThat(failure.message).doesNotContain(RAW_PASSWORD)
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("local_users")).isEqualTo(1)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.companyDao().getById(SEED_COMPANY_ID)?.name).isEqualTo("Seed Traders")
        assertThat(repo.loadDraft()).isEqualTo(draft)
    }

    @Test
    fun secondFinishReturnsSameIdsWithStillOneCompanyAndOneAdmin() = runBlocking {
        val repo = repository()
        val draft = draft()

        val first = repo.finish(draft, RAW_PASSWORD.toCharArray())
        val second = repo.finish(draft, RAW_PASSWORD.toCharArray())

        assertThat(first).isInstanceOf(FinishOnboardingResult.Success::class.java)
        assertThat(second).isEqualTo(first)
        val success = second as FinishOnboardingResult.Success
        assertThat(db.companyDao().getFirstLiveCompany()?.id).isEqualTo(success.companyId)
        assertThat(db.localUserDao().getFirstAdminUserIdForCompany(success.companyId))
            .isEqualTo(success.userId)
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("local_users")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 10)).hasSize(2)
    }

    @Test
    fun finishWithBlankGstinStoresNullGstin() = runBlocking {
        val repo = repository()

        val result = repo.finish(draft(gstin = "   "), RAW_PASSWORD.toCharArray())

        assertThat(result).isInstanceOf(FinishOnboardingResult.Success::class.java)
        val success = result as FinishOnboardingResult.Success
        assertThat(db.companyDao().getById(success.companyId)?.gstin).isNull()
    }

    @Test
    fun hasCompletedOnboardingUsesFirstLiveCompanySkippingSoftDeleted() = runBlocking {
        seedCompany(
            id = "deleted-company",
            createdAt = 1L,
            onboardingCompletedAt = 10L,
            deletedAt = 20L,
        )
        seedCompany(
            id = "live-company",
            createdAt = 2L,
            onboardingCompletedAt = null,
            deletedAt = null,
        )
        seedCompany(
            id = "later-company",
            createdAt = 3L,
            onboardingCompletedAt = 30L,
            deletedAt = null,
        )

        assertThat(db.companyDao().getFirstLiveCompany()?.id).isEqualTo("live-company")
        assertThat(repository().hasCompletedOnboarding()).isFalse()
    }

    @Test
    fun finishSeedsUncategorizedAndPresetMarkerExactlyOnce() = runBlocking {
        val outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock)
        val presetRepository = CompanyPresetRepository(
            transactionRunner = TransactionRunner(dbProvider),
            companyPresetDao = db.companyPresetDao(),
            presetResolver = PresetResolver(fixtureDefinitions()),
            categorySeeder = CategorySeeder(clock, outboxWriter),
            loadLegacyDisabledKeys = { emptySet() },
            clock = clock,
            outboxWriter = outboxWriter,
        )
        var seedCalls = 0
        val repo = repository(seedCompanyDefaults = { seededDb, companyId ->
            seedCalls++
            seededDb.withTransaction {
                CategorySeeder(clock, outboxWriter).ensureUncategorized(seededDb, companyId)
                presetRepository.seedDefaultsInTransaction(seededDb, companyId)
            }
        })
        val draft = draft(shopType = ShopType.ELECTRONICS)

        val first = repo.finish(draft, RAW_PASSWORD.toCharArray())

        assertThat(first).isInstanceOf(FinishOnboardingResult.Success::class.java)
        val companyId = (first as FinishOnboardingResult.Success).companyId
        assertThat(seedCalls).isEqualTo(1)
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(companyId))?.value).isEqualTo("1")
        assertThat(db.categoryDao().getLiveBySlug(companyId, CategoryDefinitions.UNCATEGORIZED_SLUG))
            .isNotNull()
        val presetKeys = db.companyPresetDao().getKeysByCompany(companyId)
        assertThat(presetKeys).containsExactly("refrigerator", "television").inOrder()
        val outboxAfterFirst = db.syncOutboxDao().pending(limit = 100).size

        // A retry takes the already-completed path: no second seed, no new
        // rows, no new outbox rows, and the marker timestamp is untouched.
        val second = repo.finish(draft, RAW_PASSWORD.toCharArray())

        assertThat(second).isEqualTo(first)
        assertThat(seedCalls).isEqualTo(1)
        assertThat(db.appSettingDao().getByKey(presetSeedMarkerKey(companyId))?.updatedAt)
            .isEqualTo(NOW)
        assertThat(db.companyPresetDao().getKeysByCompany(companyId)).isEqualTo(presetKeys)
        assertThat(db.syncOutboxDao().pending(limit = 100)).hasSize(outboxAfterFirst)
    }

    private fun fixtureDefinitions(): List<PresetDefinition> = listOf(
        PresetDefinition(
            key = "television", label = "Television", displayNoun = "TV",
            shopType = "electronics", group = "home_appliances", categorySlug = "televisions",
            aliases = emptyList(), keywords = emptyList(), fields = emptyList(),
            hasBrand = true, hasModelNo = true, modelNoRequired = false,
            defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
            defaultIsStockTracked = true, keyFields = emptyList(),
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

    private fun repository(
        seedCompanyDefaults: suspend (ShoppiDatabase, String) -> Unit = { _, _ -> },
    ): OnboardingRepository = OnboardingRepository(
        companyDao = db.companyDao(),
        localUserDao = db.localUserDao(),
        appSettingDao = db.appSettingDao(),
        accountRepository = AccountRepository(
            transactionRunner = TransactionRunner(dbProvider),
            outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
            passwordHasher = fakeHasher,
            clock = clock,
        ),
        clock = clock,
        database = db,
        seedCompanyDefaults = seedCompanyDefaults,
    )

    private fun draft(
        gstin: String? = "18ABCDE1234F1Z5",
        phone: String? = "9876543210",
        addressLine2: String? = "Floor 2",
        shopType: ShopType = ShopType.GROCERY,
    ): OnboardingDraft = OnboardingDraft(
        companyName = "Acme Traders",
        gstin = gstin,
        phone = phone,
        email = "user4@example.com",
        addressLine1 = "1 Market Street",
        addressLine2 = addressLine2,
        city = "Ahmedabad",
        state = "Gujarat",
        stateCode = "24",
        pincode = "380001",
        invoicePrefix = "ACME",
        shopType = shopType,
        adminDisplayName = "Alice Admin",
        adminUsername = "alice",
        adminEmail = "alice@example.com",
    )

    private suspend fun seedCompanyWithAlice() {
        seedCompany(
            id = SEED_COMPANY_ID,
            createdAt = 1L,
            onboardingCompletedAt = null,
            deletedAt = null,
        )
        db.localUserDao().insert(
            LocalUserEntity(
                id = SEED_USER_ID,
                companyId = SEED_COMPANY_ID,
                username = "alice",
                email = "alice@example.com",
                displayName = "Alice",
                role = "admin",
                passwordHash = "seed-hash",
                passwordSalt = "",
                passwordParams = "",
                isActive = true,
                failedAttempts = 0,
                lockedUntil = null,
                lastLoginAt = null,
                createdAt = 1L,
                updatedAt = 1L,
                rowVersion = 1L,
                deletedAt = null,
            ),
        )
    }

    private suspend fun seedCompany(
        id: String,
        createdAt: Long,
        onboardingCompletedAt: Long?,
        deletedAt: Long?,
    ) {
        db.companyDao().insert(
            CompanyEntity(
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
                shopType = null,
                onboardingCompletedAt = onboardingCompletedAt,
                cloudCompanyId = null,
                createdAt = createdAt,
                updatedAt = createdAt,
                rowVersion = 1L,
                deletedAt = deletedAt,
            ),
        )
    }

    private fun countRows(table: String): Int {
        db.query("SELECT COUNT(*) FROM " + table, null).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            return cursor.getInt(0)
        }
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private class FakePasswordHasher : PasswordHasher {
        override fun hash(password: CharArray): PasswordHash {
            require(password.isNotEmpty()) { "Password must not be empty" }
            return PasswordHash("fake-encoded-hash")
        }

        override fun verify(password: CharArray, encoded: String): Boolean = false
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val RAW_PASSWORD = "s3cret-passphrase"
        const val SEED_COMPANY_ID = "seed-company"
        const val SEED_USER_ID = "seed-user"
        const val DRAFT_KEY = "onboarding_draft_v1"
    }
}
