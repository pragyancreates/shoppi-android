package com.shoppi.feature.daybook.csv

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.catalog.CsvEngine
import com.shoppi.model.daybook.DaybookEntry
import org.junit.Test

/**
 * Daybook CSV export goldens (M15 Task 8, web parity
 * `src/routes/app.daybook.tsx` handleExportCSV): verbatim headers,
 * display date, raw-number money (no grouping, no fixed 2dp),
 * payment-mode fallback, `Daybook_{from|All}_{to|All}.csv`
 * filename, no BOM. Escaping goldens compose the shared
 * :core:model CsvEngine (formula guard + RFC4180 quoting) through
 * [DaybookCsv.bytes] instead of reimplementing quoting here.
 */
class DaybookCsvTest {
    @Test fun streamedDaybookMatchesLegacyBytes() {
        val entries = listOf(entry(partyName = "@A,\"₹\"\nB", totalAmountPaise = 101L))
        val actual = buildString { CsvEngine.write(this, DaybookCsv.stream(entries)) }
        assertThat(actual.toByteArray()).isEqualTo(DaybookCsv.bytes(entries))
    }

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

    @Test
    fun headers_matchWebDaybookCsvColumnsVerbatim() {
        assertThat(DaybookCsv.HEADERS).containsExactly(
            "Date",
            "Voucher Type",
            "Voucher No",
            "Party / Account",
            "Particulars",
            "Debit (INR)",
            "Credit (INR)",
            "Payment Mode",
        ).inOrder()
    }

    @Test
    fun salesRow_moneyIsRawNumberAndBlankCreditIsZero() {
        val rows = DaybookCsv.rows(listOf(entry()))

        assertThat(rows).hasSize(1)
        assertThat(rows[0]).containsExactly(
            "14-Dec-2026",
            "Sales",
            "INV/2026/001",
            "Asha Traders",
            "Tax Invoice INV/2026/001 to Asha Traders",
            "1180",
            "0",
            "Cash",
        ).inOrder()
    }

    @Test
    fun receiptRow_creditCarriesAmountAndBlankDebitIsZero() {
        val rows = DaybookCsv.rows(
            listOf(
                entry(
                    voucherType = "Receipt",
                    voucherNumber = "RCPT/2026/001",
                    particulars = "Receipt against outstanding dues",
                    totalAmountPaise = 50_000L,
                    storedPaymentMode = "Cash",
                ),
            ),
        )

        assertThat(rows[0][5]).isEqualTo("0")
        assertThat(rows[0][6]).isEqualTo("500")
    }

    @Test
    fun fractionalPaise_moneyDropsTrailingZerosButKeepsFraction() {
        val rows = DaybookCsv.rows(listOf(entry(totalAmountPaise = 118_050L)))

        assertThat(rows[0][5]).isEqualTo("1180.5")
        assertThat(rows[0][6]).isEqualTo("0")
    }

    @Test
    fun zeroAmount_bothSidesExportAsZero() {
        val rows = DaybookCsv.rows(listOf(entry(totalAmountPaise = 0L)))

        assertThat(rows[0][5]).isEqualTo("0")
        assertThat(rows[0][6]).isEqualTo("0")
    }

    @Test
    fun csvMoney_rawNumberShapes() {
        assertThat(DaybookCsv.csvMoney(118_000L)).isEqualTo("1180")
        assertThat(DaybookCsv.csvMoney(118_050L)).isEqualTo("1180.5")
        assertThat(DaybookCsv.csvMoney(0L)).isEqualTo("0")
        assertThat(DaybookCsv.csvMoney(100L)).isEqualTo("1")
        assertThat(DaybookCsv.csvMoney(110L)).isEqualTo("1.1")
        assertThat(DaybookCsv.csvMoney(101L)).isEqualTo("1.01")
    }

    @Test
    fun bytes_fullGoldenTextNoTrailingNewline() {
        val text = String(DaybookCsv.bytes(listOf(entry())), Charsets.UTF_8)

        assertThat(text).isEqualTo(
            "Date,Voucher Type,Voucher No,Party / Account,Particulars," +
                "Debit (INR),Credit (INR),Payment Mode\n" +
                "14-Dec-2026,Sales,INV/2026/001,Asha Traders," +
                "Tax Invoice INV/2026/001 to Asha Traders,1180,0,Cash",
        )
    }

    @Test
    fun bytes_noBomFirstByteIsHeaderStart() {
        val bytes = DaybookCsv.bytes(listOf(entry()))

        // UTF-8 BOM would start EF BB BF; web daybook CSV has none.
        assertThat(bytes[0]).isEqualTo('D'.code.toByte())
        assertThat(bytes[0]).isNotEqualTo(0xEF.toByte())
        assertThat(bytes[1]).isNotEqualTo(0xBB.toByte())
        assertThat(String(bytes, Charsets.UTF_8))
            .isEqualTo(CsvEngine.format(listOf(DaybookCsv.HEADERS) + DaybookCsv.rows(listOf(entry()))))
    }

    @Test
    fun bytes_emptyEntriesIsHeaderOnlyWithoutBom() {
        val bytes = DaybookCsv.bytes(emptyList())

        assertThat(String(bytes, Charsets.UTF_8)).isEqualTo(
            "Date,Voucher Type,Voucher No,Party / Account,Particulars," +
                "Debit (INR),Credit (INR),Payment Mode",
        )
    }

    @Test
    fun formulaCells_gainApostrophePrefixThroughCsvEngine() {
        val entries = listOf(
            entry(id = "v-eq", partyName = "=1+1"),
            entry(id = "v-plus", partyName = "+cmd"),
            entry(id = "v-minus", partyName = "-2"),
            entry(id = "v-at", partyName = "@x"),
            entry(id = "v-tab", particulars = "\tindented note"),
            entry(id = "v-cr", particulars = "\rreturn note"),
        )

        // Rows stay raw; the guard is applied by CsvEngine at format time.
        val rows = DaybookCsv.rows(entries)
        assertThat(rows[0][3]).isEqualTo("=1+1")
        assertThat(rows[4][4]).isEqualTo("\tindented note")

        val text = String(DaybookCsv.bytes(entries), Charsets.UTF_8)
        assertThat(text).isEqualTo(
            CsvEngine.format(listOf(DaybookCsv.HEADERS) + DaybookCsv.rows(entries)),
        )
        assertThat(text).contains("'=1+1")
        assertThat(text).contains("'+cmd")
        assertThat(text).contains("'-2")
        assertThat(text).contains("'@x")
        assertThat(text).contains("'\tindented note")
        // Leading CR is guarded before quoting (engine: guard, then RFC4180 quote).
        assertThat(text).contains("\"'\rreturn note\"")
    }

    @Test
    fun commaQuoteAndNewline_cellsAreRfc4180QuotedThroughCsvEngine() {
        val entries = listOf(
            entry(
                partyName = "Acme, Inc",
                particulars = "say \"hi\"\nsecond line",
            ),
        )

        val text = String(DaybookCsv.bytes(entries), Charsets.UTF_8)

        assertThat(text).isEqualTo(
            CsvEngine.format(listOf(DaybookCsv.HEADERS) + DaybookCsv.rows(entries)),
        )
        assertThat(text).contains("\"Acme, Inc\"")
        assertThat(text).contains("\"say \"\"hi\"\"\nsecond line\"")
    }

    @Test
    fun fileName_datedRangeAndAllRange() {
        assertThat(DaybookCsv.fileName("2026-12-14", "2026-12-14"))
            .isEqualTo("Daybook_2026-12-14_2026-12-14.csv")
        assertThat(DaybookCsv.fileName(null, null))
            .isEqualTo("Daybook_All_All.csv")
        assertThat(DaybookCsv.fileName("2026-12-01", null))
            .isEqualTo("Daybook_2026-12-01_All.csv")
        assertThat(DaybookCsv.fileName(null, "2026-12-31"))
            .isEqualTo("Daybook_All_2026-12-31.csv")
    }

    @Test
    fun rows_preserveInputOrderAndUseDisplayDate() {
        val rows = DaybookCsv.rows(
            listOf(
                entry(id = "v-b", voucherNumber = "INV/B", dateIso = "2026-01-02"),
                entry(id = "v-a", voucherNumber = "INV/A", dateIso = ""),
            ),
        )

        assertThat(rows[0][2]).isEqualTo("INV/B")
        assertThat(rows[0][0]).isEqualTo("02-Jan-2026")
        assertThat(rows[1][2]).isEqualTo("INV/A")
        assertThat(rows[1][0]).isEqualTo("\u2014")
    }

    @Test
    fun paymentMode_storedWinsThenNarrationFallback() {
        fun modeCell(e: DaybookEntry): String = DaybookCsv.rows(listOf(e))[0][7]

        // Stored (trimmed) wins over the narration heuristic.
        assertThat(
            modeCell(entry(storedPaymentMode = " UPI ", particulars = "bank transfer")),
        ).isEqualTo("UPI")
        // Blank stored falls through: upi is checked before bank.
        assertThat(
            modeCell(entry(storedPaymentMode = " ", particulars = "Paid via UPI to bank")),
        ).isEqualTo("UPI")
        assertThat(
            modeCell(entry(storedPaymentMode = null, particulars = "BANK deposit")),
        ).isEqualTo("Bank (SBI)")
        assertThat(
            modeCell(entry(storedPaymentMode = null, particulars = "cash sale")),
        ).isEqualTo("Cash")
    }
}
