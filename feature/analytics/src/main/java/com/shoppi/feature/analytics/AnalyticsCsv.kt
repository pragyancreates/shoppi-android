package com.shoppi.feature.analytics

import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.CategoryCost
import com.shoppi.model.catalog.CsvEngine
import com.shoppi.model.purchase.SupplierMetric
import com.shoppi.model.stock.formatQuantityMilli
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant

/**
 * One movement row for the stock CSV export (M19 Task 8, spec 5.6):
 * the caller joins item name/SKU and the shipped human type label
 * (web Dv3: human-readable item, never the raw id). referenceNo
 * is null when the row carries no reference.
 */
data class AnalyticsCsvMovement(
    val dateMillis: Long,
    val itemName: String,
    val itemSku: String,
    val kindLabel: String,
    val quantityMilli: Long,
    val referenceNo: String?,
)

/**
 * Fixed 2dp rupees from paise (web toFixed(2) on the same value):
 * ungrouped, no currency symbol — e.g. 123456 paise -> "1234.56".
 */
internal fun formatCsvMoney2dp(paise: Long): String =
    BigDecimal.valueOf(paise, 2).toPlainString()

/**
 * Per-item stock value in paise: stock x cost rounded half-up
 * (ties toward +infinity, web Math.round/toFixed) exactly once,
 * mirroring the T4 aggregate rounding rule in integer arithmetic.
 */
private fun itemValuePaise(item: AnalyticsItemLite): Long {
    val exactThousandthsPaise = BigInteger.valueOf(item.currentStockMilli)
        .multiply(BigInteger.valueOf(item.costPricePaise))
    val shifted = exactThousandthsPaise.add(BigInteger.valueOf(500))
    val divisor = BigInteger.valueOf(1_000L)
    var quotient = shifted.divide(divisor)
    if (shifted.signum() < 0 && shifted.remainder(divisor).signum() != 0) {
        quotient = quotient.subtract(BigInteger.ONE)
    }
    return quotient.toLong()
}

/** Movement item cell: "{name} ({sku})", or the name alone when SKU is blank (spec 5.6/Dv3). */
internal fun csvMovementItem(itemName: String, itemSku: String): String =
    if (itemSku.isBlank()) itemName else "$itemName ($itemSku)"

/**
 * Stock-tab CSV (spec 5.6, web handleExportStock): Stock rows per
 * item, blank line, Movement rows per movement, CsvEngine.format
 * escaping throughout (the shipped escaper the Daybook exporter
 * reuses — never reimplemented). Money is fixed 2dp rupees,
 * quantities use the trimmed milli formatter, dates are ISO
 * instants, and movement Type is the caller-supplied shipped
 * human label. No trailing newline (web rows.join).
 */
fun buildStockCsv(
    items: List<AnalyticsItemLite>,
    movements: List<AnalyticsCsvMovement>,
): String = buildString { CsvEngine.write(this, stockRows(items, movements.asSequence())) }

fun stockRows(
    items: List<AnalyticsItemLite>,
    movements: Sequence<AnalyticsCsvMovement>,
): Sequence<List<String>> = sequence {
    yield(
        listOf("Section", "Name", "SKU", "Qty", "Cost", "Value", "Status"),
    )
    for (item in items) {
        yield(listOf(
            "Stock",
            item.name,
            item.sku,
            formatQuantityMilli(item.currentStockMilli),
            formatCsvMoney2dp(item.costPricePaise),
            formatCsvMoney2dp(itemValuePaise(item)),
            item.status,
        ))
    }
    yield(listOf(""))
    yield(listOf("Section", "Date", "Item", "Type", "Qty", "Reference"))
    for (movement in movements) {
        yield(listOf(
            "Movement",
            Instant.ofEpochMilli(movement.dateMillis).toString(),
            csvMovementItem(movement.itemName, movement.itemSku),
            movement.kindLabel,
            formatQuantityMilli(movement.quantityMilli),
            movement.referenceNo ?: "",
        ))
    }
}

/**
 * Suppliers-tab CSV (spec 5.6, web handleExportSupplier): Supplier
 * rows per metric (null rates/lead render empty cells, never
 * fabricated), blank line, Category Cost rows sorted by cost
 * descending (stable for ties). Money is fixed 2dp rupees.
 */
fun buildSupplierCsv(
    metrics: List<SupplierMetric>,
    categoryCosts: List<CategoryCost>,
): String = buildString { CsvEngine.write(this, supplierRows(metrics, categoryCosts)) }

fun supplierRows(
    metrics: List<SupplierMetric>,
    categoryCosts: List<CategoryCost>,
): Sequence<List<String>> = sequence {
    yield(
        listOf(
            "Section",
            "Name",
            "Total POs",
            "Avg Lead Time (days)",
            "On-Time Rate (%)",
            "Fulfillment Accuracy (%)",
        ),
    )
    for (metric in metrics) {
        yield(listOf(
            "Supplier",
            metric.supplierName,
            metric.totalPOs.toString(),
            metric.avgLeadTimeDays?.toString() ?: "",
            metric.onTimeRatePercent?.toString() ?: "",
            metric.fulfillmentAccuracyPercent?.toString() ?: "",
        ))
    }
    yield(listOf(""))
    yield(listOf("Section", "Category", "Cost"))
    for (cost in categoryCosts.sortedByDescending { it.valuePaise }) {
        yield(listOf("Category Cost", cost.name, formatCsvMoney2dp(cost.valuePaise)))
    }
}