package com.shoppi.data.notification

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.model.dashboard.NotificationPrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * M18 Task 2: notification prefs load/save over a fake AppSettingDao
 * (JVM tier). Pins the ReorderDefaultsRepository parse pattern:
 * per-field fallback to FACTORY on missing/malformed/non-boolean
 * values, updatedAt from the clock.
 */
class NotificationPrefsTest {

    @Test
    fun absentKeyLoadsFactory(): Unit = runBlocking {
        val dao = FakeAppSettingDao()

        assertThat(repository(dao).loadPrefs()).isEqualTo(NotificationPrefs.FACTORY)
        assertThat(NotificationPrefs.FACTORY).isEqualTo(
            NotificationPrefs(lowStock = true, zeroStock = true, poReminder = true, poOverdue = true),
        )
    }

    @Test
    fun partialJsonFallsBackPerField(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        dao.put(
            AppSettingEntity(
                key = KEY,
                value = """{"lowStock":false,"poOverdue":false}""",
                updatedAt = NOW,
            ),
        )

        assertThat(repository(dao).loadPrefs()).isEqualTo(
            NotificationPrefs(lowStock = false, zeroStock = true, poReminder = true, poOverdue = false),
        )
    }

    @Test
    fun garbageJsonLoadsFactory(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        dao.put(AppSettingEntity(key = KEY, value = "{not-json", updatedAt = NOW))

        assertThat(repository(dao).loadPrefs()).isEqualTo(NotificationPrefs.FACTORY)
    }

    @Test
    fun nonBooleanFieldFallsBackPerField(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        dao.put(
            AppSettingEntity(
                key = KEY,
                value = """{"lowStock":"no","zeroStock":false}""",
                updatedAt = NOW,
            ),
        )

        assertThat(repository(dao).loadPrefs()).isEqualTo(
            NotificationPrefs(lowStock = true, zeroStock = false, poReminder = true, poOverdue = true),
        )
    }

    @Test
    fun saveThenLoadRoundTripsAndStampsClock(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        val repo = repository(dao)
        val prefs = NotificationPrefs(
            lowStock = false,
            zeroStock = true,
            poReminder = false,
            poOverdue = true,
        )

        repo.savePrefs(prefs)

        assertThat(repo.loadPrefs()).isEqualTo(prefs)
        val stored = dao.store[KEY]
        assertThat(stored).isNotNull()
        assertThat(stored!!.updatedAt).isEqualTo(NOW)
        assertThat(stored.value).contains("\"lowStock\":false")
        assertThat(stored.value).contains("\"zeroStock\":true")
        assertThat(stored.value).contains("\"poReminder\":false")
        assertThat(stored.value).contains("\"poOverdue\":true")
    }

    private fun repository(dao: FakeAppSettingDao): DefaultNotificationRepository =
        DefaultNotificationRepository(appSettingDao = dao, clock = FakeClock(NOW))

    private class FakeClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private class FakeAppSettingDao : AppSettingDao {
        val store = mutableMapOf<String, AppSettingEntity>()

        override suspend fun getByKey(key: String): AppSettingEntity? = store[key]

        override fun observeByKey(key: String): Flow<AppSettingEntity?> = flowOf(store[key])

        override suspend fun put(setting: AppSettingEntity) {
            store[setting.key] = setting
        }

        override suspend fun deleteByKey(key: String) {
            store.remove(key)
        }
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val KEY = "notification_prefs"
    }
}
