package com.shoppi.model.daybook

import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import org.junit.Test

class DaybookTest {

    private fun entry(
        type: String = "Sales",
        amount: Long = 0L,
        date: String = "2026-12-14",
        mode: String? = null,
        narration: String = "",
        party: String = "Acme",
        number: String = "V-1",
        source: String = "local",
        tallyGuid: String? = null,
    ): DaybookEntry = DaybookEntry(
        id = "voucher-1",
        companyId = "company-1",
        dateIso = date,
        voucherType = type,
        voucherNumber = number,
        partyName = party,
        particulars = narration,
        totalAmountPaise = amount,
        storedPaymentMode = mode,
        source = source,
        tallyGuid = tallyGuid,
        invoiceId = null,
        receiptId = null,
    )

    @Test fun `today is local calendar date and month starts on the 1st`() {
        val today = LocalDate.of(2028, 2, 29)
        assertThat(daybookRangeFor(DaybookPreset.TODAY, today)).isEqualTo(DaybookRange("2028-02-29", "2028-02-29"))
        assertThat(daybookRangeFor(DaybookPreset.MONTH, today)).isEqualTo(DaybookRange("2028-02-01", "2028-02-29"))
        assertThat(daybookRangeFor(DaybookPreset.ALL, today)).isEqualTo(DaybookRange(null, null))
        assertThat(daybookRangeFor(DaybookPreset.CUSTOM, today)).isEqualTo(DaybookRange(null, null))
    }

    @Test fun `dr cr sides are type derived and non positive amounts blank but count`() {
        val sale = entry(type = "Sales", amount = 118_000)
        val receipt = entry(type = "Receipt", amount = 50_000)
        val zero = entry(type = "Sales", amount = 0)
        val journal = entry(type = "Journal", amount = 10_000)
        assertThat(debitPaise(sale)).isEqualTo(118_000)
        assertThat(creditPaise(sale)).isNull()
        assertThat(creditPaise(receipt)).isEqualTo(50_000)
        assertThat(debitPaise(receipt)).isNull()
        assertThat(debitPaise(zero)).isNull()
        assertThat(creditPaise(zero)).isNull()
        assertThat(creditPaise(journal)).isEqualTo(10_000)
        assertThat(daybookTotals(listOf(sale, receipt, zero, journal)))
            .isEqualTo(DaybookTotals(118_000, 60_000, 4))
    }

    @Test fun `payment mode stored wins else web narration heuristic`() {
        assertThat(daybookPaymentMode(entry(mode = "UPI", narration = "bank transfer"))).isEqualTo("UPI")
        assertThat(daybookPaymentMode(entry(mode = " ", narration = "Paid by UPI"))).isEqualTo("UPI")
        assertThat(daybookPaymentMode(entry(mode = null, narration = "BANK deposit"))).isEqualTo("Bank (SBI)")
        assertThat(daybookPaymentMode(entry(mode = null, narration = "cash"))).isEqualTo("Cash")
    }

    @Test fun `payment mode from narration checks upi before bank`() {
        assertThat(daybookPaymentMode(entry(narration = "UPI to bank account"))).isEqualTo("UPI")
    }

    @Test fun `reversed range is detected and rejects rows inside the bounds`() {
        val query = DaybookQuery(fromIso = "2026-12-31", toIso = "2026-01-01")
        assertThat(query.isReversedRange).isTrue()
        assertThat(daybookMatchesQuery(entry(date = "2026-06-15"), query)).isFalse()
    }

    @Test fun `date bounds are inclusive and null bounds stay open`() {
        val query = DaybookQuery(fromIso = "2026-12-01", toIso = "2026-12-31")
        assertThat(daybookMatchesQuery(entry(date = "2026-12-01"), query)).isTrue()
        assertThat(daybookMatchesQuery(entry(date = "2026-12-31"), query)).isTrue()
        assertThat(daybookMatchesQuery(entry(date = "2026-11-30"), query)).isFalse()
        assertThat(daybookMatchesQuery(entry(date = "2027-01-01"), query)).isFalse()
        assertThat(daybookMatchesQuery(entry(date = "1999-01-01"), DaybookQuery())).isTrue()
    }

    @Test fun `type filter matrix matches case insensitively and unknown only under all`() {
        val specificMatches = mapOf(
            "Sales" to setOf(DaybookTypeFilter.SALES),
            "sales" to setOf(DaybookTypeFilter.SALES),
            "Purchase" to setOf(DaybookTypeFilter.PURCHASE),
            "Payment" to setOf(DaybookTypeFilter.PAYMENT),
            "Receipt" to setOf(DaybookTypeFilter.RECEIPT),
            "Journal" to emptySet(),
            "Unknown" to emptySet(),
        )
        for ((type, matches) in specificMatches) {
            for (filter in DaybookTypeFilter.entries) {
                val shouldMatch = filter == DaybookTypeFilter.ALL || filter in matches
                assertThat(filter.matches(type)).isEqualTo(shouldMatch)
            }
        }
    }

    @Test fun `type filter wire values mirror web tabs`() {
        assertThat(DaybookTypeFilter.ALL.wireValue).isNull()
        assertThat(DaybookTypeFilter.SALES.wireValue).isEqualTo("Sales")
        assertThat(DaybookTypeFilter.PURCHASE.wireValue).isEqualTo("Purchase")
        assertThat(DaybookTypeFilter.PAYMENT.wireValue).isEqualTo("Payment")
        assertThat(DaybookTypeFilter.RECEIPT.wireValue).isEqualTo("Receipt")
    }

    @Test fun `search is trimmed and lowercased over party number and particulars`() {
        val row = entry(party = "Acme Traders", number = "INV-42", narration = "Festive stock")
        assertThat(DaybookQuery(search = "  acme ").trimmedSearch).isEqualTo("acme")
        assertThat(daybookMatchesQuery(row, DaybookQuery(search = "  acme "))).isTrue()
        assertThat(daybookMatchesQuery(row, DaybookQuery(search = "inv-42"))).isTrue()
        assertThat(daybookMatchesQuery(row, DaybookQuery(search = "FESTIVE"))).isTrue()
        assertThat(daybookMatchesQuery(row, DaybookQuery(search = "missing"))).isFalse()
        assertThat(daybookMatchesQuery(row, DaybookQuery(search = "   "))).isTrue()
    }

    @Test fun `search treats percent as a literal character`() {
        assertThat(daybookMatchesQuery(entry(narration = "50% off"), DaybookQuery(search = "%"))).isTrue()
        assertThat(daybookMatchesQuery(entry(narration = "50 off"), DaybookQuery(search = "%"))).isFalse()
    }

    @Test fun `display date formats iso prefix and passes other text through`() {
        assertThat(daybookDisplayDate("2026-12-14T00:00:00")).isEqualTo("14-Dec-2026")
        assertThat(daybookDisplayDate("2026-01-02")).isEqualTo("02-Jan-2026")
        assertThat(daybookDisplayDate("")).isEqualTo("—")
        assertThat(daybookDisplayDate("garbage")).isEqualTo("garbage")
    }

    @Test fun `imported is tally source or non blank tally guid`() {
        assertThat(isImported(entry(source = "tally"))).isTrue()
        assertThat(isImported(entry(source = "local", tallyGuid = "guid-1"))).isTrue()
        assertThat(isImported(entry(source = "local", tallyGuid = "   "))).isFalse()
        assertThat(isImported(entry(source = "local", tallyGuid = null))).isFalse()
    }
}
