
package com.shoppi.model.preset

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Quantity
import org.junit.Test

private fun needsPreset(
    hasModelNo: Boolean = true,
    modelNoRequired: Boolean = true,
    keyFields: List<String> = listOf("capacity_ton", "type"),
) = PresetDefinition(
    key = "air_conditioner",
    label = "Air Conditioner",
    displayNoun = "AC",
    shopType = "electronics",
    group = "home_appliances",
    categorySlug = "air-conditioners",
    aliases = listOf("ac"),
    keywords = emptyList(),
    fields = listOf(
        PresetFieldDef("capacity_ton", "Capacity", PresetFieldType.NUMBER, unit = "ton"),
        PresetFieldDef("type", "Type", PresetFieldType.SELECT, options = listOf("Split", "Window")),
        PresetFieldDef("wattage", "Wattage", PresetFieldType.NUMBER, unit = "W"),
        PresetFieldDef("warranty", "Warranty", PresetFieldType.BOOLEAN),
    ),
    hasBrand = true,
    hasModelNo = hasModelNo,
    modelNoRequired = modelNoRequired,
    defaultHsn = "8415",
    defaultGstPercent = 18,
    defaultUnit = "Nos",
    defaultIsStockTracked = true,
    keyFields = keyFields,
)

private fun completeAttrs() = mapOf<String, PresetAttributeValue>(
    "capacity_ton" to PresetAttributeValue.Number(Quantity(1500)),
    "type" to PresetAttributeValue.Text("Split"),
)

class NeedsDetailsTest {

    @Test fun `needs review flag alone flags even a complete item and a legacy item`() {
        assertThat(
            needsDetails(needsPreset(), completeAttrs(), "ATFX35", false, true),
        ).isTrue()
        assertThat(needsDetails(null, emptyMap(), null, false, true)).isTrue()
    }

    @Test fun `legacy item without preset and without flag is not flagged`() {
        assertThat(needsDetails(null, emptyMap(), null, false, false)).isFalse()
        assertThat(needsDetails(null, emptyMap(), "  ", false, false)).isFalse()
    }

    @Test fun `missing key field flags`() {
        assertThat(needsDetails(needsPreset(), emptyMap(), "ATFX35", false, false)).isTrue()
        assertThat(
            needsDetails(
                needsPreset(),
                mapOf("capacity_ton" to PresetAttributeValue.Number(Quantity(1500))),
                "ATFX35",
                false,
                false,
            ),
        ).isTrue()
    }

    @Test fun `blank text key field flags`() {
        val attrs = mapOf<String, PresetAttributeValue>(
            "capacity_ton" to PresetAttributeValue.Number(Quantity(1500)),
            "type" to PresetAttributeValue.Text("   "),
        )

        assertThat(needsDetails(needsPreset(), attrs, "ATFX35", false, false)).isTrue()
    }

    @Test fun `zero number and false boolean key fields count as present`() {
        val preset = needsPreset(keyFields = listOf("capacity_ton", "warranty"))
        val attrs = mapOf<String, PresetAttributeValue>(
            "capacity_ton" to PresetAttributeValue.Number(Quantity(0)),
            "warranty" to PresetAttributeValue.Bool(false),
        )

        assertThat(needsDetails(preset, attrs, "ATFX35", false, false)).isFalse()
    }

    @Test fun `required model blank flags and not-applicable waives it`() {
        assertThat(needsDetails(needsPreset(), completeAttrs(), " ", false, false)).isTrue()
        assertThat(needsDetails(needsPreset(), completeAttrs(), null, true, false)).isFalse()
        assertThat(needsDetails(needsPreset(), completeAttrs(), "ATFX35", false, false)).isFalse()
    }

    @Test fun `optional model blank does not flag`() {
        val preset = needsPreset(modelNoRequired = false)

        assertThat(needsDetails(preset, completeAttrs(), null, false, false)).isFalse()
    }

    @Test fun `missing optional non-key field does not flag`() {
        // wattage and warranty are absent but neither is a key field.
        assertThat(needsDetails(needsPreset(), completeAttrs(), "ATFX35", false, false)).isFalse()
    }

    @Test fun `missing fields list is model first then preset field order`() {
        val preset = needsPreset()

        assertThat(presetMissingFields(preset, emptyMap(), null, false))
            .containsExactly("modelNo", "capacity_ton", "type", "wattage", "warranty")
            .inOrder()
        assertThat(presetMissingKeyFields(preset, emptyMap(), null, false))
            .containsExactly("capacity_ton", "type")
            .inOrder()
    }

    @Test fun `preset validation needsDetails delegates to the top-level predicate`() {
        assertThat(
            PresetValidation.needsDetails(needsPreset(), emptyMap(), "ATFX35", false, false),
        ).isTrue()
        assertThat(
            PresetValidation.needsDetails(needsPreset(), completeAttrs(), "ATFX35", false, false),
        ).isFalse()
    }
}
