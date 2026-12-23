package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Money
import org.junit.Assert.assertThrows
import org.junit.Test

class LineTaxTest {
    @Test fun `rejects oversized products sums and final rupee rounding`() {
        val half = line("5000000000000", 0)
        assertThrows(IllegalArgumentException::class.java) { computeLineTax(half.copy(quantity = 2), false) }
        val result = computeLineTax(half, false)
        assertThrows(IllegalArgumentException::class.java) { sumProcessedTax(listOf(result, result)) }
        val max = computeLineTax(line("9999999999999.99", 0), false)
        assertThat(max.lineTotal.paise).isEqualTo(999_999_999_999_999L)
        assertThrows(IllegalArgumentException::class.java) { sumProcessedTax(listOf(max)) }
        assertThat(computeLineTax(line("0.01", 0, 5000), false).lineTotal.paise).isEqualTo(1L)
    }

    private fun line(rate: String, gst: Int, discountBps: Int = 0) = TaxLineInput(
        quantity = 1,
        rateInclusive = Money.fromRupees(rate),
        discountBps = discountBps,
        gstRate = GstRate(gst),
    )

    @Test fun `intra state 18 percent`() {
        val r = computeLineTax(line("11800", 18), interState = false)
        assertThat(r.taxable).isEqualTo(Money.fromRupees("10000"))
        assertThat(r.cgst).isEqualTo(Money.fromRupees("900"))
        assertThat(r.sgst).isEqualTo(Money.fromRupees("900"))
        assertThat(r.igst).isEqualTo(Money.ZERO)
        assertThat(r.lineTotal).isEqualTo(Money.fromRupees("11800"))
    }

    @Test fun `inter state uses IGST`() {
        val r = computeLineTax(line("11800", 18), interState = true)
        assertThat(r.cgst).isEqualTo(Money.ZERO)
        assertThat(r.sgst).isEqualTo(Money.ZERO)
        assertThat(r.igst).isEqualTo(Money.fromRupees("1800"))
    }

    @Test fun `ten percent discount`() {
        val r = computeLineTax(line("11800", 18, discountBps = 1000), interState = false)
        assertThat(r.taxable).isEqualTo(Money.fromRupees("9000"))
        assertThat(r.cgst).isEqualTo(Money.fromRupees("810"))
        assertThat(r.sgst).isEqualTo(Money.fromRupees("810"))
    }

    @Test fun `odd paise preserves the website quirk`() {
        val r = computeLineTax(line("999.99", 18), interState = false)
        assertThat(r.taxable).isEqualTo(Money.fromRupees("847.45"))
        assertThat(r.cgst).isEqualTo(Money.fromRupees("76.27"))
        assertThat(r.sgst).isEqualTo(Money.fromRupees("76.27"))
        assertThat(r.lineTotal).isEqualTo(Money.fromRupees("999.99"))
        val totals = sumProcessedTax(listOf(r))
        assertThat(totals.rawGrandTotal).isEqualTo(Money.fromRupees("999.99"))
        assertThat(totals.grandTotal).isEqualTo(Money.fromRupees("1000"))
        assertThat(totals.roundOff).isEqualTo(Money.fromRupees("0.01"))
    }

    @Test fun `mixed rates sum exactly`() {
        val lines = listOf(
            line("10500", 5), line("11200", 12), line("11800", 18), line("12800", 28),
        ).map { computeLineTax(it, interState = false) }
        val totals = sumProcessedTax(lines)
        assertThat(totals.taxable).isEqualTo(Money.fromRupees("40000"))
        assertThat(totals.cgst).isEqualTo(Money.fromRupees("3150"))
        assertThat(totals.sgst).isEqualTo(Money.fromRupees("3150"))
        assertThat(buildRateSummary(lines, totals).map { it.rate }).containsExactly(5, 12, 18, 28).inOrder()
    }

    @Test fun `zero rated keeps the amount`() {
        val r = computeLineTax(line("5000", 0), interState = false)
        assertThat(r.taxable).isEqualTo(Money.fromRupees("5000"))
        assertThat(r.cgst).isEqualTo(Money.ZERO)
        assertThat(r.sgst).isEqualTo(Money.ZERO)
        assertThat(r.igst).isEqualTo(Money.ZERO)
    }

    @Test fun `negative quantity is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            TaxLineInput(
                quantity = -1,
                rateInclusive = Money.fromRupees("100"),
                discountBps = 0,
                gstRate = GstRate(18),
            )
        }
    }

    @Test fun `discount above 10000 bps is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            TaxLineInput(
                quantity = 1,
                rateInclusive = Money.fromRupees("100"),
                discountBps = 10001,
                gstRate = GstRate(18),
            )
        }
    }

    @Test fun `negative discount is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            TaxLineInput(
                quantity = 1,
                rateInclusive = Money.fromRupees("100"),
                discountBps = -1,
                gstRate = GstRate(18),
            )
        }
    }

    @Test fun `negative rate inclusive is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            TaxLineInput(
                quantity = 1,
                rateInclusive = Money.fromRupees("-1"),
                discountBps = 0,
                gstRate = GstRate(18),
            )
        }
    }

    @Test fun `zero quantity and zero rate are accepted`() {
        val input = TaxLineInput(
            quantity = 0,
            rateInclusive = Money.ZERO,
            discountBps = 0,
            gstRate = GstRate(18),
        )
        assertThat(input.quantity).isEqualTo(0)
        assertThat(input.rateInclusive).isEqualTo(Money.ZERO)
        val result = computeLineTax(input, interState = false)
        assertThat(result.lineTotal).isEqualTo(Money.ZERO)
    }

    @Test fun `snapshot fallback uses the stored heads first`() {
        assertThat(lineTaxFromSnapshot(Money.fromRupees("1000"), 18, null, null, null, false))
            .isEqualTo(SnapshotTax(Money.fromRupees("90"), Money.fromRupees("90"), Money.ZERO))
        assertThat(lineTaxFromSnapshot(Money.fromRupees("1000"), 18, null, null, null, true))
            .isEqualTo(SnapshotTax(Money.ZERO, Money.ZERO, Money.fromRupees("180")))
        assertThat(lineTaxFromSnapshot(Money.fromRupees("1000"), 18, Money.fromRupees("89.99"), Money.fromRupees("90.01"), null, false))
            .isEqualTo(SnapshotTax(Money.fromRupees("89.99"), Money.fromRupees("90.01"), Money.ZERO))
    }
}
