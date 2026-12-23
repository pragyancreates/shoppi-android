package com.shoppi.model.purchase

/** Port of web `src/components/suppliers/SupplierPerformance.tsx:23-69`. */

data class SupplierPerformanceMetrics(
    val avgLeadTimeDays: Double?,
    val fulfillmentAccuracyPercent: Double?,
    val receivedOrderCount: Int,
    val onTimeRatePercent: Double?,
)

private const val MIN_RECEIVED_ORDERS = 3
private const val MILLIS_PER_DAY = 86_400_000.0

fun computeSupplierPerformance(pos: List<PurchaseOrder>): SupplierPerformanceMetrics {
    val accumulator = SupplierPerformanceAccumulator()
    for (po in pos) {
        if (po.status != PurchaseOrderStatus.RECEIVED) continue
        accumulator.add(
            po.createdAtMillis, po.receivedAtMillis ?: po.updatedAtMillis,
            po.expectedDeliveryDateIso, po.items.size,
            po.items.count { it.quantityReceivedMilli >= it.quantityOrderedMilli },
        )
    }
    return accumulator.metrics()
}

class SupplierPerformanceAccumulator {
    private var leadDaysTotal = 0L
    private var count = 0
    private var totalLines = 0L
    private var fulfilledLines = 0L
    private var withBasis = 0
    private var onTime = 0

    fun add(created: Long, received: Long, expected: String?, lines: Int, fulfilled: Int) {
        count++
        val diffMillis = received - created
        leadDaysTotal += maxOf(1L, Math.round(diffMillis.toDouble() / MILLIS_PER_DAY))
        totalLines += lines
        fulfilledLines += fulfilled
        val basis = isReceivedOnTime(expected, received)
        if (basis != null) {
            withBasis++
            if (basis) onTime++
        }
    }

    fun metrics(): SupplierPerformanceMetrics {
        if (count < MIN_RECEIVED_ORDERS) return SupplierPerformanceMetrics(null, null, count, null)
        return SupplierPerformanceMetrics(
            avgLeadTimeDays = leadDaysTotal.toDouble() / count,
            fulfillmentAccuracyPercent = if (totalLines > 0) fulfilledLines.toDouble() / totalLines * 100 else null,
            receivedOrderCount = count,
            onTimeRatePercent = if (withBasis > 0) onTime.toDouble() / withBasis * 100 else null,
        )
    }
}
