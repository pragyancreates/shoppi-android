package com.shoppi.model.catalog

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * CsvEngine pins (web src/lib/csv.ts + CSVImportSheet.tsx parseCSV):
 * quote-aware parser (CRLF, doubled quotes, BOM strip on header,
 * cells trimmed, blank data rows dropped) and the RFC4180 formatter
 * with the formula-injection guard.
 */
class CsvEngineTest {
    @Test fun streamsLogicalRecordsWithoutReadingTheTail() {
        val source = sequence {
            yield("\r\n\uFEFFName,Qty\r\n\"a\"\"b\nc\",2\n")
            error("read beyond requested record")
        }
        val reader = object : java.io.Reader() {
            val chunks = source.iterator()
            override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                val chunk = chunks.next()
                chunk.toCharArray(buffer, offset)
                return chunk.length
            }
            override fun close() = Unit
        }
        assertEquals(listOf(listOf("Name", "Qty"), listOf("a\"b\nc", "2")),
            CsvEngine.rows(reader).take(2).toList())
    }

    @Test fun streamMatchesLegacyBytesAndConsumesOneRowAtATime() {
        val row = listOf("₹", "a,\"b\"\nc", "=SUM(A1)", "-1", "0.01", "")
        for (bom in listOf(false, true)) {
            val out = StringBuilder()
            val rows = sequence {
                yield(row)
                check(out.isNotEmpty())
                yield(listOf(""))
                yield(row)
            }
            CsvEngine.write(out, rows, bom)
            val golden = (if (bom) "\uFEFF" else "") + CsvEngine.format(listOf(row, listOf(""), row))
            assertEquals(golden.toByteArray().toList(), out.toString().toByteArray().toList())
        }
    }

    @Test
    fun parseTrimsCells() {
        assertEquals(
            listOf(listOf("Name", "SKU"), listOf("a", "b")),
            CsvEngine.parse(" Name , SKU \na, b "),
        )
    }

    @Test
    fun parseQuotedCommaAndDoubledQuotes() {
        val parsed = CsvEngine.parse("name,note\n\"Widget, large\",\"say \"\"hi\"\"\"")
        assertEquals(listOf("Widget, large", "say \"hi\""), parsed[1])
    }

    @Test
    fun parseQuotedNewlineStaysOneCell() {
        val parsed = CsvEngine.parse("name,sku\n\"line1\nline2\",X1")
        assertEquals(2, parsed.size)
        assertEquals("line1\nline2", parsed[1][0])
        assertEquals("X1", parsed[1][1])
    }

    @Test
    fun parseCrlf() {
        assertEquals(
            listOf(listOf("a", "b"), listOf("1", "2"), listOf("3", "4")),
            CsvEngine.parse("a,b\r\n1,2\r\n3,4"),
        )
    }

    @Test
    fun parseStripsBomFromHeader() {
        val parsed = CsvEngine.parse("\uFEFFName,SKU\nx,y")
        assertEquals(listOf("Name", "SKU"), parsed[0])
    }

    @Test
    fun parseDropsBlankDataRows() {
        val parsed = CsvEngine.parse("a,b\n\n1,2\n,\n3,4\n")
        assertEquals(
            listOf(listOf("a", "b"), listOf("1", "2"), listOf("3", "4")),
            parsed,
        )
    }

    @Test
    fun parseEmptyTextIsEmpty() {
        assertEquals(emptyList<List<String>>(), CsvEngine.parse(""))
    }

    @Test
    fun formatQuotesOnlyWhenNeeded() {
        assertEquals(
            "a,b\n\"x,y\",\"say \"\"hi\"\"\"",
            CsvEngine.format(listOf(listOf("a", "b"), listOf("x,y", "say \"hi\""))),
        )
    }

    @Test
    fun formatFormulaGuardsLeadingSpecials() {
        assertEquals(
            "'=SUM(A1),'+1,'-1,'@x",
            CsvEngine.format(listOf(listOf("=SUM(A1)", "+1", "-1", "@x"))),
        )
        // Guard applies before quoting.
        assertEquals("\"'=a,b\"", CsvEngine.format(listOf(listOf("=a,b"))))
        // Mid-string specials are not guarded.
        assertEquals("a=b", CsvEngine.format(listOf(listOf("a=b"))))
    }

    @Test
    fun formatRoundTripsThroughParse() {
        val rows = listOf(
            listOf("Name", "SKU", "Note"),
            listOf("Widget, large", "W-1", "say \"hi\""),
            listOf("Multi\nline", "W-2", "plain"),
        )
        assertEquals(rows, CsvEngine.parse(CsvEngine.format(rows)))
    }

    @Test
    fun exportFileNameUsesIsoDate() {
        assertEquals(
            "shoppi-items-2026-12-11.csv",
            CsvEngine.exportFileName("shoppi-items", LocalDate.of(2026, 12, 11)),
        )
        assertEquals(
            "shoppi-items-2026-01-05.csv",
            CsvEngine.exportFileName("shoppi-items", LocalDate.of(2026, 1, 5)),
        )
    }
}
