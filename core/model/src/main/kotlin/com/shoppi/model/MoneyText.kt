package com.shoppi.model

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Parses free rupee text into paise: trims, strips the rupee
 * sign, commas, and spaces, then rounds half-up to two
 * decimals. Blank or unparseable text returns null.
 *
 * Extracted from the invoice editor's private parseRatePaise
 * (InvoiceEditorViewModel, M11) so the M13 receive-payment
 * form reuses the same grammar instead of a second copy;
 * core [Money.fromRupees] tolerates neither the sign nor
 * grouping commas.
 */
fun parseMoneyTextPaise(text: String): Long? {
    val cleaned = text.trim().replace("\u20B9", "").replace(",", "").replace(" ", "")
    if (cleaned.isEmpty()) return null
    return try {
        BigDecimal(cleaned)
            .setScale(2, RoundingMode.HALF_UP)
            .movePointRight(2)
            .longValueExact()
    } catch (e: Exception) {
        null
    }
}
