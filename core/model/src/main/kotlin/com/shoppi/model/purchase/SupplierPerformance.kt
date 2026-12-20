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
    val received = pos.filter { it.status == PurchaseOrderStatus.RECEIVED }

    if (received.size < MIN_RECEIVED_ORDERS) {
        return SupplierPerformanceMetrics(
            avgLeadTimeDays = null,
            fulfillmentAccuracyPercent = null,
            receivedOrderCount = received.size,
            onTimeRatePercent = null,
        )
    }

    // Lead days: max(1, round((receivedAt ?: updatedAt - createdAt) / day)).
    // Epoch millis are always finite here, so no PO is skipped (web skips
    // only unparseable dates).
    var leadDaysTotal = 0L
    var leadDaysCount = 0
    for (po in received) {
        val receivedMillis = po.receivedAtMillis ?: po.updatedAtMillis
        val diffMillis = receivedMillis - po.createdAtMillis
        leadDaysTotal += maxOf(1L, Math.round(diffMillis.toDouble() / MILLIS_PER_DAY))
        leadDaysCount++
    }
    val avgLeadTimeDays = if (leadDaysCount > 0) {
        leadDaysTotal.toDouble() / leadDaysCount.toDouble()
    } else {
        null
    }

    var totalLines = 0
    var fulfilledLines = 0
    for (po in received) {
        for (line in po.items) {
            totalLines++
            if (line.quantityReceivedMilli >= line.quantityOrderedMilli) fulfilledLines++
        }
    }
    val fulfillmentAccuracyPercent = if (totalLines > 0) {
        fulfilledLines.toDouble() / totalLines.toDouble() * 100.0
    } else {
        null
    }

    var withBasis = 0
    var onTime = 0
    for (po in received) {
        val basis = isReceivedOnTime(
            po.expectedDeliveryDateIso,
            po.receivedAtMillis ?: po.updatedAtMillis,
        )
        if (basis != null) {
            withBasis++
            if (basis) onTime++
        }
    }
    val onTimeRatePercent = if (withBasis > 0) {
        onTime.toDouble() / withBasis.toDouble() * 100.0
    } else {
        null
    }

    return SupplierPerformanceMetrics(
        avgLeadTimeDays = avgLeadTimeDays,
        fulfillmentAccuracyPercent = fulfillmentAccuracyPercent,
        receivedOrderCount = received.size,
        onTimeRatePercent = onTimeRatePercent,
    )
}
