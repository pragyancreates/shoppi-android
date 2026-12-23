package com.shoppi.model.analytics

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * Full day periods from [fromMillis] to [toMillis] in [zone] (positive when
 * [toMillis] is later), truncating a partial last day toward zero.
 *
 * Faithful port of date-fns v4.4.0 `differenceInDays(later, earlier)`, used
 * by web `src/lib/reorder-engine.ts` (daily consumption buckets and
 * confidence history) and `src/lib/anomaly-engine.ts` (frequent-adjustment
 * window). Key web semantics preserved:
 *  - Calendar-day difference is computed on local dates (date-fns subtracts
 *    timezone offsets at local midnight), so a DST spring-forward 23-hour
 *    day still counts as one full day - unlike naive ms / 86_400_000.
 *  - The later value is then stepped back by that many *local* days and
 *    compared with wall-clock fields (date-fns `compareLocalAsc`), which
 *    truncates the last day when it is incomplete and treats the two
 *    instants of a DST overlap as equal.
 */
fun fullDaysBetween(fromMillis: Long, toMillis: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(toMillis).atZone(zone).fullDaysSince(fromMillis)

/** Reuse the same zoned endpoint across a movement scan. */
internal fun ZonedDateTime.fullDaysSince(fromMillis: Long): Long {
    val from = Instant.ofEpochMilli(fromMillis).atZone(zone)
    val to = this

    // date-fns compareLocalAsc: wall-clock fields, not raw instants.
    fun compareLocal(a: ZonedDateTime, b: ZonedDateTime): Int {
        val cmp = a.toLocalDateTime().compareTo(b.toLocalDateTime())
        return when {
            cmp < 0 -> -1
            cmp > 0 -> 1
            else -> 0
        }
    }

    val sign = compareLocal(to, from)
    if (sign == 0) return 0L

    // date-fns differenceInCalendarDays on local dates.
    val calendarDays = abs(ChronoUnit.DAYS.between(from.toLocalDate(), to.toLocalDate()))

    // date-fns setDate(getDate() - sign * difference): keep local time.
    val moved = to.minusDays(sign * calendarDays)
    val isLastDayNotFull = if (compareLocal(moved, from) == -sign) 1L else 0L
    val result = sign * (calendarDays - isLastDayNotFull)
    return if (result == 0L) 0L else result
}
