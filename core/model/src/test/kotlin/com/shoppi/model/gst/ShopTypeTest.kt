package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ShopTypeTest {

    @Test
    fun `storage values and labels match web SHOP_TYPES verbatim`() {
        assertThat(ShopType.entries.map { it.storageValue }).containsExactly(
            "electronics",
            "grocery",
            "pharmacy",
            "stationery",
            "mixed",
        ).inOrder()
        assertThat(ShopType.entries.map { it.label }).containsExactly(
            "Electronics & Electrical",
            "Grocery / Kirana",
            "Pharmacy",
            "Stationery",
            "Mixed / Custom",
        ).inOrder()
    }

    @Test
    fun `fromStorage round-trips every storage value`() {
        for (type in ShopType.entries) {
            assertThat(ShopType.fromStorage(type.storageValue)).isEqualTo(type)
        }
    }

    @Test
    fun `fromStorage falls back to MIXED for null empty and unknown values`() {
        assertThat(ShopType.fromStorage(null)).isEqualTo(ShopType.MIXED)
        assertThat(ShopType.fromStorage("")).isEqualTo(ShopType.MIXED)
        assertThat(ShopType.fromStorage("unknown")).isEqualTo(ShopType.MIXED)
        assertThat(ShopType.fromStorage("ELECTRONICS")).isEqualTo(ShopType.MIXED)
    }
}
