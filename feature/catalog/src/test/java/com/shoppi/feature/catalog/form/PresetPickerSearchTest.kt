package com.shoppi.feature.catalog.form

import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.model.preset.PresetDefinition
import org.junit.Test

/**
 * Web searchPresetList semantics (src/lib/presets/index.ts:139-209)
 * reconciled into the picker layer per controller ruling: enabled-first,
 * exact-label boost, whole-token boost, group/shop-type context for
 * queries of four or more characters only.
 */
class PresetPickerSearchTest {

    private val groupLabels = mapOf(
        "mobile_accessories" to "Mobile & Accessories",
        "home_appliances" to "Home Appliances",
        "grocery" to "Grocery / Kirana",
    )
    private val shopLabels = mapOf(
        "electronics" to "Electronics & Electrical",
        "grocery" to "Grocery / Kirana",
    )

    private fun preset(
        key: String,
        label: String,
        group: String = "home_appliances",
        shopType: String = "electronics",
        aliases: List<String> = emptyList(),
        keywords: List<String> = emptyList(),
        displayNoun: String = label,
    ) = PresetDefinition(
        key = key, label = label, displayNoun = displayNoun,
        shopType = shopType, group = group, categorySlug = "cat",
        aliases = aliases, keywords = keywords, fields = emptyList(),
        hasBrand = true, hasModelNo = true, modelNoRequired = false,
        defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
        defaultIsStockTracked = true, keyFields = emptyList(),
    )

    private fun custom(key: String, label: String, isActive: Boolean = true) =
        CompanyCustomPresetEntity(
            id = "row-$key", companyId = "company-1", key = key, label = label,
            basePresetKey = null, fieldsJson = "[]", defaultHsn = null,
            defaultGstPercent = 18, defaultUnit = "Nos", defaultIsStockTracked = true,
            hasModelNo = true, categoryId = "cat-1", isActive = isActive,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )

    private fun search(
        query: String,
        presets: List<PresetDefinition>,
        customs: List<CompanyCustomPresetEntity> = emptyList(),
        enabled: Set<String> = emptySet(),
    ) = searchPresetListForPicker(
        query = query,
        systemPresets = presets,
        activeCustoms = customs,
        enabledKeys = enabled,
        groupLabel = { groupLabels[it] },
        shopTypeLabel = { shopLabels[it] },
    )

    @Test
    fun enabledPresetsRankBeforeDisabledPresets() {
        val presets = listOf(
            preset("library", "Library Gadget"),
            preset("enabled", "Enabled Gadget"),
        )
        val results = search("Gadget", presets, enabled = setOf("enabled"))
        assertThat(results.map { it.preset.key }).containsExactly("enabled", "library").inOrder()
        assertThat(results.map { it.enabled }).containsExactly(true, false).inOrder()
    }

    @Test
    fun exactLabelMatchBeatsRegistryOrder() {
        val presets = listOf(
            preset("organizer", "Cable Organizer"),
            preset("cable", "Cable"),
        )
        val results = search("Cable", presets)
        assertThat(results.map { it.preset.key }).containsExactly("cable", "organizer").inOrder()
    }

    @Test
    fun wholeTokenBeatsSubstringMatch() {
        // Web example (index.ts:176-178 comments): "wire" prefers the
        // cable over "wired" earphones.
        val presets = listOf(
            preset("wired", "Wired Earbuds"),
            preset("cutter", "Wire Cutter"),
        )
        val results = search("wire", presets)
        assertThat(results.map { it.preset.key }).containsExactly("cutter", "wired").inOrder()
    }

    @Test
    fun longQueryMatchesGroupLabelButShortQueryNeverDoes() {
        val presets = listOf(
            preset("charger", "Charger", group = "mobile_accessories"),
            preset("tv", "Television", group = "home_appliances"),
        )
        val long = search("accessories", presets)
        assertThat(long.map { it.preset.key }).containsExactly("charger")
        val short = search("ac", presets)
        assertThat(short.map { it.preset.key }).isEmpty()
    }

    @Test
    fun longQueryMatchesShopTypeLabel() {
        val presets = listOf(
            preset("rice", "Rice Bag", group = "grocery", shopType = "grocery"),
            preset("tv", "Television"),
        )
        val results = search("electronics", presets)
        assertThat(results.map { it.preset.key }).containsExactly("tv")
    }

    @Test
    fun shortQueryRequiresWholeTokensOfTermsOnly() {
        val presets = listOf(
            preset("pen", "Pen"),
            preset("pencil", "Pencil"),
            preset("penstand", "Pen Stand", aliases = listOf("pen stand")),
        )
        val results = search("pen", presets)
        assertThat(results.map { it.preset.key }).containsExactlyElementsIn(listOf("pen", "penstand"))
        assertThat(results.map { it.preset.key }).doesNotContain("pencil")
    }

    @Test
    fun customsAreAppendedAfterSystemPresetsAndFlaggedCustom() {
        val presets = listOf(preset("tv", "Television"))
        val customs = listOf(custom("custom_solar", "Solar Panel"))
        val results = search("", presets, customs = customs, enabled = setOf("tv", "custom_solar"))
        assertThat(results.map { it.preset.key }).containsExactly("tv", "custom_solar").inOrder()
        assertThat(results.last().isCustom).isTrue()
        assertThat(results.last().enabled).isTrue()
        assertThat(results.first().isCustom).isFalse()
    }

    @Test
    fun emptyQueryReturnsEverythingInEnabledFirstOrder() {
        val presets = listOf(
            preset("a", "Alpha"),
            preset("b", "Beta"),
            preset("c", "Gamma"),
        )
        val results = search("  ", presets, enabled = setOf("c"))
        assertThat(results.map { it.preset.key }).containsExactly("c", "a", "b").inOrder()
    }
}
