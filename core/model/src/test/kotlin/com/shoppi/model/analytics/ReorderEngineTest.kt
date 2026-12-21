package com.shoppi.model.analytics

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.stock.AnalyticsMovementKind
import com.shoppi.model.stock.analyticsKindOfWire
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Port of web `src/lib/reorder-engine.ts` (read-only source of truth).
 * Fixtures are hand-computed in milli-units; now = 2026-12-15T12:00 local.
 */
class ReorderEngineTest {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val nowLocal: LocalDateTime = LocalDateTime.of(2026, 12, 15, 12, 0)
    private val nowMillis: Long = nowLocal.atZone(zone).toInstant().toEpochMilli()

    /** Epoch millis [daysAgo] calendar days before now, same local time. */
    private fun at(daysAgo: Long): Long =
        nowLocal.minusDays(daysAgo).atZone(zone).toInstant().toEpochMilli()

    private var seq = 0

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

    private fun item(
        id: String,
        stockMilli: Long = 20_000,
        reorderPointMilli: Long = 5_000,
        status: String = "active",
        supplierId: String? = "s1",
    ): ReorderItemInput = ReorderItemInput(
        id = id,
        name = "Item $id",
        sku = "SKU-$id",
        status = status,
        currentStockMilli = stockMilli,
        currentReorderPointMilli = reorderPointMilli,
        supplierId = supplierId,
    )

    /** One shipped movement per day for offsets [offsets] days ago. */
    private fun shipped(
        itemId: String,
        quantityMilli: Long,
        offsets: IntRange,
    ): List<ReorderMovementInput> =
        offsets.map {
            movement(itemId, AnalyticsMovementKind.SHIPPED, quantityMilli, at(it.toLong()))
        }

    private fun analyzeSingle(
        item: ReorderItemInput,
        movements: List<ReorderMovementInput>,
        leadBySupplier: Map<String, Int?> = mapOf("s1" to 7),
    ): ReorderAnalysis =
        analyzeAllItems(listOf(item), movements, leadBySupplier, nowMillis).single()

    @Test fun readsSharedHistoryOnceAndPreservesOrderedResults() {
        val items = listOf(item("b"), item("a"), item("missing"), item("inactive", status = "inactive"))
        val movements = shipped("a", 2_000, 0..89) + shipped("b", 2_000, 0..89) +
            shipped("inactive", 10_000, 0..89)
        var reads = 0
        val countedHistory = object : AbstractList<ReorderMovementInput>() {
            override val size: Int get() = movements.size
            override fun get(index: Int): ReorderMovementInput {
                reads++
                return movements[index]
            }
        }

        val results = analyzeAllItems(items, countedHistory, mapOf("s1" to 7), nowMillis)

        assertThat(reads).isEqualTo(movements.size)
        assertThat(results).containsExactly(
            analyzeSingle(items[0], movements.filter { it.itemId == "b" }),
            analyzeSingle(items[1], movements.filter { it.itemId == "a" }),
            analyzeSingle(items[2], emptyList()),
        ).inOrder()
    }

    // (a) 90 days x 2 units shipped, stock 20 units, lead 7:
    // mean 2_000, sd 0 -> point ceil(2_000*7)=14_000; qty ceil(2_000*37)=74_000;
    // daysUntil floor(20_000/2_000)=10; oldest 89d -> HIGH.
    @Test fun constantConsumptionMatchesHandComputation() {
        val analysis = analyzeSingle(
            item = item("a"),
            movements = shipped("a", 2_000, 0..89),
        )
        assertThat(analysis.itemId).isEqualTo("a")
        assertThat(analysis.itemName).isEqualTo("Item a")
        assertThat(analysis.sku).isEqualTo("SKU-a")
        assertThat(analysis.currentStockMilli).isEqualTo(20_000L)
        assertThat(analysis.currentReorderPointMilli).isEqualTo(5_000L)
        assertThat(analysis.currentReorderQuantityMilli).isEqualTo(0L)
        assertThat(analysis.avgDailyConsumptionMilli).isWithin(1e-9).of(2_000.0)
        assertThat(analysis.suggestedReorderPointMilli).isEqualTo(14_000L)
        assertThat(analysis.suggestedReorderQuantityMilli).isEqualTo(74_000L)
        assertThat(analysis.daysUntilStockout).isEqualTo(10)
        assertThat(analysis.confidence).isEqualTo(ConfidenceLevel.HIGH)
        assertThat(analysis.leadTimeDays).isEqualTo(7)
    }

    // (b) No outbound movement: avg 0, point 0 (lead known), qty = web minimum
    // 1 unit = 1_000 milli, daysUntil null.
    @Test fun noOutboundGivesZeroPointMinimumQuantityAndNullStockout() {
        val analysis = analyzeSingle(
            item = item("b"),
            movements = listOf(movement("b", AnalyticsMovementKind.RECEIVED, 9_000, at(0))),
        )
        assertThat(analysis.avgDailyConsumptionMilli).isWithin(1e-9).of(0.0)
        assertThat(analysis.suggestedReorderPointMilli).isEqualTo(0L)
        assertThat(analysis.suggestedReorderQuantityMilli).isEqualTo(1_000L)
        assertThat(analysis.daysUntilStockout).isNull()
        assertThat(analysis.leadTimeDays).isEqualTo(7)
    }

    // (c) Unknown lead time (supplier absent from map / no supplier):
    // both suggestions null, daysUntil still computed.
    @Test fun unknownLeadTimeNullsSuggestionsButKeepsStockout() {
        val missing = analyzeSingle(
            item = item("c1", supplierId = "nope"),
            movements = shipped("c1", 2_000, 0..89),
        )
        assertThat(missing.suggestedReorderPointMilli).isNull()
        assertThat(missing.suggestedReorderQuantityMilli).isNull()
        assertThat(missing.leadTimeDays).isNull()
        assertThat(missing.daysUntilStockout).isEqualTo(10)
        assertThat(missing.avgDailyConsumptionMilli).isWithin(1e-9).of(2_000.0)

        val noSupplier = analyzeSingle(
            item = item("c2", supplierId = null),
            movements = shipped("c2", 2_000, 0..89),
        )
        assertThat(noSupplier.suggestedReorderPointMilli).isNull()
        assertThat(noSupplier.suggestedReorderQuantityMilli).isNull()
        assertThat(noSupplier.leadTimeDays).isNull()
        assertThat(noSupplier.daysUntilStockout).isEqualTo(10)
    }

    // (d) Confidence from oldest movement of ANY kind in full history:
    // 60d -> HIGH, 30d -> MEDIUM, 29d -> LOW, no movements -> LOW.
    @Test fun confidenceBoundaries() {
        val items = listOf(item("c60"), item("c30"), item("c29"), item("cEmpty"))
        val movements = listOf(
            movement("c60", AnalyticsMovementKind.RECEIVED, 1_000, at(60)),
            movement("c30", AnalyticsMovementKind.RECEIVED, 1_000, at(30)),
            movement("c29", AnalyticsMovementKind.RECEIVED, 1_000, at(29)),
        )
        val byId = analyzeAllItems(items, movements, mapOf("s1" to 7), nowMillis)
            .associateBy { it.itemId }
        assertThat(byId.getValue("c60").confidence).isEqualTo(ConfidenceLevel.HIGH)
        assertThat(byId.getValue("c30").confidence).isEqualTo(ConfidenceLevel.MEDIUM)
        assertThat(byId.getValue("c29").confidence).isEqualTo(ConfidenceLevel.LOW)
        assertThat(byId.getValue("cEmpty").confidence).isEqualTo(ConfidenceLevel.LOW)
    }

    // Extra pin (C4): web differenceInDays truncates the partial last day.
    // A movement at 13:00 on the calendar day 60 days before now (12:00) is
    // only 59 full days old -> MEDIUM, not the HIGH a date-key diff reports.
    @Test fun partialPreviousDayTruncatesConfidenceHistory() {
        val sixtyCalendarDaysAgoAt13 = nowLocal.minusDays(60).plusHours(1)
            .atZone(zone).toInstant().toEpochMilli()
        val analysis = analyzeSingle(
            item = item("cPartial"),
            movements = listOf(
                movement("cPartial", AnalyticsMovementKind.RECEIVED, 1_000, sixtyCalendarDaysAgoAt13),
            ),
        )
        assertThat(analysis.confidence).isEqualTo(ConfidenceLevel.MEDIUM)
    }

    // (e) Non-active items excluded; results sorted by daysUntilStockout
    // ascending with null (no consumption) last.
    @Test fun activeOnlyAndNullsLastSort() {
        val items = listOf(
            item("calm"),
            item("mid", stockMilli = 20_000),
            item("gone", status = "discontinued"),
            item("urgent", stockMilli = 0),
            item("old", status = "archived"),
        )
        val movements = shipped("mid", 2_000, 0..89) +
            shipped("urgent", 2_000, 0..89) +
            shipped("gone", 2_000, 0..89) +
            shipped("old", 2_000, 0..89)
        val result = analyzeAllItems(items, movements, mapOf("s1" to 7), nowMillis)
        assertThat(result.map { it.itemId }).containsExactly("urgent", "mid", "calm").inOrder()
        assertThat(result.map { it.daysUntilStockout }).containsExactly(0, 10, null).inOrder()
    }

    // (f) Outbound = Shipped or Adjusted with qty < 0. Adjusted -5_000 today
    // counts 5_000 in bucket 0; Adjusted +5_000 and Received are ignored.
    // mean = 5_000/90; qty = ceil(mean*37) = 2_056; stock 0 -> daysUntil 0.
    @Test fun outboundClassification() {
        val movements = listOf(
            movement("f", AnalyticsMovementKind.ADJUSTED, -5_000, at(0)),
            movement("f", AnalyticsMovementKind.ADJUSTED, 5_000, at(0)),
            movement("f", AnalyticsMovementKind.RECEIVED, 9_000, at(0)),
        )
        val analysis = analyzeSingle(item = item("f", stockMilli = 0), movements = movements)
        assertThat(analysis.avgDailyConsumptionMilli).isWithin(1e-9).of(5_000.0 / 90.0)
        assertThat(analysis.suggestedReorderQuantityMilli).isEqualTo(2_056L)
        assertThat(analysis.daysUntilStockout).isEqualTo(0)
    }

    // (g) Window: movement 89d ago lands in bucket 89 (included);
    // movement 120d ago is excluded from consumption but still counts
    // as confidence history (HIGH). Exact cutoff (now - 90d in ms) is
    // included (web ">="), 1ms before it is excluded.
    @Test fun windowBoundaries() {
        val day89 = analyzeSingle(
            item = item("g89"),
            movements = listOf(movement("g89", AnalyticsMovementKind.SHIPPED, 9_000, at(89))),
        )
        assertThat(day89.avgDailyConsumptionMilli).isWithin(1e-9).of(100.0)

        val day120 = analyzeSingle(
            item = item("g120"),
            movements = listOf(movement("g120", AnalyticsMovementKind.SHIPPED, 9_000, at(120))),
        )
        assertThat(day120.avgDailyConsumptionMilli).isWithin(1e-9).of(0.0)
        assertThat(day120.daysUntilStockout).isNull()
        assertThat(day120.confidence).isEqualTo(ConfidenceLevel.HIGH)

        val cutoffMillis = nowMillis - 90L * 86_400_000L
        val atCutoff = analyzeSingle(
            item = item("gCut"),
            movements = listOf(
                movement("gCut", AnalyticsMovementKind.SHIPPED, 9_000, cutoffMillis),
            ),
        )
        assertThat(atCutoff.avgDailyConsumptionMilli).isWithin(1e-9).of(100.0)

        val beforeCutoff = analyzeSingle(
            item = item("gBefore"),
            movements = listOf(
                movement("gBefore", AnalyticsMovementKind.SHIPPED, 9_000, cutoffMillis - 1),
            ),
        )
        assertThat(beforeCutoff.avgDailyConsumptionMilli).isWithin(1e-9).of(0.0)
    }

    // (h) Alternating 0 / 4-unit days over 90 days (45 shipments of 4_000):
    // mean 2_000, population sd 2_000. Lead 4:
    // point = ceil(2_000*4 + 1.5*2_000*sqrt(4)) = ceil(8_000+6_000) = 14_000.
    // Lead 0 pins sqrt(max(lead,1)): ceil(1.5*2_000*1) = 3_000.
    @Test fun alternatingDaysPopulationSd() {
        val movements = (0..88 step 2).map { offset ->
            movement("h", AnalyticsMovementKind.SHIPPED, 4_000, at(offset.toLong()))
        }
        assertThat(movements).hasSize(45)
        assertThat(calculateReorderPoint(movements, 4, nowMillis)).isEqualTo(14_000L)
        assertThat(calculateReorderPoint(movements, 0, nowMillis)).isEqualTo(3_000L)
        assertThat(calculateReorderQuantity(2_000.0, 4)).isEqualTo(68_000L)
        assertThat(calculateReorderQuantity(2_000.0, 7)).isEqualTo(74_000L)
        assertThat(calculateReorderQuantity(0.0, 7)).isEqualTo(1_000L)
        assertThat(calculateReorderQuantity(-5.0, 7)).isEqualTo(1_000L)

        val analysis = analyzeSingle(
            item = item("h", stockMilli = 20_000),
            movements = movements,
            leadBySupplier = mapOf("s1" to 4),
        )
        assertThat(analysis.avgDailyConsumptionMilli).isWithin(1e-9).of(2_000.0)
        assertThat(analysis.suggestedReorderPointMilli).isEqualTo(14_000L)
        assertThat(analysis.suggestedReorderQuantityMilli).isEqualTo(68_000L)
        assertThat(analysis.daysUntilStockout).isEqualTo(10)
        assertThat(analysis.leadTimeDays).isEqualTo(4)
    }

    // Negative stock with consumption: web max(0, floor(stock/avg)) -> 0.
    @Test fun negativeStockClampsDaysUntilToZero() {
        val analysis = analyzeSingle(
            item = item("neg", stockMilli = -5_000),
            movements = shipped("neg", 2_000, 0..89),
        )
        assertThat(analysis.daysUntilStockout).isEqualTo(0)
    }

    // Wire -> kind mapping beside MovementTypeLabel (web truth:
    // useCompanyReference movementTypeMap fallback -> MovementType.Adjusted;
    // shipped movementTypeLabel else -> "Adjusted").
    // sale -> Shipped; purchase/return/invoice_reversal -> Received;
    // opening/adjustment and ANY unrecognized wire -> Adjusted.
    @Test fun wireKindMapping() {
        assertThat(analyticsKindOfWire("sale")).isEqualTo(AnalyticsMovementKind.SHIPPED)
        assertThat(analyticsKindOfWire("purchase")).isEqualTo(AnalyticsMovementKind.RECEIVED)
        assertThat(analyticsKindOfWire("return")).isEqualTo(AnalyticsMovementKind.RECEIVED)
        assertThat(analyticsKindOfWire("invoice_reversal"))
            .isEqualTo(AnalyticsMovementKind.RECEIVED)
        assertThat(analyticsKindOfWire("opening")).isEqualTo(AnalyticsMovementKind.ADJUSTED)
        assertThat(analyticsKindOfWire("adjustment")).isEqualTo(AnalyticsMovementKind.ADJUSTED)
        assertThat(analyticsKindOfWire("unknown")).isEqualTo(AnalyticsMovementKind.ADJUSTED)
        assertThat(analyticsKindOfWire("something_else")).isEqualTo(AnalyticsMovementKind.ADJUSTED)
        assertThat(analyticsKindOfWire("")).isEqualTo(AnalyticsMovementKind.ADJUSTED)
        assertThat(analyticsKindOfWire("transfer")).isEqualTo(AnalyticsMovementKind.ADJUSTED)
    }

    // Pin: an unrecognized wire ("transfer") defaults to ADJUSTED, so a
    // negative-qty movement of that kind counts as consumption (|qty|)
    // while a positive-qty one does not. mean = 5_000/90 today only.
    @Test fun unrecognizedWireDefaultsToAdjustedConsumptionSemantics() {
        val transferKind = analyticsKindOfWire("transfer")
        assertThat(transferKind).isEqualTo(AnalyticsMovementKind.ADJUSTED)
        val movements = listOf(
            movement("t", transferKind, -5_000, at(0)),
            movement("t", transferKind, 5_000, at(0)),
        )
        val analysis = analyzeSingle(item = item("t"), movements = movements)
        assertThat(analysis.avgDailyConsumptionMilli).isWithin(1e-9).of(5_000.0 / 90.0)
    }
}
