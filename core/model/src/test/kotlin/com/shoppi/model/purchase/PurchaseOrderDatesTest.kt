package com.shoppi.model.purchase

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/**
 * Date goldens ported from web @ d722949
 * `src/lib/purchase-order-dates.ts` (local calendar days, not timestamps).
 * The helpers pin to `ZoneId.systemDefault()`; this class controls it via
 * `TimeZone.setDefault` and restores the original zone afterwards.
 */
class PurchaseOrderDatesTest {

    private lateinit var originalZone: TimeZone

    @Before
    fun setUp() {
        originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(originalZone)
    }

    private fun millis(isoInstant: String): Long = Instant.parse(isoInstant).toEpochMilli()

    @Test
    fun `localDateKey at Kolkata vs UTC boundary`() {
        // 2025-12-31T19:00Z is 2026-01-01T00:30 in Asia/Kolkata.
        val epoch = millis("2025-12-31T19:00:00Z")
        assertThat(localDateKey(epoch)).isEqualTo("2026-01-01")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertThat(localDateKey(epoch)).isEqualTo("2025-12-31")
        } finally {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        }
        assertThat(localDateKey(epoch)).isEqualTo("2026-01-01")
    }

    @Test
    fun `localDateKeyOfIso date-only prefix and parse-or-null`() {
        assertThat(localDateKeyOfIso(null)).isNull()
        assertThat(localDateKeyOfIso("")).isNull()
        assertThat(localDateKeyOfIso("   ")).isNull()
        assertThat(localDateKeyOfIso("2026-12-20")).isEqualTo("2026-12-20")
        assertThat(localDateKeyOfIso("  2026-12-20  ")).isEqualTo("2026-12-20")
        // Trailing non-separator text after a date prefix passes the date through (web).
        assertThat(localDateKeyOfIso("2026-12-20xyz")).isEqualTo("2026-12-20")
        // Timestamps convert through the local zone (Asia/Kolkata pinned).
        assertThat(localDateKeyOfIso("2026-12-20T00:00:00.000Z")).isEqualTo("2026-12-20")
        assertThat(localDateKeyOfIso("2026-12-20T19:00:00Z")).isEqualTo("2026-12-21")
        // Space-separated local datetime also denotes that calendar date (web).
        assertThat(localDateKeyOfIso("2026-12-20 10:00:00")).isEqualTo("2026-12-20")
        assertThat(localDateKeyOfIso("garbage")).isNull()
        assertThat(localDateKeyOfIso("20-12-2026")).isNull()
    }

    @Test
    fun `impossible date-only strings are null`() {
        assertThat(localDateKeyOfIso("2026-02-30")).isNull()
        assertThat(localDateKeyOfIso("2026-13-45")).isNull()
        assertThat(localDateKeyOfIso("2026-01-00")).isNull()
        assertThat(localDateKeyOfIso("2026-02-29")).isNull()
    }

    @Test
    fun `impossible expected dates are null-safe in status helpers`() {
        val today = "2026-12-20"
        val received = millis("2026-12-20T12:00:00Z")
        assertThat(isExpectedOverdue("2026-02-30", today)).isFalse()
        assertThat(expectedDaysUntil("2026-02-30", today)).isNull()
        assertThat(isReceivedOnTime("2026-02-30", received)).isNull()
    }

    @Test
    fun `calendarDaysBetween across month and year`() {
        assertThat(calendarDaysBetween("2026-12-20", "2026-12-20")).isEqualTo(0)
        assertThat(calendarDaysBetween("2026-12-20", "2026-12-21")).isEqualTo(1)
        assertThat(calendarDaysBetween("2026-12-21", "2026-12-20")).isEqualTo(-1)
        assertThat(calendarDaysBetween("2026-12-31", "2027-01-01")).isEqualTo(1)
        assertThat(calendarDaysBetween("2026-01-01", "2026-12-31")).isEqualTo(364)
        // 2024 is a leap year: Feb 28 -> Mar 1 spans Feb 29.
        assertThat(calendarDaysBetween("2024-02-28", "2024-03-01")).isEqualTo(2)
        assertThat(calendarDaysBetween("2023-02-28", "2023-03-01")).isEqualTo(1)
    }

    @Test
    fun `isExpectedOverdue strict before today`() {
        val today = "2026-12-20"
        assertThat(isExpectedOverdue("2026-12-19", today)).isTrue()
        assertThat(isExpectedOverdue("2026-12-20", today)).isFalse()
        assertThat(isExpectedOverdue("2026-12-21", today)).isFalse()
        assertThat(isExpectedOverdue(null, today)).isFalse()
        assertThat(isExpectedOverdue("", today)).isFalse()
        assertThat(isExpectedOverdue("garbage", today)).isFalse()
        // ISO timestamp prefix on the previous day is overdue (local date Dec 19 in Kolkata).
        assertThat(isExpectedOverdue("2026-12-19T00:00:00.000Z", today)).isTrue()
    }

    @Test
    fun `expectedDaysUntil`() {
        val today = "2026-12-20"
        assertThat(expectedDaysUntil("2026-12-20", today)).isEqualTo(0)
        assertThat(expectedDaysUntil("2026-12-25", today)).isEqualTo(5)
        assertThat(expectedDaysUntil("2026-12-19", today)).isEqualTo(-1)
        assertThat(expectedDaysUntil(null, today)).isNull()
        assertThat(expectedDaysUntil("garbage", today)).isNull()
        assertThat(expectedDaysUntil("", today)).isNull()
    }

    @Test
    fun `isReceivedOnTime null basis and inclusive comparison`() {
        // Midday UTC is the same local date in Asia/Kolkata.
        val on20th = millis("2026-12-20T12:00:00Z")
        assertThat(isReceivedOnTime("2026-12-20", on20th)).isTrue()
        assertThat(isReceivedOnTime("2026-12-21", on20th)).isTrue()
        assertThat(isReceivedOnTime("2026-12-19", on20th)).isFalse()
        assertThat(isReceivedOnTime(null, on20th)).isNull()
        assertThat(isReceivedOnTime("2026-12-20", null)).isNull()
        assertThat(isReceivedOnTime(null, null)).isNull()
        assertThat(isReceivedOnTime("garbage", on20th)).isNull()
        assertThat(isReceivedOnTime("", on20th)).isNull()
    }
}
