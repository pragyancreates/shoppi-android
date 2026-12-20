package com.shoppi.app.shell

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.parseSuppliersDeepLinkRequest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Supplier deep-link parser pins (M10 Task 10, spec B6): mirrors
 * the catalog parser contract (CatalogShellWiringTest) on the JVM
 * via Robolectric. shoppi://suppliers?supplier=<id> is the only
 * actionable shape; everything else parses to null so the shell
 * simply lands on the Suppliers directory (or stays put).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SuppliersDeepLinkParserTest {

    @Test
    fun nullUriParsesToNull() {
        assertThat(parseSuppliersDeepLinkRequest(null)).isNull()
    }

    @Test
    fun wrongHostParsesToNull() {
        assertThat(parseSuppliersDeepLinkRequest(Uri.parse("shoppi://dashboard"))).isNull()
        assertThat(
            parseSuppliersDeepLinkRequest(Uri.parse("shoppi://stock-catalog?item=item-1")),
        ).isNull()
        // The settings deep link is unaffected by the suppliers link.
        assertThat(
            parseSuppliersDeepLinkRequest(Uri.parse("shoppi://settings?tab=users")),
        ).isNull()
    }

    @Test
    fun missingSupplierParamParsesToNull() {
        assertThat(parseSuppliersDeepLinkRequest(Uri.parse("shoppi://suppliers"))).isNull()
        assertThat(
            parseSuppliersDeepLinkRequest(Uri.parse("shoppi://suppliers?other=sup-1")),
        ).isNull()
    }

    @Test
    fun blankSupplierParamParsesToNull() {
        assertThat(
            parseSuppliersDeepLinkRequest(Uri.parse("shoppi://suppliers?supplier=")),
        ).isNull()
        assertThat(
            parseSuppliersDeepLinkRequest(Uri.parse("shoppi://suppliers?supplier=%20")),
        ).isNull()
    }

    @Test
    fun validLinkParsesRequest() {
        assertThat(
            parseSuppliersDeepLinkRequest(Uri.parse("shoppi://suppliers?supplier=sup-1")),
        ).isEqualTo(SuppliersOpenRequest(supplierId = "sup-1"))
    }
}
