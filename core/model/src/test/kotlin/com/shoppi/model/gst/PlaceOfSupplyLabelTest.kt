package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PlaceOfSupplyLabelTest {
    @Test fun `matching name and code prints name with code`() {
        assertThat(formatPlaceOfSupply("Assam", "18")).isEqualTo("Assam (18)")
    }

    @Test fun `blank name with code resolves the canonical name`() {
        assertThat(formatPlaceOfSupply("", "18")).isEqualTo("Assam (18)")
    }

    @Test fun `mismatched code prints the name without a code`() {
        assertThat(formatPlaceOfSupply("Assam", "19")).isEqualTo("Assam")
    }

    @Test fun `unknown name prints as-is`() {
        assertThat(formatPlaceOfSupply("Atlantis", "99")).isEqualTo("Atlantis")
    }

    @Test fun `both blank prints empty`() {
        assertThat(formatPlaceOfSupply("", "")).isEqualTo("")
    }

    @Test fun `name without code prints as-is and name is trimmed`() {
        assertThat(formatPlaceOfSupply("  Assam  ", "")).isEqualTo("Assam")
    }
}
