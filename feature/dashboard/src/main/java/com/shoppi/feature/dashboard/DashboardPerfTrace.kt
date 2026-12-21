package com.shoppi.feature.dashboard

import android.os.Trace
import java.util.concurrent.atomic.AtomicLong

/**
 * Temporary benchmark-only dashboard markers. Event sequence numbers are
 * deterministic within the process and labels deliberately exclude user data.
 */
internal object DashboardPerfTrace {
    private class Counters {
        val resume = AtomicLong()
        val poCountsLoad = AtomicLong()
        val dismissalLoad = AtomicLong()
        val insightRecomputeRequest = AtomicLong()
        val insightRecomputeStart = AtomicLong()
        val insightPublish = AtomicLong()
    }

    // Disabled variants allocate no AtomicLong instances and perform no increments.
    private val counters =
        if (BuildConfig.DASHBOARD_PERF_PROBES) Counters() else null

    private fun event(name: String, counter: AtomicLong) {
        val sequence = counter.incrementAndGet()
        Trace.beginSection("$name#$sequence")
        Trace.endSection()
    }

    fun resume() {
        val active = counters ?: return
        event("dashboard.resume", active.resume)
    }

    fun poCountsLoad() {
        val active = counters ?: return
        event("dashboard.loadPoCounts", active.poCountsLoad)
    }

    fun dismissalLoad() {
        val active = counters ?: return
        event("dashboard.dismissalLoad", active.dismissalLoad)
    }

    fun insightRecomputeRequest() {
        val active = counters ?: return
        event("dashboard.recomputeInsights.request", active.insightRecomputeRequest)
    }

    fun insightRecomputeStart() {
        val active = counters ?: return
        event("dashboard.recomputeInsights.start", active.insightRecomputeStart)
    }

    fun insightPublish() {
        val active = counters ?: return
        event("dashboard.recomputeInsights.publish", active.insightPublish)
    }
}
