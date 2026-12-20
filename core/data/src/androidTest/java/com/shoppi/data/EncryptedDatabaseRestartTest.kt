package com.shoppi.data

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.ShoppiDatabaseFactory
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Restart-persistence proof for the encrypted database.
 *
 * This simulates a process restart within a single instrumented test
 * process: the first [DatabaseKeyManager], its DataStore instance, and
 * the first Room/SQLCipher database are all discarded (the DataStore
 * scope is cancelled so its single-instance registration is released,
 * as process death would), then a fresh manager and database are
 * reconstructed solely from the persisted DataStore file and the
 * AndroidKeyStore wrapping key. No literal process kill is performed,
 * and nothing in-memory is carried over except the two backing stores
 * (the DataStore file on disk and the Keystore alias) that survive a
 * real restart.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedDatabaseRestartTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var databaseName: String
    private val scopes = mutableListOf<CoroutineScope>()
    private var secondManager: DatabaseKeyManager? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_restart_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_restart_test_" + suffix + ".db"
    }

    @After
    fun tearDown() {
        secondManager?.let { manager ->
            try {
                runBlocking { manager.clearForTests() }
            } catch (_: Exception) {
                // Best-effort cleanup; the temp file is deleted below.
            }
        }
        scopes.forEach { scope -> scope.cancel() }
        scopes.clear()
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        dataStoreFile.delete()
    }

    @Test
    fun freshManagerReopensSameEncryptedFileAndWrongKeyFails() {
        // Phase 1: create the key and the encrypted database, insert a
        // marker company and user, then close everything.
        val scope1 = newDataStoreScope()
        val dataStore1: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = scope1, produceFile = { dataStoreFile })
        val manager1 = DatabaseKeyManager(dataStore1)
        val key1 = runBlocking { manager1.getOrCreateKey() }
        assertThat(key1.size).isEqualTo(32)

        val firstDb = ShoppiDatabaseFactory.create(context, key1, databaseName)
        try {
            runBlocking {
                firstDb.companyDao().insert(company(id = COMPANY_ID))
                firstDb.localUserDao().insert(
                    user(id = USER_ID, companyId = COMPANY_ID),
                )
            }
        } finally {
            firstDb.close()
        }

        // The file on disk must not be a plaintext SQLite database.
        val dbFile = context.getDatabasePath(databaseName)
        assertThat(dbFile.exists()).isTrue()
        val header = dbFile.inputStream().use { input ->
            val buffer = ByteArray(PLAINTEXT_HEADER.size)
            var read = 0
            while (read < buffer.size) {
                val count = input.read(buffer, read, buffer.size - read)
                if (count < 0) break
                read += count
            }
            buffer.copyOf(read)
        }
        assertThat(header.size).isEqualTo(PLAINTEXT_HEADER.size)
        assertThat(header.toList()).isNotEqualTo(PLAINTEXT_HEADER.toList())

        // Discard all in-memory state from phase 1, as process death would.
        scope1.cancel()
        runBlocking { scope1.coroutineContext[Job]?.join() }

        // Phase 2: a fresh DataStore + key manager over the same file
        // must unwrap the identical key and reopen the same database.
        val scope2 = newDataStoreScope()
        val dataStore2: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = scope2, produceFile = { dataStoreFile })
        val manager2 = DatabaseKeyManager(dataStore2).also { secondManager = it }
        val key2 = runBlocking { manager2.getOrCreateKey() }
        assertThat(key2.toList()).isEqualTo(key1.toList())

        val reopenedDb = ShoppiDatabaseFactory.create(context, key2, databaseName)
        try {
            val company = runBlocking { reopenedDb.companyDao().getById(COMPANY_ID) }
            assertThat(company?.name).isEqualTo("Acme Traders")
            val user = runBlocking { reopenedDb.localUserDao().findByIdentifier("alice") }
            assertThat(user?.id).isEqualTo(USER_ID)
        } finally {
            reopenedDb.close()
        }

        // Phase 3: flipping one key byte must fail to open/query the file.
        // Observed type: android.database.sqlite.SQLiteException (from the
        // SQLCipher open helper beneath Room), matching the direct
        // SQLCipher wrong-key test in DatabaseKeyManagerTest.
        val wrongKey = key2.copyOf().also { candidate ->
            candidate[0] = (candidate[0].toInt() xor 0x01).toByte()
        }
        val wrongDb = ShoppiDatabaseFactory.create(context, wrongKey, databaseName)
        try {
            assertThrows(SQLiteException::class.java) {
                runBlocking { wrongDb.companyDao().getById(COMPANY_ID) }
            }
        } finally {
            try {
                wrongDb.close()
            } catch (_: Exception) {
                // The failed open may have left nothing to close.
            }
        }
    }

    private fun newDataStoreScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes.add(it) }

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

    private fun user(id: String, companyId: String): LocalUserEntity = LocalUserEntity(
        id = id,
        companyId = companyId,
        username = "alice",
        email = "alice@example.com",
        displayName = "Alice",
        role = "admin",
        passwordHash = "hash",
        passwordSalt = "salt",
        passwordParams = "params",
        isActive = true,
        failedAttempts = 0,
        lockedUntil = null,
        lastLoginAt = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private companion object {
        const val COMPANY_ID = "company-restart"
        const val USER_ID = "user-restart"
        val PLAINTEXT_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    }
}
