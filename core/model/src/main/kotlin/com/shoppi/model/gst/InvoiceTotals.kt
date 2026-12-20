package com.shoppi.model.gst

import com.shoppi.model.Money

/** Header totals of a sales invoice (RPC field names in camelCase). */
data class InvoiceTotalsHeader(
    val taxableSubtotal: Money,
    val cgstTotal: Money,
    val sgstTotal: Money,
    val igstTotal: Money,
    val roundOff: Money,
    val grandTotal: Money,
)

/** One invoice line's tax components and line total. */
data class InvoiceTotalsLine(
    val taxableAmount: Money,
    val cgstAmount: Money,
    val sgstAmount: Money,
    val igstAmount: Money,
    val lineTotal: Money,
)

data class InvoiceTotalsInput(
    val header: InvoiceTotalsHeader,
    val lines: List<InvoiceTotalsLine>,
)

data class InvoiceTotalsValidation(
    val ok: Boolean,
    val errors: List<String>,
)

// The website RPC tolerance is 0.01 rupees, exactly 1 paisa for integer Money;
// its beyond-tolerance probe (0.0100001 rupees, a fraction of a paisa) has no
// whole-paise equivalent below 2 paise. The round-off bound 0.51 rupees is
// likewise exactly 51 paise. Boundaries are inclusive: a difference strictly
// greater than the tolerance fails.
private const val TOLERANCE_PAISE: Long = 1L
private const val ROUND_OFF_LIMIT_PAISE: Long = 51L

private fun exceedsTolerance(actual: Money, expected: Money, tolerancePaise: Long): Boolean {
    val diffPaise = actual.paise - expected.paise
    return diffPaise > tolerancePaise || diffPaise < -tolerancePaise
}

/**
 * Mirrors the website create_sales_invoice identities before save: each
 * line_total equals taxable + CGST + SGST + IGST, each header total equals
 * the sum of its lines, |round_off| is within 51 paise, and grand_total
 * equals the header totals plus round_off. Error messages name the
 * server-side fields (line_total, taxable_subtotal, cgst_total, sgst_total,
 * igst_total, round_off, grand_total).
 */
fun validateInvoiceTotals(input: InvoiceTotalsInput): InvoiceTotalsValidation {
    val errors = mutableListOf<String>()

    input.lines.forEachIndexed { index, line ->
        val expected = line.taxableAmount + line.cgstAmount + line.sgstAmount + line.igstAmount
        if (exceedsTolerance(line.lineTotal, expected, TOLERANCE_PAISE)) {
            errors += "line ${index + 1} line_total: expected ${expected.formatInr()} " +
                "but was ${line.lineTotal.formatInr()}"
        }
    }

    fun sumLines(selector: (InvoiceTotalsLine) -> Money): Money =
        input.lines.fold(Money.ZERO) { acc, line -> acc + selector(line) }

    fun checkHeader(field: String, actual: Money, expected: Money) {
        if (exceedsTolerance(actual, expected, TOLERANCE_PAISE)) {
            errors += "$field: expected ${expected.formatInr()} but was ${actual.formatInr()}"
        }
    }

    val header = input.header
    checkHeader("taxable_subtotal", header.taxableSubtotal, sumLines { it.taxableAmount })
    checkHeader("cgst_total", header.cgstTotal, sumLines { it.cgstAmount })
    checkHeader("sgst_total", header.sgstTotal, sumLines { it.sgstAmount })
    checkHeader("igst_total", header.igstTotal, sumLines { it.igstAmount })

    if (header.roundOff.paise > ROUND_OFF_LIMIT_PAISE || header.roundOff.paise < -ROUND_OFF_LIMIT_PAISE) {
        errors += "round_off: expected within ${Money(ROUND_OFF_LIMIT_PAISE).formatInr()} of zero " +
            "but was ${header.roundOff.formatInr()}"
    }

    val expectedGrand = header.taxableSubtotal + header.cgstTotal + header.sgstTotal +
        header.igstTotal + header.roundOff
    checkHeader("grand_total", header.grandTotal, expectedGrand)

    return InvoiceTotalsValidation(ok = errors.isEmpty(), errors = errors.toList())
}