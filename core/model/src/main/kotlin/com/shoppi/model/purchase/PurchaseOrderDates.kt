package com.shoppi.model.purchase

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Port of web `src/lib/purchase-order-dates.ts`: whole local calendar days. */

private val dateOnlyPattern = Regex("""^\d{4}-\d{2}-\d{2}$""")
private val datePrefixPattern = Regex("""^\d{4}-\d{2}-\d{2}""")

fun localDateKey(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .toString()

/**
 * Web `localDateKey` string branch: a date prefix passes through its first
 * 10 chars unless followed by a time separator (`T` or space); otherwise the
 * value is parsed (ISO instant / local datetime) into its local date key,
 * or null when missing/unparseable. Date-only/prefixed keys are validated
 * with LocalDate.parse so impossible calendar dates (e.g. 2026-02-30) are
 * rejected rather than flowing into calendarDaysBetween, which cannot
 * represent them. This is deliberately stricter than the web localDateKey
 * string branch, which slices unvalidated because JS Date normalizes those
 * values; downstream status helpers here would otherwise throw.
 */
fun localDateKeyOfIso(iso: String?): String? {
    if (iso == null) return null
    val trimmed = iso.trim()
    if (trimmed.isEmpty()) return null
    if (dateOnlyPattern.matches(trimmed)) return dateKeyOrNull(trimmed)
    val separator = trimmed.getOrNull(10)
    if (datePrefixPattern.containsMatchIn(trimmed) && separator != 'T' && separator != ' ') {
        return dateKeyOrNull(trimmed.take(10))
    }
    return parseLocalDateKeyOrNull(trimmed)
}

/** Return a YYYY-MM-DD key only when it is a real calendar date. */
private fun dateKeyOrNull(key: String): String? = try {
    LocalDate.parse(key)
    key
} catch (e: DateTimeException) {
    null
}

private fun parseLocalDateKeyOrNull(value: String): String? {
    val zone = ZoneId.systemDefault()
    try {
        return OffsetDateTime.parse(value).atZoneSameInstant(zone).toLocalDate().toString()
    } catch (e: DateTimeException) {
        // Fall through to the next shape.
    }
    try {
        return Instant.parse(value).atZone(zone).toLocalDate().toString()
    } catch (e: DateTimeException) {
        // Fall through to the next shape.
    }
    try {
        return LocalDateTime.parse(value).toLocalDate().toString()
    } catch (e: DateTimeException) {
        // Fall through to the next shape.
    }
    // Space-separated local datetime: `new Date` accepts it, ISO parsers want `T`.
    try {
        val swapped = value.replace(' ', 'T')
        return try {
            OffsetDateTime.parse(swapped).atZoneSameInstant(zone).toLocalDate().toString()
        } catch (e: DateTimeException) {
            LocalDateTime.parse(swapped).toLocalDate().toString()
        }
    } catch (e: DateTimeException) {
        return null
    }
}

fun calendarDaysBetween(fromKey: String, toKey: String): Int {
    val from = LocalDate.parse(fromKey)
    val to = LocalDate.parse(toKey)
    return ChronoUnit.DAYS.between(from, to).toInt()
}

fun isExpectedOverdue(expectedIso: String?, todayKey: String): Boolean {
    val expectedKey = localDateKeyOfIso(expectedIso) ?: return false
    return expectedKey < todayKey
}

fun expectedDaysUntil(expectedIso: String?, todayKey: String): Int? {
    val expectedKey = localDateKeyOfIso(expectedIso) ?: return null
    return try {
        calendarDaysBetween(todayKey, expectedKey)
    } catch (e: DateTimeException) {
        null
    }
}

fun isReceivedOnTime(expectedIso: String?, receivedEpochMillis: Long?): Boolean? {
    val expectedKey = localDateKeyOfIso(expectedIso) ?: return null
    val receivedMillis = receivedEpochMillis ?: return null
    return localDateKey(receivedMillis) <= expectedKey
}
