package com.shoppi.app.sync

import com.shoppi.data.cloud.sync.SyncEngine

/** Process-wide provider seam: workers resolve the engine through this, tests
 * substitute a fake. Production wires it once from AppGraph when configured. */
interface SyncEngineProvider {
    suspend fun current(): SyncEngine?
    suspend fun withEngine(block: suspend (SyncEngine) -> Unit) {
        current()?.let { block(it) }
    }
}

/** Scheduling decisions need build config + link truth + the foreground stamp,
 * all owned by AppGraph. Kept as a seam so JVM/instrumented tests can supply
 * pure fakes without a live Supabase or a real WorkManager database. */
interface SyncSchedulingDeps {
    fun isConfigured(): Boolean
    suspend fun isEligible(): Boolean
    suspend fun lastForegroundAt(): Long?
    suspend fun stampForeground(nowMillis: Long)
}

/**
 * The AppGraph holder accessible to WorkManager workers and lifecycle hooks.
 * The existing AppGraphHolder in MainActivity is an AndroidViewModel scoped to
 * the activity, which a worker cannot reach; this process-wide holder is the
 * worker-visible counterpart. Null until AppGraph.init() completes: a worker
 * that fires before init (or in an unconfigured build) is an intentional no-op.
 */
object SyncGraph {
    @Volatile var engineProvider: SyncEngineProvider? = null
    @Volatile var schedulingDeps: SyncSchedulingDeps? = null
    /** Wave #5: process application context set by ShoppiApplication.onCreate for headless workers. */
    @Volatile var appContext: android.content.Context? = null

    internal fun clearForTests() {
        engineProvider = null
        schedulingDeps = null
    }
}
