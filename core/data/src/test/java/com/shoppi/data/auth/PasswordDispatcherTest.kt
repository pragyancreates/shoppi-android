package com.shoppi.data.auth

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.account.AccountRepository
import com.shoppi.data.account.AdminDraft
import com.shoppi.data.account.CompanyDraft
import com.shoppi.data.account.CreateAccountFailure
import com.shoppi.data.account.CreateAccountResult
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.UserDraft
import com.shoppi.data.user.UserFailure
import com.shoppi.data.user.UserMutationResult
import com.shoppi.data.user.UserRepository
import com.shoppi.database.dao.LocalUserDao
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.Executors

/**
 * JVM evidence that Argon2 hashing/verification runs on the injected
 * password dispatcher, not on the calling (main/test) thread.
 *
 * The three repositories are constructed with fakes; the capturing
 * hasher records Thread.currentThread().name and then throws a private
 * marker so the call returns before any Room/SQLCipher transaction is
 * opened. No Android framework or database behaviour is exercised, so
 * these tests run on the JVM. The equivalent instrumented tests in
 * core/data/src/androidTest exercise the same seam against real Room.
 */
class PasswordDispatcherTest {

    @Test
    fun authRepositoryVerifiesOnPasswordDispatcher() {
        val dispatcher = namedDispatcher()
        val captured = mutableListOf<String>()
        val hasher = object : PasswordHasher {
            override fun hash(password: CharArray): PasswordHash = PasswordHash("unused")
            override fun verify(password: CharArray, encoded: String): Boolean {
                captured += Thread.currentThread().name
                throw AbortAtHasher()
            }
        }
        val dao = fakeLocalUserDao()
        val repository = AuthRepository(
            transactionRunner = dummyTransactionRunner(),
            localUserDao = dao,
            passwordHasher = hasher,
            clock = FakeClock(),
            passwordDispatcher = dispatcher,
        )

        try {
            assertThrows(AbortAtHasher::class.java) {
                runBlocking { repository.login("alice", "correct".toCharArray()) }
            }
            assertThat(captured).hasSize(1)
            // Coroutines in debug mode appends " @coroutine#N" to the thread name.
            assertThat(captured.first()).startsWith("password-test")
            assertThat(captured.first()).isNotEqualTo(Thread.currentThread().name)
        } finally {
            dispatcher.close()
        }
    }

    @Test
    fun accountRepositoryHashesOnPasswordDispatcher() {
        val dispatcher = namedDispatcher()
        val captured = mutableListOf<String>()
        val hasher = object : PasswordHasher {
            override fun hash(password: CharArray): PasswordHash {
                captured += Thread.currentThread().name
                throw AbortAtHasher()
            }
            override fun verify(password: CharArray, encoded: String): Boolean = false
        }
        val clock = FakeClock()
        val repository = AccountRepository(
            transactionRunner = dummyTransactionRunner(),
            outboxWriter = OutboxWriter({ throw UnsupportedOperationException() }, clock),
            passwordHasher = hasher,
            clock = clock,
            passwordDispatcher = dispatcher,
        )

        try {
            val result = runBlocking {
                repository.createCompanyWithAdmin(
                    company = CompanyDraft(
                        name = "Acme", gstin = null, phone = null, email = null,
                        addressLine1 = null, addressLine2 = null, city = null,
                        state = null, stateCode = null, pincode = null,
                        invoicePrefix = "A/", shopType = null,
                    ),
                    admin = AdminDraft("Alice", "alice", "alice@example.com"),
                    password = "correct".toCharArray(),
                )
            }
            assertThat(result).isInstanceOf(CreateAccountResult.Failure::class.java)
            assertThat((result as CreateAccountResult.Failure).reason)
                .isEqualTo(CreateAccountFailure.STORAGE)
            assertThat(captured).hasSize(1)
            assertThat(captured.first()).startsWith("password-test")
        } finally {
            dispatcher.close()
        }
    }

    @Test
    fun userRepositoryHashesOnPasswordDispatcher() {
        val dispatcher = namedDispatcher()
        val captured = mutableListOf<String>()
        val hasher = object : PasswordHasher {
            override fun hash(password: CharArray): PasswordHash {
                captured += Thread.currentThread().name
                throw AbortAtHasher()
            }
            override fun verify(password: CharArray, encoded: String): Boolean = false
        }
        val clock = FakeClock()
        val repository = UserRepository(
            transactionRunner = dummyTransactionRunner(),
            localUserDao = fakeLocalUserDao(),
            passwordHasher = hasher,
            clock = clock,
            softDelete = SoftDelete(clock),
            outboxWriter = OutboxWriter({ throw UnsupportedOperationException() }, clock),
            passwordDispatcher = dispatcher,
        )

        try {
            val added = runBlocking {
                repository.addUser(
                    "actor", UserDraft("Bob", "bob", "bob@example.com", com.shoppi.model.auth.Role.ADMIN),
                    "correct".toCharArray(),
                )
            }
            assertThat(added).isEqualTo(UserMutationResult.Failure(UserFailure.STORAGE, "Could not save user. Please try again."))

            val reset = runBlocking {
                repository.resetPassword("actor", "target", "correct".toCharArray())
            }
            assertThat(reset).isEqualTo(UserMutationResult.Failure(UserFailure.STORAGE, "Could not save user. Please try again."))

            assertThat(captured).hasSize(2)
            captured.forEach { assertThat(it).startsWith("password-test") }
        } finally {
            dispatcher.close()
        }
    }

    private fun namedDispatcher(): ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { r -> Thread(r, "password-test") }
            .asCoroutineDispatcher()

    private fun fakeLocalUserDao(): LocalUserDao = object : LocalUserDao {
        override suspend fun insert(user: LocalUserEntity) = Unit
        override suspend fun getById(id: String): LocalUserEntity? = null
        override fun observeActiveRole(id: String): Flow<String?> = MutableStateFlow(null)
        override suspend fun findByIdentifier(identifier: String): LocalUserEntity? = user()
        // M22/M23 cloud sync additions to LocalUserDao: unused by the
        // dispatcher test, kept as no-ops so the fake satisfies the interface.
        override suspend fun findByCloudUserId(cloudUserId: String): LocalUserEntity? = null
        override suspend fun findByCloudUserIdIncludingTombstoned(cloudUserId: String): LocalUserEntity? = null
        override fun observeUsers(companyId: String): Flow<List<LocalUserEntity>> =
            MutableStateFlow(emptyList())
        override suspend fun getFirstAdminUserIdForCompany(companyId: String): String? = null
        override suspend fun countActiveAdmins(companyId: String): Int = 0
        override suspend fun update(user: LocalUserEntity) = Unit
        override suspend fun upsert(user: LocalUserEntity) = Unit
    }

    private fun user(): LocalUserEntity = LocalUserEntity(
        id = "user-1", companyId = "company-1", username = "alice",
        email = "alice@example.com", displayName = "Alice", role = "admin",
        passwordHash = "stored-hash", passwordSalt = "", passwordParams = "",
        isActive = true, failedAttempts = 0, lockedUntil = null, lastLoginAt = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun dummyTransactionRunner(): TransactionRunner {
        // inTransaction is never reached: the capturing hasher aborts first.
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
        }
        return TransactionRunner(
            AppDatabaseProvider(context, DatabaseKeyManager(FakeDataStore()), "unused.db"),
        )
    }

    private class FakeDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    private class FakeClock : Clock {
        override fun nowMillis(): Long = 1_700_000_000_000L
    }

    private class AbortAtHasher : RuntimeException("test marker - no passwords logged")
}
