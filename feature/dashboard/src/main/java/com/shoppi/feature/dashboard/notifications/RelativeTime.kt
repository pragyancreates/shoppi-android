package com.shoppi.feature.dashboard.notifications

import java.time.Instant
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.floor

/**
 * Faithful port of shipped date-fns v4 `formatDistance` (web
 * node_modules date-fns 4.4.0, formatDistance.js + differenceInMonths.js
 * + differenceInCalendarMonths.js + en-US locale) as used by
 * `formatDistanceToNow(createdAt, { addSuffix: true })`
 * (NotificationCenter.tsx:148). Structure mirrors the source:
 * whole-minute rounding (Math.round = floor(x+0.5)) drives every
 * bucket threshold (30s -> 1 minute, 44m30s -> about 1 hour,
 * 23h59m30s -> 1 day, 42h extent, about-2-months band 30-60d);
 * beyond 60 days, full calendar months (local fields, JS setMonth
 * rollover semantics) drive the about/over/almost year cycle.
 * Suffix: past (epoch <= now) "X ago", future (epoch > now) "in X".
 * The timezone-offset term mirrors date-fns' wall-clock correction
 * across DST transitions (pinned against date-fns 4.4.0 in
 * RelativeTimeTest, including explicit spring/fall zone pins).
 */
fun formatRelativeTime(epochMillis: Long, nowMillis: Long): String =
    formatRelativeTime(epochMillis, nowMillis, ZoneId.systemDefault())

/** [formatRelativeTime] with an explicit zone so DST pins are host-independent. */
internal fun formatRelativeTime(epochMillis: Long, nowMillis: Long, zone: ZoneId): String {
    // date-fns compareAsc(laterDate=epoch, earlierDate=now): >0 only
    // when the timestamp is in the future relative to now.
    val comparison = epochMillis.compareTo(nowMillis)
    val earlierMillis = minOf(epochMillis, nowMillis)
    val laterMillis = maxOf(epochMillis, nowMillis)
    val earlier = Instant.ofEpochMilli(earlierMillis).atZone(zone)
    val later = Instant.ofEpochMilli(laterMillis).atZone(zone)

    // differenceInSeconds truncates toward zero (positive here).
    val seconds = (laterMillis - earlierMillis) / 1000L
    // date-fns: offsetInSeconds = (JS offset of the later instant) -
    // (JS offset of the earlier instant), where JS offset = UTC - local.
    // java.time ZoneOffset is the negation (local - UTC), so the JS
    // difference is (earlier Java offset) - (later Java offset). This
    // sign is DST-critical: date-fns subtracts it from the raw seconds.
    val offsetSeconds = (earlier.offset.totalSeconds - later.offset.totalSeconds).toDouble()
    val minutes = mathRound((seconds - offsetSeconds) / 60.0)

    val core = when {
        minutes < 2L ->
            if (minutes == 0L) "less than a minute" else pluralMinutes(minutes)

        minutes < 45L -> pluralMinutes(minutes)

        minutes < 90L -> "about 1 hour"

        minutes < MINUTES_IN_DAY -> "about ${mathRound(minutes / 60.0)} hours"

        // minutesInAlmostTwoDays = 2520 (42h)
        minutes < 2520L -> "1 day"

        minutes < MINUTES_IN_MONTH -> "${mathRound(minutes / MINUTES_IN_DAY.toDouble())} days"

        minutes < MINUTES_IN_MONTH * 2 ->
            aboutMonths(mathRound(minutes / MINUTES_IN_MONTH.toDouble()))

        else -> {
            val months = differenceInMonths(later.toLocalDateTime(), earlier.toLocalDateTime())
            if (months < 12L) {
                val nearest = mathRound(minutes / MINUTES_IN_MONTH.toDouble())
                if (nearest == 1L) "1 month" else "$nearest months"
            } else {
                val monthsSinceStartOfYear = months % 12L
                val years = months / 12L
                when {
                    monthsSinceStartOfYear < 3L -> aboutYears(years)
                    monthsSinceStartOfYear < 9L -> overYears(years)
                    else -> "almost ${years + 1L} years"
                }
            }
        }
    }
    return if (comparison > 0) "in $core" else "$core ago"
}

/** JS Math.round: ties toward positive infinity. */
private fun mathRound(value: Double): Long = floor(value + 0.5).toLong()

private fun pluralMinutes(minutes: Long): String =
    if (minutes == 1L) "1 minute" else "$minutes minutes"

private fun aboutMonths(months: Long): String =
    if (months == 1L) "about 1 month" else "about $months months"

private fun aboutYears(years: Long): String =
    if (years == 1L) "about 1 year" else "about $years years"

private fun overYears(years: Long): String =
    if (years == 1L) "over 1 year" else "over $years years"

/**
 * Port of date-fns `differenceInMonths` for later >= earlier:
 * calendar-month difference, minus one when the final month is not
 * full yet. JS `setMonth` rolls overflowing days into the next month
 * (Mar 31 minus 1 month -> Mar 3); java.time minusMonths clamps, so
 * the subtraction is emulated via YearMonth + day rollover. The
 * February day>27 -> setDate(30) pre-adjustment rolls the same way.
 */
private fun differenceInMonths(later: LocalDateTime, earlier: LocalDateTime): Long {
    val difference = abs(
        (later.year - earlier.year) * 12L + (later.monthValue - earlier.monthValue),
    )
    if (difference < 1L) return 0L

    var working = later
    if (working.monthValue == 2 && working.dayOfMonth > 27) {
        // JS setDate(30) on a February date rolls into early March.
        working = working.withDayOfMonth(1).plusDays(29)
    }
    val shiftedYearMonth = YearMonth.from(working).minusMonths(difference)
    working = LocalDateTime.of(
        shiftedYearMonth.atDay(1).plusDays((working.dayOfMonth - 1).toLong()),
        working.toLocalTime(),
    )

    var isLastMonthNotFull = working.isBefore(earlier)
    if (isLastDayOfMonth(later) && difference == 1L) {
        isLastMonthNotFull = false
    }
    return difference - if (isLastMonthNotFull) 1L else 0L
}

private fun isLastDayOfMonth(date: LocalDateTime): Boolean =
    date.dayOfMonth == date.toLocalDate().lengthOfMonth()

private const val MINUTES_IN_DAY = 1440L
private const val MINUTES_IN_MONTH = 43200L