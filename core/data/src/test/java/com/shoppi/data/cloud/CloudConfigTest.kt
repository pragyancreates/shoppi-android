package com.shoppi.data.cloud

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** JVM tests for the fail-closed cloud configuration gate (M22 T1). */
class CloudConfigTest {

    @Test
    fun `empty url and key are not configured`() {
        assertThat(CloudConfig("", "").isConfigured).isFalse()
    }

    @Test
    fun `blank url or key is not configured`() {
        assertThat(CloudConfig("   ", "k").isConfigured).isFalse()
        assertThat(CloudConfig("https://x", "  ").isConfigured).isFalse()
    }

    @Test
    fun `non-empty url and key are configured`() {
        assertThat(CloudConfig("https://x", "k").isConfigured).isTrue()
    }
}
