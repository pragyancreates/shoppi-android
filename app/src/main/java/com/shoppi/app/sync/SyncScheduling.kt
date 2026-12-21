package com.shoppi.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.shoppi.data.cloud.sync.SyncTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** M23 T8 WorkManager scheduling + trigger entry points. All enqueue paths
 * are no-ops unless the build is configured AND the tablet has an imported
 * link; the worker repeats that gate defensively. */
object SyncScheduling {
    const val PERIODIC_INTERVAL_MINUTES = 15L
    const val UNIQUE_PERIODIC = "m23-sync-periodic"
    const val UNIQUE_NOW = "m23-sync"
    const val KEY_TRIGGER = "m23_sync_trigger"
    const val FOREGROUND_THROTTLE_MS = 5L * 60 * 1000L

    /** Pure eligibility decision (JVM-testable): both gates must pass. */
    fun shouldEnqueue(configured: Boolean, eligible: Boolean): Boolean = configured && eligible

    /** Pure foreground throttle decision (JVM-testable): first call always runs. */
    fun shouldThrottleForeground(now: Long, lastAt: Long?, minIntervalMs: Long = FOREGROUND_THROTTLE_MS): Boolean =
        lastAt != null && now - lastAt < minIntervalMs

    suspend fun enqueuePeriodic(context: Context) {
        val deps = SyncGraph.schedulingDeps ?: return
        if (!shouldEnqueue(deps.isConfigured(), deps.isEligible())) return
        val request = PeriodicWorkRequestBuilder<SyncWorker>(
            PERIODIC_INTERVAL_MINUTES, TimeUnit.MINUTES,
        ).setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
        ).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request,
        )
    }

    /** Public API Task 9's Sync-now button calls (MANUAL). Unique REPLACE coalesces. */
    suspend fun enqueueNow(context: Context, trigger: SyncTrigger): androidx.work.Operation? {
        val deps = SyncGraph.schedulingDeps ?: return null
        if (!shouldEnqueue(deps.isConfigured(), deps.isEligible())) return null
        // Expedited one-time request deliberately has NO constraints: WorkManager
        // rejects expedited work with constraints. The connectivity trigger is
        // gated by the validated-network callback; the worker contains failures.
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf(KEY_TRIGGER to trigger.name))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        return WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_NOW, ExistingWorkPolicy.REPLACE, request,
        )
    }

    @Volatile private var connectivityRegistered = false

    /** Register the validated-internet callback exactly once per process. */
    fun onConnectivityRegained(context: Context) {
        if (connectivityRegistered) return
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = manager.getNetworkCapabilities(network)
                if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) return
                triggerScope.launch { enqueueNow(context, SyncTrigger.CONNECTIVITY) }
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        // FIX R3: mark registered only after a real registration; a null
        // ConnectivityManager must leave this callable again.
        connectivityRegistered = true
    }

    /** Foreground trigger, throttled to one enqueue per [FOREGROUND_THROTTLE_MS]. */
    suspend fun onForegrounded(context: Context) {
        val deps = SyncGraph.schedulingDeps ?: return
        if (!deps.isConfigured()) return
        val now = System.currentTimeMillis()
        if (shouldThrottleForeground(now, deps.lastForegroundAt())) return
        deps.stampForeground(now)
        enqueueNow(context, SyncTrigger.FOREGROUND)
    }

    internal fun clearConnectivityGuardForTests() {
        connectivityRegistered = false
    }

    private val triggerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
