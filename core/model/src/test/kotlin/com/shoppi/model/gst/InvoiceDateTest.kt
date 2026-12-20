package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class InvoiceDateTest {
    @Test fun `accepts the website formats`() {
        assertThat(InvoiceDate.parse("9-Dec-26")).isEqualTo(InvoiceDateResult.Ok("2026-12-09", "20261209"))
        assertThat(InvoiceDate.parse("09/12/2026")).isEqualTo(InvoiceDateResult.Ok("2026-12-09", "20261209"))
        assertThat(InvoiceDate.parse("2026-12-09")).isEqualTo(InvoiceDateResult.Ok("2026-12-09", "20261209"))
        assertThat(InvoiceDate.parse("29/02/2028")).isEqualTo(InvoiceDateResult.Ok("2028-02-29", "20280229"))
        assertThat(InvoiceDate.parse("20261031")).isEqualTo(InvoiceDateResult.Ok("2026-10-31", "20261031"))
        assertThat(InvoiceDate.parse("31 10 2026")).isEqualTo(InvoiceDateResult.Ok("2026-10-31", "20261031"))
        assertThat(InvoiceDate.parse("31/10/26")).isEqualTo(InvoiceDateResult.Ok("2026-10-31", "20261031"))
        assertThat(InvoiceDate.parse("31/Oct/2026")).isEqualTo(InvoiceDateResult.Ok("2026-10-31", "20261031"))
        assertThat(InvoiceDate.parse("31 Oct 2026")).isEqualTo(InvoiceDateResult.Ok("2026-10-31", "20261031"))
    }

    @Test fun `rejects impossible and unparseable dates`() {
        assertThat(InvoiceDate.parse("31/02/2026")).isEqualTo(InvoiceDateResult.Fail(InvoiceDateError.IMPOSSIBLE))
        assertThat(InvoiceDate.parse("29/02/2027")).isEqualTo(InvoiceDateResult.Fail(InvoiceDateError.IMPOSSIBLE))
        assertThat(InvoiceDate.parse("20260231")).isEqualTo(InvoiceDateResult.Fail(InvoiceDateError.IMPOSSIBLE))
        assertThat(InvoiceDate.parse("")).isEqualTo(InvoiceDateResult.Fail(InvoiceDateError.EMPTY))
        assertThat(InvoiceDate.parse("abc")).isEqualTo(InvoiceDateResult.Fail(InvoiceDateError.UNPARSEABLE))
        assertThat(InvoiceDate.parse("31 October 2026")).isEqualTo(InvoiceDateResult.Fail(InvoiceDateError.UNPARSEABLE))
        assertThat(InvoiceDate.parse("09-Foo-2026")).isEqualTo(InvoiceDateResult.Fail(InvoiceDateError.UNPARSEABLE))
    }
}
