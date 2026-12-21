package com.shoppi.data.invoice

import com.shoppi.data.BuildConfig
import android.os.Trace
import java.util.concurrent.atomic.AtomicLong

/** Benchmark-only invoice paging counters. Labels never include bind values or identifiers. */
internal object InvoicePagingPerfTrace {
    private class Counters {
        val loadAttempts = AtomicLong()
        val loadOutcomes = AtomicLong()
        val loadAllAttempts = AtomicLong()
        val loadAllOutcomes = AtomicLong()
        val rowsFetched = AtomicLong()
        val rowsReturned = AtomicLong()
    }

    private val counters =
        if (BuildConfig.INVOICE_PAGING_PERF_PROBES) Counters() else null

    private fun event(name: String, counter: AtomicLong, count: Int? = null) {
        val sequence = counter.incrementAndGet()
        val suffix = if (count == null) "" else ".count=$count"
        Trace.beginSection("invoice.paging.$name#$sequence$suffix")
        Trace.endSection()
        android.util.Log.i("ShoppiProbe", "invoice.paging.$name#$sequence$suffix")
    }

    fun loadAttempt() {
        val active = counters ?: return
        event("load.attempt", active.loadAttempts)
    }

    fun loadOutcome(outcome: String) {
        val active = counters ?: return
        event("load.outcome.$outcome", active.loadOutcomes)
    }

    fun loadAllAttempt() {
        val active = counters ?: return
        event("loadAll.attempt", active.loadAllAttempts)
    }

    fun loadAllOutcome(outcome: String) {
        val active = counters ?: return
        event("loadAll.outcome.$outcome", active.loadAllOutcomes)
    }

    fun rowsFetched(count: Int) {
        val active = counters ?: return
        event("rows.fetched", active.rowsFetched, count.coerceAtLeast(0))
    }

    fun rowsReturned(count: Int) {
        val active = counters ?: return
        event("rows.returned", active.rowsReturned, count.coerceAtLeast(0))
    }
}
