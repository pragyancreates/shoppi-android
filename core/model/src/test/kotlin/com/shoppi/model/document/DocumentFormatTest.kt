package com.shoppi.model.document

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DocumentFormatTest {
    @Test fun `safeFilePart normalizes fullwidth via NFKC`() {
        // Fullwidth MEA + fullwidth solidus + fullwidth 1.
        assertThat(safeFilePart("\uFF2D\uFF25\uFF21\uFF0F\uFF11", "fallback")).isEqualTo("MEA_1")
    }

    @Test fun `safeFilePart replaces separators and collapses runs`() {
        assertThat(safeFilePart("INV/2026/001", "fallback")).isEqualTo("INV_2026_001")
        assertThat(safeFilePart("INV//2026\\001", "fallback")).isEqualTo("INV_2026_001")
        assertThat(safeFilePart("a  --  b", "fallback")).isEqualTo("a_b")
    }

    @Test fun `safeFilePart trims leading and trailing underscores`() {
        assertThat(safeFilePart("/INV/2026/", "fallback")).isEqualTo("INV_2026")
        assertThat(safeFilePart("___INV___", "fallback")).isEqualTo("INV")
    }

    @Test fun `safeFilePart caps at 60 code points with no trailing underscore`() {
        assertThat(safeFilePart("A".repeat(70), "fallback")).isEqualTo("A".repeat(60))
        assertThat(safeFilePart("A".repeat(59) + "/2026/001", "fallback")).isEqualTo("A".repeat(59))
    }

    @Test fun `safeFilePart falls back when blank`() {
        assertThat(safeFilePart("", "fallback")).isEqualTo("fallback")
        assertThat(safeFilePart("///", "fallback")).isEqualTo("fallback")
        assertThat(safeFilePart("   ", "fallback")).isEqualTo("fallback")
    }

    @Test fun `packAddressRows leaves zero one and two lines unchanged`() {
        assertThat(packAddressRows(emptyList())).isEmpty()
        assertThat(packAddressRows(listOf("only"))).containsExactly("only")
        assertThat(packAddressRows(listOf("a", "b"))).containsExactly("a", "b")
    }

    @Test fun `packAddressRows packs four lines preserving the last`() {
        assertThat(packAddressRows(listOf("a", "b", "c", "781001")))
            .containsExactly("a, b, c", "781001")
    }

    @Test fun `packAddressRows packs three lines preserving the last`() {
        assertThat(packAddressRows(listOf("a", "b", "781001")))
            .containsExactly("a, b", "781001")
    }

    @Test fun `formatAddressLines drops a city already inside the address`() {
        // Containment dedup (web party-address.ts pushLines :56-57):
        // "Guwahati" is a contiguous token sequence of the address line.
        assertThat(formatAddressLines("12 MG Road, Guwahati", "Guwahati", "Assam"))
            .containsExactly("12 MG Road, Guwahati", "Assam")
        // Case-insensitive (web normalize lowercases before tokenizing).
        assertThat(formatAddressLines("12 MG Road, Guwahati", "GUWAHATI", null))
            .containsExactly("12 MG Road, Guwahati")
        // Word-token boundary (web tokens comment :28): "Guwahati2" does
        // not contain the token "Guwahati", so the city line survives.
        assertThat(formatAddressLines("Guwahati2", "Guwahati", null))
            .containsExactly("Guwahati2", "Guwahati")
    }

    @Test fun `formatAddressLines fuller line replaces contained shorter lines`() {
        assertThat(formatAddressLines("Guwahati", "12 MG Road, Guwahati", null))
            .containsExactly("12 MG Road, Guwahati")
        // Removal keeps order stable: the fuller line lands at the end,
        // the untouched middle line keeps its place (pushLines :59-64).
        assertThat(formatAddressLines("Guwahati\nPark Street", "12 MG Road, Guwahati", null))
            .containsExactly("Park Street", "12 MG Road, Guwahati")
    }

    @Test fun `formatAddressLines strips ADDRESS tags`() {
        assertThat(formatAddressLines("<ADDRESS>12 MG Road</ADDRESS>", null, null))
            .containsExactly("12 MG Road")
        // Case-insensitive with attributes (web ADDRESS_TAG /<\/?ADDRESS[^>]*>/gi).
        assertThat(formatAddressLines("<address line=\"1\">Park Street</address>", null, null))
            .containsExactly("Park Street")
    }

    @Test fun `formatAddressLines strips None tokens`() {
        // Trailing ", None" -> token replaced, then dangling edge
        // punctuation stripped (cleanLine :18-20 order).
        assertThat(formatAddressLines("12 MG Road, None", null, null))
            .containsExactly("12 MG Road")
        assertThat(formatAddressLines("Park Street, none", null, null))
            .containsExactly("Park Street")
        assertThat(formatAddressLines("None", null, null)).isEmpty()
    }

    @Test fun `formatAddressLines strips edge punctuation`() {
        assertThat(formatAddressLines("...12 MG Road... ,;", null, null))
            .containsExactly("12 MG Road")
        assertThat(formatAddressLines("- Park Street -", null, null))
            .containsExactly("Park Street")
    }

    @Test fun `formatAddressLines empty and null inputs yield no lines`() {
        assertThat(formatAddressLines(null, null, null)).isEmpty()
        assertThat(formatAddressLines("", "", "")).isEmpty()
        assertThat(formatAddressLines("   ", null, " \n ")).isEmpty()
    }

    @Test fun `formatAddressLines splits multi-line address`() {
        assertThat(formatAddressLines("12 MG Road\nNear Park\r\nGuwahati", null, null))
            .containsExactly("12 MG Road", "Near Park", "Guwahati")
    }
}
