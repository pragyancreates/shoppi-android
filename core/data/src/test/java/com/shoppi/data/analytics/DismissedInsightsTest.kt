package com.shoppi.data.analytics

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.model.analytics.InsightDismissKind
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * M19 Task 5: dismissed-insights store over a fake AppSettingDao
 * (JVM tier, NotificationPrefsTest precedent). Persists a JSON
 * string array under insight_dismissed:{userId}:{companyId}:{kind.wire};
 * missing/corrupt payloads read as empty, never crash (spec 5.7/Dv2).
 */
class DismissedInsightsTest {

    @Test
    fun saveThenLoadRoundTrips(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        val repo = repository(dao)
        val keys = setOf("item-1:5000:30000", "item-2:0:1000")

        repo.save(USER, COMPANY, InsightDismissKind.REORDER, keys)

        assertThat(repo.load(USER, COMPANY, InsightDismissKind.REORDER)).isEqualTo(keys)
    }

    @Test
    fun missingKeyLoadsEmpty(): Unit = runBlocking {
        val dao = FakeAppSettingDao()

        assertThat(repository(dao).load(USER, COMPANY, InsightDismissKind.ANOMALY)).isEmpty()
    }

    @Test
    fun corruptJsonLoadsEmpty(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        val repo = repository(dao)
        repo.save(USER, COMPANY, InsightDismissKind.REORDER, setOf("k1"))

        dao.put(
            AppSettingEntity(
                key = KEY_REORDER,
                value = "{not-json",
                updatedAt = NOW,
            ),
        )
        assertThat(repo.load(USER, COMPANY, InsightDismissKind.REORDER)).isEmpty()

        dao.put(
            AppSettingEntity(
                key = KEY_REORDER,
                value = """{"k1":true}""",
                updatedAt = NOW,
            ),
        )
        assertThat(repo.load(USER, COMPANY, InsightDismissKind.REORDER)).isEmpty()
    }

    @Test
    fun nonStringArrayElementsAreSkipped(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        dao.put(
            AppSettingEntity(
                key = KEY_REORDER,
                value = """["a",1,true,"b"]""",
                updatedAt = NOW,
            ),
        )

        assertThat(repository(dao).load(USER, COMPANY, InsightDismissKind.REORDER))
            .containsExactly("a", "b")
    }

    @Test
    fun keyFormatAndScopingByUserCompanyAndKind(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        val repo = repository(dao)

        repo.save(USER, COMPANY, InsightDismissKind.REORDER, setOf("item-1:5000:30000"))
        repo.save(USER, COMPANY, InsightDismissKind.ANOMALY, setOf("quantity_spike-m1"))

        assertThat(dao.store.keys).containsExactly(KEY_REORDER, KEY_ANOMALY).inOrder()
        assertThat(repo.load("user-2", COMPANY, InsightDismissKind.REORDER)).isEmpty()
        assertThat(repo.load(USER, "company-2", InsightDismissKind.REORDER)).isEmpty()
        assertThat(repo.load(USER, COMPANY, InsightDismissKind.ANOMALY))
            .containsExactly("quantity_spike-m1")
    }

    @Test
    fun saveUnionsWithStoredSetAndStampsClock(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        val repo = repository(dao)

        repo.save(USER, COMPANY, InsightDismissKind.REORDER, setOf("k1", "k2"))
        repo.save(USER, COMPANY, InsightDismissKind.REORDER, setOf("k3"))

        // Additive (M19 final-review fix 1): the second save must not
        // drop k1/k2 the way the old whole-set replace did.
        assertThat(repo.load(USER, COMPANY, InsightDismissKind.REORDER))
            .containsExactly("k1", "k2", "k3")
        val stored = dao.store[KEY_REORDER]
        assertThat(stored).isNotNull()
        assertThat(stored!!.updatedAt).isEqualTo(NOW)
        assertThat(stored.value).contains("k3")
    }

    @Test
    fun twoWritersWholeSnapshotsUnionWithoutLosingKeys(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        val repo = repository(dao)

        // Cross-VM sequence from finding 1: Dashboard saves its cached
        // snapshot, then Insights (which never loaded Dashboard's key)
        // saves its own whole snapshot, then Dashboard dismisses again.
        repo.save(USER, COMPANY, InsightDismissKind.REORDER, setOf("dashboard-key"))
        repo.save(USER, COMPANY, InsightDismissKind.REORDER, setOf("insights-key"))
        repo.save(
            USER, COMPANY, InsightDismissKind.REORDER,
            setOf("dashboard-key", "dashboard-key-2"),
        )

        assertThat(repo.load(USER, COMPANY, InsightDismissKind.REORDER))
            .containsExactly("dashboard-key", "insights-key", "dashboard-key-2")
    }

    @Test
    fun concurrentishSequentialSavesDoNotLoseKeys(): Unit = runBlocking {
        val dao = FakeAppSettingDao()
        val repo = repository(dao)

        val saves = listOf(
            async { repo.save(USER, COMPANY, InsightDismissKind.ANOMALY, setOf("a1")) },
            async { repo.save(USER, COMPANY, InsightDismissKind.ANOMALY, setOf("a2")) },
            async { repo.save(USER, COMPANY, InsightDismissKind.ANOMALY, setOf("a3", "a1")) },
        )
        saves.awaitAll()

        assertThat(repo.load(USER, COMPANY, InsightDismissKind.ANOMALY))
            .containsExactly("a1", "a2", "a3")
    }

    private fun repository(dao: FakeAppSettingDao): DefaultDismissedInsightsRepository =
        DefaultDismissedInsightsRepository(appSettingDao = dao, clock = FakeClock(NOW))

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
        const val USER = "user-1"
        const val COMPANY = "company-1"
        const val KEY_REORDER = "insight_dismissed:user-1:company-1:reorder"
        const val KEY_ANOMALY = "insight_dismissed:user-1:company-1:anomaly"
    }
}
