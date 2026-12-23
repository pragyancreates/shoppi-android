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
import androidx.work.await
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import com.shoppi.data.cloud.sync.SyncTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** M23 T8 WorkManager scheduling + trigger entry points. All enqueue paths
 * are no-ops unless the build is configured AND the tablet has an imported
 * link; the worker repeats that gate defensively. */
internal class ValidationEdge {
    private var validated = false
    fun update(value: Boolean): Boolean {
        val rising = value && !validated
        validated = value
        return rising
    }
}

object SyncScheduling {
    private val foregroundLock = Mutex()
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
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodicRequest(),
        )
    }

    internal fun periodicRequest() = PeriodicWorkRequestBuilder<SyncWorker>(
            PERIODIC_INTERVAL_MINUTES, TimeUnit.MINUTES,
        ).setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build(),
        ).setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS).build()

    internal fun expedite(trigger: SyncTrigger, sdk: Int) = trigger == SyncTrigger.MANUAL && sdk >= 31

    internal fun request(trigger: SyncTrigger) = OneTimeWorkRequestBuilder<SyncWorker>()
        .setInputData(workDataOf(KEY_TRIGGER to trigger.name))
        .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .apply {
            if (expedite(trigger, android.os.Build.VERSION.SDK_INT)) {
                setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
        }.build()

    suspend fun manualAndAwait(context: Context) {
        enqueueNow(context, SyncTrigger.MANUAL)?.await() ?: return
        withTimeoutOrNull(150_000L) {
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("$UNIQUE_NOW-manual")
                .first { infos ->
                    infos.isNotEmpty() && infos.all {
                        it.state.isFinished ||
                            (it.runAttemptCount > 0 && it.state == androidx.work.WorkInfo.State.ENQUEUED)
                    }
                }
        }
    }

    suspend fun enqueueNow(context: Context, trigger: SyncTrigger): androidx.work.Operation? {
        val deps = SyncGraph.schedulingDeps ?: return null
        if (!shouldEnqueue(deps.isConfigured(), deps.isEligible())) return null
        val name = if (trigger == SyncTrigger.MANUAL) "$UNIQUE_NOW-manual" else UNIQUE_NOW
        return WorkManager.getInstance(context).enqueueUniqueWork(
            name, ExistingWorkPolicy.KEEP, request(trigger),
        )
    }

    @Volatile private var connectivityRegistered = false

    /** Register the validated-internet callback exactly once per process. */
    fun onConnectivityRegained(context: Context) {
        if (connectivityRegistered) return
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private val edge = ValidationEdge()
            private var current: Network? = null
            override fun onAvailable(network: Network) {
                current = network
                edge.update(false)
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (network != current || !edge.update(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))) return
                triggerScope.launch { enqueueNow(context, SyncTrigger.CONNECTIVITY) }
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        // FIX R3: mark registered only after a real registration; a null
        // ConnectivityManager must leave this callable again.
        connectivityRegistered = true
    }

    /** Foreground trigger, throttled to one enqueue per [FOREGROUND_THROTTLE_MS]. */
    suspend fun onForegrounded(context: Context): Unit = foregroundLock.withLock {
        val deps = SyncGraph.schedulingDeps ?: return
        if (!deps.isConfigured()) return
        val now = System.currentTimeMillis()
        if (shouldThrottleForeground(now, deps.lastForegroundAt())) return
        enqueueNow(context, SyncTrigger.FOREGROUND)?.await() ?: return
        deps.stampForeground(now)
    }

    internal fun clearConnectivityGuardForTests() {
        connectivityRegistered = false
    }

    private val triggerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
