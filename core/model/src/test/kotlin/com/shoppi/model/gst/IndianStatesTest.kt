package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IndianStatesTest {
    @Test fun `has 36 GST states`() {
        assertThat(IndianStates.all).hasSize(36)
        assertThat(IndianStates.stateForCode("18")?.name).isEqualTo("Assam")
        assertThat(IndianStates.stateForCode("26")?.name)
            .isEqualTo("Dadra and Nagar Haveli and Daman and Diu")
        assertThat(IndianStates.codeForState("west bengal")).isEqualTo("19")
    }

    @Test fun `GSTIN state code uses the first two digits`() {
        assertThat(IndianStates.gstinStateCode("18AAAAA0000A1Z5")).isEqualTo("18")
        assertThat(IndianStates.gstinStateCode("not-a-gstin")).isNull()
    }

    @Test fun `checksum accepts a valid GSTIN and rejects a corrupted one`() {
        assertThat(IndianStates.hasValidGstinChecksum("27ABCDE1234F1Z0")).isTrue()
        assertThat(IndianStates.hasValidGstinChecksum("27AAPFU0939F1ZX")).isFalse()
    }
}
