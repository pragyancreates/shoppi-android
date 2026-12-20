package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Money
import org.junit.Test

class LineTaxSummaryTest {
    private fun line(rate: String, gst: Int) = TaxLineInput(
        quantity = 1,
        rateInclusive = Money.fromRupees(rate),
        discountBps = 0,
        gstRate = GstRate(gst),
    )

    private fun computed(rate: String, gst: Int) = computeLineTax(line(rate, gst), interState = false)

    @Test fun `drift absorbed into largest taxable row`() {
        val lines = listOf(
            computed("10500", 5),
            computed("11200", 12),
            computed("23600", 18),
        )
        // Header CGST drifted by +0.01 against the sum of the lines.
        val totals = sumProcessedTax(lines).copy(cgst = Money.fromRupees("2650.01"))
        val rows = buildRateSummary(lines, totals)

        assertThat(rows.map { it.rate }).containsExactly(5, 12, 18).inOrder()
        // The 18% row has the largest taxable value (20000), so it absorbs the drift.
        assertThat(rows[2].taxable).isEqualTo(Money.fromRupees("20000"))
        assertThat(rows[2].cgst).isEqualTo(Money.fromRupees("1800.01"))
        assertThat(rows[2].sgst).isEqualTo(Money.fromRupees("1800"))
        assertThat(rows[0].cgst).isEqualTo(Money.fromRupees("250"))
        assertThat(rows[1].cgst).isEqualTo(Money.fromRupees("600"))
        assertThat(rows.fold(Money.ZERO) { acc, row -> acc + row.taxable })
            .isEqualTo(totals.taxable)
        assertThat(rows.fold(Money.ZERO) { acc, row -> acc + row.cgst })
            .isEqualTo(totals.cgst)
        assertThat(rows.fold(Money.ZERO) { acc, row -> acc + row.sgst })
            .isEqualTo(totals.sgst)
        assertThat(rows.fold(Money.ZERO) { acc, row -> acc + row.igst })
            .isEqualTo(totals.igst)
    }

    @Test fun `legacy zero line tax collapses to rate null row`() {
        val taxedLines = listOf(
            computed("11800", 18),
            computed("10500", 5),
        )
        val totals = sumProcessedTax(taxedLines)
        val legacyLines = taxedLines.map {
            it.copy(cgst = Money.ZERO, sgst = Money.ZERO, igst = Money.ZERO)
        }

        val rows = buildRateSummary(legacyLines, totals)

        assertThat(rows).hasSize(1)
        assertThat(rows[0].rate).isNull()
        assertThat(rows[0].taxable).isEqualTo(totals.taxable)
        assertThat(rows[0].cgst).isEqualTo(totals.cgst)
        assertThat(rows[0].sgst).isEqualTo(totals.sgst)
        assertThat(rows[0].igst).isEqualTo(totals.igst)
    }

    @Test fun `zero rated billable line keeps a zero percent row`() {
        val lines = listOf(
            computed("5000", 0),
            computed("11800", 18),
        )
        val rows = buildRateSummary(lines, sumProcessedTax(lines))

        assertThat(rows.map { it.rate }).containsExactly(0, 18).inOrder()
        assertThat(rows[0].taxable).isEqualTo(Money.fromRupees("5000"))
        assertThat(rows[0].cgst).isEqualTo(Money.ZERO)
        assertThat(rows[0].sgst).isEqualTo(Money.ZERO)
        assertThat(rows[0].igst).isEqualTo(Money.ZERO)
    }

    @Test fun `all zero rated billable lines keep a zero percent row`() {
        val lines = listOf(computed("5000", 0))
        val rows = buildRateSummary(lines, sumProcessedTax(lines))

        assertThat(rows.map { it.rate }).containsExactly(0).inOrder()
        assertThat(rows[0].taxable).isEqualTo(Money.fromRupees("5000"))
    }

    @Test fun `empty items with taxable only totals returns no rows`() {
        val totals = sumProcessedTax(listOf(computed("5000", 0)))
        assertThat(totals.taxable).isEqualTo(Money.fromRupees("5000"))
        assertThat(totals.cgst).isEqualTo(Money.ZERO)

        val rows = buildRateSummary(emptyList(), totals)

        assertThat(rows).isEmpty()
    }
}
