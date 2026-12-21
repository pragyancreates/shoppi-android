package com.shoppi.feature.parties.suppliers

/** Supplier row compositions alive at the first populated draw, excluding shell nodes. */
internal class SupplierPaintProbe {
    private val start = android.os.SystemClock.elapsedRealtimeNanos()
    private var recorded = false
    var rows = 0

    fun firstDraw() {
        if (recorded || rows == 0) return
        recorded = true
        val elapsed = android.os.SystemClock.elapsedRealtimeNanos() - start
        android.util.Log.i("ShoppiProbe", "supplierRows=$rows firstContentDrawNs=$elapsed")
    }
}
