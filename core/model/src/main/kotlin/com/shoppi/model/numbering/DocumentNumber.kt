package com.shoppi.model.numbering

import java.time.LocalDate
import java.util.Locale

private const val DEFAULT_INVOICE_PREFIX = "INV"
private const val MAX_PREFIX_LENGTH = 8
private const val MAX_INVOICE_NO_LENGTH = 64

private val INVOICE_NO_PATTERN = Regex("^[A-Za-z0-9/_-]{1,64}$")

/** Uppercase A-Z0-9 only, capped at 8 chars; falls back to INV when nothing usable remains. */
fun resolveInvoicePrefix(raw: String?): String {
    val cleaned = raw.orEmpty()
        .uppercase(Locale.ROOT)
        .filter { it in 'A'..'Z' || it in '0'..'9' }
    return cleaned.take(MAX_PREFIX_LENGTH).ifEmpty { DEFAULT_INVOICE_PREFIX }
}

fun isValidInvoiceNo(value: String): Boolean = INVOICE_NO_PATTERN.matches(value)

fun sanitizeInvoiceNoInput(value: String): String =
    value.filter {
        it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '/' || it == '_' || it == '-'
    }.take(MAX_INVOICE_NO_LENGTH)

fun formatInvoiceNumber(prefix: String, date: LocalDate, sequence: Int): String =
    "$prefix/${yyyymmdd(date)}/${paddedSequence(sequence)}"

fun formatReceiptNumber(date: LocalDate, sequence: Int): String =
    "RCPT/${yyyymmdd(date)}/${paddedSequence(sequence)}"

fun formatPurchaseOrderNumber(sequence: Int): String = "PO/$sequence"

private fun yyyymmdd(date: LocalDate): String {
    val yyyy = date.year.toString().padStart(4, '0')
    val mm = date.monthValue.toString().padStart(2, '0')
    val dd = date.dayOfMonth.toString().padStart(2, '0')
    return "$yyyy$mm$dd"
}

private fun paddedSequence(sequence: Int): String = sequence.toString().padStart(3, '0')

/**
 * M22 cutover: seed a `number_sequences` row from the trailing numeric segment
 * of an imported invoice number. A '/' is required, and only the segment after
 * the last '/' counts; manual / free-form numbers (no slash or no numeric tail)
 * never seed a sequence. Null means "ignore this number for seeding"
 * (spec §6.6 rule 4; I2 ruling).
 */
fun parseInvoiceSequence(invoiceNo: String): Int? = trailingNumericSequence(invoiceNo)

/** Same trailing-segment rule as [parseInvoiceSequence] for `RCPT/` numbers. */
fun parseReceiptSequence(receiptNo: String): Int? = trailingNumericSequence(receiptNo)

private fun trailingNumericSequence(value: String): Int? {
    val slash = value.lastIndexOf('/')
    if (slash < 0) return null
    val segment = value.substring(slash + 1)
    return if (segment.isNotEmpty() && segment.all { it in '0'..'9' }) segment.toIntOrNull() else null
}
