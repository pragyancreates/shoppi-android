package com.shoppi.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.security.DatabaseKeyManager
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

@RunWith(AndroidJUnit4::class)
class ReorderDefaultsRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_reorder_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_reorder_test_" + suffix + ".db"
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
    fun loadReturnsWebFactoryDefaultsWhenNothingStored() = runBlocking {
        assertThat(repository().load()).isEqualTo(ReorderDefaults.FACTORY)
        assertThat(ReorderDefaults.FACTORY.reorderPoint).isEqualTo(10.0)
        assertThat(ReorderDefaults.FACTORY.leadTimeDays).isEqualTo(7)
        assertThat(ReorderDefaults.FACTORY.safetyMultiplier).isEqualTo(1.5)
        assertThat(ReorderDefaults.FACTORY.orderQuantity).isEqualTo(25.0)
    }

    @Test
    fun saveThenLoadRoundtripsAndPersistsJsonUnderKey() = runBlocking {
        val repo = repository()
        val defaults = ReorderDefaults(
            reorderPoint = 12.0,
            leadTimeDays = 3,
            safetyMultiplier = 2.0,
            orderQuantity = 40.0,
        )

        val saved = repo.save(defaults)

        assertThat(saved).isTrue()
        assertThat(repo.load()).isEqualTo(defaults)
        val stored = db.appSettingDao().getByKey(KEY)
        assertThat(stored).isNotNull()
        assertThat(stored!!.updatedAt).isEqualTo(NOW)
        val json = JSONObject(stored.value)
        assertThat(json.optDouble("reorderPoint")).isEqualTo(12.0)
        assertThat(json.optInt("leadTimeDays")).isEqualTo(3)
        assertThat(json.optDouble("safetyMultiplier")).isEqualTo(2.0)
        assertThat(json.optDouble("orderQuantity")).isEqualTo(40.0)
    }

    @Test
    fun malformedStoredJsonFallsBackToFactoryDefaults() = runBlocking {
        db.appSettingDao().put(AppSettingEntity(key = KEY, value = "{not-json", updatedAt = NOW))

        assertThat(repository().load()).isEqualTo(ReorderDefaults.FACTORY)
    }

    @Test
    fun missingStoredFieldsFallBackToFactoryDefaults() = runBlocking {
        db.appSettingDao().put(AppSettingEntity(key = KEY, value = "{}", updatedAt = NOW))

        assertThat(repository().load()).isEqualTo(ReorderDefaults.FACTORY)
    }

    @Test
    fun outOfBoundsStoredValuesFallBackPerField() = runBlocking {
        db.appSettingDao().put(
            AppSettingEntity(
                key = KEY,
                value = JSONObject()
                    .put("reorderPoint", 5.0)
                    .put("leadTimeDays", 0)
                    .put("safetyMultiplier", 2.5)
                    .put("orderQuantity", 9.0)
                    .toString(),
                updatedAt = NOW,
            ),
        )

        assertThat(repository().load()).isEqualTo(
            ReorderDefaults(
                reorderPoint = 5.0,
                leadTimeDays = 7,
                safetyMultiplier = 2.5,
                orderQuantity = 9.0,
            ),
        )
    }

    @Test
    fun invalidSaveIsRejectedAndNothingIsPersisted() = runBlocking {
        val repo = repository()

        assertThat(
            repo.save(ReorderDefaults(reorderPoint = -1.0, leadTimeDays = 7, safetyMultiplier = 1.5, orderQuantity = 25.0)),
        ).isFalse()
        assertThat(
            repo.save(ReorderDefaults(reorderPoint = 10.0, leadTimeDays = 0, safetyMultiplier = 1.5, orderQuantity = 25.0)),
        ).isFalse()
        assertThat(
            repo.save(ReorderDefaults(reorderPoint = 10.0, leadTimeDays = 7, safetyMultiplier = 0.5, orderQuantity = 25.0)),
        ).isFalse()
        assertThat(
            repo.save(ReorderDefaults(reorderPoint = 10.0, leadTimeDays = 7, safetyMultiplier = 1.5, orderQuantity = 0.0)),
        ).isFalse()

        assertThat(db.appSettingDao().getByKey(KEY)).isNull()
        assertThat(repo.load()).isEqualTo(ReorderDefaults.FACTORY)
    }

    private fun repository(): ReorderDefaultsRepository = ReorderDefaultsRepository(
        appSettingDao = db.appSettingDao(),
        clock = clock,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val KEY = "reorder_defaults"
    }
}
