
package com.shoppi.model.preset

import com.google.common.truth.Truth.assertThat
import org.junit.Test

private fun searchPreset(
    key: String,
    label: String,
    displayNoun: String,
    group: String = "home_appliances",
    shopType: String = "electronics",
    aliases: List<String> = emptyList(),
    keywords: List<String> = emptyList(),
) = PresetDefinition(
    key = key,
    label = label,
    displayNoun = displayNoun,
    shopType = shopType,
    group = group,
    categorySlug = key,
    aliases = aliases,
    keywords = keywords,
    fields = emptyList(),
    hasBrand = true,
    hasModelNo = true,
    modelNoRequired = true,
    defaultHsn = null,
    defaultGstPercent = 18,
    defaultUnit = "Nos",
    defaultIsStockTracked = true,
    keyFields = emptyList(),
)

class SearchPresetsTest {

    private val television = searchPreset(
        key = "television",
        label = "Television",
        displayNoun = "TV",
        aliases = listOf("tv", "led tv", "smart tv"),
        keywords = listOf("oled", "screen"),
    )
    private val airConditioner = searchPreset(
        key = "air_conditioner",
        label = "Air Conditioner",
        displayNoun = "AC",
        aliases = listOf("split ac", "window ac"),
        keywords = listOf("ton", "inverter ac"),
    )
    private val phoneCase = searchPreset(
        key = "phone_case",
        label = "Phone Case",
        displayNoun = "Cover",
        group = "mobile_accessories",
        aliases = listOf("cover", "case"),
        keywords = listOf("silicone"),
    )
    private val all = listOf(television, airConditioner, phoneCase)

    @Test fun `blank query returns all presets in input order`() {
        assertThat(searchPresets("", all)).isEqualTo(all)
        assertThat(searchPresets("   ", all)).isEqualTo(all)
    }

    @Test fun `short query matches whole tokens only`() {
        assertThat(searchPresets("tv", all)).containsExactly(television)
        assertThat(searchPresets("te", all)).isEmpty()
        assertThat(searchPresets("TV", all)).containsExactly(television)
    }

    @Test fun `short query ac matches AC preset but never the accessories group label`() {
        // "ac" is a substring of "Accessories" but not a whole token of any
        // phoneCase term, and group labels are not searched.
        assertThat(searchPresets("ac", all)).containsExactly(airConditioner)
    }

    @Test fun `four char query is a substring of label noun aliases keywords`() {
        assertThat(searchPresets("tele", all)).containsExactly(television)
        assertThat(searchPresets("cond", all)).containsExactly(airConditioner)
        assertThat(searchPresets("smart", all)).containsExactly(television)
        assertThat(searchPresets("oled", all)).containsExactly(television)
    }

    @Test fun `search is case insensitive`() {
        assertThat(searchPresets("TELEVISION", all)).containsExactly(television)
        assertThat(searchPresets("Air Conditioner", all)).containsExactly(airConditioner)
    }

    @Test fun `group and shop type labels are never searched`() {
        assertThat(searchPresets("mobile accessories", all)).isEmpty()
        assertThat(searchPresets("electronics", all)).isEmpty()
        assertThat(searchPresets("home appliances", all)).isEmpty()
    }

    @Test fun `multiword long query matches as substring across joined terms`() {
        assertThat(searchPresets("ac split", all)).containsExactly(airConditioner)
    }
}
