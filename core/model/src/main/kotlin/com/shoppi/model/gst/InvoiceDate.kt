package com.shoppi.model.gst

import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale

enum class InvoiceDateError { EMPTY, UNPARSEABLE, IMPOSSIBLE }

sealed interface InvoiceDateResult {
    data class Ok(val isoDate: String, val yyyymmdd: String) : InvoiceDateResult
    data class Fail(val reason: InvoiceDateError) : InvoiceDateResult
}

object InvoiceDate {
    private val months = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )

    private val isoPattern = Regex("^(\\d{4})[-\\s/]?(\\d{2})[-\\s/]?(\\d{2})$")
    private val namedMonthPattern = Regex("^(\\d{1,2})[-\\s/]([A-Za-z]{3})[-\\s/](\\d{2}|\\d{4})$")
    private val dmyPattern = Regex("^(\\d{1,2})[-\\s/](\\d{1,2})[-\\s/](\\d{2}|\\d{4})$")

    fun parse(input: String): InvoiceDateResult {
        val str = input.trim()
        if (str.isEmpty()) return InvoiceDateResult.Fail(InvoiceDateError.EMPTY)

        isoPattern.matchEntire(str)?.let { match ->
            val (year, month, day) = match.destructured
            return buildResult(year.toInt(), month.toInt(), day.toInt())
        }

        namedMonthPattern.matchEntire(str)?.let { match ->
            val (day, monthName, yearRaw) = match.destructured
            val month = months[monthName.lowercase(Locale.ROOT)] ?: return InvoiceDateResult.Fail(InvoiceDateError.UNPARSEABLE)
            return buildResult(expandYear(yearRaw), month, day.toInt())
        }

        dmyPattern.matchEntire(str)?.let { match ->
            val (day, month, yearRaw) = match.destructured
            return buildResult(expandYear(yearRaw), month.toInt(), day.toInt())
        }

        return InvoiceDateResult.Fail(InvoiceDateError.UNPARSEABLE)
    }

    private fun expandYear(rawYear: String): Int =
        if (rawYear.length == 2) 2000 + rawYear.toInt() else rawYear.toInt()

    private fun buildResult(year: Int, month: Int, day: Int): InvoiceDateResult {
        val date = try {
            LocalDate.of(year, month, day)
        } catch (e: DateTimeException) {
            return InvoiceDateResult.Fail(InvoiceDateError.IMPOSSIBLE)
        }
        val yyyy = date.year.toString().padStart(4, '0')
        val mm = date.monthValue.toString().padStart(2, '0')
        val dd = date.dayOfMonth.toString().padStart(2, '0')
        return InvoiceDateResult.Ok("$yyyy-$mm-$dd", "$yyyy$mm$dd")
    }
}
