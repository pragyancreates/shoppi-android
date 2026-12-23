package com.shoppi.model.analytics

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.catalog.StockStatus
import com.shoppi.model.purchase.PurchaseSpendEvent
import com.shoppi.model.stock.AnalyticsMovementKind
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Hand-computed fixtures for the analytics transforms (spec §5.2/§5.3/§5.4/§5.5).
 * Web sources (read-only): StockSummaryCards, StockByCategoryChart,
 * StockStatusChart, MovementTrendsChart, TurnoverAnalysis,
 * CostByCategoryChart, CostTrendChart, ForecastSummary,
 * DemandForecastChart, DashboardReorderSection, useDismissedInsights.
 * Now = Tue 2026-12-15T12:00 local (so Dec 14 = Monday, Dec 13 = Sunday).
 * Quantities are milli-units, money is paise.
 */
class AnalyticsTransformsTest {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val nowLocal: LocalDateTime = LocalDateTime.of(2026, 12, 15, 12, 0)
    private val nowMillis: Long = nowLocal.atZone(zone).toInstant().toEpochMilli()

    private fun atLocal(year: Int, month: Int, day: Int, hour: Int = 10): Long =
        LocalDateTime.of(year, month, day, hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun startOfDayMillis(date: LocalDate): Long =
        date.atStartOfDay(zone).toInstant().toEpochMilli()

    private var seq = 0

    private fun lite(
        id: String,
        stockMilli: Long = 0,
        reorderPointMilli: Long = 0,
        costPricePaise: Long = 0,
        categoryId: String? = null,
        supplierId: String? = null,
        status: String = "active",
    ): AnalyticsItemLite = AnalyticsItemLite(
        id = id,
        name = "Item $id",
        sku = "SKU-$id",
        status = status,
        categoryId = categoryId,
        supplierId = supplierId,
        currentStockMilli = stockMilli,
        reorderPointMilli = reorderPointMilli,
        costPricePaise = costPricePaise,
    )

    private fun movement(
        itemId: String,
        kind: AnalyticsMovementKind,
        quantityMilli: Long,
        createdAtMillis: Long,
    ): ReorderMovementInput {
        seq++
        return ReorderMovementInput(
            id = "m$seq",
            itemId = itemId,
            kind = kind,
            quantityMilli = quantityMilli,
            createdAtMillis = createdAtMillis,
        )
    }

    private fun analysis(
        id: String,
        currentPointMilli: Long,
        suggestedPointMilli: Long?,
        suggestedQtyMilli: Long?,
        daysUntilStockout: Int?,
        stockMilli: Long = 10_000,
    ): ReorderAnalysis = ReorderAnalysis(
        itemId = id,
        itemName = "Item $id",
        sku = "SKU-$id",
        currentStockMilli = stockMilli,
        currentReorderPointMilli = currentPointMilli,
        suggestedReorderPointMilli = suggestedPointMilli,
        suggestedReorderQuantityMilli = suggestedQtyMilli,
        avgDailyConsumptionMilli = 0.0,
        daysUntilStockout = daysUntilStockout,
        confidence = ConfidenceLevel.LOW,
        leadTimeDays = null,
    )

    // (a) Cards over 3 items incl negative stock:
    // A: 10u x Rs250 = 250_000p; B: -2u x Rs100 = -20_000p; C: 4.002u x Rs100 = 40_020p.
    // Total 270_020p; mean stock = (10_000 - 2_000 + 4_002)/3 = 4_000.667 -> 4_001 half-up;
    // below reorder: B (-2_000 < 1_000) and C (4_002 < 5_000) = 2.
    @Test fun stockCardsIncludeNegativeStockAndRoundAverageHalfUp() {
        val items = listOf(
            lite("a", stockMilli = 10_000, reorderPointMilli = 5_000, costPricePaise = 25_000),
            lite("b", stockMilli = -2_000, reorderPointMilli = 1_000, costPricePaise = 10_000),
            lite("c", stockMilli = 4_002, reorderPointMilli = 5_000, costPricePaise = 10_000),
        )
        val metrics = summarizeStockCards(items)
        assertThat(metrics.totalValuePaise).isEqualTo(270_020L)
        assertThat(metrics.totalSkus).isEqualTo(3)
        assertThat(metrics.avgStockMilli).isEqualTo(4_001L)
        assertThat(metrics.belowReorderCount).isEqualTo(2)

        assertThat(summarizeStockCards(emptyList())).isEqualTo(
            StockSummaryMetrics(
                totalValuePaise = 0,
                totalSkus = 0,
                avgStockMilli = 0,
                belowReorderCount = 0,
            ),
        )
    }

    // (b) Category counts: null-category and unknown-category items excluded,
    // zero-count categories excluded, sorted by count desc.
    @Test fun itemsByCategoryExcludesNullUnknownAndZero() {
        val categories = listOf("cat-a" to "Produce", "cat-b" to "Dairy", "cat-c" to "Empty")
        val items = listOf(
            lite("i1", categoryId = "cat-a"),
            lite("i2", categoryId = "cat-a"),
            lite("i3", categoryId = "cat-b"),
            lite("i4", categoryId = null),
            lite("i5", categoryId = "cat-x"),
        )
        assertThat(itemsByCategory(items, categories)).containsExactly(
            CategoryCount(categoryId = "cat-a", name = "Produce", count = 2),
            CategoryCount(categoryId = "cat-b", name = "Dairy", count = 1),
        ).inOrder()
    }

    // (c) Status slices in IN/LOW/OUT order, zero-count slices dropped (web
    // filters value > 0); negative stock vanishes from every slice.
    // IN: 10_000 > 5_000 (1). LOW: stock == reorder and 0 < stock <= reorder (2).
    // OUT: stock == 0 (1). Negative items (2) are in no slice.
    @Test fun stockStatusDistributionDropsZeroSlicesAndNegativeVanishes() {
        val items = listOf(
            lite("in", stockMilli = 10_000, reorderPointMilli = 5_000),
            lite("low-eq", stockMilli = 5_000, reorderPointMilli = 5_000),
            lite("low", stockMilli = 1_000, reorderPointMilli = 5_000),
            lite("out", stockMilli = 0, reorderPointMilli = 5_000),
            lite("neg1", stockMilli = -1_000, reorderPointMilli = 0),
            lite("neg2", stockMilli = -5_000, reorderPointMilli = 1_000),
        )
        assertThat(stockStatusDistribution(items)).containsExactly(
            StatusSlice(kind = StockStatus.IN, count = 1),
            StatusSlice(kind = StockStatus.LOW, count = 2),
            StatusSlice(kind = StockStatus.OUT, count = 1),
        ).inOrder()

        val onlyIn = listOf(
            lite("in", stockMilli = 10_000, reorderPointMilli = 5_000),
            lite("neg", stockMilli = -1_000, reorderPointMilli = 0),
        )
        assertThat(stockStatusDistribution(onlyIn)).containsExactly(
            StatusSlice(kind = StockStatus.IN, count = 1),
        ).inOrder()
        assertThat(stockStatusDistribution(emptyList())).isEmpty()
    }

    // (d) Cost by category: Produce 250_000 - 20_000 = 230_000; Uncategorized
    // (null 100_000 + unknown-category 10_000) = 110_000; Dairy 40_000.
    // Descending, positive only.
    @Test fun costByCategoryIncludesUncategorizedAndPositiveOnly() {
        val categories = listOf("cat-a" to "Produce", "cat-b" to "Dairy")
        val items = listOf(
            lite("a", stockMilli = 10_000, costPricePaise = 25_000, categoryId = "cat-a"),
            lite("b", stockMilli = -2_000, costPricePaise = 10_000, categoryId = "cat-a"),
            lite("c", stockMilli = 4_000, costPricePaise = 10_000, categoryId = "cat-b"),
            lite("d", stockMilli = 10_000, costPricePaise = 10_000, categoryId = null),
            lite("e", stockMilli = 1_000, costPricePaise = 10_000, categoryId = "cat-x"),
        )
        assertThat(costByCategory(items, categories)).containsExactly(
            CategoryCost(categoryId = "cat-a", name = "Produce", valuePaise = 230_000),
            CategoryCost(categoryId = null, name = "Uncategorized", valuePaise = 110_000),
            CategoryCost(categoryId = "cat-b", name = "Dairy", valuePaise = 40_000),
        ).inOrder()

        val negativeOnly = listOf(
            lite("n", stockMilli = -2_000, costPricePaise = 10_000, categoryId = "cat-a"),
        )
        assertThat(costByCategory(negativeOnly, categories)).isEmpty()
    }

    // (d2) Fractional-paise aggregate rounding (fix round 1): each item's
    // exact value is 1 milli x 400 paise = 400 thousandths of a paise =
    // 0.4 paise, rounding DOWN to 0 per item. Aggregated first (the web
    // points): 3 x 0.4 = 1.2 paise -> rounds half-up once to 1 paise.
    // Per-item rounding would give a 0 total and an empty (filtered-out)
    // category. Mirror case: 2 items at 0.6 paise each round UP to 1 per
    // item (per-item total 2), but the aggregate 1.2 paise rounds to 1.
    @Test fun stockValueRoundsOnceAtAggregateNotPerItem() {
        val categories = listOf("cat-a" to "Produce")
        val downItems = listOf(
            lite("f1", stockMilli = 1, reorderPointMilli = 0, costPricePaise = 400, categoryId = "cat-a"),
            lite("f2", stockMilli = 1, reorderPointMilli = 0, costPricePaise = 400, categoryId = "cat-a"),
            lite("f3", stockMilli = 1, reorderPointMilli = 0, costPricePaise = 400, categoryId = "cat-a"),
        )
        assertThat(summarizeStockCards(downItems).totalValuePaise).isEqualTo(1L)
        assertThat(costByCategory(downItems, categories)).containsExactly(
            CategoryCost(categoryId = "cat-a", name = "Produce", valuePaise = 1),
        ).inOrder()

        val upItems = listOf(
            lite("u1", stockMilli = 1, reorderPointMilli = 0, costPricePaise = 600, categoryId = "cat-a"),
            lite("u2", stockMilli = 1, reorderPointMilli = 0, costPricePaise = 600, categoryId = "cat-a"),
        )
        assertThat(summarizeStockCards(upItems).totalValuePaise).isEqualTo(1L)
        assertThat(costByCategory(upItems, categories)).containsExactly(
            CategoryCost(categoryId = "cat-a", name = "Produce", valuePaise = 1),
        ).inOrder()
    }

    // (e) Daily buckets (days <= 30): cutoff is now - 30d to the millisecond
    // and inclusive; buckets only for days with movements, ascending.
    // Nov 15 12:00 = exact cutoff -> shipped 1. Dec 13: received 1, shipped 1.
    // Dec 15: adjusted 1. Nov 10 movement is before the cutoff.
    @Test fun movementTrendsDailyBucketsWithInclusiveCutoff() {
        val movements = listOf(
            movement("x", AnalyticsMovementKind.RECEIVED, 1_000, atLocal(2026, 12, 13, 10)),
            movement("x", AnalyticsMovementKind.SHIPPED, -1_000, atLocal(2026, 12, 13, 11)),
            movement("x", AnalyticsMovementKind.ADJUSTED, -500, atLocal(2026, 12, 15, 9)),
            movement("x", AnalyticsMovementKind.RECEIVED, 1_000, atLocal(2026, 11, 10, 10)),
            movement("x", AnalyticsMovementKind.SHIPPED, -1_000, nowMillis - 30L * 86_400_000L),
        )
        val buckets = movementTrendBuckets(movements, days = 30, nowMillis = nowMillis)
        assertThat(buckets).containsExactly(
            TrendBucket(
                dayKeyStartMillis = startOfDayMillis(LocalDate.of(2026, 11, 15)),
                label = "Nov 15", received = 0, shipped = 1, adjusted = 0,
            ),
            TrendBucket(
                dayKeyStartMillis = startOfDayMillis(LocalDate.of(2026, 12, 13)),
                label = "Dec 13", received = 1, shipped = 1, adjusted = 0,
            ),
            TrendBucket(
                dayKeyStartMillis = startOfDayMillis(LocalDate.of(2026, 12, 15)),
                label = "Dec 15", received = 0, shipped = 0, adjusted = 1,
            ),
        ).inOrder()
        assertThat(movementTrendBuckets(emptyList(), days = 30, nowMillis = nowMillis)).isEmpty()
    }

    // (f) Weekly buckets (days > 30): Monday week-start. Sunday Dec 13 and
    // Saturday Dec 12 / Wednesday Dec 9 fall in the week starting Mon Dec 7;
    // Mon Dec 14 and Tue Dec 15 fall in the week starting Mon Dec 14.
    // A September movement is outside the 90-day window.
    @Test fun movementTrendsWeeklyBucketsStartOnMonday() {
        val movements = listOf(
            movement("x", AnalyticsMovementKind.RECEIVED, 1_000, atLocal(2026, 12, 13, 10)),
            movement("x", AnalyticsMovementKind.RECEIVED, 1_000, atLocal(2026, 12, 9, 10)),
            movement("x", AnalyticsMovementKind.SHIPPED, -1_000, atLocal(2026, 12, 14, 9)),
            movement("x", AnalyticsMovementKind.ADJUSTED, 500, atLocal(2026, 12, 15, 9)),
            movement("x", AnalyticsMovementKind.RECEIVED, 1_000, atLocal(2026, 9, 1, 10)),
        )
        val buckets = movementTrendBuckets(movements, days = 90, nowMillis = nowMillis)
        assertThat(buckets).containsExactly(
            TrendBucket(
                dayKeyStartMillis = startOfDayMillis(LocalDate.of(2026, 12, 7)),
                label = "Dec 7", received = 2, shipped = 0, adjusted = 0,
            ),
            TrendBucket(
                dayKeyStartMillis = startOfDayMillis(LocalDate.of(2026, 12, 14)),
                label = "Dec 14", received = 0, shipped = 1, adjusted = 1,
            ),
        ).inOrder()
    }

    // (g) Turnover: outbound = sum |qty| of SHIPPED only; rate =
    // outbound / max(stock, 1 unit). W: 4_000/max(0,1_000)=4.0; X: 30_000/10_000=3.0;
    // Z: 40_000/20_000=2.0; Y: 5_000/5_000=1.0. Most-reordered counts
    // RECEIVED movements only (Y=3, Z=2, X=1, W=0); shipped/adjusted
    // movements and other items' movements never inflate the count.
    @Test fun turnoverRankingsTieFreeWithReceivedOnlyMostReordered() {
        val items = listOf(
            lite("x", stockMilli = 10_000),
            lite("y", stockMilli = 5_000),
            lite("z", stockMilli = 20_000),
            lite("w", stockMilli = 0),
        )
        val movements = listOf(
            movement("x", AnalyticsMovementKind.SHIPPED, -30_000, atLocal(2026, 12, 10)),
            movement("y", AnalyticsMovementKind.SHIPPED, -5_000, atLocal(2026, 12, 10)),
            movement("z", AnalyticsMovementKind.SHIPPED, -40_000, atLocal(2026, 12, 10)),
            movement("w", AnalyticsMovementKind.SHIPPED, -4_000, atLocal(2026, 12, 10)),
            movement("x", AnalyticsMovementKind.RECEIVED, 5_000, atLocal(2026, 12, 11)),
            movement("y", AnalyticsMovementKind.RECEIVED, 5_000, atLocal(2026, 12, 11)),
            movement("y", AnalyticsMovementKind.RECEIVED, 5_000, atLocal(2026, 12, 12)),
            movement("y", AnalyticsMovementKind.RECEIVED, 5_000, atLocal(2026, 12, 13)),
            movement("y", AnalyticsMovementKind.ADJUSTED, -1_000, atLocal(2026, 12, 13)),
            movement("z", AnalyticsMovementKind.RECEIVED, 5_000, atLocal(2026, 12, 11)),
            movement("z", AnalyticsMovementKind.RECEIVED, 5_000, atLocal(2026, 12, 12)),
            movement("ghost", AnalyticsMovementKind.RECEIVED, 5_000, atLocal(2026, 12, 12)),
        )
        val rankings = turnoverRankings(items, movements)

        assertThat(rankings.fastest.map { it.itemId }).containsExactly("w", "x", "z", "y").inOrder()
        assertThat(rankings.fastest.map { it.turnoverRate })
            .containsExactly(4.0, 3.0, 2.0, 1.0).inOrder()
        assertThat(rankings.fastest[1].outboundMilli).isEqualTo(30_000L)
        assertThat(rankings.fastest[1].name).isEqualTo("Item x")
        assertThat(rankings.fastest[1].sku).isEqualTo("SKU-x")
        assertThat(rankings.slowest.map { it.itemId }).containsExactly("y", "z", "x", "w").inOrder()
        assertThat(rankings.mostReordered.map { it.itemId })
            .containsExactly("y", "z", "x", "w").inOrder()
        assertThat(rankings.mostReordered.map { it.receivedCount })
            .containsExactly(3, 2, 1, 0).inOrder()
    }

    // Turnover lists are capped at top 10: 12 items with rates 1.0..12.0.
    @Test fun turnoverListsCapAtTen() {
        val items = (1..12).map { i -> lite("t$i", stockMilli = 1_000) }
        val movements = (1..12).map { i ->
            movement("t$i", AnalyticsMovementKind.SHIPPED, -1_000L * i, atLocal(2026, 12, 10))
        }
        val rankings = turnoverRankings(items, movements)
        assertThat(rankings.fastest).hasSize(10)
        assertThat(rankings.slowest).hasSize(10)
        assertThat(rankings.mostReordered).hasSize(10)
        assertThat(rankings.fastest.first().itemId).isEqualTo("t12")
        assertThat(rankings.fastest.last().turnoverRate).isWithin(1e-9).of(3.0)
        assertThat(rankings.slowest.first().itemId).isEqualTo("t1")
    }

    // (h) Monthly spend: Nov 10_000 + 5_000 = 15_000 (cum 15_000);
    // Dec 2_500 (cum 17_500); Jan 7_500 (cum 25_000). Input is shuffled.
    @Test fun monthlySpendSeriesSortsAndAccumulates() {
        val events = listOf(
            PurchaseSpendEvent("s1", 7_500, atLocal(2027, 1, 5, 12)),
            PurchaseSpendEvent("s1", 2_500, atLocal(2026, 12, 1, 12)),
            PurchaseSpendEvent("s2", 5_000, atLocal(2026, 11, 20, 12)),
            PurchaseSpendEvent("s1", 10_000, atLocal(2026, 11, 15, 12)),
        )
        assertThat(monthlySpendSeries(events)).containsExactly(
            MonthSpend(monthKey = "2026-11", label = "Nov 2026",
                spendPaise = 15_000, cumulativePaise = 15_000),
            MonthSpend(monthKey = "2026-12", label = "Dec 2026",
                spendPaise = 2_500, cumulativePaise = 17_500),
            MonthSpend(monthKey = "2027-01", label = "Jan 2027",
                spendPaise = 7_500, cumulativePaise = 25_000),
        ).inOrder()
        assertThat(monthlySpendSeries(emptyList())).isEmpty()
    }

    // (i) Forecast summary hand computation:
    // A1 days=10, 20_000 -> 23_000 delta exactly 15% (NOT > 15%), qty 50_000.
    // A2 days=45, 10_000 -> 20_000 delta 100%, qty 30_000.
    // A3 days=null, suggested nulls.
    // A4 days=30, 20_000 -> 21_000 delta 5%, qty 12_000 (days<30 false, not visible).
    // A5 days=0, 5_000 -> 6_000 delta 20%, qty 12_000.
    // atRisk (days <= 30, non-null): A1, A4, A5 = 3.
    // avgDays over non-null (10+45+30+0)/4 = 21.25 -> 21.
    // Suggested units (dashboard-visible, point+qty known): A1 (via days<30)
    // 50_000 + A2 30_000 + A5 12_000 = 92_000.
    // Needs attention (delta strictly > 15%): A2, A5 = 2 (A1 exactly 15% out).
    @Test fun forecastSummaryHandComputedWithExactlyFifteenPercentBoundary() {
        val a1 = analysis("a1", 20_000, 23_000, 50_000, daysUntilStockout = 10)
        val a2 = analysis("a2", 10_000, 20_000, 30_000, daysUntilStockout = 45)
        val a3 = analysis("a3", 5_000, null, null, daysUntilStockout = null)
        val a4 = analysis("a4", 20_000, 21_000, 12_000, daysUntilStockout = 30)
        val a5 = analysis("a5", 5_000, 6_000, 12_000, daysUntilStockout = 0)

        val summary = forecastSummary(listOf(a1, a2, a3, a4, a5))
        assertThat(summary.atRiskCount).isEqualTo(3)
        assertThat(summary.avgDaysOfSupply).isEqualTo(21)
        assertThat(summary.suggestedReorderUnitsMilli).isEqualTo(92_000L)
        assertThat(summary.needsAttentionCount).isEqualTo(2)

        // All-null stockout basis: average is 0, never fabricated.
        val none = forecastSummary(listOf(a3))
        assertThat(none).isEqualTo(
            ForecastSummaryMetrics(
                atRiskCount = 0,
                avgDaysOfSupply = 0,
                suggestedReorderUnitsMilli = 0,
                needsAttentionCount = 0,
            ),
        )
    }

    // Visibility/delta helpers (§5.4): delta ratio uses max(current, 1 unit);
    // exactly 15% is not visible on delta alone but IS visible via days < 30;
    // a null suggestion with days < 30 is still dashboard-visible; null
    // suggestion with no stockout clock is not visible and its ratio is 0.
    @Test fun dashboardVisibilityAndDeltaRatioBoundaries() {
        val exactly15Far = analysis("e15far", 20_000, 23_000, 50_000, daysUntilStockout = 45)
        val exactly15Near = analysis("e15near", 20_000, 23_000, 50_000, daysUntilStockout = 10)
        val bigDeltaNoClock = analysis("big", 10_000, 20_000, 30_000, daysUntilStockout = null)
        val nullSuggNear = analysis("nsn", 5_000, null, null, daysUntilStockout = 10)
        val nullSuggNoClock = analysis("nsnc", 5_000, null, null, daysUntilStockout = null)
        val zeroCurrent = analysis("zc", 0, 2_000, 9_000, daysUntilStockout = null)

        assertThat(reorderDeltaRatio(exactly15Far)).isWithin(1e-9).of(0.15)
        assertThat(reorderDeltaRatio(bigDeltaNoClock)).isWithin(1e-9).of(1.0)
        assertThat(reorderDeltaRatio(nullSuggNoClock)).isWithin(1e-9).of(0.0)
        // Denominator floors at 1 unit: |2_000 - 0| / max(0, 1_000) = 2.0.
        assertThat(reorderDeltaRatio(zeroCurrent)).isWithin(1e-9).of(2.0)

        assertThat(isDashboardVisibleReorder(exactly15Far)).isFalse()
        assertThat(isDashboardVisibleReorder(exactly15Near)).isTrue()
        assertThat(isDashboardVisibleReorder(bigDeltaNoClock)).isTrue()
        assertThat(isDashboardVisibleReorder(nullSuggNear)).isTrue()
        assertThat(isDashboardVisibleReorder(nullSuggNoClock)).isFalse()
    }

    // Dismissal keys: web template "{itemId}:{suggestedPoint}:{suggestedQty}"
    // with nulls rendering literally "null"; kind wires feed the T5 store key.
    @Test fun reorderDismissKeyRendersMilliValuesAndNulls() {
        val known = analysis("a1", 20_000, 23_000, 50_000, daysUntilStockout = 10)
        val unknown = analysis("a3", 5_000, null, null, daysUntilStockout = null)
        assertThat(reorderDismissKey(known)).isEqualTo("a1:23000:50000")
        assertThat(reorderDismissKey(unknown)).isEqualTo("a3:null:null")
        assertThat(InsightDismissKind.REORDER.wire).isEqualTo("reorder")
        assertThat(InsightDismissKind.ANOMALY.wire).isEqualTo("anomaly")
    }

    // (j) Demand series, 5 movements, web DemandForecastChart sign rules
    // (quantities signed as stored: received +, shipped -, adjusted signed):
    //   Dec 15 09:00 SHIPPED -2_000; Dec 14 10:00 RECEIVED +10_000;
    //   Dec 13 10:00 ADJUSTED -1_000; Dec 10 10:00 SHIPPED -6_000;
    //   Dec 5 10:00 RECEIVED +5_000. Current stock 20_000.
    // Outbound in 90d: 2_000 + 1_000 (adj<0) + 6_000 = 9_000 -> avg 100.0/day;
    // stockout = ceil(20_000/100) = 200.
    // Actual(d) = max(0, 20_000 + netFuture) with netFuture over moves after
    // end-of-day(d) and <= now, undo of each signed delta: RECEIVED -= qty,
    // SHIPPED -= qty, ADJUSTED -= qty.
    //   d -30..-11 (before Dec 5): all 5 moves future; backward undo of the
    //     signed delta subtracts each qty: -5_000 (recv) +6_000 (ship -6_000)
    //     +1_000 (adj -1_000) -10_000 (recv) +2_000 (ship -2_000) = -6_000 -> 14_000.
    //   d -10..-6 (Dec 5..9): Dec 5 receipt excluded: net -1_000 -> 19_000.
    //   d -5..-3 (Dec 10..12): Dec 10 shipment also excluded: net -7_000 -> 13_000.
    //   d -2 (Dec 13): adjustment also excluded: net -8_000 -> 12_000.
    //   d -1 (Dec 14): receipt also excluded: net +2_000 -> 22_000.
    //   d 0 (Dec 15): nothing future: 20_000.
    // Projection at 100/day, rounded to 0.1 unit (100 milli):
    //   d1 19_900, d2 19_800, d90 11_000.
    @Test fun demandBucketsMatchDayEndScanAtMidnightAndFutureCutoffs() {
        val item = lite("a", stockMilli = 100_000)
        val starts = (-29..0).map {
            nowLocal.toLocalDate().plusDays(it.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
        }
        val rows = starts.flatMap {
            listOf(movement("a", AnalyticsMovementKind.RECEIVED, 100, it - 1),
                movement("a", AnalyticsMovementKind.ADJUSTED, -200, it))
        }.reversed() + movement("a", AnalyticsMovementKind.SHIPPED, -3000, nowMillis + 1)
        val series = demandSeries(item, rows, nowMillis)
        assertThat(series.avgDailyMilli).isEqualTo(100.0)
        for ((index, start) in starts.withIndex()) {
            val net = rows.filter { it.createdAtMillis in start..nowMillis }.sumOf { it.quantityMilli }
            assertThat(series.points[index].actualMilli).isEqualTo(item.currentStockMilli - net)
        }
        assertThat(series.points[30].actualMilli).isEqualTo(item.currentStockMilli)
    }

    @Test fun demandSeriesFiveMovementsReconstructsDayByDay() {
        val item = lite("d1", stockMilli = 20_000)
        val movements = listOf(
            movement("d1", AnalyticsMovementKind.SHIPPED, -2_000, atLocal(2026, 12, 15, 9)),
            movement("d1", AnalyticsMovementKind.RECEIVED, 10_000, atLocal(2026, 12, 14, 10)),
            movement("d1", AnalyticsMovementKind.ADJUSTED, -1_000, atLocal(2026, 12, 13, 10)),
            movement("d1", AnalyticsMovementKind.SHIPPED, -6_000, atLocal(2026, 12, 10, 10)),
            movement("d1", AnalyticsMovementKind.RECEIVED, 5_000, atLocal(2026, 12, 5, 10)),
        )
        val series = demandSeries(item, movements, nowMillis)

        assertThat(series.avgDailyMilli).isWithin(1e-9).of(100.0)
        assertThat(series.stockoutDay).isEqualTo(200)
        assertThat(series.points).hasSize(121)

        val actualByOffset = series.points
            .filter { it.actualMilli != null }
            .associate { it.dayOffset to it.actualMilli }
        assertThat(series.points.map { it.dayOffset }).containsExactlyElementsIn(-30..90).inOrder()
        assertThat(actualByOffset.keys).containsExactlyElementsIn(-30..0)
        assertThat(actualByOffset.getValue(-30)).isEqualTo(14_000L)
        assertThat(actualByOffset.getValue(-11)).isEqualTo(14_000L)
        assertThat(actualByOffset.getValue(-10)).isEqualTo(19_000L)
        assertThat(actualByOffset.getValue(-6)).isEqualTo(19_000L)
        assertThat(actualByOffset.getValue(-5)).isEqualTo(13_000L)
        assertThat(actualByOffset.getValue(-3)).isEqualTo(13_000L)
        assertThat(actualByOffset.getValue(-2)).isEqualTo(12_000L)
        assertThat(actualByOffset.getValue(-1)).isEqualTo(22_000L)
        assertThat(actualByOffset.getValue(0)).isEqualTo(20_000L)
        // Historical points carry no projection and vice versa.
        assertThat(series.points.single { it.dayOffset == 0 }.projectedMilli).isNull()
        assertThat(series.points.single { it.dayOffset == 1 }.actualMilli).isNull()

        val projectedByOffset = series.points
            .filter { it.projectedMilli != null }
            .associate { it.dayOffset to it.projectedMilli }
        assertThat(projectedByOffset.keys).containsExactlyElementsIn(1..90)
        assertThat(projectedByOffset.getValue(1)).isEqualTo(19_900L)
        assertThat(projectedByOffset.getValue(2)).isEqualTo(19_800L)
        assertThat(projectedByOffset.getValue(90)).isEqualTo(11_000L)
    }

    // Demand clamps: a large future receipt drives reconstructed actuals to
    // the 0 floor and a fast burn drives projections to 0 and holds them.
    // Stock 1_000; RECEIVED +50_000 Dec 15 (future for days -2..-1, so those
    // actuals clamp to 0), SHIPPED -90_000 Dec 5 (in-window outbound only, so
    // it drives the average without masking the receipt's clamp):
    // avg = 90_000/90 = 1_000/day; stockout = ceil(1_000/1_000) = 1.
    @Test fun demandSeriesClampsActualAndProjectedAtZero() {
        val item = lite("d2", stockMilli = 1_000)
        val movements = listOf(
            movement("d2", AnalyticsMovementKind.SHIPPED, -90_000, atLocal(2026, 12, 5, 10)),
            movement("d2", AnalyticsMovementKind.RECEIVED, 50_000, atLocal(2026, 12, 15, 9)),
        )
        val series = demandSeries(item, movements, nowMillis)
        assertThat(series.avgDailyMilli).isWithin(1e-9).of(1_000.0)
        assertThat(series.stockoutDay).isEqualTo(1)
        val byOffset = series.points.associateBy { it.dayOffset }
        assertThat(byOffset.getValue(0).actualMilli).isEqualTo(1_000L)
        assertThat(byOffset.getValue(-1).actualMilli).isEqualTo(0L)
        assertThat(byOffset.getValue(-2).actualMilli).isEqualTo(0L)
        assertThat(byOffset.getValue(1).projectedMilli).isEqualTo(0L)
        assertThat(byOffset.getValue(90).projectedMilli).isEqualTo(0L)

        // No consumption: stockout stays null (never fabricated).
        val idle = demandSeries(item, emptyList(), nowMillis)
        assertThat(idle.avgDailyMilli).isWithin(1e-9).of(0.0)
        assertThat(idle.stockoutDay).isNull()
        assertThat(idle.points.single { it.dayOffset == 90 }.projectedMilli).isEqualTo(1_000L)
    }

    // Stockout day must never fabricate a negative/zero-day clock: when
    // current stock is <= 0 the ceil() result is clamped to 0, not shown as
    // a negative "days until stockout" badge.
    @Test fun negativeStockProducesZeroStockoutDay() {
        val item = lite("d4", stockMilli = -5_000)
        val movements = listOf(
            movement("d4", AnalyticsMovementKind.SHIPPED, -90_000, atLocal(2026, 12, 10, 10)),
        )
        val series = demandSeries(item, movements, nowMillis)
        assertThat(series.avgDailyMilli).isWithin(1e-9).of(1_000.0)
        assertThat(series.stockoutDay).isEqualTo(0)
    }

    @Test fun zeroStockProducesZeroStockoutDay() {
        val item = lite("d5", stockMilli = 0)
        val movements = listOf(
            movement("d5", AnalyticsMovementKind.SHIPPED, -90_000, atLocal(2026, 12, 10, 10)),
        )
        val series = demandSeries(item, movements, nowMillis)
        assertThat(series.avgDailyMilli).isWithin(1e-9).of(1_000.0)
        assertThat(series.stockoutDay).isEqualTo(0)
    }

    // Movements belonging to other items never enter an item's demand series
    // (web filters by itemId before reconstructing).
    @Test fun demandSeriesIgnoresOtherItemsMovements() {
        val item = lite("d3", stockMilli = 5_000)
        val movements = listOf(
            movement("other", AnalyticsMovementKind.SHIPPED, -9_000, atLocal(2026, 12, 15, 9)),
        )
        val series = demandSeries(item, movements, nowMillis)
        assertThat(series.avgDailyMilli).isWithin(1e-9).of(0.0)
        assertThat(series.stockoutDay).isNull()
        assertThat(series.points.single { it.dayOffset == 0 }.actualMilli).isEqualTo(5_000L)
    }
}
