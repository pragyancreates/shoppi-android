package com.shoppi.feature.settings

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Web `resolveSettingsTab` parity (app.settings.tsx): valid tab values
 * map to their tab; unknown values and the retired "whatsapp" tab fall
 * back to Shop Owner.
 */
class SettingsTabResolveTest {

    @Test
    fun `valid web tab values resolve to their tabs`() {
        assertThat(resolveSettingsTab("shop-owner")).isEqualTo(SettingsTab.ShopOwner)
        assertThat(resolveSettingsTab("categories")).isEqualTo(SettingsTab.Categories)
        assertThat(resolveSettingsTab("reorder-defaults")).isEqualTo(SettingsTab.ReorderDefaults)
        assertThat(resolveSettingsTab("users")).isEqualTo(SettingsTab.Users)
        assertThat(resolveSettingsTab("system")).isEqualTo(SettingsTab.System)
        assertThat(resolveSettingsTab("presets")).isEqualTo(SettingsTab.Presets)
    }

    @Test
    fun `whatsapp unknown and missing values fall back to shop owner`() {
        assertThat(resolveSettingsTab("whatsapp")).isEqualTo(SettingsTab.ShopOwner)
        assertThat(resolveSettingsTab("bogus")).isEqualTo(SettingsTab.ShopOwner)
        assertThat(resolveSettingsTab("")).isEqualTo(SettingsTab.ShopOwner)
        assertThat(resolveSettingsTab(null)).isEqualTo(SettingsTab.ShopOwner)
    }
}
