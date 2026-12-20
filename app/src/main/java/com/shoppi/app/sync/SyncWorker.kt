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
        val engine = provider.current() ?: return@withContext Result.success()
        val trigger = runCatching {
            SyncTrigger.valueOf(inputData.getString(SyncScheduling.KEY_TRIGGER) ?: SyncTrigger.PERIODIC.name)
        }.getOrDefault(SyncTrigger.PERIODIC)
        try {
            engine.runSyncPass(trigger)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.success()
        }
    }

    companion object {
        /** Test seam: instrumented tests inject a fake engine provider here. */
        @Volatile var provider: SyncEngineProvider = object : SyncEngineProvider {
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
