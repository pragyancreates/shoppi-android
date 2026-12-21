package com.shoppi.feature.parties.suppliers

import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.ui.layout.LayoutInfo

/** Supplier row compositions alive at the first populated draw, excluding shell nodes. */
internal class SupplierPaintProbe {
    private val start = android.os.SystemClock.elapsedRealtimeNanos()
    private var recorded = false
    var rows = 0
    val tables = mutableSetOf<CompositionData>()

    private fun nodes(table: CompositionData): Int = table.compositionGroups.sumOf { group ->
        val layout = group.node as? LayoutInfo
        val active = layout != null && layout.isAttached && !layout.isDeactivated
        (if (active) 1 else 0) + nodes(group)
    }

    fun firstDraw() {
        if (recorded || rows == 0) return
        recorded = true
        val elapsed = android.os.SystemClock.elapsedRealtimeNanos() - start
        // Read after the timestamp so walking the slot tables cannot inflate first draw.
        val count = tables.sumOf(::nodes)
        android.util.Log.i("ShoppiProbe", "supplierRows=$rows contentNodes=$count firstContentDrawNs=$elapsed")
    }
}
