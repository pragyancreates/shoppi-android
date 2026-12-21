package com.shoppi.model.analytics

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.stock.AnalyticsMovementKind
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Port of web `src/lib/anomaly-engine.ts` (read-only source of truth).
 * Fixtures are hand-computed in milli-units; now = 2026-12-15T12:00 local
 * (a Tuesday). 2026-12-12 is a Saturday, 2026-12-14 a Monday.
 */
class AnomalyEngineTest {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val nowLocal: LocalDateTime = LocalDateTime.of(2026, 12, 15, 12, 0)
    private val nowMillis: Long = nowLocal.atZone(zone).toInstant().toEpochMilli()

    /** Epoch millis [daysAgo] calendar days before now, same local time. */
    private fun at(daysAgo: Long): Long =
        nowLocal.minusDays(daysAgo).atZone(zone).toInstant().toEpochMilli()

    private fun atLocal(local: LocalDateTime): Long =
        local.atZone(zone).toInstant().toEpochMilli()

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

    private fun received(
        itemId: String,
        quantityMilli: Long,
        createdAtMillis: Long,
    ): ReorderMovementInput =
        movement(itemId, AnalyticsMovementKind.RECEIVED, quantityMilli, createdAtMillis)

    private fun spikesOf(alerts: List<AnomalyAlert>): List<AnomalyAlert> =
        alerts.filter { it.type == AnomalyType.QUANTITY_SPIKE }

    private fun freqOf(alerts: List<AnomalyAlert>): List<AnomalyAlert> =
        alerts.filter { it.type == AnomalyType.FREQUENT_ADJUSTMENTS }

    private fun timingOf(alerts: List<AnomalyAlert>): List<AnomalyAlert> =
        alerts.filter { it.type == AnomalyType.UNUSUAL_TIMING }

    /** Five prior RECEIVED movements of [priorMilli] 20..16 days ago. */
    private fun priorFive(itemId: String, priorMilli: Long = 10_000): List<ReorderMovementInput> =
        (20L downTo 16L).map { received(itemId, priorMilli, at(it)) }

    @Test fun tiedTimestampsUseInputOrderForPriorHistory() {
        val history = priorFive("a")
        val first = received("a", 35_000, at(1))
        val second = received("a", 40_000, at(1))

        assertThat(spikesOf(analyzeMovements(history + first + second, nowMillis)).map { it.movementId })
            .containsExactly(first.id)
        assertThat(spikesOf(analyzeMovements(history + second + first, nowMillis)).map { it.movementId })
            .containsExactly(second.id)
    }

    // (a) Prior 5 x 10 units, spike 35 units (3.5x) at -1d -> WARNING.
    @Test fun quantitySpikeWarningAtThreePointFiveTimes() {
        val spike = received("a", 35_000, at(1))
        val alerts = analyzeMovements(priorFive("a") + spike, nowMillis)

        val alert = spikesOf(alerts).single()
        assertThat(alert.severity).isEqualTo(AnomalySeverity.WARNING)
        assertThat(alert.title).isEqualTo("Quantity spike: 35 units")
        assertThat(alert.description).isEqualTo(
            "This movement of 35 units is 3.5× the average of 10 units for this item.",
        )
        assertThat(alert.movementId).isEqualTo(spike.id)
        assertThat(alert.itemId).isEqualTo("a")
        assertThat(alert.detectedAtMillis).isEqualTo(at(1))
    }

    // (b) 55 units against a 10-unit average is >5x -> CRITICAL.
    @Test fun quantitySpikeCriticalAboveFiveTimes() {
        val spike = received("b", 55_000, at(1))
        val alerts = analyzeMovements(priorFive("b") + spike, nowMillis)

        val alert = spikesOf(alerts).single()
        assertThat(alert.severity).isEqualTo(AnomalySeverity.CRITICAL)
        assertThat(alert.title).isEqualTo("Quantity spike: 55 units")
        assertThat(alert.description).isEqualTo(
            "This movement of 55 units is 5.5× the average of 10 units for this item.",
        )
    }

    // (c) Only 4 prior movements -> MIN_HISTORY (5) not met -> no spike.
    @Test fun quantitySpikeNeedsFivePriorMovements() {
        val priors = (5L downTo 2L).map { received("c", 10_000, at(it)) }
        val alerts = analyzeMovements(priors + received("c", 35_000, at(1)), nowMillis)

        assertThat(spikesOf(alerts)).isEmpty()
    }

    // (d) Exactly 3x the average (30 units vs 10) is not >3x -> no spike.
    @Test fun quantitySpikeExactlyThreeTimesIsNotFlagged() {
        val alerts = analyzeMovements(
            priorFive("d") + received("d", 30_000, at(1)),
            nowMillis,
        )

        assertThat(spikesOf(alerts)).isEmpty()
    }

    // Extra pin: web Math.round(avg) is half-up -- a 10.5-unit average renders
    // as 11 units; ratio 40 / 10.5 = 3.809.. -> "3.8" to 1dp.
    @Test fun quantitySpikeAverageRoundsHalfUpToWholeUnits() {
        val spike = received("avg", 40_000, at(1))
        val alerts = analyzeMovements(priorFive("avg", priorMilli = 10_500) + spike, nowMillis)

        val alert = spikesOf(alerts).single()
        assertThat(alert.severity).isEqualTo(AnomalySeverity.WARNING)
        assertThat(alert.title).isEqualTo("Quantity spike: 40 units")
        assertThat(alert.description).isEqualTo(
            "This movement of 40 units is 3.8× the average of 11 units for this item.",
        )
    }

    // Extra pin: milli quantities render trimmed-decimal via formatQuantityMilli.
    @Test fun quantitySpikeTitleRendersFractionalMilliTrimmed() {
        val spike = received("frac", 35_500, at(1))
        val alerts = analyzeMovements(priorFive("frac") + spike, nowMillis)

        assertThat(spikesOf(alerts).single().title).isEqualTo("Quantity spike: 35.5 units")
    }

    // (e) Frequent adjustments: >3 ADJUSTED within 7 days (calendar day-diff
    // <= 7 from now) -> WARNING, >5 -> CRITICAL, exactly 3 -> no alert.
    // The MIN_HISTORY gate counts ALL of the item's movements, so filler
    // RECEIVED movements top the total up to >= 5 where needed.
    @Test fun frequentAdjustmentsWarningCriticalAndNullBoundaries() {
        fun case(
            itemId: String,
            adjustmentOffsets: List<Long>,
            fillerOffsets: List<Long>,
        ): List<ReorderMovementInput> =
            adjustmentOffsets.map {
                movement(itemId, AnalyticsMovementKind.ADJUSTED, -1_000, at(it))
            } + fillerOffsets.map { received(itemId, 1_000, at(it)) }

        // 4 adjustments in window -> WARNING, latest (offset 0) is the alert movement.
        val four = case("f4", listOf(0L, 1L, 2L, 3L), listOf(20L))
        val alert4 = freqOf(analyzeMovements(four, nowMillis)).single()
        assertThat(alert4.severity).isEqualTo(AnomalySeverity.WARNING)
        assertThat(alert4.title).isEqualTo("4 adjustments in 7 days")
        assertThat(alert4.description).isEqualTo(
            "This item has been adjusted 4 times in the last 7 days, " +
                "which may indicate counting issues or process problems.",
        )
        assertThat(alert4.detectedAtMillis).isEqualTo(at(0))
        assertThat(alert4.movementId).isEqualTo(
            four.filter { it.kind == AnalyticsMovementKind.ADJUSTED }
                .maxByOrNull { it.createdAtMillis }!!.id,
        )

        // 6 adjustments in window -> CRITICAL.
        val six = case("f6", listOf(0L, 1L, 2L, 3L, 4L, 5L), emptyList())
        val alert6 = freqOf(analyzeMovements(six, nowMillis)).single()
        assertThat(alert6.severity).isEqualTo(AnomalySeverity.CRITICAL)
        assertThat(alert6.title).isEqualTo("6 adjustments in 7 days")
        assertThat(alert6.description).isEqualTo(
            "This item has been adjusted 6 times in the last 7 days, " +
                "which may indicate counting issues or process problems.",
        )

        // Exactly 3 adjustments in window (total movements = 5) -> no alert.
        val three = case("f3", listOf(0L, 1L, 2L), listOf(20L, 21L))
        assertThat(freqOf(analyzeMovements(three, nowMillis))).isEmpty()
    }

    // (e) Window pin via shipped key ports: calendar day-diff <= 7 from now
    // counts, 8 days ago does not. 3 recent + 1 at -7d -> flagged (4);
    // 3 recent + 1 at -8d -> not flagged (3).
    @Test fun frequentAdjustmentsWindowIsSevenCalendarDays() {
        fun case(itemId: String, fourthOffset: Long): List<ReorderMovementInput> =
            listOf(0L, 1L, 2L, fourthOffset).map {
                movement(itemId, AnalyticsMovementKind.ADJUSTED, -1_000, at(it))
            } + received(itemId, 1_000, at(20))

        val atSeven = freqOf(analyzeMovements(case("w7", 7L), nowMillis))
        assertThat(atSeven.single().title).isEqualTo("4 adjustments in 7 days")

        val atEight = freqOf(analyzeMovements(case("w8", 8L), nowMillis))
        assertThat(atEight).isEmpty()
    }

    // Extra pin (C4): a movement at 23:00 eight calendar days ago is only
    // 7 full days before now (12:00), so it still lands in the web's 7-day
    // window; the same day at 11:00 is 8 full days and falls outside.
    @Test fun frequentAdjustmentsWindowUsesFullDaysNotCalendarKeys() {
        fun case(itemId: String, eighthDayLocal: LocalDateTime): List<ReorderMovementInput> =
            listOf(0L, 1L, 2L).map {
                movement(itemId, AnalyticsMovementKind.ADJUSTED, -1_000, at(it))
            } + movement(itemId, AnalyticsMovementKind.ADJUSTED, -1_000, atLocal(eighthDayLocal)) +
                received(itemId, 1_000, at(20))

        val at23 = freqOf(
            analyzeMovements(case("full23", LocalDateTime.of(2026, 12, 7, 23, 0)), nowMillis),
        )
        assertThat(at23.single().title).isEqualTo("4 adjustments in 7 days")

        val at11 = freqOf(
            analyzeMovements(case("full11", LocalDateTime.of(2026, 12, 7, 11, 0)), nowMillis),
        )
        assertThat(at11).isEmpty()
    }

    @Test fun frequentAdjustmentsMatchesIndependentReferenceAndKeepsCompleteOrder() {
        // This reference intentionally retains the old filter/sort approach.
        // Use one common Tuesday timestamp per item so no timing/spike alerts
        // can obscure the complete ordered result.
        val cases = listOf(
            "zero" to 0,
            "three" to 3,
            "four" to 4,
            "five" to 5,
            "six" to 6,
            "seven" to 7,
        )
        val inputs = cases.flatMap { (item, count) ->
            (0 until count).map {
                movement(item, AnalyticsMovementKind.ADJUSTED, 0, at(0))
            } + (0 until maxOf(0, 5 - count)).map {
                received(item, 0, at(20))
            }
        }

        fun reference(itemId: String, movements: List<ReorderMovementInput>): AnomalyAlert? {
            val adjustments = movements.filter {
                it.itemId == itemId &&
                    it.kind == AnalyticsMovementKind.ADJUSTED &&
                    fullDaysBetween(it.createdAtMillis, nowMillis, zone) <= 7
            }
            if (adjustments.size <= 3) return null
            val latest = adjustments.sortedByDescending { it.createdAtMillis }.first()
            return AnomalyAlert(
                movementId = latest.id,
                itemId = itemId,
                type = AnomalyType.FREQUENT_ADJUSTMENTS,
                severity = if (adjustments.size > 5) AnomalySeverity.CRITICAL else AnomalySeverity.WARNING,
                title = "${adjustments.size} adjustments in 7 days",
                description = "This item has been adjusted ${adjustments.size} times in the last " +
                    "7 days, which may indicate counting issues or process problems.",
                detectedAtMillis = latest.createdAtMillis,
            )
        }

        val expected = cases.mapNotNull { (item, _) -> reference(item, inputs) }
            .sortedWith(
                compareBy<AnomalyAlert> {
                    if (it.severity == AnomalySeverity.CRITICAL) 0 else 1
                }.thenByDescending { it.detectedAtMillis },
            )
        assertThat(analyzeMovements(inputs, nowMillis)).containsExactlyElementsIn(expected).inOrder()
    }

    @Test fun frequentAdjustmentsReferenceCoversWindowKindsAndStableTimestampTies() {
        val tieTime = at(2)
        val firstTie = movement("ties", AnalyticsMovementKind.ADJUSTED, 0, tieTime)
        val secondTie = movement("ties", AnalyticsMovementKind.ADJUSTED, 0, tieTime)
        val mixed = listOf(
            firstTie,
            movement("ties", AnalyticsMovementKind.RECEIVED, 0, at(0)),
            movement("ties", AnalyticsMovementKind.SHIPPED, 0, at(1)),
            secondTie,
            movement("ties", AnalyticsMovementKind.ADJUSTED, 0, at(3)),
            movement("ties", AnalyticsMovementKind.ADJUSTED, 0, at(7)),
            movement("ties", AnalyticsMovementKind.ADJUSTED, 0, atLocal(nowLocal.minusDays(7).minusHours(1))),
            received("ties", 0, at(20)),
        )

        val referenceAdjustments = mixed.filter {
            it.kind == AnalyticsMovementKind.ADJUSTED &&
                fullDaysBetween(it.createdAtMillis, nowMillis, zone) <= 7
        }
        val expectedLatest = referenceAdjustments.sortedByDescending { it.createdAtMillis }.first()
        val alert = freqOf(analyzeMovements(mixed, nowMillis)).single()
        assertThat(alert.movementId).isEqualTo(expectedLatest.id)
        assertThat(alert.title).isEqualTo("${referenceAdjustments.size} adjustments in 7 days")
        assertThat(alert.severity).isEqualTo(AnomalySeverity.WARNING)
        assertThat(alert.detectedAtMillis).isEqualTo(expectedLatest.createdAtMillis)
        assertThat(firstTie.createdAtMillis).isEqualTo(secondTie.createdAtMillis)
    }

    /** Ten weekday-only local datetimes strictly before Sat 2026-12-12. */
    private fun tenWeekdayPriors(itemId: String): List<ReorderMovementInput> {
        val days = listOf(
            LocalDateTime.of(2026, 11, 23, 12, 0),
            LocalDateTime.of(2026, 11, 24, 12, 0),
            LocalDateTime.of(2026, 11, 25, 12, 0),
            LocalDateTime.of(2026, 11, 26, 12, 0),
            LocalDateTime.of(2026, 11, 27, 12, 0),
            LocalDateTime.of(2026, 11, 30, 12, 0),
            LocalDateTime.of(2026, 12, 1, 12, 0),
            LocalDateTime.of(2026, 12, 2, 12, 0),
            LocalDateTime.of(2026, 12, 3, 12, 0),
            LocalDateTime.of(2026, 12, 4, 12, 0),
        )
        return days.map { received(itemId, 10_000, atLocal(it)) }
    }

    // (f) Saturday movement with 10 weekday-only priors -> WARNING.
    @Test fun unusualTimingFlagsWeekendMovementAgainstWeekdayHistory() {
        val saturday = received(
            "t1",
            10_000,
            atLocal(LocalDateTime.of(2026, 12, 12, 12, 0)),
        )
        val alerts = analyzeMovements(tenWeekdayPriors("t1") + saturday, nowMillis)

        val alert = timingOf(alerts).single()
        assertThat(alert.severity).isEqualTo(AnomalySeverity.WARNING)
        assertThat(alert.title).isEqualTo("Unusual weekend activity")
        assertThat(alert.description).isEqualTo(
            "This movement occurred on a weekend, while only 0 of 10 prior " +
                "movements were on weekends.",
        )
        assertThat(alert.movementId).isEqualTo(saturday.id)
        assertThat(alert.detectedAtMillis).isEqualTo(saturday.createdAtMillis)
    }

    // (f) 1 of 10 priors on a weekend is exactly 10%, not < 10% -> no alert.
    // The lone weekend prior (Sat 2026-11-28) is the 5th movement, so it is
    // itself judged against only 4 priors and never flags; the Dec 12
    // movement then sees exactly 1-of-10 weekend history.
    @Test fun unusualTimingExactlyTenPercentWeekendHistoryIsNotFlagged() {
        val priorDays = listOf(
            LocalDateTime.of(2026, 11, 23, 12, 0),
            LocalDateTime.of(2026, 11, 24, 12, 0),
            LocalDateTime.of(2026, 11, 25, 12, 0),
            LocalDateTime.of(2026, 11, 26, 12, 0),
            LocalDateTime.of(2026, 11, 28, 12, 0),
            LocalDateTime.of(2026, 11, 30, 12, 0),
            LocalDateTime.of(2026, 12, 1, 12, 0),
            LocalDateTime.of(2026, 12, 2, 12, 0),
            LocalDateTime.of(2026, 12, 3, 12, 0),
            LocalDateTime.of(2026, 12, 4, 12, 0),
        )
        val priors = priorDays.map { received("t2", 10_000, atLocal(it)) }
        val saturday = received(
            "t2",
            10_000,
            atLocal(LocalDateTime.of(2026, 12, 12, 12, 0)),
        )
        val alerts = analyzeMovements(priors + saturday, nowMillis)

        assertThat(timingOf(alerts)).isEmpty()
    }

    // (f) A weekday movement is never unusual timing.
    @Test fun unusualTimingWeekdayMovementIsNotFlagged() {
        val monday = received(
            "t3",
            10_000,
            atLocal(LocalDateTime.of(2026, 12, 14, 12, 0)),
        )
        val alerts = analyzeMovements(tenWeekdayPriors("t3") + monday, nowMillis)

        assertThat(timingOf(alerts)).isEmpty()
    }

    // (g) Critical before warning regardless of age; within a severity,
    // newest detectedAt first. Input order deliberately differs.
    @Test fun alertsSortCriticalFirstThenDetectedAtDescending() {
        fun spikeItem(itemId: String, spikeMilli: Long, spikeAt: LocalDateTime) =
            tenWeekdayPriors(itemId).take(5) + received(itemId, spikeMilli, atLocal(spikeAt))

        val crit = spikeItem("crit", 55_000, LocalDateTime.of(2026, 12, 10, 12, 0))
        val warnNew = spikeItem("warnNew", 35_000, LocalDateTime.of(2026, 12, 14, 12, 0))
        val warnOld = spikeItem("warnOld", 35_000, LocalDateTime.of(2026, 12, 11, 12, 0))

        val alerts = analyzeMovements(warnOld + warnNew + crit, nowMillis)

        assertThat(alerts).hasSize(3)
        assertThat(alerts.map { it.itemId })
            .containsExactly("crit", "warnNew", "warnOld").inOrder()
        assertThat(alerts.map { it.severity })
            .containsExactly(
                AnomalySeverity.CRITICAL,
                AnomalySeverity.WARNING,
                AnomalySeverity.WARNING,
            ).inOrder()
    }

    // (h) Spike is judged against prior movements only: a huge first
    // movement never flags itself, and later small movements are not spikes
    // against a history containing it.
    @Test fun hugeFirstMovementNeverFlagsItself() {
        val movements = listOf(received("h", 1_000_000, at(20))) +
            (19L downTo 15L).map { received("h", 10_000, at(it)) }

        val alerts = analyzeMovements(movements, nowMillis)

        assertThat(spikesOf(alerts)).isEmpty()
        assertThat(alerts.none { it.movementId == movements.first().id }).isTrue()
    }

    // Dismissal key: "{type.wire}-{movementId}" (spec section 5.7 anomaly keys).
    @Test fun anomalyDismissKeyUsesWebWireNames() {
        fun alert(type: AnomalyType) = AnomalyAlert(
            movementId = "m42",
            itemId = "item1",
            type = type,
            severity = AnomalySeverity.WARNING,
            title = "t",
            description = "d",
            detectedAtMillis = 123L,
        )

        assertThat(anomalyDismissKey(alert(AnomalyType.QUANTITY_SPIKE)))
            .isEqualTo("quantity_spike-m42")
        assertThat(anomalyDismissKey(alert(AnomalyType.FREQUENT_ADJUSTMENTS)))
            .isEqualTo("frequent_adjustments-m42")
        assertThat(anomalyDismissKey(alert(AnomalyType.UNUSUAL_TIMING)))
            .isEqualTo("unusual_timing-m42")
    }
}
