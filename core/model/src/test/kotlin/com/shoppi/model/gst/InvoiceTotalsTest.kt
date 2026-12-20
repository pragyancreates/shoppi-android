package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Money
import org.junit.Test

class InvoiceTotalsTest {
    private fun line(
        taxable: Money = Money.fromRupees("1000"),
        cgst: Money = Money.fromRupees("90"),
        sgst: Money = Money.fromRupees("90"),
        igst: Money = Money.ZERO,
        lineTotal: Money = Money.fromRupees("1180"),
    ) = InvoiceTotalsLine(
        taxableAmount = taxable,
        cgstAmount = cgst,
        sgstAmount = sgst,
        igstAmount = igst,
        lineTotal = lineTotal,
    )

    private fun header(
        taxableSubtotal: Money = Money.fromRupees("1000"),
        cgstTotal: Money = Money.fromRupees("90"),
        sgstTotal: Money = Money.fromRupees("90"),
        igstTotal: Money = Money.ZERO,
        roundOff: Money = Money.ZERO,
        grandTotal: Money = Money.fromRupees("1180"),
    ) = InvoiceTotalsHeader(
        taxableSubtotal = taxableSubtotal,
        cgstTotal = cgstTotal,
        sgstTotal = sgstTotal,
        igstTotal = igstTotal,
        roundOff = roundOff,
        grandTotal = grandTotal,
    )

    private fun validInput(
        lines: List<InvoiceTotalsLine> = listOf(line()),
        header: InvoiceTotalsHeader = header(),
    ) = InvoiceTotalsInput(header = header, lines = lines)

    @Test fun `valid header and lines pass`() {
        val result = validateInvoiceTotals(validInput())
        assertThat(result.ok).isTrue()
        assertThat(result.errors).isEmpty()
    }

    @Test fun `line total off by one rupee blames line 1 line_total`() {
        val result = validateInvoiceTotals(
            validInput(lines = listOf(line(lineTotal = Money.fromRupees("1181")))),
        )
        assertThat(result.ok).isFalse()
        assertThat(result.errors.any { it.contains("line 1 line_total") }).isTrue()
    }

    @Test fun `header cgst total below sum of lines blames cgst_total`() {
        val result = validateInvoiceTotals(
            validInput(
                header = header(
                    cgstTotal = Money.fromRupees("89"),
                    grandTotal = Money.fromRupees("1179"),
                ),
            ),
        )
        assertThat(result.ok).isFalse()
        assertThat(result.errors.any { it.contains("cgst_total") }).isTrue()
    }

    @Test fun `round-off of 0_60 rupees blames round_off`() {
        val result = validateInvoiceTotals(
            validInput(
                header = header(
                    roundOff = Money.fromRupees("0.60"),
                    grandTotal = Money.fromRupees("1180.60"),
                ),
            ),
        )
        assertThat(result.ok).isFalse()
        assertThat(result.errors.any { it.contains("round_off") }).isTrue()
    }

    @Test fun `each other header total mismatch names its field`() {
        // Grand totals follow the header fields so each case isolates one field.
        val taxable = validateInvoiceTotals(
            validInput(
                header = header(
                    taxableSubtotal = Money.fromRupees("999"),
                    grandTotal = Money.fromRupees("1179"),
                ),
            ),
        )
        val sgst = validateInvoiceTotals(
            validInput(
                header = header(
                    sgstTotal = Money.fromRupees("89"),
                    grandTotal = Money.fromRupees("1179"),
                ),
            ),
        )
        val igst = validateInvoiceTotals(
            validInput(
                header = header(
                    igstTotal = Money.fromRupees("1"),
                    grandTotal = Money.fromRupees("1181"),
                ),
            ),
        )
        assertThat(taxable.errors.any { it.contains("taxable_subtotal") }).isTrue()
        assertThat(sgst.errors.any { it.contains("sgst_total") }).isTrue()
        assertThat(igst.errors.any { it.contains("igst_total") }).isTrue()
    }

    @Test fun `grand total of 1181 rupees blames grand_total`() {
        val result = validateInvoiceTotals(
            validInput(header = header(grandTotal = Money.fromRupees("1181"))),
        )
        assertThat(result.ok).isFalse()
        assertThat(result.errors.any { it.contains("grand_total") }).isTrue()
    }

    @Test fun `round-off of 51 paise is valid`() {
        val result = validateInvoiceTotals(
            validInput(
                header = header(
                    roundOff = Money(51),
                    grandTotal = Money.fromRupees("1180") + Money(51),
                ),
            ),
        )
        assertThat(result.ok).isTrue()
        assertThat(result.errors).isEmpty()
    }

    @Test fun `round-off of minus 52 paise is invalid`() {
        val result = validateInvoiceTotals(
            validInput(
                header = header(
                    roundOff = Money(-52),
                    grandTotal = Money.fromRupees("1180") - Money(52),
                ),
            ),
        )
        assertThat(result.ok).isFalse()
        assertThat(result.errors.any { it.contains("round_off") }).isTrue()
    }

    private fun igstLine1() = line(
        cgst = Money.ZERO,
        sgst = Money.ZERO,
        igst = Money.fromRupees("180"),
        lineTotal = Money.fromRupees("1180"),
    )

    private fun igstLine2(lineTotal: Money = Money.fromRupees("590")) = line(
        taxable = Money.fromRupees("500"),
        cgst = Money.ZERO,
        sgst = Money.ZERO,
        igst = Money.fromRupees("90"),
        lineTotal = lineTotal,
    )

    private fun igstHeader() = header(
        taxableSubtotal = Money.fromRupees("1500"),
        cgstTotal = Money.ZERO,
        sgstTotal = Money.ZERO,
        igstTotal = Money.fromRupees("270"),
        grandTotal = Money.fromRupees("1770"),
    )

    @Test fun `two IGST lines valid`() {
        val result = validateInvoiceTotals(
            validInput(lines = listOf(igstLine1(), igstLine2()), header = igstHeader()),
        )
        assertThat(result.ok).isTrue()
        assertThat(result.errors).isEmpty()
    }

    @Test fun `wrong second IGST line blames line 2 only`() {
        val result = validateInvoiceTotals(
            validInput(
                lines = listOf(igstLine1(), igstLine2(lineTotal = Money.fromRupees("591"))),
                header = igstHeader(),
            ),
        )
        assertThat(result.ok).isFalse()
        assertThat(result.errors).hasSize(1)
        assertThat(result.errors.first()).contains("line 2 line_total")
        assertThat(result.errors.any { it.contains("line 1") }).isFalse()
    }

    // Underscores stand in for dots: '.' is illegal in backtick test names.
    // The website values are 0.01 and 0.0100001 rupees.
    @Test fun `tolerance of 1 paisa - website 0_01 rupees - is valid in both directions`() {
        val above = validateInvoiceTotals(
            validInput(lines = listOf(line(lineTotal = Money.fromRupees("1180") + Money(1)))),
        )
        val below = validateInvoiceTotals(
            validInput(lines = listOf(line(lineTotal = Money.fromRupees("1180") - Money(1)))),
        )
        assertThat(above.ok).isTrue()
        assertThat(below.ok).isTrue()
    }

    @Test fun `tolerance of 2 paise - website 0_0100001 adapted - is invalid`() {
        val above = validateInvoiceTotals(
            validInput(lines = listOf(line(lineTotal = Money.fromRupees("1180") + Money(2)))),
        )
        val below = validateInvoiceTotals(
            validInput(lines = listOf(line(lineTotal = Money.fromRupees("1180") - Money(2)))),
        )
        assertThat(above.ok).isFalse()
        assertThat(above.errors.any { it.contains("line 1 line_total") }).isTrue()
        assertThat(below.ok).isFalse()
        assertThat(below.errors.any { it.contains("line 1 line_total") }).isTrue()
    }
}
