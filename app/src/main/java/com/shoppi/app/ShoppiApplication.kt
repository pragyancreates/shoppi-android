package com.shoppi.app

import android.app.Application
import com.shoppi.app.di.initializeProcessAppGraph
import com.shoppi.app.sync.SyncGraph
import com.shoppi.app.sync.SyncTriggers
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class ShoppiApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.BUILD_TYPE == "benchmark") {
            System.setProperty(
                "shoppi.benchmark.denyAnalytics",
                getSharedPreferences("benchmark", MODE_PRIVATE).getBoolean("denyAnalytics", false).toString(),
            )
        }
        // Wave #5 headless WorkManager: expose the process context and start
        // process-wide AppGraph init here (not only MainActivity) so
        // SyncGraph.engineProvider/schedulingDeps are installed even when a
        // worker starts with no Activity. Idempotent with MainActivity's init.
        SyncGraph.appContext = applicationContext
        appScope.launch {
            try {
                initializeProcessAppGraph(this@ShoppiApplication)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort; the worker's lazy provider / next trigger retries.
            }
        }
        // M23 T8: periodic seed + validated-connectivity callback + foreground
        // observer. Guarded for double registration; all enqueue paths are
        // no-ops until AppGraph.init() supplies the configured/build + link deps.
        SyncTriggers.register(this)
    }
}
