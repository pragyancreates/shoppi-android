package com.shoppi.feature.analytics

import android.os.SystemClock
import android.util.Log

/** Benchmark process only. A superseding selection invalidates the pending draw. */
internal object RangeProbe {
    private var generation = 0
    @Volatile private var pending: Selection? = null
    private data class Selection(val id: Int, val days: Int, val start: Long)

    fun select(days: Int) {
        pending = Selection(++generation, days, SystemClock.elapsedRealtimeNanos())
        mark("select", days)
    }

    fun mark(event: String, days: Int) {
        val sample = pending?.takeIf { it.days == days } ?: return
        val elapsed = SystemClock.elapsedRealtimeNanos() - sample.start
        Log.i("ShoppiProbe", "range=${sample.id} days=$days event=$event ns=$elapsed thread=${Thread.currentThread().name}")
        if (event == "draw") pending = null
    }
}
