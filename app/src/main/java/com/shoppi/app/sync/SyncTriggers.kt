package com.shoppi.app.sync

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** M23 T8 registration points. Called once from ShoppiApplication.onCreate.
 * All three registrations are guarded so a second Application creation cannot
 * double-seed periodic work, double-register the network callback or attach a
 * second lifecycle observer. */
object SyncTriggers {
    @Volatile private var registered = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun register(application: Application) {
        if (registered) return
        registered = true
        scope.launch { SyncScheduling.enqueuePeriodic(application) }
        SyncScheduling.onConnectivityRegained(application)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                scope.launch { SyncScheduling.onForegrounded(application) }
            }
        })
    }

    internal fun clearForTests() {
        registered = false
        SyncScheduling.clearConnectivityGuardForTests()
    }
}
