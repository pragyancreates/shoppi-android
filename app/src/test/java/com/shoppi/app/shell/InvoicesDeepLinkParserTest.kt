package com.shoppi.app.shell

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.parseInvoicesDeepLinkRequest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Invoice deep-link parser pins (M11 Task 10, spec section 12):
 * mirrors the suppliers parser contract (SuppliersDeepLinkParserTest)
 * on the JVM via Robolectric. shoppi://invoices?invoice=<id> seeds
 * the detail open request and shoppi://create-invoice seeds the
 * new-editor variant; everything else parses to null so the shell
 * simply lands on the invoice list (or stays put). A bare
 * shoppi://invoices link carries no seed - list start destination.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InvoicesDeepLinkParserTest {

    @Test
    fun nullUriParsesToNull() {
        assertThat(parseInvoicesDeepLinkRequest(null)).isNull()
    }

    @Test
    fun wrongHostParsesToNull() {
        assertThat(parseInvoicesDeepLinkRequest(Uri.parse("shoppi://dashboard"))).isNull()
        assertThat(
            parseInvoicesDeepLinkRequest(Uri.parse("shoppi://stock-catalog?item=item-1")),
        ).isNull()
        assertThat(
            parseInvoicesDeepLinkRequest(Uri.parse("shoppi://suppliers?supplier=sup-1")),
        ).isNull()
        assertThat(
            parseInvoicesDeepLinkRequest(Uri.parse("shoppi://settings?tab=users")),
        ).isNull()
    }

    @Test
    fun missingInvoiceParamParsesToNull() {
        assertThat(parseInvoicesDeepLinkRequest(Uri.parse("shoppi://invoices"))).isNull()
        assertThat(
            parseInvoicesDeepLinkRequest(Uri.parse("shoppi://invoices?other=inv-1")),
        ).isNull()
    }

    @Test
    fun blankInvoiceParamParsesToNull() {
        assertThat(
            parseInvoicesDeepLinkRequest(Uri.parse("shoppi://invoices?invoice=")),
        ).isNull()
        assertThat(
            parseInvoicesDeepLinkRequest(Uri.parse("shoppi://invoices?invoice=%20")),
        ).isNull()
    }

    @Test
    fun validInvoiceLinkParsesDetailRequest() {
        assertThat(
            parseInvoicesDeepLinkRequest(Uri.parse("shoppi://invoices?invoice=inv-1")),
        ).isEqualTo(InvoiceOpenRequest(invoiceId = "inv-1"))
    }

    @Test
    fun createInvoiceLinkParsesNewEditorRequest() {
        // shoppi://create-invoice must land on the EDITOR (new), not
        // the list: the parser seeds the new-editor variant and the
        // nav host navigates straight to editor/resume=false. Draft
        // resume stays reachable from the list draft banner.
        assertThat(
            parseInvoicesDeepLinkRequest(Uri.parse("shoppi://create-invoice")),
        ).isEqualTo(InvoiceOpenRequest(openNewEditor = true))
    }
}
