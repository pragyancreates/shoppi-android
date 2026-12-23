package com.shoppi.app.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.shoppi.data.cloud.sync.SyncEngine
import com.shoppi.data.cloud.sync.SyncTrigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** M23 T8 background sync worker. No engine (unconfigured/pre-init) is an
 * intentional no-op success; a contained engine failure is also success — the
 * 15-minute periodic schedule is the retry. Cancellation always propagates. */
class SyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val trigger = runCatching {
            SyncTrigger.valueOf(inputData.getString(SyncScheduling.KEY_TRIGGER) ?: SyncTrigger.PERIODIC.name)
        }.getOrDefault(SyncTrigger.PERIODIC)
        try {
            var retry = false
            provider.withEngine { retry = it.runSyncPass(trigger).retry }
            if (retry) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        /** Test seam: instrumented tests inject a fake engine provider here. */
        @Volatile var provider: SyncEngineProvider = object : SyncEngineProvider {
            override suspend fun withEngine(block: suspend (SyncEngine) -> Unit) {
                if (SyncGraph.engineProvider == null) current()
                SyncGraph.engineProvider?.withEngine(block)
            }
            override suspend fun current(): SyncEngine? {
                SyncGraph.engineProvider?.let { provider -> return provider.current() }
                // Wave #5: headless worker start — lazily initialize the process
                // graph (Application.onCreate normally already did) and retry.
                val context = SyncGraph.appContext ?: return null
                return try {
                    com.shoppi.app.di.initializeProcessAppGraph(context)
                    SyncGraph.engineProvider?.current()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }

        fun inputData(trigger: SyncTrigger) = workDataOf(SyncScheduling.KEY_TRIGGER to trigger.name)
    }
}
