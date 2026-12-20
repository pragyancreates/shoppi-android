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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PresetPreferencesRepositoryTest {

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
        dataStoreFile = File(context.cacheDir, "shoppi_preset_prefs_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_preset_prefs_test_" + suffix + ".db"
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
    fun loadAndObserveReturnEmptyWhenNothingStored() = runBlocking {
        val repository = repository()

        assertThat(repository.loadDisabledKeys()).isEmpty()
        assertThat(repository.observeDisabledKeys().first()).isEmpty()
    }

    @Test
    fun disablingPersistsJsonArrayUnderPresetDisabledKeysAndRoundtrips() = runBlocking {
        val repository = repository()

        repository.setEnabled("television", enabled = false)
        repository.setEnabled("rice_atta_dal", enabled = false)

        assertThat(repository.loadDisabledKeys()).containsExactly("television", "rice_atta_dal")
        assertThat(repository.observeDisabledKeys().first())
            .containsExactly("television", "rice_atta_dal")

        val stored = db.appSettingDao().getByKey(KEY)
        assertThat(stored).isNotNull()
        assertThat(stored!!.updatedAt).isEqualTo(NOW)
        val array = JSONArray(stored.value)
        assertThat(array.length()).isEqualTo(2)
        assertThat(array.getString(0)).isEqualTo("television")
        assertThat(array.getString(1)).isEqualTo("rice_atta_dal")
    }

    @Test
    fun reEnablingRemovesOnlyThatKeyAndDisablingTwiceIsIdempotent() = runBlocking {
        val repository = repository()
        repository.setEnabled("television", enabled = false)
        repository.setEnabled("television", enabled = false)
        repository.setEnabled("pen", enabled = false)
        assertThat(repository.loadDisabledKeys()).containsExactly("television", "pen")

        repository.setEnabled("television", enabled = true)

        assertThat(repository.loadDisabledKeys()).containsExactly("pen")
        repository.setEnabled("pen", enabled = true)
        assertThat(repository.loadDisabledKeys()).isEmpty()
        assertThat(repository.observeDisabledKeys().first()).isEmpty()
    }

    @Test
    fun corruptStoredValueLoadsEmptyAndNextDisableRepairsIt(): Unit = runBlocking {
        db.appSettingDao().put(AppSettingEntity(key = KEY, value = "{not-json", updatedAt = NOW))
        val repository = repository()

        assertThat(repository.loadDisabledKeys()).isEmpty()
        assertThat(repository.observeDisabledKeys().first()).isEmpty()

        repository.setEnabled("pen", enabled = false)

        assertThat(repository.loadDisabledKeys()).containsExactly("pen")
    }

    @Test
    fun nonArrayAndMixedArrayStoredValuesLoadTolerantly(): Unit = runBlocking {
        val repository = repository()
        db.appSettingDao().put(AppSettingEntity(key = KEY, value = "{}", updatedAt = NOW))
        assertThat(repository.loadDisabledKeys()).isEmpty()

        db.appSettingDao().put(
            AppSettingEntity(key = KEY, value = "[1, \"pen\", true]", updatedAt = NOW),
        )
        assertThat(repository.loadDisabledKeys()).containsExactly("pen")
    }

    @Test
    fun setEnabledTouchesOnlyTheDisabledSetAndIgnoresBlankKeys() = runBlocking {
        val repository = repository()
        db.appSettingDao().put(
            AppSettingEntity(key = "reorder_defaults", value = "{\"reorderPoint\":10.0}", updatedAt = 7L),
        )
        db.appSettingDao().put(AppSettingEntity(key = KEY, value = "[\"pen\"]", updatedAt = 7L))

        repository.setEnabled("  ", enabled = false)
        repository.setEnabled("pen", enabled = false)

        assertThat(repository.loadDisabledKeys()).containsExactly("pen")
        val other = db.appSettingDao().getByKey("reorder_defaults")
        assertThat(other!!.value).isEqualTo("{\"reorderPoint\":10.0}")
        assertThat(other.updatedAt).isEqualTo(7L)
    }

    private fun repository(): PresetPreferencesRepository = PresetPreferencesRepository(
        appSettingDao = db.appSettingDao(),
        clock = clock,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val KEY = "preset_disabled_keys"
    }
}
