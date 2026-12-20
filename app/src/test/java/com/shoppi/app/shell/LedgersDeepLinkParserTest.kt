package com.shoppi.app.shell

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.parseLedgersDeepLinkRequest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Ledger deep-link parser pins (M14 Task 9, spec Dv13): mirrors the
 * invoices parser contract (InvoicesDeepLinkParserTest) on the JVM
 * via Robolectric. shoppi://ledgers?customer=<id> seeds the detail
 * open request (openStatement=false); everything else parses to
 * null so the shell simply lands on the ledger list. A bare
 * shoppi://ledgers link carries no seed - list start destination.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LedgersDeepLinkParserTest {

    @Test
    fun nullUriParsesToNull() {
        assertThat(parseLedgersDeepLinkRequest(null)).isNull()
    }

    @Test
    fun wrongHostParsesToNull() {
        assertThat(parseLedgersDeepLinkRequest(Uri.parse("shoppi://dashboard"))).isNull()
        assertThat(
            parseLedgersDeepLinkRequest(Uri.parse("shoppi://invoices?invoice=inv-1")),
        ).isNull()
        assertThat(
            parseLedgersDeepLinkRequest(Uri.parse("shoppi://customers")),
        ).isNull()
    }

    @Test
    fun missingCustomerParamParsesToNull() {
        assertThat(parseLedgersDeepLinkRequest(Uri.parse("shoppi://ledgers"))).isNull()
        assertThat(
            parseLedgersDeepLinkRequest(Uri.parse("shoppi://ledgers?other=cust-1")),
        ).isNull()
    }

    @Test
    fun blankCustomerParamParsesToNull() {
        assertThat(
            parseLedgersDeepLinkRequest(Uri.parse("shoppi://ledgers?customer=")),
        ).isNull()
        assertThat(
            parseLedgersDeepLinkRequest(Uri.parse("shoppi://ledgers?customer=%20")),
        ).isNull()
    }

    @Test
    fun validLedgersLinkParsesDetailRequest() {
        assertThat(
            parseLedgersDeepLinkRequest(Uri.parse("shoppi://ledgers?customer=cust-1")),
        ).isEqualTo(
            LedgersOpenRequest(partyId = "cust-1", openStatement = false, nonce = 0L),
        )
    }
}
