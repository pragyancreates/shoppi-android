package com.shoppi.data.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.UserMutationResult
import com.shoppi.data.user.UserRepository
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
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
class AuthRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var databaseName: String
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: FakeClock
    private lateinit var hasher: FakePasswordHasher
    private lateinit var repository: AuthRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_auth_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_auth_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = FakeClock(now = NOW)
        hasher = FakePasswordHasher()
        db = runBlocking { dbProvider.database() }
        repository = authRepository(hasher)
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        if (::keyManager.isInitialized) {
            try {
                runBlocking { keyManager.clearForTests() }
            } catch (_: Exception) {
                // Best-effort cleanup; temp files are deleted below.
            }
        }
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        if (::dataStoreFile.isInitialized) {
            dataStoreFile.delete()
        }
    }

    @Test
    fun successfulLoginResetsCountersAndStampsLastLogin() = runBlocking {
        seedUser(failedAttempts = 3, lockedUntil = NOW - 1_000L)

        val password = CORRECT_PASSWORD.toCharArray()
        val result = repository.login("alice", password)

        assertThat(result).isEqualTo(LoginResult.Success(USER_ID))
        assertThat(String(password)).isEqualTo(CORRECT_PASSWORD)
        assertThat(hasher.verifyCalls).isEqualTo(1)
        assertThat(hasher.lastEncoded).isEqualTo("fake-hash")
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(0)
        assertThat(stored?.lockedUntil).isNull()
        assertThat(stored?.lastLoginAt).isEqualTo(NOW)
        assertThat(stored?.updatedAt).isEqualTo(NOW)
        assertThat(stored?.rowVersion).isEqualTo(2L)
    }

    @Test
    fun unknownIdentifierReturnsInvalidCredentialsWithoutVerifying() = runBlocking {
        seedUser()

        val result = repository.login("unknown-user", CORRECT_PASSWORD.toCharArray())

        assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        assertThat(hasher.verifyCalls).isEqualTo(0)
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(0)
        assertThat(stored?.rowVersion).isEqualTo(1L)
    }

    @Test
    fun wrongPasswordReturnsInvalidCredentialsAndIncrementsFailedAttempts() = runBlocking {
        seedUser()

        val result = repository.login("alice", WRONG_PASSWORD.toCharArray())

        assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        assertThat(hasher.verifyCalls).isEqualTo(1)
        assertThat(hasher.lastEncoded).isEqualTo("fake-hash")
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(1)
        assertThat(stored?.lockedUntil).isNull()
        assertThat(stored?.lastLoginAt).isNull()
        assertThat(stored?.updatedAt).isEqualTo(NOW)
        assertThat(stored?.rowVersion).isEqualTo(2L)
    }

    @Test
    fun inactiveUserReturnsInvalidCredentialsWithoutVerifying() = runBlocking {
        seedUser(isActive = false, failedAttempts = 2, rowVersion = 3L)

        val result = repository.login("alice", CORRECT_PASSWORD.toCharArray())

        assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        assertThat(hasher.verifyCalls).isEqualTo(0)
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(2)
        assertThat(stored?.rowVersion).isEqualTo(3L)
        assertThat(stored?.lastLoginAt).isNull()
    }

    @Test
    fun fifthWrongPasswordLocksForThirtySeconds() = runBlocking {
        seedUser()

        repeat(4) {
            val result = repository.login("alice", WRONG_PASSWORD.toCharArray())
            assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        }
        val fifth = repository.login("alice", WRONG_PASSWORD.toCharArray())

        assertThat(fifth).isEqualTo(LoginResult.Locked(NOW + 30_000L))
        assertThat(hasher.verifyCalls).isEqualTo(5)
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(5)
        assertThat(stored?.lockedUntil).isEqualTo(NOW + 30_000L)
        assertThat(stored?.rowVersion).isEqualTo(6L)
    }

    @Test
    fun lockedUserWithCorrectPasswordIsRejectedWithoutVerifying() = runBlocking {
        seedUser(failedAttempts = 5, lockedUntil = NOW + 60_000L, rowVersion = 6L)

        val result = repository.login("alice", CORRECT_PASSWORD.toCharArray())

        assertThat(result).isEqualTo(LoginResult.Locked(NOW + 60_000L))
        assertThat(hasher.verifyCalls).isEqualTo(0)
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(5)
        assertThat(stored?.lockedUntil).isEqualTo(NOW + 60_000L)
        assertThat(stored?.rowVersion).isEqualTo(6L)
        assertThat(stored?.lastLoginAt).isNull()
    }

    @Test
    fun correctPasswordSucceedsAfterLockExpires() = runBlocking {
        seedUser(failedAttempts = 5, lockedUntil = NOW + 30_000L, rowVersion = 6L)
        clock.now = NOW + 30_001L

        val result = repository.login("alice", CORRECT_PASSWORD.toCharArray())

        assertThat(result).isEqualTo(LoginResult.Success(USER_ID))
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(0)
        assertThat(stored?.lockedUntil).isNull()
        assertThat(stored?.lastLoginAt).isEqualTo(NOW + 30_001L)
        assertThat(stored?.rowVersion).isEqualTo(7L)
    }

    @Test
    fun correctPasswordSucceedsAtExactLockExpiry() = runBlocking {
        // lockedUntil == now is expired: the lock check is strictly
        // lockedUntil > now, so equality must not lock the user out.
        seedUser(failedAttempts = 5, lockedUntil = NOW, rowVersion = 6L)

        val result = repository.login("alice", CORRECT_PASSWORD.toCharArray())

        assertThat(result).isEqualTo(LoginResult.Success(USER_ID))
        assertThat(hasher.verifyCalls).isEqualTo(1)
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(0)
        assertThat(stored?.lockedUntil).isNull()
        assertThat(stored?.lastLoginAt).isEqualTo(NOW)
        assertThat(stored?.rowVersion).isEqualTo(7L)
    }

    @Test
    fun loginIsCaseInsensitiveForUsernameAndEmail() = runBlocking {
        seedUser(username = "Alice", email = "ALICE@EXAMPLE.COM")

        val byUsername = repository.login("alice", CORRECT_PASSWORD.toCharArray())
        val byEmail = repository.login("alice@example.com", CORRECT_PASSWORD.toCharArray())

        assertThat(byUsername).isEqualTo(LoginResult.Success(USER_ID))
        assertThat(byEmail).isEqualTo(LoginResult.Success(USER_ID))
        assertThat(hasher.verifyCalls).isEqualTo(2)
    }

    @Test
    fun emptyPasswordIsAFailedAttemptWithoutVerifying() = runBlocking {
        seedUser()

        val result = repository.login("alice", CharArray(0))

        assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        assertThat(hasher.verifyCalls).isEqualTo(0)
        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(1)
    }

    @Test
    fun lockoutDurationDoublesAfterExpiryUntilThreeHundredSecondCap() = runBlocking {
        seedUser(failedAttempts = 5, lockedUntil = NOW + 30_000L, rowVersion = 6L)

        // Attempt 6 after the 30s lock expires: 30s * 2^(6-5) = 60s.
        clock.now = NOW + 30_001L
        val sixth = repository.login("alice", WRONG_PASSWORD.toCharArray())
        val sixthLockUntil = clock.now + 60_000L
        assertThat(sixth).isEqualTo(LoginResult.Locked(sixthLockUntil))

        // Attempt 7: 30s * 2^(7-5) = 120s.
        clock.now = sixthLockUntil + 1L
        val seventh = repository.login("alice", WRONG_PASSWORD.toCharArray())
        val seventhLockUntil = clock.now + 120_000L
        assertThat(seventh).isEqualTo(LoginResult.Locked(seventhLockUntil))

        // Attempt 8: 30s * 2^(8-5) = 240s, still below the cap.
        clock.now = seventhLockUntil + 1L
        val eighth = repository.login("alice", WRONG_PASSWORD.toCharArray())
        val eighthLockUntil = clock.now + 240_000L
        assertThat(eighth).isEqualTo(LoginResult.Locked(eighthLockUntil))

        // Attempt 9: 30s * 2^(9-5) = 480s, capped at 300s.
        clock.now = eighthLockUntil + 1L
        val ninth = repository.login("alice", WRONG_PASSWORD.toCharArray())
        val ninthLockUntil = clock.now + 300_000L
        assertThat(ninth).isEqualTo(LoginResult.Locked(ninthLockUntil))

        // Attempt 10 stays at the 300s cap.
        clock.now = ninthLockUntil + 1L
        val tenth = repository.login("alice", WRONG_PASSWORD.toCharArray())
        assertThat(tenth).isEqualTo(LoginResult.Locked(clock.now + 300_000L))

        val stored = db.localUserDao().findByIdentifier("alice")
        assertThat(stored?.failedAttempts).isEqualTo(10)
        assertThat(stored?.lockedUntil).isEqualTo(clock.now + 300_000L)
    }


    @Test
    fun loginTrimsPaddedIdentifier() = runBlocking {
        seedUser()

        val byUsername = repository.login("  alice  ", CORRECT_PASSWORD.toCharArray())
        val byEmail = repository.login("\talice@example.com ", CORRECT_PASSWORD.toCharArray())

        assertThat(byUsername).isEqualTo(LoginResult.Success(USER_ID))
        assertThat(byEmail).isEqualTo(LoginResult.Success(USER_ID))
        assertThat(hasher.verifyCalls).isEqualTo(2)
    }

    @Test
    fun passwordResetDuringVerificationRejectsOldPassword() = runBlocking {
        seedUser()
        val mutatingHasher = MutatingPasswordHasher()
        val userRepo = userRepository(mutatingHasher)
        mutatingHasher.onFirstVerify = {
            val resetResult = runBlocking {
                userRepo.resetPassword(USER_ID, USER_ID, NEW_PASSWORD.toCharArray())
            }
            assertThat(resetResult).isEqualTo(UserMutationResult.Success)
        }
        val authRepo = authRepository(mutatingHasher)

        val result = authRepo.login("alice", CORRECT_PASSWORD.toCharArray())

        // The hash changed while verify() was in flight; the stale
        // successful login must be rejected, not overwrite the new hash.
        assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        val stored = db.localUserDao().getById(USER_ID)
        assertThat(stored).isNotNull()
        assertThat(stored!!.passwordHash).isEqualTo("hash-of-" + NEW_PASSWORD)
        assertThat(
            mutatingHasher.matches(NEW_PASSWORD.toCharArray(), stored.passwordHash),
        ).isTrue()
        assertThat(
            mutatingHasher.matches(CORRECT_PASSWORD.toCharArray(), stored.passwordHash),
        ).isFalse()
        // Seed (1) -> resetPassword (2); the rejected login writes nothing.
        assertThat(stored.rowVersion).isEqualTo(2L)
        assertThat(stored.failedAttempts).isEqualTo(0)
        assertThat(stored.lastLoginAt).isNull()
    }

    @Test
    fun deactivationDuringVerificationRejectsLogin() = runBlocking {
        seedUser()
        val mutatingHasher = MutatingPasswordHasher()
        mutatingHasher.onFirstVerify = {
            runBlocking {
                val current = db.localUserDao().getById(USER_ID)!!
                db.localUserDao().update(
                    current.copy(
                        isActive = false,
                        updatedAt = NOW,
                        rowVersion = current.rowVersion + 1,
                    ),
                )
            }
        }
        val authRepo = authRepository(mutatingHasher)

        val result = authRepo.login("alice", CORRECT_PASSWORD.toCharArray())

        assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        val stored = db.localUserDao().getById(USER_ID)
        assertThat(stored).isNotNull()
        assertThat(stored!!.isActive).isFalse()
        assertThat(stored.failedAttempts).isEqualTo(0)
        assertThat(stored.lastLoginAt).isNull()
        // Seed (1) -> deactivation (2); the rejected login writes nothing.
        assertThat(stored.rowVersion).isEqualTo(2L)
    }

    @Test
    fun lockDuringVerificationRejectsLogin() = runBlocking {
        seedUser()
        val mutatingHasher = MutatingPasswordHasher()
        mutatingHasher.onFirstVerify = {
            runBlocking {
                val current = db.localUserDao().getById(USER_ID)!!
                db.localUserDao().update(
                    current.copy(
                        lockedUntil = NOW + 60_000L,
                        updatedAt = NOW,
                        rowVersion = current.rowVersion + 1,
                    ),
                )
            }
        }
        val authRepo = authRepository(mutatingHasher)

        val result = authRepo.login("alice", CORRECT_PASSWORD.toCharArray())

        // The pre-verify lock check saw no lock, but the in-transaction
        // revalidation must reject and must not clear the fresh lock.
        assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        val stored = db.localUserDao().getById(USER_ID)
        assertThat(stored).isNotNull()
        assertThat(stored!!.lockedUntil).isEqualTo(NOW + 60_000L)
        assertThat(stored.failedAttempts).isEqualTo(0)
        assertThat(stored.lastLoginAt).isNull()
        // Seed (1) -> lock (2); the rejected login writes nothing.
        assertThat(stored.rowVersion).isEqualTo(2L)
    }

    @Test
    fun passwordResetDuringFailedAttemptDoesNotIncrementResetAccount() = runBlocking {
        seedUser()
        val mutatingHasher = MutatingPasswordHasher()
        val userRepo = userRepository(mutatingHasher)
        mutatingHasher.onFirstVerify = {
            val resetResult = runBlocking {
                userRepo.resetPassword(USER_ID, USER_ID, NEW_PASSWORD.toCharArray())
            }
            assertThat(resetResult).isEqualTo(UserMutationResult.Success)
        }
        val authRepo = authRepository(mutatingHasher)

        // Wrong password exercises the failed-attempt transaction.
        val result = authRepo.login("alice", WRONG_PASSWORD.toCharArray())

        assertThat(result).isEqualTo(LoginResult.InvalidCredentials)
        val stored = db.localUserDao().getById(USER_ID)
        assertThat(stored).isNotNull()
        assertThat(stored!!.passwordHash).isEqualTo("hash-of-" + NEW_PASSWORD)
        // The counter must not be bumped on an account whose hash
        // changed during verification.
        assertThat(stored.failedAttempts).isEqualTo(0)
        assertThat(stored.lockedUntil).isNull()
        assertThat(stored.lastLoginAt).isNull()
        // Seed (1) -> resetPassword (2); the rejected write leaves it at 2.
        assertThat(stored.rowVersion).isEqualTo(2L)
    }

    @Test
    fun verificationRunsOnPasswordDispatcher() = runBlocking {
        seedUser()
        val capturedNames = mutableListOf<String>()
        val hasher = object : PasswordHasher {
            override fun hash(password: CharArray): PasswordHash = PasswordHash("fake-hash")
            override fun verify(password: CharArray, encoded: String): Boolean {
                // Coroutines debug mode may append " @coroutine#N".
                capturedNames += Thread.currentThread().name
                return true
            }
        }
        val dispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "password-test")
        }.asCoroutineDispatcher()
        try {
            val result = authRepository(hasher, dispatcher)
                .login("alice", CORRECT_PASSWORD.toCharArray())
            assertThat(result).isEqualTo(LoginResult.Success(USER_ID))
            assertThat(capturedNames).hasSize(1)
            assertThat(capturedNames.first()).startsWith("password-test")
        } finally {
            dispatcher.close()
        }
    }

    private fun authRepository(
        hasher: PasswordHasher,
        passwordDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): AuthRepository = AuthRepository(
        transactionRunner = TransactionRunner(dbProvider),
        localUserDao = db.localUserDao(),
        passwordHasher = hasher,
        clock = clock,
        passwordDispatcher = passwordDispatcher,
    )

    private fun userRepository(hasher: PasswordHasher): UserRepository = UserRepository(
        transactionRunner = TransactionRunner(dbProvider),
        localUserDao = db.localUserDao(),
        passwordHasher = hasher,
        clock = clock,
        softDelete = SoftDelete(clock),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
    )

    private suspend fun seedUser(
        username: String = "alice",
        email: String = "alice@example.com",
        isActive: Boolean = true,
        failedAttempts: Int = 0,
        lockedUntil: Long? = null,
        rowVersion: Long = 1L,
    ) {
        db.companyDao().insert(company(id = COMPANY_ID))
        db.localUserDao().insert(
            user(
                id = USER_ID,
                companyId = COMPANY_ID,
                username = username,
                email = email,
                isActive = isActive,
                failedAttempts = failedAttempts,
                lockedUntil = lockedUntil,
                rowVersion = rowVersion,
            ),
        )
    }

    private fun company(id: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Acme Traders",
        gstin = "18ABCDE1234F1Z5",
        phone = null,
        email = null,
        addressLine1 = null,
        addressLine2 = null,
        city = null,
        state = null,
        stateCode = null,
        pincode = null,
        invoicePrefix = "A/",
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
    )

    private fun user(
        id: String,
        companyId: String,
        username: String,
        email: String,
        isActive: Boolean,
        failedAttempts: Int,
        lockedUntil: Long?,
        rowVersion: Long,
    ): LocalUserEntity = LocalUserEntity(
        id = id,
        companyId = companyId,
        username = username,
        email = email,
        displayName = "Alice",
        role = "admin",
        passwordHash = "fake-hash",
        passwordSalt = "salt",
        passwordParams = "params",
        isActive = isActive,
        failedAttempts = failedAttempts,
        lockedUntil = lockedUntil,
        lastLoginAt = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = rowVersion,
        deletedAt = null,
    )

    private class FakeClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }


    private class MutatingPasswordHasher : PasswordHasher {
        var onFirstVerify: (() -> Unit)? = null
        private var firstVerifyDone = false

        override fun hash(password: CharArray): PasswordHash =
            PasswordHash("hash-of-" + String(password))

        override fun verify(password: CharArray, encoded: String): Boolean {
            if (!firstVerifyDone) {
                firstVerifyDone = true
                onFirstVerify?.invoke()
            }
            // Verdict as if checked against the pre-mutation hash: only
            // the original password is accepted, whatever the action did.
            return String(password) == "correct"
        }

        fun matches(password: CharArray, encoded: String): Boolean =
            encoded == "hash-of-" + String(password)
    }

    private class FakePasswordHasher : PasswordHasher {
        var verifyCalls: Int = 0
        var lastEncoded: String? = null

        override fun hash(password: CharArray): PasswordHash = PasswordHash("fake-hash")

        override fun verify(password: CharArray, encoded: String): Boolean {
            verifyCalls++
            lastEncoded = encoded
            return String(password) == "correct"
        }
    }

    private companion object {
        const val COMPANY_ID = "company-auth"
        const val USER_ID = "user-1"
        const val NOW = 1_700_000_000_000L
        const val CORRECT_PASSWORD = "correct"
        const val NEW_PASSWORD = "new-password"
        const val WRONG_PASSWORD = "wrong"
    }
}
