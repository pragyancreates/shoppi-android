package com.shoppi.feature.invoices.list

import com.shoppi.feature.invoices.BuildConfig
import android.os.Trace
import java.util.concurrent.atomic.AtomicLong

/** Temporary benchmark-only invoice-list markers; event labels contain no query data. */
internal object InvoiceListPerfTrace {
    private val publications =
        if (BuildConfig.INVOICE_LIST_PERF_PROBES) AtomicLong() else null

    fun publishQuery() {
        val counter = publications ?: return
        val sequence = counter.incrementAndGet()
        Trace.beginSection("invoice.publishQuery#$sequence")
        Trace.endSection()
        android.util.Log.i("ShoppiProbe", "invoice.publishQuery#$sequence")
    }
}
