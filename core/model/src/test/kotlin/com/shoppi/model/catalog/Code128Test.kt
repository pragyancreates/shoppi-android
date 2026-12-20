package com.shoppi.model.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Code128B vectors pinned against the web encoder
 * (src/components/catalog/BarcodeDisplay.tsx:9-62 and the duplicate in
 * PrintBarcodeLabel.tsx:6-48, web read-only). Expected run-lengths below
 * were produced by executing the web algorithm over
 * CODE128B_PATTERNS; checksum codes: ABC123=67, STK-X7K2=67,
 * STK-XXXX=42, 0123456789=78, abc123xy=42, A=34.
 *
 * Fix round 1 (controller ruling): the web START_B_PATTERN
 * [2,1,1,4,1,2] (BarcodeDisplay.tsx:39, PrintBarcodeLabel.tsx:31) is
 * the standard Start A width set (symbol 103), while the web checksum
 * seeds 104 — spec decoders reject every web-printed label. Vectors
 * below therefore use the spec-correct Start B [2,1,1,2,1,4] (only
 * the first six runs differ from web; checksum codes are unchanged
 * because the seed stays 104). The spec-decode tests at the bottom
 * pin this: start symbol decodes to 104 and the checksum symbol
 * recomputes mod 103.
 *
 * Android divergence (recorded, audit 04 \u00a79.3): chars outside printable
 * ASCII 0x20..0x7E are REJECTED here, never silently skipped as the web
 * encoder does (BarcodeDisplay.tsx:47). Save-time validation is Task 4
 * (ItemRepository printable-ASCII); the encoder asserts the same range.
 */
class Code128Test {

    /** Boolean modules -> run lengths (first run is the leading quiet zone). */
    private fun runsOf(modules: List<Boolean>): List<Int> {
        val runs = mutableListOf<Int>()
        for (module in modules) {
            // Run 1 (the quiet zone) is spaces; runs alternate space/bar.
            val currentIsBar = runs.size % 2 == 0 && runs.isNotEmpty()
            if (runs.isEmpty() || currentIsBar != module) {
                runs.add(1)
            } else {
                runs[runs.lastIndex] += 1
            }
        }
        return runs
    }

    private fun assertVector(value: String, webBars: List<Int>) {
        val modules = Code128B.encode(value)
        // Leading + trailing 10-module quiet zones around the web bars.
        assertEquals(listOf(10) + webBars + listOf(10), runsOf(modules))
        assertEquals(20 + webBars.sum(), modules.size)
        assertFalse(modules.first())
        assertFalse(modules.last())
    }

    @Test
    fun encodesAbc123MatchingWeb() {
        assertVector(
            "ABC123",
            listOf(
                2, 1, 1, 2, 1, 4, 1, 1, 1, 3, 2, 3, 1, 3, 1, 1, 2, 3, 1, 3, 1, 3, 2, 1,
                1, 2, 3, 2, 2, 1, 2, 2, 3, 2, 1, 1, 2, 2, 1, 1, 3, 2, 1, 4, 1, 1, 2, 2,
                2, 3, 3, 1, 1, 1, 2,
            ),
        )
    }

    @Test
    fun encodesSkuMatchingWeb() {
        assertVector(
            "STK-X7K2",
            listOf(
                2, 1, 1, 2, 1, 4, 2, 1, 3, 1, 1, 3, 2, 1, 3, 3, 1, 1, 1, 1, 2, 3, 3, 1,
                1, 2, 2, 1, 3, 2, 3, 3, 1, 1, 2, 1, 3, 1, 2, 1, 3, 1, 1, 1, 2, 3, 3, 1,
                2, 2, 3, 2, 1, 1, 1, 4, 1, 1, 2, 2, 2, 3, 3, 1, 1, 1, 2,
            ),
        )
    }

    @Test
    fun encodesDigitsOnlyMatchingWeb() {
        assertVector(
            "0123456789",
            listOf(
                2, 1, 1, 2, 1, 4, 1, 2, 3, 1, 2, 2, 1, 2, 3, 2, 2, 1, 2, 2, 3, 2, 1, 1,
                2, 2, 1, 1, 3, 2, 2, 2, 1, 2, 3, 1, 2, 1, 3, 2, 1, 2, 2, 2, 3, 1, 1, 2,
                3, 1, 2, 1, 3, 1, 3, 1, 1, 2, 2, 2, 3, 2, 1, 1, 2, 2, 2, 4, 1, 1, 1, 2,
                2, 3, 3, 1, 1, 1, 2,
            ),
        )
    }

    @Test
    fun encodesLowercaseMatchingWeb() {
        assertVector(
            "abc123xy",
            listOf(
                2, 1, 1, 2, 1, 4, 1, 2, 1, 1, 2, 4, 1, 2, 1, 4, 2, 1, 1, 4, 1, 1, 2, 2,
                1, 2, 3, 2, 2, 1, 2, 2, 3, 2, 1, 1, 2, 2, 1, 1, 3, 2, 4, 2, 1, 2, 1, 1,
                2, 1, 2, 1, 4, 1, 1, 1, 2, 1, 3, 3, 2, 3, 3, 1, 1, 1, 2,
            ),
        )
    }

    @Test
    fun encodesSingleCharWithStartChecksumStop() {
        // Start B [2,1,1,2,1,4], 'A' pattern, checksum 34 pattern, stop.
        assertVector(
            "A",
            listOf(
                2, 1, 1, 2, 1, 4, 1, 1, 1, 3, 2, 3, 1, 3, 1, 1, 2, 3, 2, 3, 3, 1, 1, 1, 2,
            ),
        )
    }

    @Test
    fun isPrintableBarcodeMatchesTask4Range() {
        assertTrue(Code128B.isPrintableBarcode("ABC123"))
        assertTrue(Code128B.isPrintableBarcode("STK-X7K2"))
        assertTrue(Code128B.isPrintableBarcode("~"))
        assertTrue(Code128B.isPrintableBarcode(" "))
        assertFalse(Code128B.isPrintableBarcode(""))
        assertFalse(Code128B.isPrintableBarcode("ABC\u00e9"))
        assertFalse(Code128B.isPrintableBarcode("A\tB"))
        assertFalse(Code128B.isPrintableBarcode("A\nB"))
        assertFalse(Code128B.isPrintableBarcode("\u007f"))
    }

    @Test
    fun encodeRejectsNonPrintableInsteadOfSkipping() {
        assertThrows(IllegalArgumentException::class.java) { Code128B.encode("") }
        assertThrows(IllegalArgumentException::class.java) { Code128B.encode("ABC\u00e9DEF") }
        assertThrows(IllegalArgumentException::class.java) { Code128B.encode("A\tB") }
        assertThrows(IllegalArgumentException::class.java) { Code128B.encode("\u007f") }
        assertThrows(IllegalArgumentException::class.java) { Code128B.encode("\u20ac") }
    }

    // --- Spec-decode regression (fix round 1) ---

    // Spec symbol table (values 0..106; 103/104/105 = Start A/B/C), as
    // run-width strings. Independent of the production table shape.
    private val specTable: List<String> = (
        "212222 222122 222221 121223 121322 131222 122213 122312 132212 221213 " +
        "221312 231212 112232 122132 122231 113222 123122 123221 223211 221132 " +
        "221231 213212 223112 312131 311222 321122 321221 312212 322112 322211 " +
        "212123 212321 232121 111323 131123 131321 112313 132113 132311 211313 " +
        "231113 231311 112133 112331 132131 113123 113321 133121 313121 211331 " +
        "231131 213113 213311 213131 311123 311321 331121 312113 312311 332111 " +
        "314111 221411 431111 111224 111422 121124 121421 141122 141221 112214 " +
        "112412 122114 122411 142112 142211 241211 221114 413111 241112 134111 " +
        "111242 121142 121241 114212 124112 124211 411212 421112 421211 212141 " +
        "214121 412121 111143 111341 131141 114113 114311 411113 411311 113141 " +
        "114131 311141 411131 211412 211214 211232 2331112"
        ).split(" ")

    /** Groups a bar-first module list into run lengths. */
    private fun barFirstRuns(body: List<Boolean>): List<Int> {
        val runs = mutableListOf<Int>()
        for (module in body) {
            if (runs.isEmpty() || ((runs.size % 2 == 1) != module)) runs.add(1)
            else runs[runs.lastIndex] += 1
        }
        return runs
    }

    /** Spec decoder: modules (incl. quiet zones) -> symbol values, stop last. */
    private fun decodeSpec(modules: List<Boolean>): List<Int> {
        val body = modules.drop(10).dropLast(10)
        val runs = barFirstRuns(body)
        val symbols = mutableListOf<Int>()
        var index = 0
        while (index < runs.size) {
            val remaining = runs.size - index
            if (remaining == 7) {
                val pattern = runs.subList(index, runs.size).joinToString("")
                val value = specTable.indexOf(pattern)
                assertTrue("unknown stop pattern " + pattern, value >= 0)
                symbols.add(value)
                index = runs.size
            } else {
                val pattern = runs.subList(index, index + 6).joinToString("")
                val value = specTable.indexOf(pattern)
                assertTrue("unknown symbol pattern " + pattern, value >= 0)
                symbols.add(value)
                index += 6
            }
        }
        return symbols
    }

    @Test
    fun specDecodeYieldsStartB104NotStartA103() {
        for (value in listOf("ABC123", "STK-X7K2", "0123456789", "abc123xy", "A")) {
            val symbols = decodeSpec(Code128B.encode(value))
            assertEquals("start symbol for " + value, 104, symbols.first())
            assertEquals("stop symbol for " + value, 106, symbols.last())
        }
    }

    @Test
    fun specDecodeChecksumRecomputesAndLowercaseRoundTrips() {
        val fixtures = listOf("ABC123", "STK-X7K2", "0123456789", "abc123xy", "Hello-World_42", "A")
        for (value in fixtures) {
            val symbols = decodeSpec(Code128B.encode(value))
            val data = symbols.drop(1).dropLast(2)
            // Subset B round-trip: data symbol + 32 is the character.
            assertEquals(value, data.map { (it + 32).toChar() }.joinToString(""))
            val expectedChecksum =
                (104 + data.mapIndexed { i, code -> code * (i + 1) }.sum()) % 103
            assertEquals(
                "checksum symbol for " + value,
                expectedChecksum,
                symbols[symbols.size - 2],
            )
        }
    }
}
