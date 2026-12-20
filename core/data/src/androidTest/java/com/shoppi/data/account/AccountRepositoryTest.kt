package com.shoppi.data.account

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.PasswordHash
import com.shoppi.data.auth.PasswordHasher
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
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
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
class AccountRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_account_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_account_test_" + suffix + ".db"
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
            // Best-effort cleanup; temp files are deleted below.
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
    fun createCompanyWithAdminPersistsCompanyAdminAndTwoOutboxRows() = runBlocking {
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(),
            admin = AdminDraft(
                displayName = "Alice Admin",
                username = "alice",
                email = "alice@example.com",
            ),
            password = RAW_PASSWORD.toCharArray(),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Success::class.java)
        val success = result as CreateAccountResult.Success
        assertThat(UUID.fromString(success.userId).toString()).isEqualTo(success.userId)
        assertThat(fakeHasher.lastPassword).isEqualTo(RAW_PASSWORD)

        val storedUser = db.localUserDao().findByIdentifier("alice")
        assertThat(storedUser).isNotNull()
        assertThat(storedUser!!.id).isEqualTo(success.userId)
        assertThat(storedUser.companyId).isNotEmpty()
        assertThat(storedUser.displayName).isEqualTo("Alice Admin")
        assertThat(storedUser.username).isEqualTo("alice")
        assertThat(storedUser.email).isEqualTo("alice@example.com")
        assertThat(storedUser.role).isEqualTo("admin")
        assertThat(storedUser.passwordHash).isEqualTo("fake-encoded-hash")
        assertThat(storedUser.passwordSalt).isEmpty()
        assertThat(storedUser.passwordParams).isEmpty()
        assertThat(storedUser.isActive).isTrue()
        assertThat(storedUser.failedAttempts).isEqualTo(0)
        assertThat(storedUser.lockedUntil).isNull()
        assertThat(storedUser.lastLoginAt).isNull()
        assertThat(storedUser.createdAt).isEqualTo(NOW)
        assertThat(storedUser.updatedAt).isEqualTo(NOW)
        assertThat(storedUser.rowVersion).isEqualTo(1L)
        assertThat(storedUser.deletedAt).isNull()

        val storedCompany = db.companyDao().getById(storedUser.companyId)
        assertThat(storedCompany).isNotNull()
        assertThat(storedCompany!!.name).isEqualTo("Acme Traders")
        assertThat(storedCompany.gstin).isEqualTo("18ABCDE1234F1Z5")
        assertThat(storedCompany.phone).isEqualTo("9876543210")
        assertThat(storedCompany.email).isEqualTo("user4@example.com")
        assertThat(storedCompany.addressLine1).isEqualTo("1 Market Street")
        assertThat(storedCompany.addressLine2).isEqualTo("Floor 2")
        assertThat(storedCompany.city).isEqualTo("Ahmedabad")
        assertThat(storedCompany.state).isEqualTo("Gujarat")
        assertThat(storedCompany.stateCode).isEqualTo("24")
        assertThat(storedCompany.pincode).isEqualTo("380001")
        assertThat(storedCompany.invoicePrefix).isEqualTo("ACME")
        assertThat(storedCompany.shopType).isEqualTo("electronics")
        assertThat(storedCompany.bankName).isNull()
        assertThat(storedCompany.bankAccountHolder).isNull()
        assertThat(storedCompany.bankAccountNumber).isNull()
        assertThat(storedCompany.bankBranch).isNull()
        assertThat(storedCompany.bankIfsc).isNull()
        assertThat(storedCompany.onboardingCompletedAt).isNull()
        assertThat(storedCompany.cloudCompanyId).isNull()
        assertThat(storedCompany.createdAt).isEqualTo(NOW)
        assertThat(storedCompany.updatedAt).isEqualTo(NOW)
        assertThat(storedCompany.rowVersion).isEqualTo(1L)
        assertThat(storedCompany.deletedAt).isNull()

        val pending = db.syncOutboxDao().pending(limit = 10)
        assertThat(pending).hasSize(2)
        assertThat(pending.map { it.entityType }).containsExactly("company", "user")
        val byType = pending.associateBy { it.entityType }
        val companyRow = byType.getValue("company")
        val userRow = byType.getValue("user")
        assertThat(companyRow.entityId).isEqualTo(storedCompany.id)
        assertThat(userRow.entityId).isEqualTo(storedUser.id)
        for (row in pending) {
            assertThat(row.opType).isEqualTo("UPSERT")
            assertThat(row.status).isEqualTo("PENDING")
            assertThat(row.baseRowVersion).isNull()
            assertThat(row.createdAt).isEqualTo(NOW)
            assertThat(row.error).isNull()
            assertThat(row.opId).isNotEmpty()
            assertThat(UUID.fromString(row.opId).toString()).isEqualTo(row.opId)
            // Payloads must never carry password material.
            assertThat(row.payloadJson.lowercase()).doesNotContain("password")
            assertThat(row.payloadJson).doesNotContain("fake-encoded-hash")
            assertThat(row.payloadJson).doesNotContain(RAW_PASSWORD)
            assertThat(JSONObject(row.payloadJson).optLong("rowVersion")).isEqualTo(1L)
        }
        val companyPayload = JSONObject(companyRow.payloadJson)
        assertThat(companyPayload.getString("id")).isEqualTo(storedCompany.id)
        assertThat(companyPayload.getString("name")).isEqualTo("Acme Traders")
        assertThat(companyPayload.getString("invoicePrefix")).isEqualTo("ACME")
        assertThat(companyPayload.optString("createdAt")).isEqualTo(NOW.toString())
        val userPayload = JSONObject(userRow.payloadJson)
        assertThat(userPayload.getString("id")).isEqualTo(storedUser.id)
        assertThat(userPayload.getString("companyId")).isEqualTo(storedCompany.id)
        assertThat(userPayload.getString("username")).isEqualTo("alice")
        assertThat(userPayload.getString("email")).isEqualTo("alice@example.com")
        assertThat(userPayload.getString("displayName")).isEqualTo("Alice Admin")
        assertThat(userPayload.getString("role")).isEqualTo("admin")
    }

    @Test
    fun duplicateUsernameCaseInsensitivelyRollsBackCompanyAndOutbox() = runBlocking {
        seedCompanyWithAlice()
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(name = "Other Traders"),
            admin = AdminDraft(
                displayName = "Alice Clone",
                username = "ALICE",
                email = "other@example.com",
            ),
            password = RAW_PASSWORD.toCharArray(),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Failure::class.java)
        val failure = result as CreateAccountResult.Failure
        assertThat(failure.reason).isEqualTo(CreateAccountFailure.DUPLICATE_USERNAME)
        assertThat(failure.message).doesNotContain(RAW_PASSWORD)
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("local_users")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.companyDao().getById(SEED_COMPANY_ID)?.name).isEqualTo("Seed Traders")
    }

    @Test
    fun duplicateEmailCaseInsensitivelyRollsBackCompanyAndOutbox() = runBlocking {
        seedCompanyWithAlice()
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(name = "Other Traders"),
            admin = AdminDraft(
                displayName = "Bob Clone",
                username = "bob",
                email = "ALICE@EXAMPLE.COM",
            ),
            password = RAW_PASSWORD.toCharArray(),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Failure::class.java)
        val failure = result as CreateAccountResult.Failure
        assertThat(failure.reason).isEqualTo(CreateAccountFailure.DUPLICATE_EMAIL)
        assertThat(failure.message).doesNotContain(RAW_PASSWORD)
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("local_users")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.companyDao().getById(SEED_COMPANY_ID)?.name).isEqualTo("Seed Traders")
    }

    @Test
    fun newUsernameCollidingWithExistingEmailFailsAsDuplicateEmailAndRollsBack() = runBlocking {
        seedCompanyWithAlice()
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(name = "Other Traders"),
            admin = AdminDraft(
                displayName = "Alice Email Clone",
                username = "ALICE@EXAMPLE.COM",
                email = "other@example.com",
            ),
            password = RAW_PASSWORD.toCharArray(),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Failure::class.java)
        val failure = result as CreateAccountResult.Failure
        // Pinned cross-column semantics: classified by the existing column
        // that matched (the seeded email), not by the draft field name.
        assertThat(failure.reason).isEqualTo(CreateAccountFailure.DUPLICATE_EMAIL)
        assertThat(failure.message).doesNotContain(RAW_PASSWORD)
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("local_users")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.companyDao().getById(SEED_COMPANY_ID)?.name).isEqualTo("Seed Traders")
    }

    @Test
    fun newEmailCollidingWithExistingUsernameFailsAsDuplicateUsernameAndRollsBack() = runBlocking {
        seedCompanyWithAlice()
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(name = "Other Traders"),
            admin = AdminDraft(
                displayName = "Bob Username Clone",
                username = "bob",
                email = "Alice",
            ),
            password = RAW_PASSWORD.toCharArray(),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Failure::class.java)
        val failure = result as CreateAccountResult.Failure
        // Pinned cross-column semantics: classified by the existing column
        // that matched (the seeded username), not by the draft field name.
        assertThat(failure.reason).isEqualTo(CreateAccountFailure.DUPLICATE_USERNAME)
        assertThat(failure.message).doesNotContain(RAW_PASSWORD)
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("local_users")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(countRows("sync_outbox")).isEqualTo(0)
        assertThat(db.companyDao().getById(SEED_COMPANY_ID)?.name).isEqualTo("Seed Traders")
    }

    @Test
    fun hasherFailureReturnsStorageAndWritesNothing() = runBlocking {
        fakeHasher.failure = IllegalStateException("argon2 unavailable")
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(),
            admin = AdminDraft(
                displayName = "Alice Admin",
                username = "alice",
                email = "alice@example.com",
            ),
            password = RAW_PASSWORD.toCharArray(),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Failure::class.java)
        val failure = result as CreateAccountResult.Failure
        assertThat(failure.reason).isEqualTo(CreateAccountFailure.STORAGE)
        assertThat(failure.message).isEqualTo("Could not create the account. Please try again.")
        assertThat(countRows("companies")).isEqualTo(0)
        assertThat(countRows("local_users")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    @Test
    fun emptyPasswordReturnsStorageAndWritesNothing() = runBlocking {
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(),
            admin = AdminDraft(
                displayName = "Alice Admin",
                username = "alice",
                email = "alice@example.com",
            ),
            password = CharArray(0),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Failure::class.java)
        val failure = result as CreateAccountResult.Failure
        assertThat(failure.reason).isEqualTo(CreateAccountFailure.STORAGE)
        assertThat(countRows("companies")).isEqualTo(0)
        assertThat(countRows("local_users")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }


    @Test
    fun paddedAdminIdentifiersAreTrimmedBeforeStorage() = runBlocking {
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(),
            admin = AdminDraft(
                displayName = "  Alice Admin  ",
                username = " alice ",
                email = " user2@example.com ",
            ),
            password = RAW_PASSWORD.toCharArray(),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Success::class.java)
        val success = result as CreateAccountResult.Success
        val storedUser = db.localUserDao().getById(success.userId)
        assertThat(storedUser).isNotNull()
        // Trimmed before storage; case is preserved.
        assertThat(storedUser!!.username).isEqualTo("alice")
        assertThat(storedUser.email).isEqualTo("user2@example.com")
        assertThat(storedUser.displayName).isEqualTo("Alice Admin")
        assertThat(db.localUserDao().findByIdentifier("alice")?.id).isEqualTo(success.userId)
    }

    @Test
    fun paddedDuplicateUsernameIsRejectedAfterTrimmingAndRollsBack() = runBlocking {
        seedCompanyWithAlice()
        val repository = repository()

        val result = repository.createCompanyWithAdmin(
            company = companyDraft(name = "Other Traders"),
            admin = AdminDraft(
                displayName = "Alice Clone",
                username = " alice ",
                email = "other@example.com",
            ),
            password = RAW_PASSWORD.toCharArray(),
        )

        assertThat(result).isInstanceOf(CreateAccountResult.Failure::class.java)
        val failure = result as CreateAccountResult.Failure
        assertThat(failure.reason).isEqualTo(CreateAccountFailure.DUPLICATE_USERNAME)
        assertThat(countRows("companies")).isEqualTo(1)
        assertThat(countRows("local_users")).isEqualTo(1)
        assertThat(countRows("sync_outbox")).isEqualTo(0)
    }

    @Test
    fun hashingRunsOnPasswordDispatcher() = runBlocking {
        val capturedNames = mutableListOf<String>()
        val hasher = object : PasswordHasher {
            override fun hash(password: CharArray): PasswordHash {
                // Coroutines debug mode may append " @coroutine#N".
                capturedNames += Thread.currentThread().name
                return PasswordHash("fake-encoded-hash")
            }
            override fun verify(password: CharArray, encoded: String): Boolean = false
        }
        val dispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "password-test")
        }.asCoroutineDispatcher()
        try {
            val result = repository(hasher, dispatcher).createCompanyWithAdmin(
                company = companyDraft(),
                admin = AdminDraft("Alice Admin", "alice", "alice@example.com"),
                password = RAW_PASSWORD.toCharArray(),
            )
            assertThat(result).isInstanceOf(CreateAccountResult.Success::class.java)
            assertThat(capturedNames).hasSize(1)
            assertThat(capturedNames.first()).startsWith("password-test")
        } finally {
            dispatcher.close()
        }
    }

    private fun repository(
        hasher: PasswordHasher = fakeHasher,
        passwordDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): AccountRepository = AccountRepository(
        transactionRunner = TransactionRunner(dbProvider),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        passwordHasher = hasher,
        clock = clock,
        passwordDispatcher = passwordDispatcher,
    )

    private fun companyDraft(name: String = "Acme Traders"): CompanyDraft = CompanyDraft(
        name = name,
        gstin = "18ABCDE1234F1Z5",
        phone = "9876543210",
        email = "user4@example.com",
        addressLine1 = "1 Market Street",
        addressLine2 = "Floor 2",
        city = "Ahmedabad",
        state = "Gujarat",
        stateCode = "24",
        pincode = "380001",
        invoicePrefix = "ACME",
        shopType = "electronics",
    )

    private suspend fun seedCompanyWithAlice() {
        db.companyDao().insert(
            CompanyEntity(
                id = SEED_COMPANY_ID,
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
                onboardingCompletedAt = null,
                cloudCompanyId = null,
                createdAt = 1L,
                updatedAt = 1L,
                rowVersion = 1L,
                deletedAt = null,
            ),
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
        var failure: Throwable? = null
        var lastPassword: String? = null

        override fun hash(password: CharArray): PasswordHash {
            lastPassword = String(password)
            failure?.let { throw it }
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
    }
}
