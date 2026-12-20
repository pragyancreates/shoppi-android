package com.shoppi.model.numbering

import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import org.junit.Test

class DocumentNumberTest {
    @Test fun `resolves invoice prefix`() {
        assertThat(resolveInvoicePrefix("MEA")).isEqualTo("MEA")
        assertThat(resolveInvoicePrefix(" mea ")).isEqualTo("MEA")
        assertThat(resolveInvoicePrefix("")).isEqualTo("INV")
        assertThat(resolveInvoicePrefix(null)).isEqualTo("INV")
        assertThat(resolveInvoicePrefix("m-e/a!")).isEqualTo("MEA")
        assertThat(resolveInvoicePrefix("abcdefghijkl")).isEqualTo("ABCDEFGH")
    }

    @Test fun `validates invoice numbers`() {
        assertThat(isValidInvoiceNo("MEA/2026/001")).isTrue()
        assertThat(isValidInvoiceNo("MEA_2026-001")).isTrue()
        assertThat(isValidInvoiceNo("A".repeat(64))).isTrue()
        assertThat(isValidInvoiceNo("<001>")).isFalse()
        assertThat(isValidInvoiceNo("")).isFalse()
        assertThat(isValidInvoiceNo("A".repeat(65))).isFalse()
    }

    @Test fun `sanitizes invoice number input`() {
        assertThat(sanitizeInvoiceNoInput("<MEA/2026/001>")).isEqualTo("MEA/2026/001")
        assertThat(sanitizeInvoiceNoInput("A".repeat(80))).isEqualTo("A".repeat(64))
    }

    @Test fun `formats document numbers`() {
        val date = LocalDate.of(2026, 12, 9)
        assertThat(formatInvoiceNumber("MEA", date, 1)).isEqualTo("MEA/20261209/001")
        assertThat(formatInvoiceNumber("MEA", date, 1234)).isEqualTo("MEA/20261209/1234")
        assertThat(formatReceiptNumber(date, 7)).isEqualTo("RCPT/20261209/007")
        assertThat(formatPurchaseOrderNumber(1)).isEqualTo("PO/1")
    }
}
