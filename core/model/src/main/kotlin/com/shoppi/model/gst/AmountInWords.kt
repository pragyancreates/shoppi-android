package com.shoppi.model.gst

import com.shoppi.model.Money

private val ONES = arrayOf(
    "",
    "One",
    "Two",
    "Three",
    "Four",
    "Five",
    "Six",
    "Seven",
    "Eight",
    "Nine",
    "Ten",
    "Eleven",
    "Twelve",
    "Thirteen",
    "Fourteen",
    "Fifteen",
    "Sixteen",
    "Seventeen",
    "Eighteen",
    "Nineteen",
)

private val TENS = arrayOf(
    "",
    "",
    "Twenty",
    "Thirty",
    "Forty",
    "Fifty",
    "Sixty",
    "Seventy",
    "Eighty",
    "Ninety",
)

/** Words for a group of 0 to 999, e.g. 234 -> "Two Hundred Thirty Four". */
private fun convertGroup(value: Int): String {
    val parts = mutableListOf<String>()
    val hundreds = value / 100
    val remainder = value % 100
    if (hundreds > 0) {
        parts += "${ONES[hundreds]} Hundred"
    }
    if (remainder > 0) {
        if (remainder < 20) {
            parts += ONES[remainder]
        } else {
            val tensWord = TENS[remainder / 10]
            val onesWord = ONES[remainder % 10]
            parts += if (onesWord.isEmpty()) tensWord else "$tensWord $onesWord"
        }
    }
    return parts.joinToString(" ")
}

/** Rupees in words using Indian grouping (crore, lakh, thousand, hundred). */
private fun rupeesInWords(rupees: Long): String {
    if (rupees == 0L) return "Zero"
    val parts = mutableListOf<String>()
    val crores = rupees / 10_000_000L
    val afterCrores = rupees % 10_000_000L
    if (crores > 0) {
        parts += "${rupeesInWords(crores)} Crore"
    }
    val lakhs = afterCrores / 100_000L
    val afterLakhs = afterCrores % 100_000L
    if (lakhs > 0) {
        parts += "${convertGroup(lakhs.toInt())} Lakh"
    }
    val thousands = afterLakhs / 1_000L
    val remainder = afterLakhs % 1_000L
    if (thousands > 0) {
        parts += "${convertGroup(thousands.toInt())} Thousand"
    }
    if (remainder > 0) {
        parts += convertGroup(remainder.toInt())
    }
    return parts.joinToString(" ")
}

/**
 * Amount in words for invoices and receipts, e.g.
 * "INR One Thousand Two Hundred Thirty Four and Fifty Six Paise Only".
 * Amounts are never negative on an invoice, so a negative [amount] is rejected.
 */
fun numberToWordsInr(amount: Money): String {
    require(amount.paise >= 0)
    val rupees = amount.paise / 100
    val paise = (amount.paise % 100).toInt()
    val paiseWords = if (paise > 0) " and ${convertGroup(paise)} Paise" else ""
    return "INR ${rupeesInWords(rupees)}$paiseWords Only"
}
