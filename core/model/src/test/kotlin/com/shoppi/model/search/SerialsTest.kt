package com.shoppi.model.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SerialsTest {

    @Test fun `normalizeSerial trims and collapses whitespace`() {
        assertThat(normalizeSerial("  AB  12 ")).isEqualTo("AB 12")
        assertThat(normalizeSerial("Ab\t12")).isEqualTo("Ab 12")
        assertThat(normalizeSerial("")).isEqualTo("")
        assertThat(normalizeSerial("   ")).isEqualTo("")
    }

    @Test fun `normalizeSerials trims collapses and drops blanks`() {
        assertThat(normalizeSerials(listOf("  AB  12 ", "", "   ", "CD-3")))
            .containsExactly("AB 12", "CD-3")
            .inOrder()
    }

    @Test fun `normalizeSerials dedupes case-insensitively first wins`() {
        assertThat(normalizeSerials(listOf("ab-1", "AB-1", "ab-2")))
            .containsExactly("ab-1", "ab-2")
            .inOrder()
    }

    @Test fun `normalizeSerials preserves order`() {
        assertThat(normalizeSerials(listOf("b-2", " a-1 ", "B-2")))
            .containsExactly("b-2", "a-1")
            .inOrder()
    }

    @Test fun `normalizeSerials collapses unicode whitespace`() {
        assertThat(normalizeSerials(listOf("AB\u00A0\u300012", "\u00A0")))
            .containsExactly("AB 12")
            .inOrder()
    }

    @Test fun `serialKey uppercases the normalized value`() {
        assertThat(serialKey("  a  b ")).isEqualTo("A B")
    }

    @Test fun `scan serial constants match web`() {
        assertThat(MAX_SCAN_SERIALS).isEqualTo(50)
        assertThat(MAX_SERIAL_LENGTH).isEqualTo(120)
    }

    @Test fun `mergeSerials adds normalized values in order`() {
        val result = mergeSerials(emptyList(), listOf(" b-2 ", "A-1"))
        assertThat(result.serials).containsExactly("b-2", "A-1").inOrder()
        assertThat(result.added).containsExactly("b-2", "A-1").inOrder()
        assertThat(result.duplicates).isEmpty()
        assertThat(result.overflow).isEmpty()
    }

    @Test fun `mergeSerials first casing wins on case-insensitive duplicate`() {
        val result = mergeSerials(emptyList(), listOf("Ab1", "aB1"))
        assertThat(result.serials).containsExactly("Ab1").inOrder()
        assertThat(result.added).containsExactly("Ab1").inOrder()
        assertThat(result.duplicates).containsExactly("aB1").inOrder()
    }

    @Test fun `mergeSerials dedupes against existing keeping existing casing`() {
        val result = mergeSerials(listOf("ABC"), listOf("abc", "DEF"), max = 2)
        assertThat(result.serials).containsExactly("ABC", "DEF").inOrder()
        assertThat(result.duplicates).containsExactly("abc").inOrder()
    }

    @Test fun `mergeSerials skips blanks`() {
        val result = mergeSerials(emptyList(), listOf("  ", "A", ""))
        assertThat(result.serials).containsExactly("A").inOrder()
        assertThat(result.added).containsExactly("A").inOrder()
        assertThat(result.duplicates).isEmpty()
        assertThat(result.overflow).isEmpty()
    }

    @Test fun `mergeSerials reports cap overflow raw and does not add it`() {
        val result = mergeSerials(listOf("A"), listOf("B", "  C  "), max = 2)
        assertThat(result.serials).containsExactly("A", "B").inOrder()
        assertThat(result.added).containsExactly("B").inOrder()
        assertThat(result.overflow).containsExactly("  C  ").inOrder()
    }

    @Test fun `mergeSerials counts a duplicate at cap as duplicate not overflow`() {
        val result = mergeSerials(listOf("A"), listOf("a"), max = 1)
        assertThat(result.duplicates).containsExactly("a").inOrder()
        assertThat(result.overflow).isEmpty()
    }

    @Test fun `mergeSerials does not mutate existing`() {
        val existing = mutableListOf("A")
        val result = mergeSerials(existing, listOf("B"))
        assertThat(existing).containsExactly("A").inOrder()
        assertThat(result.serials).containsExactly("A", "B").inOrder()
    }

    @Test fun `mergeSerials default cap is MAX_SCAN_SERIALS`() {
        val incoming = (1..(MAX_SCAN_SERIALS + 1)).map { "S$it" }
        val result = mergeSerials(emptyList(), incoming)
        assertThat(result.serials).hasSize(MAX_SCAN_SERIALS)
        assertThat(result.overflow).containsExactly("S${MAX_SCAN_SERIALS + 1}").inOrder()
    }

    @Test fun `decideSerialCapture allows a single add`() {
        val decision = decideSerialCapture(emptyList(), listOf(listOf(" A1 ")), quantity = 2)
        assertThat(decision.allowed).isTrue()
        assertThat(decision.reason).isEqualTo(SerialCaptureBlockReason.OK)
        assertThat(decision.serials).containsExactly("A1").inOrder()
        assertThat(decision.added).containsExactly("A1").inOrder()
    }

    @Test fun `decideSerialCapture duplicate-only group is allowed with serials unchanged`() {
        val decision = decideSerialCapture(listOf("A"), listOf(listOf("a")), quantity = 3)
        assertThat(decision.allowed).isTrue()
        assertThat(decision.reason).isEqualTo(SerialCaptureBlockReason.OK)
        assertThat(decision.serials).containsExactly("A").inOrder()
        assertThat(decision.added).isEmpty()
        assertThat(decision.duplicates).containsExactly("a").inOrder()
    }

    @Test fun `decideSerialCapture overflow blocks with OVERFLOW`() {
        val decision = decideSerialCapture(emptyList(), listOf(listOf("A", "B"), listOf("C")), quantity = 2)
        assertThat(decision.allowed).isFalse()
        assertThat(decision.reason).isEqualTo(SerialCaptureBlockReason.OVERFLOW)
        assertThat(decision.serials).containsExactly("A", "B").inOrder()
        assertThat(decision.overflow).containsExactly("C").inOrder()
    }

    @Test fun `decideSerialCapture folds groups accumulating added and duplicates`() {
        val decision = decideSerialCapture(emptyList(), listOf(listOf("OLD-1"), listOf("OLD-1", "NEW-1")), quantity = 2)
        assertThat(decision.allowed).isTrue()
        assertThat(decision.serials).containsExactly("OLD-1", "NEW-1").inOrder()
        assertThat(decision.added).containsExactly("OLD-1", "NEW-1").inOrder()
        assertThat(decision.duplicates).containsExactly("OLD-1").inOrder()
    }

    @Test fun `decideSerialCapture quantity below one is INVALID_QUANTITY`() {
        val zero = decideSerialCapture(emptyList(), listOf(listOf("A")), quantity = 0)
        assertThat(zero.allowed).isFalse()
        assertThat(zero.reason).isEqualTo(SerialCaptureBlockReason.INVALID_QUANTITY)
        assertThat(zero.serials).isEmpty()
        assertThat(zero.added).isEmpty()

        val negative = decideSerialCapture(listOf("A"), listOf(listOf("B")), quantity = -1)
        assertThat(negative.allowed).isFalse()
        assertThat(negative.reason).isEqualTo(SerialCaptureBlockReason.INVALID_QUANTITY)
        assertThat(negative.serials).containsExactly("A").inOrder()
    }

    @Test fun `decideSerialCapture existing larger than quantity is QUANTITY_TOO_LOW with tail overflow`() {
        val decision = decideSerialCapture(listOf("A", "B", "C"), listOf(listOf("D")), quantity = 2)
        assertThat(decision.allowed).isFalse()
        assertThat(decision.reason).isEqualTo(SerialCaptureBlockReason.QUANTITY_TOO_LOW)
        assertThat(decision.serials).containsExactly("A", "B", "C").inOrder()
        assertThat(decision.overflow).containsExactly("C").inOrder()
        assertThat(decision.added).isEmpty()
    }

    @Test fun `decideSerialCapture cap exactly reached is allowed`() {
        val decision = decideSerialCapture(listOf("A"), listOf(listOf("B")), quantity = 2)
        assertThat(decision.allowed).isTrue()
        assertThat(decision.reason).isEqualTo(SerialCaptureBlockReason.OK)
        assertThat(decision.serials).containsExactly("A", "B").inOrder()
        assertThat(decision.overflow).isEmpty()
    }
}
