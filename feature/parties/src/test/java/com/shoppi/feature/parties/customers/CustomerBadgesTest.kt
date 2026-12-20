package com.shoppi.feature.parties.customers

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * sanitizeAddress port pins (web src/lib/customer-address.ts):
 * strip ADDRESS tags and None tokens, trim, trim edge ,\\s-,
 * empty renders an em dash.
 */
class CustomerBadgesTest {

    @Test
    fun nullAndBlankAddressesRenderEmDash() {
        assertThat(sanitizeAddress(null)).isEqualTo("\u2014")
        assertThat(sanitizeAddress("")).isEqualTo("\u2014")
        assertThat(sanitizeAddress("   ")).isEqualTo("\u2014")
    }

    @Test
    fun addressTagsAreStrippedCaseInsensitively() {
        assertThat(sanitizeAddress("<ADDRESS>12 MG Road</ADDRESS>")).isEqualTo("12 MG Road")
        assertThat(sanitizeAddress("<address class=\"x\">12 MG Road</address>")).isEqualTo("12 MG Road")
    }

    @Test
    fun noneTokensAreStrippedAndEdgePunctuationTrimmed() {
        assertThat(sanitizeAddress("None, 12 MG Road, None")).isEqualTo("12 MG Road")
        assertThat(sanitizeAddress(",- 12 MG Road -,")).isEqualTo("12 MG Road")
        assertThat(sanitizeAddress("None")).isEqualTo("\u2014")
    }

    @Test
    fun typeLabelIsB2bOnlyWhenGstinPresent() {
        assertThat(customerTypeLabel("19AAAAA0000A1Z5")).isEqualTo("B2B")
        assertThat(customerTypeLabel(null)).isEqualTo("B2C Consumer")
        assertThat(customerTypeLabel("  ")).isEqualTo("B2C Consumer")
    }

    @Test
    fun debtTextUsesNilForZeroAndRupeesWithDrForPositive() {
        assertThat(formatDebtText(0L)).isEqualTo("Nil")
        assertThat(formatDebtText(1500_00L)).contains("\u20B91,500")
        assertThat(formatOutstandingPaise(0L)).isEqualTo("\u20B90")
        assertThat(formatOutstandingPaise(1500_00L)).isEqualTo("\u20B91,500")
    }
}