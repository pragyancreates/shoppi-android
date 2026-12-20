package com.shoppi.feature.daybook.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookTotals
import com.shoppi.model.daybook.daybookTotals
import java.time.LocalDate
import org.junit.Test

/**
 * Daybook document builder goldens (M15 Task 9): period label pinned
 * by the brief (`{fromIso ?: "beginning"} to {toIso ?: "today"}`,
 * web `periodLabel` in daybook-pdf.ts:90-94), generated date = injected
 * local today in ISO (web UTC `toISOString` quirk deliberately not
 * copied, spec Dv9), address packing via the shared `:core:model`
 * `packAddressRows` (M13 `ReceiptDocumentBuilder` precedent: trim lines,
 * drop blanks, then pack), entry mapping through the Task 1 pure
 * functions (`daybookDisplayDate`/`debitPaise`/`creditPaise`/
 * `daybookPaymentMode`), totals = [daybookTotals] authoritative.
 */
class DaybookDocumentBuilderTest {

    private fun entry(
        id: String = "v-1",
        dateIso: String = "2026-12-14",
        voucherType: String = "Sales",
        voucherNumber: String = "INV/2026/001",
        partyName: String = "Asha Traders",
        particulars: String = "Tax Invoice INV/2026/001 to Asha Traders",
        totalAmountPaise: Long = 118_000L,
        storedPaymentMode: String? = null,
    ): DaybookEntry = DaybookEntry(
        id = id,
        companyId = "company-1",
        dateIso = dateIso,
        voucherType = voucherType,
        voucherNumber = voucherNumber,
        partyName = partyName,
        particulars = particulars,
        totalAmountPaise = totalAmountPaise,
        storedPaymentMode = storedPaymentMode,
        source = "app",
        tallyGuid = null,
        invoiceId = null,
        receiptId = null,
    )

    private fun build(
        entries: List<DaybookEntry> = emptyList(),
        companyName: String = "Shoppi Traders",
        companyAddressLines: List<String> = listOf("12 MG Road"),
        companyGstin: String? = null,
        companyPhone: String? = null,
        fromIso: String? = null,
        toIso: String? = null,
        today: LocalDate = LocalDate.of(2026, 12, 14),
    ): DaybookDocument = DaybookDocumentBuilder.build(
        companyName = companyName,
        companyAddressLines = companyAddressLines,
        companyGstin = companyGstin,
        companyPhone = companyPhone,
        entries = entries,
        fromIso = fromIso,
        toIso = toIso,
        today = today,
    )

    @Test
    fun periodLabel_boundedNullAndMixedBounds() {
        assertThat(build(fromIso = "2026-12-01", toIso = "2026-12-14").periodLabel)
            .isEqualTo("2026-12-01 to 2026-12-14")
        assertThat(build(fromIso = null, toIso = null).periodLabel)
            .isEqualTo("beginning to today")
        assertThat(build(fromIso = null, toIso = "2026-12-14").periodLabel)
            .isEqualTo("beginning to 2026-12-14")
        assertThat(build(fromIso = "2026-12-01", toIso = null).periodLabel)
            .isEqualTo("2026-12-01 to today")
    }

    @Test
    fun generatedDateLabel_isInjectedLocalTodayInIso() {
        assertThat(build(today = LocalDate.of(2026, 12, 14)).generatedDateLabel)
            .isEqualTo("2026-12-14")
        assertThat(build(today = LocalDate.of(2028, 2, 29)).generatedDateLabel)
            .isEqualTo("2028-02-29")
    }

    @Test
    fun addressPacking_trimsDropsBlanksJoinsAllButLastPackAddressRows() {
        // packAddressRows (core:model DocumentFormat.kt:12-15): >2 lines
        // join all but the last with ", " and preserve the last line.
        val packed = build(
            companyAddressLines = listOf(" 12 MG Road ", "", "Guwahati", "781001", "Assam"),
        )
        assertThat(packed.companyAddressRows)
            .containsExactly("12 MG Road, Guwahati, 781001", "Assam")
            .inOrder()

        // Two lines pass through unchanged (after trim/blank-drop).
        val two = build(companyAddressLines = listOf(" 12 MG Road ", "Guwahati"))
        assertThat(two.companyAddressRows).containsExactly("12 MG Road", "Guwahati").inOrder()
    }

    @Test
    fun companyHeader_trimmedAndBlankContactsBecomeNull() {
        // ReceiptDocumentBuilder precedent (ReceiptDocument.kt:74-80):
        // name trimmed; GSTIN/phone trimmed-or-null.
        val doc = build(
            companyName = " Shoppi Traders ",
            companyGstin = " 18ABCDE1234F1Z5 ",
            companyPhone = " ",
        )
        assertThat(doc.companyName).isEqualTo("Shoppi Traders")
        assertThat(doc.companyGstin).isEqualTo("18ABCDE1234F1Z5")
        assertThat(doc.companyPhone).isNull()
    }

    @Test
    fun entryMapping_salesRowDebitSideDisplayDateAndStoredModeWins() {
        val source = entry(storedPaymentMode = " UPI ", particulars = "bank transfer")
        val doc = build(entries = listOf(source))

        assertThat(doc.entries).hasSize(1)
        assertThat(doc.entries[0]).isEqualTo(
            DaybookDocumentEntry(
                dateLabel = "14-Dec-2026",
                voucherType = "Sales",
                voucherNo = "INV/2026/001",
                partyName = "Asha Traders",
                particulars = "bank transfer",
                debitPaise = 118_000L,
                creditPaise = null,
                paymentMode = "UPI",
            ),
        )
    }

    @Test
    fun entryMapping_creditRowNarrationModesZeroRowAndOrderPreserved() {
        val sale = entry(id = "v-sale", voucherNumber = "INV/1")
        val receipt = entry(
            id = "v-receipt",
            voucherType = "Receipt",
            voucherNumber = "RCPT/1",
            totalAmountPaise = 50_000L,
            particulars = "BANK deposit",
        )
        val zero = entry(
            id = "v-zero",
            voucherType = "Sales",
            voucherNumber = "INV/0",
            totalAmountPaise = 0L,
            particulars = "cash sale",
        )
        val doc = build(entries = listOf(sale, receipt, zero))

        // Input order preserved exactly.
        assertThat(doc.entries.map { it.voucherNo })
            .containsExactly("INV/1", "RCPT/1", "INV/0")
            .inOrder()

        // Receipt: credit side only; narration heuristic bank -> Bank (SBI).
        assertThat(doc.entries[1].debitPaise).isNull()
        assertThat(doc.entries[1].creditPaise).isEqualTo(50_000L)
        assertThat(doc.entries[1].paymentMode).isEqualTo("Bank (SBI)")

        // Zero amount: both sides blank in the model, mode still resolved.
        assertThat(doc.entries[2].debitPaise).isNull()
        assertThat(doc.entries[2].creditPaise).isNull()
        assertThat(doc.entries[2].paymentMode).isEqualTo("Cash")
    }

    @Test
    fun totals_areAuthoritativeDaybookTotals() {
        val entries = listOf(
            entry(id = "v-sale", voucherType = "Sales", totalAmountPaise = 118_000L),
            entry(id = "v-receipt", voucherType = "Receipt", totalAmountPaise = 50_000L),
            entry(id = "v-zero", voucherType = "Sales", totalAmountPaise = 0L),
            entry(id = "v-journal", voucherType = "Journal", totalAmountPaise = 10_000L),
        )
        val doc = build(entries = entries)

        // Debit = Sales 118000; credit = Receipt 50000 + Journal 10000
        // (Journal is not Sales/Payment, Task 1 creditPaise); count = rows.
        assertThat(doc.totals).isEqualTo(DaybookTotals(118_000L, 60_000L, 4))
        assertThat(doc.totals).isEqualTo(daybookTotals(entries))
    }

    @Test
    fun emptyEntries_zeroTotalsAndNoRows() {
        val doc = build(entries = emptyList())
        assertThat(doc.entries).isEmpty()
        assertThat(doc.totals).isEqualTo(DaybookTotals(0L, 0L, 0))
    }
}
