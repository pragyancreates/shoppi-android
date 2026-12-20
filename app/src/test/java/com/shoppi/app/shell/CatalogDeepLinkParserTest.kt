package com.shoppi.app.shell

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.parseCatalogDeepLinkRequest
import com.shoppi.model.catalog.StockStatusFilter
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Catalog deep-link parser pins on the JVM via Robolectric
 * (pattern: SuppliersDeepLinkParserTest): the pre-existing
 * instrumented pins live in CatalogShellWiringTest. M18 adds the
 * status seed param (spec 5.2): shoppi://stock-catalog?status=
 * in-stock|low-stock|out-of-stock maps to the matching
 * StockStatusFilter; unknown/absent/blank map to null. A status
 * on its own is actionable (plain browse seeded with that
 * filter); combined with item=/newItem= it still parses and the
 * pinned consumption precedence (scanCode > focusSearch >
 * newItem/itemId > status seed) is applied by the catalog host.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogDeepLinkParserTest {

    @Test
    fun inStockStatusParamParsesSeededRequest() {
        assertThat(
            parseCatalogDeepLinkRequest(Uri.parse("shoppi://stock-catalog?status=in-stock")),
        ).isEqualTo(CatalogOpenRequest(stockStatus = StockStatusFilter.IN_STOCK, nonce = 1L))
    }

    @Test
    fun lowStockStatusParamParsesSeededRequest() {
        assertThat(
            parseCatalogDeepLinkRequest(Uri.parse("shoppi://stock-catalog?status=low-stock")),
        ).isEqualTo(CatalogOpenRequest(stockStatus = StockStatusFilter.LOW, nonce = 1L))
    }

    @Test
    fun outOfStockStatusParamParsesSeededRequest() {
        assertThat(
            parseCatalogDeepLinkRequest(Uri.parse("shoppi://stock-catalog?status=out-of-stock")),
        ).isEqualTo(CatalogOpenRequest(stockStatus = StockStatusFilter.OUT, nonce = 1L))
    }

    @Test
    fun unknownStatusParamAloneParsesToNull() {
        assertThat(
            parseCatalogDeepLinkRequest(Uri.parse("shoppi://stock-catalog?status=bogus")),
        ).isNull()
        assertThat(
            parseCatalogDeepLinkRequest(Uri.parse("shoppi://stock-catalog?status=")),
        ).isNull()
    }

    @Test
    fun unknownStatusWithItemParsesItemWithoutStatus() {
        val request = parseCatalogDeepLinkRequest(
            Uri.parse("shoppi://stock-catalog?status=bogus&item=item-1"),
        )
        assertThat(request?.itemId).isEqualTo("item-1")
        assertThat(request?.stockStatus).isNull()
    }

    @Test
    fun statusParamCombinesWithItemParam() {
        val request = parseCatalogDeepLinkRequest(
            Uri.parse("shoppi://stock-catalog?status=low-stock&item=item-1"),
        )
        assertThat(request?.itemId).isEqualTo("item-1")
        assertThat(request?.stockStatus).isEqualTo(StockStatusFilter.LOW)
        assertThat(request?.nonce).isEqualTo(1L)
    }

    @Test
    fun newItemWithInStockStatusParsesBothFields() {
        val request = parseCatalogDeepLinkRequest(
            Uri.parse("shoppi://stock-catalog?newItem=true&status=in-stock"),
        )
        assertThat(request?.newItem).isTrue()
        assertThat(request?.stockStatus).isEqualTo(StockStatusFilter.IN_STOCK)
        assertThat(request?.nonce).isEqualTo(1L)
    }

    @Test
    fun absentStatusLeavesStockStatusNull() {
        val request = parseCatalogDeepLinkRequest(
            Uri.parse("shoppi://stock-catalog?item=item-1"),
        )
        assertThat(request?.itemId).isEqualTo("item-1")
        assertThat(request?.stockStatus).isNull()
    }
}
