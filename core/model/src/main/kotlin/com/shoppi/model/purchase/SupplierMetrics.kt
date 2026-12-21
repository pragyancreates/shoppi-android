package com.shoppi.model.purchase

/**
 * Port of web src/lib/supplier-metrics.ts (computeMetrics,
 * purchaseSpendEvents, receivedPurchaseOrderSpend). Paise are exact Long,
 * so the web round2 on rupees is moot; rates are integer percents via
 * Math.round half-up, and a missing basis stays null (never fabricated).
 * This sits alongside the shipped SupplierPerformance.kt, whose >=3-order
 * gate and fractional rates are deliberately different semantics.
 */

data class SupplierMetric(
    val supplierId: String,
    val supplierName: String,
    val totalPOs: Int,
    val avgLeadTimeDays: Int?,
    val onTimeRatePercent: Int?,
    val fulfillmentAccuracyPercent: Int?,
)

data class PurchaseSpendEvent(
    val supplierId: String,
    val amountPaise: Long,
    val dateMillis: Long,
)

private const val MILLIS_PER_DAY = 86_400_000.0

/** The date a received PO actually landed: receivedAt, else the legacy updatedAt proxy. */
private fun PurchaseOrder.receivedDateMillis(): Long = receivedAtMillis ?: updatedAtMillis

/**
 * Spend for one received PO. Receipts are the cash truth when present;
 * a PO with no receipts (legacy/migrated rows) falls back to its total.
 */
fun receivedSpendPaise(po: PurchaseOrder): Long =
    if (po.receipts.isNotEmpty()) {
        po.receipts.sumOf { it.totalAmountPaise }
    } else {
        po.totalCostPaise
    }

/**
 * Spend events: one per receipt (dated by the receipt) for any PO with
 * receipts, regardless of status; only a received PO with no receipts
 * falls back to a single event carrying the PO total at its receipt date.
 */
fun purchaseSpendEvents(
    purchaseOrders: List<PurchaseOrder>,
    checkCancellation: () -> Unit = {},
): List<PurchaseSpendEvent> {
    val events = mutableListOf<PurchaseSpendEvent>()
    var processed = 0
    for (po in purchaseOrders) {
        if ((processed++ and 255) == 0) checkCancellation()
        if (po.receipts.isNotEmpty()) {
            for (receipt in po.receipts) {
                if ((processed++ and 255) == 0) checkCancellation()
                events.add(
                    PurchaseSpendEvent(
                        supplierId = po.supplierId,
                        amountPaise = receipt.totalAmountPaise,
                        dateMillis = receipt.createdAtMillis,
                    ),
                )
            }
        } else if (po.status == PurchaseOrderStatus.RECEIVED) {
            events.add(
                PurchaseSpendEvent(
                    supplierId = po.supplierId,
                    amountPaise = po.totalCostPaise,
                    dateMillis = po.receivedDateMillis(),
                ),
            )
        }
    }
    return events
}

/**
 * Per-supplier performance over received POs only. Suppliers with no
 * received PO are omitted entirely, and each rate is null (rendered as
 * unavailable) when its basis is missing. Suppliers arrive as id+name
 * pairs so :core:model stays free of :core:data types.
 */
fun computeSupplierMetrics(
    suppliers: List<Pair<String, String>>,
    purchaseOrders: List<PurchaseOrder>,
    checkCancellation: () -> Unit = {},
): List<SupplierMetric> {
    val metrics = mutableListOf<SupplierMetric>()

    for ((supplierId, supplierName) in suppliers) {
        checkCancellation()
        var processed = 0
        val receivedPOs = purchaseOrders.filter {
            if ((processed++ and 255) == 0) checkCancellation()
            it.supplierId == supplierId && it.status == PurchaseOrderStatus.RECEIVED
        }
        if (receivedPOs.isEmpty()) continue

        // Avg lead time: days between createdAt and the receipt date.
        // Epoch millis are always finite here, so no PO is skipped (web
        // skips only unparseable date strings).
        val leadTimes = mutableListOf<Long>()
        for (po in receivedPOs) {
            if ((processed++ and 255) == 0) checkCancellation()
            val diffMillis = po.receivedDateMillis() - po.createdAtMillis
            leadTimes.add(maxOf(1L, Math.round(diffMillis.toDouble() / MILLIS_PER_DAY)))
        }
        val avgLeadTimeDays = if (leadTimes.isNotEmpty()) {
            Math.round(leadTimes.sum().toDouble() / leadTimes.size.toDouble()).toInt()
        } else {
            null
        }

        // On-time rate: POs without a usable expected/received date pair
        // have no basis (isReceivedOnTime null) and are skipped.
        var withExpected = 0
        var onTime = 0
        for (po in receivedPOs) {
            if ((processed++ and 255) == 0) checkCancellation()
            when (isReceivedOnTime(po.expectedDeliveryDateIso, po.receivedDateMillis())) {
                true -> {
                    withExpected++
                    onTime++
                }
                false -> withExpected++
                null -> Unit
            }
        }
        val onTimeRatePercent = if (withExpected > 0) {
            Math.round(onTime.toDouble() / withExpected.toDouble() * 100.0).toInt()
        } else {
            null
        }

        // Fulfillment accuracy: % of line items received at ordered qty.
        var totalLines = 0
        var accurateLines = 0
        for (po in receivedPOs) {
            for (item in po.items) {
                if ((processed++ and 255) == 0) checkCancellation()
                totalLines++
                if (item.quantityReceivedMilli >= item.quantityOrderedMilli) accurateLines++
            }
        }
        val fulfillmentAccuracyPercent = if (totalLines > 0) {
            Math.round(accurateLines.toDouble() / totalLines.toDouble() * 100.0).toInt()
        } else {
            null
        }

        metrics.add(
            SupplierMetric(
                supplierId = supplierId,
                supplierName = supplierName,
                totalPOs = receivedPOs.size,
                avgLeadTimeDays = avgLeadTimeDays,
                onTimeRatePercent = onTimeRatePercent,
                fulfillmentAccuracyPercent = fulfillmentAccuracyPercent,
            ),
        )
    }

    return metrics
}
