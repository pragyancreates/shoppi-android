package com.shoppi.model.numbering

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * M22 Task 3: sequence parsers used to seed `number_sequences` at cutover.
 *
 * Rule (spec §6.6 rule 4): the trailing numeric segment after the last '/'
 * is the sequence; absent / non-numeric / overflowing segments are ignored
 * (null) so manual numbers never seed a sequence. Synthetic values only.
 */
class DocumentNumberParseTest {
    @Test fun `parses invoice trailing sequence`() {
        assertThat(parseInvoiceSequence("INV/20261216/007")).isEqualTo(7)
        assertThat(parseInvoiceSequence("MEA/20261216/1234")).isEqualTo(1234)
        assertThat(parseInvoiceSequence("INV/20261216/1")).isEqualTo(1)
    }

    @Test fun `parses receipt trailing sequence`() {
        assertThat(parseReceiptSequence("RCPT/20261216/042")).isEqualTo(42)
        assertThat(parseReceiptSequence("RCPT/20261216/000")).isEqualTo(0)
    }

    @Test fun `manual and garbage numbers do not seed`() {
        assertThat(parseInvoiceSequence("INV-2026-002")).isNull()
        // I2: a slash is mandatory — a bare number is not an import format.
        assertThat(parseInvoiceSequence("12345")).isNull()
        assertThat(parseReceiptSequence("12345")).isNull()
        assertThat(parseInvoiceSequence("garbage")).isNull()
        assertThat(parseReceiptSequence("RCPT/20261216/")).isNull()
        assertThat(parseReceiptSequence("INV/20261216/007")).isEqualTo(7)
        assertThat(parseInvoiceSequence("INV/20261216/007-extra")).isNull()
        assertThat(parseInvoiceSequence("999999999999999999999999")).isNull()
        assertThat(parseInvoiceSequence("")).isNull()
    }
}
