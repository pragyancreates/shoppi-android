package com.shoppi.model.catalog

import java.time.LocalDate

/**
 * Pure CSV engine (Plan 07 Task 10), mirroring the web pair:
 * - Formatter: src/lib/csv.ts escapeCsvCell (formula-injection guard
 *   prefixes a single quote when a cell starts with = + - @, tab or
 *   CR, then RFC 4180 quoting when the cell contains a comma, quote,
 *   CR or LF) joined with a newline exactly like CSVExportButton.tsx.
 *   The UTF-8 BOM is NOT added here; the Android write path
 *   prepends it at write time (CSVExportButton.tsx BOM const).
 * - Parser: CSVImportSheet.tsx parseCSV semantics (CRLF, BOM strip
 *   on the header, cells trimmed, blank data rows dropped, quoted
 *   commas/newlines are cell content). One recorded deviation: web
 *   splits lines first and re-splits them, which silently drops
 *   doubled quotes ("" becomes nothing); this single-pass parser
 *   keeps doubled quotes as literal quotes (RFC 4180 + brief pin
 *   "doubled quotes"). All other observable behaviour matches.
 */
object CsvEngine {

    /** Escape one cell (web src/lib/csv.ts:8-13). */
    fun escapeCsvCell(value: String?): String {
        val raw = value ?: ""
        val guarded = if (raw.isNotEmpty() && raw[0] in "=+-@\t\r") "'$raw" else raw
        return if (guarded.any { it == '"' || it == ',' || it == '\r' || it == '\n' }) {
            "\"" + guarded.replace("\"", "\"\"") + "\""
        } else {
            guarded
        }
    }

    /** Format rows to CSV text (no BOM; caller prepends at write time). */
    fun format(rows: List<List<String>>): String =
        rows.joinToString("\n") { row -> row.joinToString(",") { escapeCsvCell(it) } }

    fun write(out: Appendable, rows: Sequence<List<String>>, bom: Boolean = false) {
        if (bom) out.append('\uFEFF')
        rows.forEachIndexed { index, row ->
            if (index != 0) out.append('\n')
            row.joinTo(out, ",") { escapeCsvCell(it) }
        }
    }

    /**
     * Parse CSV text into header + data rows: quote-aware single
     * pass (doubled quotes are literal), CRLF/LF row breaks outside
     * quotes, cells trimmed, BOM stripped from the first header
     * cell, blank data rows dropped, leading blank lines skipped
     * (web drops empty lines before the first line).
     */
    fun parse(text: String): List<List<String>> {
        val rows = mutableListOf<Pair<Int, List<String>>>() // rawLength to cells
        var cells = mutableListOf<String>()
        var cell = StringBuilder()
        var inQuotes = false
        var rawLength = 0

        fun endCell() {
            cells += cell.toString().trim()
            cell = StringBuilder()
        }
        fun endRow() {
            endCell()
            rows += rawLength to cells
            cells = mutableListOf()
            rawLength = 0
        }

        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '"' && inQuotes && i + 1 < text.length && text[i + 1] == '"' -> {
                    cell.append('"')
                    rawLength += 2
                    i++
                }
                ch == '"' -> {
                    inQuotes = !inQuotes
                    rawLength++
                }
                ch == ',' && !inQuotes -> {
                    endCell()
                    rawLength++
                }
                (ch == '\n' || ch == '\r') && !inQuotes -> {
                    endRow()
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                }
                else -> {
                    cell.append(ch)
                    rawLength++
                }
            }
            i++
        }
        if (rawLength > 0 || cells.isNotEmpty()) endRow()

        val nonLeadingBlank = rows.dropWhile { it.first == 0 }
        if (nonLeadingBlank.isEmpty()) return emptyList()
        val header = nonLeadingBlank.first().second.toMutableList()
        if (header.isNotEmpty() && header[0].startsWith('\uFEFF')) {
            header[0] = header[0].substring(1)
        }
        val dataRows = nonLeadingBlank.drop(1)
            .map { it.second }
            .filter { row -> row.any { it.isNotEmpty() } }
        return listOf(header) + dataRows
    }

    /** Prefix-date.csv (CSVExportButton.tsx filename rule). */
    fun exportFileName(prefix: String, date: LocalDate): String = "$prefix-$date.csv"
}
