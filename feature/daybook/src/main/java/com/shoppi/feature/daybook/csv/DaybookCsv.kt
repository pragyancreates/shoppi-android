package com.shoppi.feature.daybook.csv

import com.shoppi.model.catalog.CsvEngine
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.creditPaise
import com.shoppi.model.daybook.daybookDisplayDate
import com.shoppi.model.daybook.daybookPaymentMode
import com.shoppi.model.daybook.debitPaise
import java.math.BigDecimal

/**
 * Daybook CSV export (M15 Task 8, web parity
 * `src/routes/app.daybook.tsx` handleExportCSV): verbatim headers,
 * display date, voucher type/number, party, particulars, debit/
 * credit as raw numbers (blank side exports `0`), and resolved
 * payment mode. Cell escaping (formula guard + RFC4180 quoting,
 * web lib/csv.ts escapeCsvCell) is reused from the shared
 * :core:model [CsvEngine] — never reimplemented here. Unlike the
 * supplier/catalog exports there is **no BOM** (web daybook path
 * builds a plain UTF-8 blob).
 */
object DaybookCsv {

    val HEADERS: List<String> = listOf(
        "Date",
        "Voucher Type",
        "Voucher No",
        "Party / Account",
        "Particulars",
        "Debit (INR)",
        "Credit (INR)",
        "Payment Mode",
    )

    /**
     * Data rows for [entries], in input order (callers pass the
     * repository's filtered order). Money cells are raw numbers via
     * [csvMoney], or `"0"` on the blank side.
     */
    fun rows(entries: List<DaybookEntry>): List<List<String>> = dataRows(entries).toList()

    fun stream(entries: List<DaybookEntry>) = sequenceOf(HEADERS) + dataRows(entries)

    private fun dataRows(entries: List<DaybookEntry>) = entries.asSequence().map { entry ->
        listOf(
            daybookDisplayDate(entry.dateIso),
            entry.voucherType,
            entry.voucherNumber,
            entry.partyName,
            entry.particulars,
            debitPaise(entry)?.let { csvMoney(it) } ?: "0",
            creditPaise(entry)?.let { csvMoney(it) } ?: "0",
            daybookPaymentMode(entry),
        )
    }

    /** Full export bytes: header + rows via [CsvEngine.format], UTF-8, no BOM. */
    fun bytes(entries: List<DaybookEntry>): ByteArray =
        CsvEngine.format(listOf(HEADERS) + rows(entries)).toByteArray(Charsets.UTF_8)

    /** `Daybook_{from|All}_{to|All}.csv` (web filename rule). */
    fun fileName(fromIso: String?, toIso: String?): String =
        "Daybook_${fromIso ?: "All"}_${toIso ?: "All"}.csv"

    /**
     * Paise as a raw decimal (web JS number rendering): `118000` ->
     * `1180`, `118050` -> `1180.5`, `0` -> `0` — never Indian
     * grouped, never fixed 2dp.
     */
    internal fun csvMoney(paise: Long): String =
        BigDecimal.valueOf(paise, 2).stripTrailingZeros().toPlainString()
}
