package com.shoppi.model.analytics

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Pure parity pins for web `date-fns@4.4.0 differenceInDays(later, earlier)`
 * (src/lib/reorder-engine.ts, src/lib/anomaly-engine.ts). The result counts
 * full days in the supplied zone: a partial last calendar day is truncated,
 * and a "day" can be 23/25 hours across a DST change. Deliberately NOT the
 * naive `(toMillis - fromMillis) / 86_400_000L`.
 */
class FullDaysBetweenTest {

    private val zone: ZoneId = ZoneId.systemDefault()

    @Test fun reusedEndpointStillResolvesMissingLocalTimeInSpringGap() {
        val ny = ZoneId.of("America/New_York")
        val now = LocalDateTime.of(2026, 3, 9, 2, 30).atZone(ny)
        // Stepping back lands at 03:30 because 02:30 does not exist on March 8.
        assertThat(now.fullDaysSince(at(LocalDateTime.of(2026, 3, 8, 3, 15), ny))).isEqualTo(1L)
        assertThat(now.fullDaysSince(at(LocalDateTime.of(2026, 3, 8, 3, 45), ny))).isEqualTo(0L)
    }

    private fun at(local: LocalDateTime, inZone: ZoneId = zone): Long =
        local.atZone(inZone).toInstant().toEpochMilli()

    @Test fun identicalAndPartialPreviousDayAreZero() {
        val now = at(LocalDateTime.of(2026, 12, 15, 12, 0))
        assertThat(fullDaysBetween(now, now, zone)).isEqualTo(0L)
        // Web fixture: now 12:00, movement 13:00 the previous day -> 0, not 1.
        val yesterday13 = at(LocalDateTime.of(2026, 12, 14, 13, 0))
        assertThat(fullDaysBetween(yesterday13, now, zone)).isEqualTo(0L)
        assertThat(fullDaysBetween(now, yesterday13, zone)).isEqualTo(0L)
    }

    @Test fun previousDayEarlierTimeIsOneFullDay() {
        val now = at(LocalDateTime.of(2026, 12, 15, 12, 0))
        val yesterday11 = at(LocalDateTime.of(2026, 12, 14, 11, 0))
        assertThat(fullDaysBetween(yesterday11, now, zone)).isEqualTo(1L)
        assertThat(fullDaysBetween(now, yesterday11, zone)).isEqualTo(-1L)
    }

    @Test fun eightCalendarDaysAt23IsSevenFullDays() {
        val now = at(LocalDateTime.of(2026, 12, 15, 12, 0))
        assertThat(fullDaysBetween(at(LocalDateTime.of(2026, 12, 7, 23, 0)), now, zone))
            .isEqualTo(7L)
        assertThat(fullDaysBetween(at(LocalDateTime.of(2026, 12, 7, 11, 0)), now, zone))
            .isEqualTo(8L)
    }

    @Test fun springForwardDayIsOneFullDayNotZero() {
        val ny = ZoneId.of("America/New_York")
        // 2026-03-08 is the US spring-forward (23-hour local day).
        val before = at(LocalDateTime.of(2026, 3, 7, 12, 0), ny)
        val after = at(LocalDateTime.of(2026, 3, 8, 12, 0), ny)
        assertThat(fullDaysBetween(before, after, ny)).isEqualTo(1L)
        // Plain ms division would wrongly report 0 here (23h / 24h).
        assertThat((after - before) / 86_400_000L).isEqualTo(0L)
    }

    @Test fun fallBackAmbiguousWallClockComparesEqual() {
        val ny = ZoneId.of("America/New_York")
        val ambiguous = LocalDateTime.of(2026, 11, 1, 1, 30)
        val first = ambiguous.atZone(ny).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        val second = ambiguous.atZone(ny).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        // date-fns compareLocalAsc compares wall-clock fields, not instants.
        assertThat(fullDaysBetween(first, second, ny)).isEqualTo(0L)
        assertThat(
            fullDaysBetween(
                at(LocalDateTime.of(2026, 10, 31, 12, 0), ny),
                at(LocalDateTime.of(2026, 11, 1, 12, 0), ny),
                ny,
            ),
        ).isEqualTo(1L)
    }
}
