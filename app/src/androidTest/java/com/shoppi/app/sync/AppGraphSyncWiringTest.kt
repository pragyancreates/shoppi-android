package com.shoppi.app.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.di.AppGraph
import com.shoppi.data.cloud.CloudSessionStore
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * M23 T8 wiring pin: the engine holder and scheduling deps exist exactly when
 * the build is cloud-configured. local.properties presence is build-variant
 * dependent; this test asserts the branch matching THIS test APK's BuildConfig.
 */
@RunWith(AndroidJUnit4::class)
class AppGraphSyncWiringTest {
    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private lateinit var databaseName: String
    private lateinit var keyStoreFileName: String

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        databaseName = "shoppi_syncgraph_test_$suffix.db"
        keyStoreFileName = "shoppi_syncgraph_test_$suffix.preferences_pb"
        graph = AppGraph(context, databaseName, keyStoreFileName)
        SyncGraph.clearForTests()
    }

    @After fun tearDown() {
        try { WorkManager.getInstance(context).cancelUniqueWork(SyncScheduling.UNIQUE_PERIODIC).getResult().get() } catch (_: Exception) {}
        try { runBlocking { graph.databaseProvider.closeForRestore() } } catch (_: Exception) {}
        try { context.deleteDatabase(databaseName) } catch (_: Exception) {}
        val path = context.getDatabasePath(databaseName).path
        File(path).delete(); File("$path-journal").delete()
        File("$path-wal").delete(); File("$path-shm").delete()
        File(File(context.filesDir, "datastore"), keyStoreFileName).delete()
        SyncGraph.clearForTests()
    }

    /**
     * FIX R1 pin: a store that was linked BEFORE this init (the upgraded
     * pre-M23 case) must seed periodic work during init itself — Application
     * onCreate's seed cannot, because schedulingDeps is not published yet.
     */
    @Test fun initWithLinkedStoreSeedsPeriodicWork(): Unit = runBlocking {
        if (!graph.isCloudConfigured()) return@runBlocking // unconfigured build: no cloud work
        WorkManager.getInstance(context).cancelUniqueWork(SyncScheduling.UNIQUE_PERIODIC).getResult().get()

        // Stage link + session through a seed graph over the SAME encrypted DB.
        val seedGraph = AppGraph(context, databaseName, keyStoreFileName)
        seedGraph.init()
        seedGraph.syncStateDao.put(SyncStateEntity("cloud_session", "session-json", 0L))
        seedGraph.syncStateDao.put(
            SyncStateEntity(CloudSessionStore.KEY_CLOUD_COMPANY_ID, "cloud-company-1", 0L),
        )
        seedGraph.databaseProvider.closeForRestore()

        // Fresh init now sees the staged link and must enqueue periodic work.
        graph.init()
        val infos: List<WorkInfo> = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(SyncScheduling.UNIQUE_PERIODIC).get()
        assertThat(infos).hasSize(1)
        assertThat(infos[0].state).isEqualTo(WorkInfo.State.ENQUEUED)
    }

    @Test fun failedBootstrapWithholdsProvidersUntilRetry(): Unit = runBlocking {
        org.junit.Assume.assumeTrue(graph.isCloudConfigured())
        val failure = java.io.IOException()
        val result = runCatching {
            graph.start(allowFirstInstall = true) {
                check(SyncGraph.engineProvider == null && SyncGraph.schedulingDeps == null)
                throw failure
            }
        }
        check(result.exceptionOrNull() === failure)
        check(SyncGraph.engineProvider == null && SyncGraph.schedulingDeps == null)
        val worker = androidx.work.testing.TestListenableWorkerBuilder.from(context, SyncWorker::class.java).build()
        assertThat(worker.doWork()).isEqualTo(androidx.work.ListenableWorker.Result.success())
        check(SyncGraph.engineProvider == null && SyncGraph.schedulingDeps == null)
        val company = graph.start(allowFirstInstall = false)
        check(!company.completed && !company.exists)
        check(SyncGraph.engineProvider?.current() != null && SyncGraph.schedulingDeps != null)

        com.shoppi.app.seedCompletedCompany(graph)
        graph.databaseProvider.closeForRestore()
        SyncGraph.clearForTests()
        graph = AppGraph(context, databaseName, keyStoreFileName)
        val replay = graph.start(allowFirstInstall = false)
        check(replay.exists && replay.completed)
        check(graph.sessionManager.state.value !is com.shoppi.data.auth.SessionState.Unlocked)
    }

    @Test fun unresolvedRecoveryBlocksGraphWorkerAndScheduling() = runBlocking {
        graph.init()
        org.junit.Assume.assumeTrue(graph.isCloudConfigured())
        val engine = checkNotNull(SyncGraph.engineProvider)
        val scheduling = checkNotNull(SyncGraph.schedulingDeps)
        val marker = graph.databaseProvider.restoreMarkerFile()
        try {
            check(marker.createNewFile())
            check(runCatching { graph.init() }.isFailure)
            check(engine.current() == null)
            engine.withEngine { error("recovery bypass") }
            check(!scheduling.isEligible())
            scheduling.stampForeground(42)
            check(scheduling.lastForegroundAt() == null)
            val worker = androidx.work.testing.TestListenableWorkerBuilder.from(context, SyncWorker::class.java).build()
            assertThat(worker.doWork()).isEqualTo(androidx.work.ListenableWorker.Result.success())
        } finally {
            marker.delete()
        }
        check(scheduling.lastForegroundAt() != 42L)
    }

    @Test fun engineHolderMatchesConfiguredBuild() = runBlocking {
        graph.init()

        if (graph.isCloudConfigured()) {
            assertThat(SyncGraph.engineProvider).isNotNull()
            assertThat(SyncGraph.engineProvider!!.current()).isNotNull()
            assertThat(SyncGraph.schedulingDeps).isNotNull()
            assertThat(SyncGraph.schedulingDeps!!.isConfigured()).isTrue()
        } else {
            assertThat(SyncGraph.engineProvider).isNull()
            assertThat(SyncGraph.schedulingDeps).isNull()
        }
    }
}
