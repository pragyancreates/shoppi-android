package com.shoppi.model.analytics

import com.shoppi.model.catalog.StockStatus
import com.shoppi.model.catalog.stockStatusOf
import com.shoppi.model.purchase.PurchaseSpendEvent
import com.shoppi.model.purchase.localDateKey
import com.shoppi.model.stock.AnalyticsMovementKind
import java.math.BigInteger
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Pure analytics transforms, ports of the web analytics/insights
 * computations (read-only sources of truth, in `Shoppi v-1.01`):
 * `StockSummaryCards.tsx`, `StockByCategoryChart.tsx`,
 * `StockStatusChart.tsx`, `MovementTrendsChart.tsx`,
 * `TurnoverAnalysis.tsx`, `CostByCategoryChart.tsx`, `CostTrendChart.tsx`,
 * `ForecastSummary.tsx`, `DemandForecastChart.tsx`,
 * `DashboardReorderSection.tsx`, `hooks/useDismissedInsights.ts`.
 *
 * Quantities are milli-units and money is paise end to end (spec Dv4);
 * Double appears only in the turnover-rate ratio, the reorder delta
 * ratio, and the demand average/projection internals.
 */

private const val ONE_UNIT_MILLI = 1_000L
private const val DAY_MS = 86_400_000L
private const val TREND_WEEKLY_THRESHOLD_DAYS = 30

/** One item row for the analytics transforms. Quantities are milli-units. */
data class AnalyticsItemLite(
    val id: String,
    val name: String,
    val sku: String,
    val status: String,
    val categoryId: String?,
    val supplierId: String?,
    val currentStockMilli: Long,
    val reorderPointMilli: Long,
    val costPricePaise: Long,
)

data class StockSummaryMetrics(
    val totalValuePaise: Long,
    val totalSkus: Int,
    val avgStockMilli: Long,
    val belowReorderCount: Int,
)

data class CategoryCount(
    val categoryId: String,
    val name: String,
    val count: Int,
)

/** A non-zero stock-status bucket; [kind] is never NEGATIVE (web donut gap). */
data class StatusSlice(
    val kind: StockStatus,
    val count: Int,
)

data class CategoryCost(
    val categoryId: String?,
    val name: String,
    val valuePaise: Long,
)

data class TrendBucket(
    val dayKeyStartMillis: Long,
    val label: String,
    val received: Int,
    val shipped: Int,
    val adjusted: Int,
)

data class TurnoverEntry(
    val itemId: String,
    val name: String,
    val sku: String,
    val turnoverRate: Double,
    val receivedCount: Int,
    val outboundMilli: Long,
)

data class TurnoverRankings(
    val fastest: List<TurnoverEntry>,
    val slowest: List<TurnoverEntry>,
    val mostReordered: List<TurnoverEntry>,
)

data class MonthSpend(
    val monthKey: String,
    val label: String,
    val spendPaise: Long,
    val cumulativePaise: Long,
)

data class ForecastSummaryMetrics(
    val atRiskCount: Int,
    val avgDaysOfSupply: Int,
    val suggestedReorderUnitsMilli: Long,
    val needsAttentionCount: Int,
)

data class DemandPoint(
    val dayOffset: Int,
    val actualMilli: Long?,
    val projectedMilli: Long?,
)

data class DemandSeries(
    val avgDailyMilli: Double,
    val stockoutDay: Int?,
    val points: List<DemandPoint>,
)

/**
 * Dismissal kinds for insight cards (web `InsightDismissKind` in
 * `useDismissedInsights.ts`). The wire value is the persisted
 * `app_settings` key segment consumed by the data layer (spec §5.7).
 */
enum class InsightDismissKind(val wire: String) {
    REORDER("reorder"),
    ANOMALY("anomaly"),
}

private val trendLabelFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
private val monthLabelFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

/**
 * floor((2*sum + count) / (2*count)) — Math.round half-up (ties toward
 * +infinity, as web) of sum/count, computed exactly in integers.
 * A zero count yields 0 (the web empty-mean guard).
 */
private fun roundHalfUpMean(sum: Long, count: Int): Long {
    if (count == 0) return 0L
    val n = BigInteger.valueOf(count.toLong())
    // BigInteger.TWO is absent on older supported Android runtimes.
    val two = BigInteger.valueOf(2L)
    val numerator = BigInteger.valueOf(sum).multiply(two).add(n)
    val denominator = n.multiply(two)
    var quotient = numerator.divide(denominator)
    if (numerator.signum() < 0 && numerator.remainder(denominator).signum() != 0) {
        quotient = quotient.subtract(BigInteger.ONE)
    }
    return quotient.toLong()
}

/**
 * Exact stock value of one item in thousandths of a paise:
 * stockMilli * costPricePaise. No rounding here — per web and spec Dv4,
 * quantization happens only at the aggregate points (the summary-card
 * total, and each per-category total in CostByCategoryChart via
 * Math.round(cost * 100) / 100); negative stock yields negative value.
 */
private fun stockValueThousandthsPaise(item: AnalyticsItemLite): BigInteger =
    BigInteger.valueOf(item.currentStockMilli)
        .multiply(BigInteger.valueOf(item.costPricePaise))

/**
 * Rounds an exact thousandths-of-a-paise aggregate to whole paise,
 * half-up (ties toward +infinity, web Math.round), exactly once.
 */
private fun roundHalfUpPaise(exactThousandthsPaise: BigInteger): Long {
    val shifted = exactThousandthsPaise.add(BigInteger.valueOf(500))
    val divisor = BigInteger.valueOf(ONE_UNIT_MILLI)
    var quotient = shifted.divide(divisor)
    if (shifted.signum() < 0 && shifted.remainder(divisor).signum() != 0) {
        quotient = quotient.subtract(BigInteger.ONE)
    }
    return quotient.toLong()
}

/**
 * Web `StockSummaryCards`: total value = sum(stock x cost), SKUs = item
 * count, average stock = rounded mean, below-reorder =
 * count(stock < reorderPoint) — over the caller-supplied (filtered,
 * incl. archived/negative) item set, with no tracked filter. The exact
 * milli x paise products are summed unrounded (web sums unrounded) and
 * rounded half-up to paise once, at this total.
 */
fun summarizeStockCards(items: List<AnalyticsItemLite>): StockSummaryMetrics =
    StockSummaryMetrics(
        totalValuePaise = roundHalfUpPaise(
            items.fold(BigInteger.ZERO) { acc, item -> acc + stockValueThousandthsPaise(item) },
        ),
        totalSkus = items.size,
        avgStockMilli = roundHalfUpMean(items.sumOf { it.currentStockMilli }, items.size),
        belowReorderCount = items.count { it.currentStockMilli < it.reorderPointMilli },
    )

/**
 * Web `StockByCategoryChart`: item count per category, sorted by count
 * descending (stable for ties). Items with a null category — and items
 * whose category is not in [categories] — are excluded (web iterates
 * the category list), as are zero-count categories.
 */
fun itemsByCategory(
    items: List<AnalyticsItemLite>,
    categories: List<Pair<String, String>>,
): List<CategoryCount> {
    val counts = mutableMapOf<String, Int>()
    for (item in items) {
        val categoryId = item.categoryId ?: continue
        counts[categoryId] = (counts[categoryId] ?: 0) + 1
    }
    return categories
        .mapNotNull { (id, name) ->
            counts[id]?.let { count -> CategoryCount(categoryId = id, name = name, count = count) }
        }
        .sortedByDescending { it.count }
}

/**
 * Web `StockStatusChart`: In Stock (stock > reorder), Low Stock
 * (0 < stock <= reorder), Out of Stock (stock == 0), in that order,
 * dropping zero-count slices. Negative-stock items fall in no slice
 * (the canonical [stockStatusOf] NEGATIVE bucket, web-verbatim).
 */
fun stockStatusDistribution(items: List<AnalyticsItemLite>): List<StatusSlice> {
    val counts = items.groupingBy { stockStatusOf(it.currentStockMilli, it.reorderPointMilli) }
        .eachCount()
    return listOf(StockStatus.IN, StockStatus.LOW, StockStatus.OUT)
        .mapNotNull { kind ->
            counts[kind]
                ?.takeIf { it > 0 }
                ?.let { StatusSlice(kind = kind, count = it) }
        }
}

/**
 * Web `CostByCategoryChart`: sum(stock x cost) per category,
 * including "Uncategorized" for null (or unknown) categories. Exact
 * milli x paise products are aggregated per category first and rounded
 * half-up to paise once per category total (web
 * Math.round(cost * 100) / 100), then positive totals only, sorted
 * descending (stable for ties by first occurrence).
 */
fun costByCategory(
    items: List<AnalyticsItemLite>,
    categories: List<Pair<String, String>>,
): List<CategoryCost> {
    val categoryNames = categories.toMap()
    val costs = linkedMapOf<String?, BigInteger>()
    for (item in items) {
        val key = item.categoryId?.takeIf { it in categoryNames }
        costs[key] = (costs[key] ?: BigInteger.ZERO) + stockValueThousandthsPaise(item)
    }
    return costs.entries
        .map { (categoryId, exactThousandthsPaise) ->
            CategoryCost(
                categoryId = categoryId,
                name = categoryNames[categoryId] ?: "Uncategorized",
                valuePaise = roundHalfUpPaise(exactThousandthsPaise),
            )
        }
        .filter { it.valuePaise > 0 }
        .sortedByDescending { it.valuePaise }
}

private class TrendCounts {
    var received: Int = 0
    var shipped: Int = 0
    var adjusted: Int = 0
}

/**
 * Web `MovementTrendsChart`: per-bucket movement counts by kind.
 * Movements before `nowMillis - days` (millisecond cutoff, inclusive,
 * web `subDays`) drop out; buckets are daily for ranges up to 30 days
 * and Monday-start weeks above 30. Only buckets containing a movement
 * appear, ascending by bucket start. Labels are web's `MMM d` for both
 * granularities. Day keys come from the shipped [localDateKey] port;
 * week starts use `java.time` Monday adjustment at the system zone.
 */
fun movementTrendBuckets(
    movements: List<ReorderMovementInput>,
    days: Int,
    nowMillis: Long,
    checkCancellation: () -> Unit = {},
): List<TrendBucket> {
    val zone = ZoneId.systemDefault()
    val cutoffMillis = nowMillis - days.toLong() * DAY_MS
    val weekly = days > TREND_WEEKLY_THRESHOLD_DAYS

    val buckets = mutableMapOf<LocalDate, TrendCounts>()
    var processed = 0
    for (movement in movements) {
        if ((processed++ and 255) == 0) checkCancellation()
        if (movement.createdAtMillis < cutoffMillis) continue
        val date = LocalDate.parse(localDateKey(movement.createdAtMillis))
        val bucketDate = if (weekly) {
            date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        } else {
            date
        }
        val counts = buckets.getOrPut(bucketDate) { TrendCounts() }
        when (movement.kind) {
            AnalyticsMovementKind.RECEIVED -> counts.received++
            AnalyticsMovementKind.SHIPPED -> counts.shipped++
            AnalyticsMovementKind.ADJUSTED -> counts.adjusted++
        }
    }

    return buckets.entries
        .sortedBy { it.key }
        .map { (bucketDate, counts) ->
            TrendBucket(
                dayKeyStartMillis = bucketDate.atStartOfDay(zone).toInstant().toEpochMilli(),
                label = bucketDate.format(trendLabelFormatter),
                received = counts.received,
                shipped = counts.shipped,
                adjusted = counts.adjusted,
            )
        }
}

/**
 * Web `TurnoverAnalysis`: outbound = sum |qty| of SHIPPED movements
 * only; turnoverRate = outbound / max(currentStock, 1 unit) as a
 * Double milli-ratio (displayed `x.x` by callers). Fastest (desc) and
 * slowest (asc) by rate, most-reordered by RECEIVED-movement count
 * (desc) — top 10 each, stable for ties; every item participates,
 * including zero-activity ones (rate 0, web-verbatim).
 */
fun turnoverRankings(
    items: List<AnalyticsItemLite>,
    movements: List<ReorderMovementInput>,
    checkCancellation: () -> Unit = {},
): TurnoverRankings {
    val outboundByItem = mutableMapOf<String, Long>()
    val receivedByItem = mutableMapOf<String, Int>()
    var processed = 0
    for (movement in movements) {
        if ((processed++ and 255) == 0) checkCancellation()
        when (movement.kind) {
            AnalyticsMovementKind.SHIPPED -> outboundByItem[movement.itemId] =
                (outboundByItem[movement.itemId] ?: 0L) + abs(movement.quantityMilli)
            AnalyticsMovementKind.RECEIVED -> receivedByItem[movement.itemId] =
                (receivedByItem[movement.itemId] ?: 0) + 1
            AnalyticsMovementKind.ADJUSTED -> Unit
        }
    }

    checkCancellation()
    val entries = items.mapIndexed { index, item ->
        if ((index and 255) == 0) checkCancellation()
        val outboundMilli = outboundByItem[item.id] ?: 0L
        val denominator = maxOf(item.currentStockMilli, ONE_UNIT_MILLI)
        TurnoverEntry(
            itemId = item.id,
            name = item.name,
            sku = item.sku,
            turnoverRate = outboundMilli.toDouble() / denominator.toDouble(),
            receivedCount = receivedByItem[item.id] ?: 0,
            outboundMilli = outboundMilli,
        )
    }

    return TurnoverRankings(
        fastest = entries.sortedByDescending { it.turnoverRate }.take(10),
        slowest = entries.sortedBy { it.turnoverRate }.take(10),
        mostReordered = entries.sortedByDescending { it.receivedCount }.take(10),
    )
}

/**
 * Web `CostTrendChart`: monthly sums of purchase-spend events with a
 * running cumulative total, ascending by month. Epoch-millis dates are
 * always finite here, so web's unparseable-date skip has no Android
 * counterpart (every event lands in exactly one month).
 */
fun monthlySpendSeries(
    events: List<PurchaseSpendEvent>,
    checkCancellation: () -> Unit = {},
): List<MonthSpend> {
    val zone = ZoneId.systemDefault()
    val byMonth = mutableMapOf<YearMonth, Long>()
    var processed = 0
    for (event in events) {
        if ((processed++ and 255) == 0) checkCancellation()
        val month = YearMonth.from(
            Instant.ofEpochMilli(event.dateMillis).atZone(zone).toLocalDate(),
        )
        byMonth[month] = (byMonth[month] ?: 0L) + event.amountPaise
    }

    var cumulativePaise = 0L
    return byMonth.entries
        .sortedBy { it.key }
        .map { (month, spendPaise) ->
            cumulativePaise += spendPaise
            MonthSpend(
                monthKey = month.toString(),
                label = month.format(monthLabelFormatter),
                spendPaise = spendPaise,
                cumulativePaise = cumulativePaise,
            )
        }
}

/**
 * |suggested - current| reorder point / max(current, 1 unit) as a
 * Double ratio (web's inline forecast/dashboard delta). A null
 * suggestion (unknown lead time) has no delta and yields 0.0; callers
 * that must distinguish that case check the suggestion itself first,
 * exactly as the web filters do.
 */
fun reorderDeltaRatio(analysis: ReorderAnalysis): Double {
    val suggested = analysis.suggestedReorderPointMilli ?: return 0.0
    val denominator = maxOf(analysis.currentReorderPointMilli, ONE_UNIT_MILLI)
    return abs(suggested - analysis.currentReorderPointMilli).toDouble() /
        denominator.toDouble()
}

/**
 * Web dashboard visibility rule (`DashboardReorderSection`, spec §5.4):
 * the suggested point differs from current by strictly more than 15%,
 * OR stockout is expected in strictly under 30 days.
 */
fun isDashboardVisibleReorder(analysis: ReorderAnalysis): Boolean =
    (analysis.suggestedReorderPointMilli != null && reorderDeltaRatio(analysis) > 0.15) ||
        (analysis.daysUntilStockout != null && analysis.daysUntilStockout < 30)

/**
 * Web `ForecastSummary` metrics over all analyses (undismissed
 * included): at-risk = non-null stockout <= 30 days; average days of
 * supply = rounded mean of the non-null stockout days (0 when none);
 * suggested reorder units = sum of suggested quantities over analyses
 * with both suggestions known that pass [isDashboardVisibleReorder]
 * (web's waste `x (stock > 0 ? 1 : 1)` factor is a plain sum);
 * needing attention = suggested point known and delta strictly > 15%.
 */
fun forecastSummary(analyses: List<ReorderAnalysis>): ForecastSummaryMetrics {
    val stockoutDays = analyses.mapNotNull { it.daysUntilStockout }
    return ForecastSummaryMetrics(
        atRiskCount = analyses.count {
            it.daysUntilStockout != null && it.daysUntilStockout <= 30
        },
        avgDaysOfSupply = roundHalfUpMean(
            stockoutDays.sumOf { it.toLong() },
            stockoutDays.size,
        ).toInt(),
        suggestedReorderUnitsMilli = analyses
            .filter {
                it.suggestedReorderPointMilli != null &&
                    it.suggestedReorderQuantityMilli != null &&
                    isDashboardVisibleReorder(it)
            }
            .sumOf { it.suggestedReorderQuantityMilli ?: 0L },
        needsAttentionCount = analyses.count {
            it.suggestedReorderPointMilli != null && reorderDeltaRatio(it) > 0.15
        },
    )
}

/**
 * Web `reorderDismissKey` (`useDismissedInsights.ts`): embedding the
 * suggested values in milli means a changed suggestion resurfaces
 * instead of staying dismissed, and nulls render literally as "null"
 * exactly as the web template literal renders them.
 */
fun reorderDismissKey(analysis: ReorderAnalysis): String =
    "${analysis.itemId}:${analysis.suggestedReorderPointMilli}:${analysis.suggestedReorderQuantityMilli}"

/**
 * Web `DemandForecastChart.buildChartData` in milli (spec Dv8: the
 * simplified backward reconstruction is ported verbatim, quirks and
 * all). Quantities are signed as stored (received +, shipped -,
 * adjusted signed); movements of other items are ignored.
 *
 * Average daily consumption = |qty| of outbound (SHIPPED, or ADJUSTED
 * with qty < 0) within the last 90 days, divided by 90.
 *
 * Actuals, offsets -30..0: stock at end of day d reconstructed as
 * `max(0, currentStock + netFuture)` where netFuture sums movements
 * strictly after end-of-day(d) up to now. Each movement is undone by
 * subtracting its signed delta: RECEIVED -= qty, SHIPPED -= qty,
 * ADJUSTED -= qty. (Web's DemandForecastChart uses SHIPPED += qty,
 * which double-negates the stored negative shipped quantity and shows
 * past stock too high; Android deliberately corrects that sign.)
 *
 * Projections, offsets 1..90: linear burn at the daily average from
 * current stock, clamped at 0 each step, rounded to 0.1 unit
 * (100 milli, web `Math.round(x * 10) / 10`).
 *
 * Stockout day = ceil(currentStock / avgDaily) when avgDaily > 0,
 * else null (never fabricated).
 */
fun demandSeries(
    item: AnalyticsItemLite,
    movements: List<ReorderMovementInput>,
    nowMillis: Long,
): DemandSeries {
    val zone = ZoneId.systemDefault()
    val cutoffMillis = nowMillis - 90L * DAY_MS
    val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val starts = LongArray(30) { nowDate.minusDays(29L - it).atStartOfDay(zone).toInstant().toEpochMilli() }
    val changes = LongArray(starts.size)
    var outboundMilli = 0L
    for (movement in movements) {
        if (movement.itemId != item.id) continue
        val time = movement.createdAtMillis
        // The web average has only a lower bound; actuals stop at now.
        if (time >= cutoffMillis && (movement.kind == AnalyticsMovementKind.SHIPPED ||
                (movement.kind == AnalyticsMovementKind.ADJUSTED && movement.quantityMilli < 0))) {
            outboundMilli += abs(movement.quantityMilli)
        }
        if (time < starts.first() || time > nowMillis) continue
        // Last start <= time, including coincident starts across a skipped local date.
        var lo = 0
        var hi = starts.size
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            if (starts[mid] <= time) lo = mid else hi = mid
        }
        changes[lo] += movement.quantityMilli
    }
    val avgDailyMilli = outboundMilli.toDouble() / 90.0

    val points = mutableListOf<DemandPoint>()
    var actual = item.currentStockMilli - changes.sum()
    for (dayOffset in -30..0) {
        if (dayOffset > -30) actual += changes[dayOffset + 29]
        points += DemandPoint(
            dayOffset = dayOffset,
            actualMilli = maxOf(0L, actual),
            projectedMilli = null,
        )
    }

    var projectedMilli = item.currentStockMilli.toDouble()
    for (dayOffset in 1..90) {
        projectedMilli = maxOf(0.0, projectedMilli - avgDailyMilli)
        points += DemandPoint(
            dayOffset = dayOffset,
            actualMilli = null,
            projectedMilli = Math.round(projectedMilli / 100.0) * 100L,
        )
    }

    val stockoutDay = if (avgDailyMilli > 0) {
        ceil(item.currentStockMilli.toDouble() / avgDailyMilli).toInt().coerceAtLeast(0)
    } else {
        null
    }

    return DemandSeries(
        avgDailyMilli = avgDailyMilli,
        stockoutDay = stockoutDay,
        points = points,
    )
}
