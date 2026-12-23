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
        buildString { write(this, rows.asSequence()) }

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
    fun parse(text: String): List<List<String>> = rows(text.reader()).toList()

    /** Caller owns the reader. Only the current logical record spans chunks. */
    fun rows(reader: java.io.Reader, checkActive: () -> Unit = {}): Sequence<List<String>> = sequence {
        var header = true
        var cells = mutableListOf<String>()
        var cell = StringBuilder()
        var inQuotes = false
        var rawLength = 0

        fun endCell() {
            cells += cell.toString().trim()
            cell = StringBuilder()
        }
        suspend fun SequenceScope<List<String>>.endRow() {
            endCell()
            if (header && rawLength > 0) {
                cells[0] = cells[0].removePrefix("\uFEFF")
                header = false
                yield(cells)
            } else if (!header && cells.any { it.isNotEmpty() }) {
                yield(cells)
            }
            cells = mutableListOf()
            rawLength = 0
        }

        val buffer = CharArray(8192)
        var closedQuote = false
        while (true) {
            checkActive()
            val size = reader.read(buffer)
            if (size < 0) break
            for (i in 0 until size) {
                val ch = buffer[i]
                if (ch == '"') {
                    if (closedQuote) cell.append('"')
                    closedQuote = inQuotes
                    inQuotes = !inQuotes
                    rawLength++
                    continue
                }
                closedQuote = false
                if (!inQuotes && (ch == '\n' || ch == '\r')) {
                    // Empty records, including the LF after CR, are ignored.
                    if (rawLength > 0) endRow()
                    continue
                }
                if (ch == ',' && !inQuotes) endCell() else cell.append(ch)
                rawLength++
            }
        }
        if (rawLength > 0) endRow()
    }.constrainOnce()

    /** Prefix-date.csv (CSVExportButton.tsx filename rule). */
    fun exportFileName(prefix: String, date: LocalDate): String = "$prefix-$date.csv"
}
