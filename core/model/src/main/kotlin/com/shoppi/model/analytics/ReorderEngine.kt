package com.shoppi.model.analytics

import com.shoppi.model.stock.AnalyticsMovementKind
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Port of web `src/lib/reorder-engine.ts` (read-only source of truth):
 * 90-bucket daily consumption, population sd, ceil/floor quantization at the
 * web's own points. Quantities are milli-units end to end; Double appears
 * only inside mean/sd/sqrt/division and the public display field
 * [ReorderAnalysis.avgDailyConsumptionMilli] (spec Dv4).
 */

enum class ConfidenceLevel { HIGH, MEDIUM, LOW }

/** One item row for the reorder analysis. Quantities are milli-units. */
data class ReorderItemInput(
    val id: String,
    val name: String,
    val sku: String,
    val status: String,
    val currentStockMilli: Long,
    val currentReorderPointMilli: Long,
    val supplierId: String?,
    val oldestBeforeWindowMillis: Long? = null,
)

/**
 * One movement for the item's full history. Quantity signed as
 * stored. [referenceNo] (Task 8) carries the ledger reference for
 * CSV export only; engines ignore it. Defaulted so existing
 * constructions stay source-compatible.
 */
data class ReorderMovementInput(
    val id: String,
    val itemId: String,
    val kind: AnalyticsMovementKind,
    val quantityMilli: Long,
    val createdAtMillis: Long,
    val referenceNo: String? = null,
)

/**
 * Web `ReorderAnalysis` in milli. [currentReorderQuantityMilli] is always 0:
 * neither platform persists a reorder quantity (spec Dv9). Suggestions are
 * null when the supplier lead time is unknown (never fabricated).
 */
data class ReorderAnalysis(
    val itemId: String,
    val itemName: String,
    val sku: String,
    val currentStockMilli: Long,
    val currentReorderPointMilli: Long,
    val currentReorderQuantityMilli: Long = 0,
    val suggestedReorderPointMilli: Long?,
    val suggestedReorderQuantityMilli: Long?,
    val avgDailyConsumptionMilli: Double,
    val daysUntilStockout: Int?,
    val confidence: ConfidenceLevel,
    val leadTimeDays: Int?,
)

private const val WINDOW_DAYS = 90
private const val DAY_MS = 86_400_000L
private const val ONE_UNIT_MILLI = 1_000L
private const val ORDER_FREQUENCY_DAYS = 30

/**
 * Per-day outbound totals (milli) for the 90 buckets ending at [nowMillis],
 * web `getDailyConsumption`: outbound = SHIPPED or (ADJUSTED with qty < 0),
 * included when `createdAt >= now - 90d` in ms, summed by clamped calendar
 * day offset via [fullDaysBetween] (date-fns `differenceInDays` parity).
 * Days with no activity count as 0.
 */
private fun dailyConsumptionBuckets(
    movements: List<ReorderMovementInput>,
    nowMillis: Long,
): LongArray {
    val buckets = LongArray(WINDOW_DAYS)
    val cutoffMillis = nowMillis - WINDOW_DAYS * DAY_MS
    val now = java.time.Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault())
    for (movement in movements) {
        val outbound = movement.kind == AnalyticsMovementKind.SHIPPED ||
            (movement.kind == AnalyticsMovementKind.ADJUSTED && movement.quantityMilli < 0)
        if (!outbound || movement.createdAtMillis < cutoffMillis) continue
        val dayOffset = now.fullDaysSince(movement.createdAtMillis)
            .coerceIn(0L, (WINDOW_DAYS - 1).toLong())
            .toInt()
        buckets[dayOffset] += abs(movement.quantityMilli)
    }
    return buckets
}

/** Web `mean`: arithmetic mean, 0 for an empty array. */
private fun mean(values: LongArray): Double =
    if (values.isEmpty()) 0.0 else values.sumOf { it.toDouble() } / values.size

/** Web `stdDev`: population sd (divide by N), 0 for fewer than 2 values. */
private fun populationStdDev(values: LongArray, mean: Double): Double {
    if (values.size < 2) return 0.0
    val meanSquaredDiff =
        values.sumOf { val diff = it.toDouble() - mean; diff * diff } / values.size
    return sqrt(meanSquaredDiff)
}

/**
 * Web `calculateReorderPoint` for one item's movements (milli return):
 * `ceil(avg * lead + 1.5 * sd * sqrt(max(lead, 1)))`.
 */
fun calculateReorderPoint(
    movements: List<ReorderMovementInput>,
    leadTimeDays: Int,
    nowMillis: Long,
): Long {
    val daily = dailyConsumptionBuckets(movements, nowMillis)
    return reorderPointForBuckets(daily, mean(daily), leadTimeDays)
}

private fun reorderPointForBuckets(daily: LongArray, avg: Double, leadTimeDays: Int): Long {
    val sd = populationStdDev(daily, avg)
    val safetyStock = 1.5 * sd * sqrt(maxOf(leadTimeDays, 1).toDouble())
    return ceil(avg * leadTimeDays + safetyStock).toLong()
}

/**
 * Web `calculateReorderQuantity` (milli return): minimum 1 unit (1_000 milli)
 * when avg <= 0, else `max(1 unit, ceil(avg * (lead + 30)))`.
 */
fun calculateReorderQuantity(avgDailyConsumptionMilli: Double, leadTimeDays: Int): Long {
    if (avgDailyConsumptionMilli <= 0) return ONE_UNIT_MILLI
    return maxOf(
        ONE_UNIT_MILLI,
        ceil(avgDailyConsumptionMilli * (leadTimeDays + ORDER_FREQUENCY_DAYS)).toLong(),
    )
}

/**
 * Web `getConfidence` over the item's full supplied history (any kind):
 * no movements -> LOW; else >= 60d HIGH, >= 30d MEDIUM, else LOW.
 */
private fun confidenceFor(
    movements: List<ReorderMovementInput>,
    nowMillis: Long,
    oldestBeforeWindowMillis: Long?,
): ConfidenceLevel {
    val oldestMillis = oldestBeforeWindowMillis ?: movements.minOfOrNull { it.createdAtMillis }
        ?: return ConfidenceLevel.LOW
    val historyDays = fullDaysBetween(oldestMillis, nowMillis, ZoneId.systemDefault())
    return when {
        historyDays >= 60L -> ConfidenceLevel.HIGH
        historyDays >= 30L -> ConfidenceLevel.MEDIUM
        else -> ConfidenceLevel.LOW
    }
}

private fun analyzeItem(
    item: ReorderItemInput,
    itemMovements: List<ReorderMovementInput>,
    leadTimeBySupplierId: Map<String, Int?>,
    nowMillis: Long,
): ReorderAnalysis {
    // Unknown lead time stays unknown: no default is fabricated, and the
    // lead-time-dependent suggestions below are null rather than guesses.
    val leadTimeDays = item.supplierId?.let { leadTimeBySupplierId[it] }

    val daily = dailyConsumptionBuckets(itemMovements, nowMillis)
    val avgDailyConsumption = mean(daily)

    val suggestedReorderPoint = leadTimeDays?.let {
        reorderPointForBuckets(daily, avgDailyConsumption, it)
    }
    val suggestedReorderQuantity = leadTimeDays?.let {
        calculateReorderQuantity(avgDailyConsumption, it)
    }
    val daysUntilStockout = if (avgDailyConsumption > 0) {
        maxOf(0, floor(item.currentStockMilli.toDouble() / avgDailyConsumption).toInt())
    } else {
        null
    }

    return ReorderAnalysis(
        itemId = item.id,
        itemName = item.name,
        sku = item.sku,
        currentStockMilli = item.currentStockMilli,
        currentReorderPointMilli = item.currentReorderPointMilli,
        suggestedReorderPointMilli = suggestedReorderPoint,
        suggestedReorderQuantityMilli = suggestedReorderQuantity,
        avgDailyConsumptionMilli = avgDailyConsumption,
        daysUntilStockout = daysUntilStockout,
        confidence = confidenceFor(itemMovements, nowMillis, item.oldestBeforeWindowMillis),
        leadTimeDays = leadTimeDays,
    )
}

/**
 * Web `analyzeAllItems`: active items only, sorted most-urgent-first by
 * daysUntilStockout ascending with nulls last (web uses Infinity); the sort
 * is stable, so equal keys keep input order.
 */
fun analyzeAllItems(
    items: List<ReorderItemInput>,
    movements: List<ReorderMovementInput>,
    leadTimeBySupplierId: Map<String, Int?>,
    nowMillis: Long,
    checkCancellation: () -> Unit = {},
): List<ReorderAnalysis> {
    val activeItems = ArrayList<ReorderItemInput>()
    val historyByItem = HashMap<String, MutableList<ReorderMovementInput>>()
    items.forEach { item ->
        checkCancellation()
        if (item.status == "active") {
            activeItems += item
            historyByItem.getOrPut(item.id) { ArrayList() }
        }
    }
    if (activeItems.isEmpty()) return emptyList()
    movements.forEachIndexed { index, movement ->
        if ((index and 1023) == 0) checkCancellation()
        historyByItem[movement.itemId]?.add(movement)
    }
    val analyses = activeItems.map { item ->
        checkCancellation()
        analyzeItem(item, historyByItem.getValue(item.id), leadTimeBySupplierId, nowMillis)
    }
    checkCancellation()
    return analyses.sortedBy { it.daysUntilStockout ?: Int.MAX_VALUE }
}
