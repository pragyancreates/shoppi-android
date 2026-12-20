package com.shoppi.feature.dashboard.notifications

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Relative-time pins (M18 Task 6, fix round 1): faithful port of
 * shipped date-fns v4 `formatDistance` (web node_modules date-fns
 * 4.4.0, formatDistance.js) with addSuffix both directions — the
 * production call is formatDistanceToNow(createdAt, {addSuffix:true})
 * (NotificationCenter.tsx:148). Expected strings verified
 * empirically against that build at the fixed local anchor
 * 2026-01-15T12:00 (system zone), including the 30s-scale rounding
 * boundaries (Math.round on whole minutes), the 42h "1 day" extent,
 * the about-2-months band, calendar-months year cycle
 * (about/over/almost), and future "in X" suffixes.
 */
class RelativeTimeTest {

    private val now: Long = LocalDateTime.of(2026, 1, 15, 12, 0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun ago(millis: Long): String = formatRelativeTime(now - millis, now)
    private fun ahead(millis: Long): String = formatRelativeTime(now + millis, now)

    @Test fun minuteBoundariesUseRoundedMinutes() {
        assertThat(ago(0)).isEqualTo("less than a minute ago")
        assertThat(ago(29_000)).isEqualTo("less than a minute ago")
        assertThat(ago(30_000)).isEqualTo("1 minute ago")
        assertThat(ago(44_000)).isEqualTo("1 minute ago")
        assertThat(ago(89_000)).isEqualTo("1 minute ago")
        assertThat(ago(90_000)).isEqualTo("2 minutes ago")
        assertThat(ago(5 * MINUTE)).isEqualTo("5 minutes ago")
        assertThat(ago(44 * MINUTE)).isEqualTo("44 minutes ago")
    }

    @Test fun hourBoundariesUseRoundedMinutes() {
        assertThat(ago(44 * MINUTE + 30_000)).isEqualTo("about 1 hour ago")
        assertThat(ago(45 * MINUTE)).isEqualTo("about 1 hour ago")
        assertThat(ago(89 * MINUTE)).isEqualTo("about 1 hour ago")
        assertThat(ago(89 * MINUTE + 30_000)).isEqualTo("about 2 hours ago")
        assertThat(ago(90 * MINUTE)).isEqualTo("about 2 hours ago")
        assertThat(ago(12 * HOUR)).isEqualTo("about 12 hours ago")
        assertThat(ago(23 * HOUR + 59 * MINUTE)).isEqualTo("about 24 hours ago")
    }

    @Test fun dayBoundariesExtendOneDayTo42Hours() {
        assertThat(ago(23 * HOUR + 59 * MINUTE + 30_000)).isEqualTo("1 day ago")
        assertThat(ago(24 * HOUR)).isEqualTo("1 day ago")
        assertThat(ago(36 * HOUR)).isEqualTo("1 day ago")
        assertThat(ago(41 * HOUR + 59 * MINUTE)).isEqualTo("1 day ago")
        assertThat(ago(41 * HOUR + 59 * MINUTE + 30_000)).isEqualTo("2 days ago")
        assertThat(ago(42 * HOUR)).isEqualTo("2 days ago")
        assertThat(ago(29 * DAY)).isEqualTo("29 days ago")
    }

    @Test fun monthBandIncludesAboutTwoMonths() {
        assertThat(ago(29 * DAY + 23 * HOUR + 59 * MINUTE + 30_000)).isEqualTo("about 1 month ago")
        assertThat(ago(30 * DAY)).isEqualTo("about 1 month ago")
        assertThat(ago(45 * DAY)).isEqualTo("about 2 months ago")
        assertThat(ago(59 * DAY)).isEqualTo("about 2 months ago")
        assertThat(ago(60 * DAY)).isEqualTo("2 months ago")
        assertThat(ago(344 * DAY)).isEqualTo("11 months ago")
        assertThat(ago(345 * DAY)).isEqualTo("12 months ago")
    }

    @Test fun calendarMonthYearCycleAboutOverAlmost() {
        assertThat(ago(510 * DAY)).isEqualTo("over 1 year ago")
        assertThat(ago(540 * DAY)).isEqualTo("over 1 year ago")
        assertThat(ago(720 * DAY)).isEqualTo("almost 2 years ago")
        assertThat(ago(800 * DAY)).isEqualTo("about 2 years ago")
        assertThat(ago(1_095 * DAY)).isEqualTo("almost 3 years ago")
        // Exact calendar anchors (same local time-of-day).
        assertThat(ago(365 * DAY)).isEqualTo("about 1 year ago")
    }

    @Test fun futureTimestampsUseInSuffix() {
        assertThat(ahead(30_000)).isEqualTo("in 1 minute")
        assertThat(ahead(60_000)).isEqualTo("in 1 minute")
        assertThat(ahead(5 * MINUTE)).isEqualTo("in 5 minutes")
        assertThat(ahead(45 * DAY)).isEqualTo("in about 2 months")
        assertThat(ahead(720 * DAY)).isEqualTo("in almost 2 years")
    }

    @Test fun calendarMonthEdgeSemanticsMatchDateFns() {
        // Explicit local date pairs (earlier -> later); expected cores
        // verified against node_modules date-fns 4.4.0 formatDistance.
        fun between(earlier: LocalDateTime, later: LocalDateTime): String =
            formatRelativeTime(
                earlier.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                later.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            )
        // JS setMonth rollover: Mar 31 minus 2 months = Jan 31 > Jan 30.
        assertThat(
            between(LocalDateTime.of(2026, 1, 30, 12, 0), LocalDateTime.of(2026, 3, 31, 12, 0)),
        ).isEqualTo("2 months ago")
        // February day>27 pre-adjustment (setDate(30) rolls to Mar 1/2).
        assertThat(
            between(LocalDateTime.of(2025, 12, 29, 12, 0), LocalDateTime.of(2026, 2, 28, 12, 0)),
        ).isEqualTo("2 months ago")
        assertThat(
            between(LocalDateTime.of(2023, 11, 30, 12, 0), LocalDateTime.of(2024, 2, 29, 12, 0)),
        ).isEqualTo("3 months ago")
        // Rollover in the year cycle: Dec 31 minus 35 months = Dec 1, not full -> 34 -> almost 3.
        assertThat(
            between(LocalDateTime.of(2024, 1, 30, 12, 0), LocalDateTime.of(2026, 12, 31, 12, 0)),
        ).isEqualTo("almost 3 years ago")
    }

    @Test fun springForwardDistanceMatchesDateFns() {
        val ny = ZoneId.of("America/New_York")
        // 2026-03-08 is the US spring-forward (23-hour local day).
        // date-fns formatDistance subtracts its UTC-offset correction, so
        // 12 REAL hours across the jump read as 13 wall-clock hours.
        val earlier = java.time.Instant.parse("2026-03-08T04:00:00Z").toEpochMilli()
        val later = java.time.Instant.parse("2026-03-08T16:00:00Z").toEpochMilli()
        assertThat(formatRelativeTime(earlier, later, ny)).isEqualTo("about 13 hours ago")
        // 12 wall-clock hours on the transition day are only 11 real hours.
        val localMidnight = java.time.Instant.parse("2026-03-08T05:00:00Z").toEpochMilli()
        assertThat(formatRelativeTime(localMidnight, later, ny)).isEqualTo("about 12 hours ago")
    }

    @Test fun fallBackDistanceMatchesDateFns() {
        val ny = ZoneId.of("America/New_York")
        // 2026-11-01 is the US fall-back (25-hour local day).
        val earlier = java.time.Instant.parse("2026-11-01T03:00:00Z").toEpochMilli()
        val later = java.time.Instant.parse("2026-11-01T17:00:00Z").toEpochMilli()
        assertThat(formatRelativeTime(earlier, later, ny)).isEqualTo("about 13 hours ago")
        val localMidnight = java.time.Instant.parse("2026-11-01T04:00:00Z").toEpochMilli()
        assertThat(formatRelativeTime(localMidnight, later, ny)).isEqualTo("about 12 hours ago")
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 3_600_000L
        const val DAY = 86_400_000L
    }
}