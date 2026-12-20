package com.shoppi.data.cloud

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.TestDataStores
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.sync.SyncStateRepository
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device test: the cloud session JSON lives only inside the SQLCipher DB's
 * `sync_state` table (spec §6.1), never in plaintext preferences.
 *
 * Uses a throwaway encrypted Room DB with the same key manager/provider as the
 * production app; all payloads are synthetic (no tokens, no real emails).
 */
@RunWith(AndroidJUnit4::class)
class CloudSessionStoreTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var testDataStores: TestDataStores
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase

    private val clock = object : Clock {
        override fun nowMillis(): Long = NOW
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dataStoreFile = File(context.cacheDir, "shoppi_cloud_session_test_" + System.nanoTime() + ".preferences_pb")
        databaseName = "shoppi_cloud_session_test_" + System.nanoTime() + ".db"
        testDataStores = TestDataStores()
        keyManager = DatabaseKeyManager(testDataStores.create(dataStoreFile))
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        db = runBlocking { dbProvider.database() }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
        context.deleteDatabase(databaseName)
        val path = context.getDatabasePath(databaseName).path
        File("$path-journal").delete()
        File("$path-wal").delete()
        File("$path-shm").delete()
        runBlocking { keyManager.clearForTests() }
        testDataStores.close()
        dataStoreFile.delete()
    }

    @Test
    fun saveThenLoadThenClearRoundTripsOverEncryptedSyncState() = runBlocking {
        val store = CloudSessionStore(db.syncStateDao(), clock)
        assertThat(store.load()).isNull()

        store.save(SYNTHETIC_SESSION_JSON)

        assertThat(store.load()).isEqualTo(SYNTHETIC_SESSION_JSON)
        val row = db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_SESSION)
        assertThat(row).isNotNull()
        assertThat(row!!.value).isEqualTo(SYNTHETIC_SESSION_JSON)
        assertThat(row.updatedAt).isEqualTo(NOW)

        store.clear()

        assertThat(store.load()).isNull()
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_SESSION)).isNull()
    }

    @Test
    fun overwritingSessionReplacesValueAndStampsClock() = runBlocking {
        val store = CloudSessionStore(db.syncStateDao(), clock)
        store.save("first")
        store.save("second")

        assertThat(store.load()).isEqualTo("second")
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_SESSION)!!.updatedAt).isEqualTo(NOW)
    }

    @Test
    fun pkceVerifierUsesSeparateSyncStateKeyFromSession() = runBlocking {
        val sessionStore = CloudSessionStore(db.syncStateDao(), clock)
        val verifierStore = CloudSessionStore(db.syncStateDao(), clock, CloudSessionStore.KEY_PKCE_VERIFIER)
        sessionStore.save(SYNTHETIC_SESSION_JSON)
        verifierStore.save("synthetic-code-verifier")

        assertThat(sessionStore.load()).isEqualTo(SYNTHETIC_SESSION_JSON)
        assertThat(verifierStore.load()).isEqualTo("synthetic-code-verifier")
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_SESSION)!!.value)
            .isEqualTo(SYNTHETIC_SESSION_JSON)
        assertThat(db.syncStateDao().getByKey(CloudSessionStore.KEY_PKCE_VERIFIER)!!.value)
            .isEqualTo("synthetic-code-verifier")

        verifierStore.clear()
        assertThat(verifierStore.load()).isNull()
        assertThat(sessionStore.load()).isEqualTo(SYNTHETIC_SESSION_JSON)
    }

    @Test
    fun storeCoexistsWithExistingSyncStateConsumers() = runBlocking {
        val repo = SyncStateRepository(db.syncStateDao(), clock)
        repo.put("cloud_company_id", "synthetic-company")
        val store = CloudSessionStore(db.syncStateDao(), clock)
        store.save(SYNTHETIC_SESSION_JSON)

        assertThat(repo.get("cloud_company_id")).isEqualTo("synthetic-company")
        assertThat(store.load()).isEqualTo(SYNTHETIC_SESSION_JSON)
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SYNTHETIC_SESSION_JSON = """{"access_token":"dummy","refresh_token":"dummy"}"""
    }
}
