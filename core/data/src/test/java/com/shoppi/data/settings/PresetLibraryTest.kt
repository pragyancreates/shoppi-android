
package com.shoppi.data.settings

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.preset.PresetFieldType
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class PresetLibraryTest {

    private fun assetText(): String {
        val candidates = listOf(
            File("src/main/assets/preset-library.json"),
            File("core/data/src/main/assets/preset-library.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("preset-library.json not found from " + File("").absolutePath)
        return file.readText(Charsets.UTF_8)
    }

    private fun fullPresetJson(
        key: String = "a",
        label: String = "A Label",
        fieldKey: String = "size",
        fieldType: String = "number",
        gst: Int = 18,
        includeDisplayNoun: Boolean = true,
        extraField: String = "",
        fieldsJson: String? = null,
    ): String {
        val fields = fieldsJson ?: ("[{\"key\":\"" + fieldKey + "\",\"label\":\"Size\",\"type\":\"" + fieldType + "\"}]")
        val displayNoun = if (includeDisplayNoun) "\"displayNoun\":\"A\"," else ""
        return "[{" +
            "\"key\":\"" + key + "\"," +
            "\"label\":\"" + label + "\"," +
            displayNoun +
            "\"shopType\":\"electronics\"," +
            "\"group\":\"home_appliances\"," +
            "\"categorySlug\":\"a-category\"," +
            "\"aliases\":[\"a\"]," +
            "\"keywords\":[], " +
            "\"fields\":" + fields + "," +
            "\"hasBrand\":true," +
            "\"hasModelNo\":true," +
            "\"modelNoRequired\":true," +
            "\"defaultHsn\":\"8415\"," +
            "\"defaultGst\":" + gst + "," +
            "\"defaultUnit\":\"Nos\"," +
            "\"defaultIsStockTracked\":true," +
            "\"keyFields\":[\"" + fieldKey + "\"]" +
            extraField +
            "}]"
    }

    @Test
    fun assetParsesTo73EntriesWithNonBlankUniqueFieldsInRegistryOrder() {
        val items = PresetLibrary.parse(assetText())

        assertThat(items).hasSize(73)
        assertThat(items.map { it.key }.toSet()).hasSize(items.size)
        assertThat(items.all { it.key.isNotBlank() && it.label.isNotBlank() }).isTrue()
        assertThat(items.all { it.group.isNotBlank() && it.shopType.isNotBlank() }).isTrue()
        assertThat(items.first().key).isEqualTo("television")
        assertThat(items.first().label).isEqualTo("Television")
        assertThat(items.first().group).isEqualTo("home_appliances")
        assertThat(items.first().shopType).isEqualTo("electronics")
        assertThat(items.last().key).isEqualTo("office_tools")
        assertThat(items.last().group).isEqualTo("stationery")

        val byGroup = items.groupingBy { it.group }.eachCount()
        assertThat(byGroup["home_appliances"]).isEqualTo(26)
        assertThat(byGroup["mobile_accessories"]).isEqualTo(9)
        assertThat(byGroup["electrical_hardware"]).isEqualTo(10)
        assertThat(byGroup["general_commercial"]).isEqualTo(3)
        assertThat(byGroup["grocery"]).isEqualTo(10)
        assertThat(byGroup["pharmacy"]).isEqualTo(7)
        assertThat(byGroup["stationery"]).isEqualTo(8)

        val byShopType = items.groupingBy { it.shopType }.eachCount()
        assertThat(byShopType["electronics"]).isEqualTo(48)
        assertThat(byShopType["grocery"]).isEqualTo(10)
        assertThat(byShopType["pharmacy"]).isEqualTo(7)
        assertThat(byShopType["stationery"]).isEqualTo(8)

        val rice = items.single { it.key == "rice_atta_dal" }
        assertThat(rice.label).isEqualTo("Rice / Atta / Dal")
        assertThat(rice.group).isEqualTo("grocery")
        assertThat(rice.shopType).isEqualTo("grocery")
    }

    @Test
    fun parseFromInputStreamMatchesParseFromString() {
        val text = assetText()

        val fromStream = PresetLibrary.parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))

        assertThat(fromStream).isEqualTo(PresetLibrary.parse(text))
    }

    @Test
    fun orderedForShopTypeNullAndMixedReturnRegistryOrder() {
        val items = PresetLibrary.parse(assetText())

        assertThat(PresetLibrary.orderedForShopType(items, null)).isEqualTo(items)
        assertThat(PresetLibrary.orderedForShopType(items, "mixed")).isEqualTo(items)
    }

    @Test
    fun orderedForShopTypePutsCompanyShopTypeItemsFirstPreservingRegistryOrder() {
        val items = PresetLibrary.parse(assetText())

        val groceryFirst = PresetLibrary.orderedForShopType(items, "grocery")
        assertThat(groceryFirst.take(10).map { it.group }).containsExactlyElementsIn(
            List(10) { "grocery" },
        )
        assertThat(groceryFirst.take(10)).isEqualTo(items.filter { it.shopType == "grocery" })
        assertThat(groceryFirst.drop(10)).isEqualTo(items.filter { it.shopType != "grocery" })

        val electronicsFirst = PresetLibrary.orderedForShopType(items, "electronics")
        assertThat(electronicsFirst.take(48)).isEqualTo(items.filter { it.shopType == "electronics" })
        assertThat(electronicsFirst.drop(48)).isEqualTo(items.filter { it.shopType != "electronics" })

        val pharmacyFirst = PresetLibrary.orderedForShopType(items, "pharmacy")
        assertThat(pharmacyFirst.take(7)).isEqualTo(items.filter { it.shopType == "pharmacy" })
        assertThat(pharmacyFirst.drop(7)).isEqualTo(items.filter { it.shopType != "pharmacy" })
    }

    @Test
    fun orderedGroupsMirrorsWebOrderedGroups() {
        assertThat(PresetLibrary.orderedGroups(null).map { it.key }).containsExactly(
            "home_appliances",
            "mobile_accessories",
            "electrical_hardware",
            "general_commercial",
            "grocery",
            "pharmacy",
            "stationery",
        ).inOrder()

        assertThat(PresetLibrary.orderedGroups("grocery").map { it.key }).containsExactly(
            "grocery",
            "home_appliances",
            "mobile_accessories",
            "electrical_hardware",
            "general_commercial",
            "pharmacy",
            "stationery",
        ).inOrder()

        assertThat(PresetLibrary.orderedGroups("electronics").map { it.key }).containsExactly(
            "home_appliances",
            "mobile_accessories",
            "electrical_hardware",
            "general_commercial",
            "grocery",
            "pharmacy",
            "stationery",
        ).inOrder()

        assertThat(PresetLibrary.orderedGroups("mixed").map { it.key }).containsExactly(
            "home_appliances",
            "mobile_accessories",
            "electrical_hardware",
            "general_commercial",
            "grocery",
            "pharmacy",
            "stationery",
        ).inOrder()

        val groceryGroup = PresetLibrary.orderedGroups("grocery").first()
        assertThat(groceryGroup.label).isEqualTo("Grocery / Kirana")
        assertThat(groceryGroup.shopType).isEqualTo("grocery")
        assertThat(groceryGroup.defaultEnabled).isTrue()
        val generalGroup = PresetLibrary.PRESET_GROUPS.single { it.key == "general_commercial" }
        assertThat(generalGroup.defaultEnabled).isFalse()
    }

    @Test
    fun parseRejectsBlankFieldsDuplicateKeysAndMalformedJson() {
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parse(
                "[{\"key\":\" \",\"label\":\"X\",\"group\":\"g\",\"shopType\":\"s\"}]",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parse(
                "[{\"key\":\"a\",\"label\":\"X\",\"group\":\"g\",\"shopType\":\"s\"}" +
                    ",{\"key\":\"a\",\"label\":\"Y\",\"group\":\"g\",\"shopType\":\"s\"}]",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parse("{not-json")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parse("[{\"key\":\"a\"}]")
        }
    }

    @Test
    fun parseIgnoresUnknownExtraFields() {
        val items = PresetLibrary.parse(
            fullPresetJson(extraField = ",\"future\":1"),
        )

        assertThat(items).containsExactly(
            PresetSpineItem(key = "a", label = "A Label", group = "home_appliances", shopType = "electronics"),
        )
    }

    @Test fun `parseDefinitions returns the full 73 preset registry in spine order`() {
        val definitions = PresetLibrary.parseDefinitions(assetText())
        val spine = PresetLibrary.parse(assetText())

        assertThat(definitions).hasSize(73)
        assertThat(definitions.map { it.key }).isEqualTo(spine.map { it.key })
        assertThat(definitions.map { it.key }.toSet()).hasSize(73)

        val byGroup = definitions.groupingBy { it.group }.eachCount()
        assertThat(byGroup["home_appliances"]).isEqualTo(26)
        assertThat(byGroup["mobile_accessories"]).isEqualTo(9)
        assertThat(byGroup["electrical_hardware"]).isEqualTo(10)
        assertThat(byGroup["general_commercial"]).isEqualTo(3)
        assertThat(byGroup["grocery"]).isEqualTo(10)
        assertThat(byGroup["pharmacy"]).isEqualTo(7)
        assertThat(byGroup["stationery"]).isEqualTo(8)
    }

    @Test fun `parseDefinitions carries full television fields and defaults`() {
        val television = PresetLibrary.parseDefinitions(assetText()).single { it.key == "television" }

        assertThat(television.label).isEqualTo("Television")
        assertThat(television.displayNoun).isEqualTo("TV")
        assertThat(television.categorySlug).isEqualTo("televisions")
        assertThat(television.aliases).containsExactly("tv", "television", "led tv", "smart tv").inOrder()
        assertThat(television.fields.map { it.key })
            .containsExactly("size_in_inches", "display", "resolution").inOrder()
        assertThat(television.fields.map { it.type }).containsExactly(
            PresetFieldType.NUMBER,
            PresetFieldType.SELECT,
            PresetFieldType.SELECT,
        ).inOrder()
        assertThat(television.fields[0].unit).isEqualTo("in")
        assertThat(television.fields[1].options).containsExactly("LED", "QLED", "OLED").inOrder()
        assertThat(television.keyFields).containsExactly("size_in_inches")
        assertThat(television.hasBrand).isTrue()
        assertThat(television.hasModelNo).isTrue()
        assertThat(television.modelNoRequired).isTrue()
        assertThat(television.defaultHsn).isEqualTo("8528")
        assertThat(television.defaultGstPercent).isEqualTo(18)
        assertThat(television.defaultUnit).isEqualTo("Nos")
        assertThat(television.defaultIsStockTracked).isTrue()
    }

    @Test fun `parseDefinitions carries service preset untracked defaults`() {
        val service = PresetLibrary.parseDefinitions(assetText()).single { it.key == "service" }

        assertThat(service.defaultIsStockTracked).isFalse()
        assertThat(service.hasBrand).isFalse()
        assertThat(service.hasModelNo).isFalse()
        assertThat(service.modelNoRequired).isFalse()
        assertThat(service.defaultUnit).isEqualTo("Job")
        assertThat(service.defaultHsn).isEqualTo("9987")
        assertThat(service.keyFields).isEmpty()
        assertThat(service.fields.map { it.key }).containsExactly("service_type", "charge_basis").inOrder()
    }

    @Test fun `parseDefinitions from stream matches parse from string`() {
        val text = assetText()

        val fromStream = PresetLibrary.parseDefinitions(
            ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)),
        )

        assertThat(fromStream).isEqualTo(PresetLibrary.parseDefinitions(text))
    }

    @Test fun `parseDefinitions rejects duplicate keys unknown field types and bad field keys`() {
        assertThrows(IllegalArgumentException::class.java) {
            val one = fullPresetJson().removePrefix("[").removeSuffix("]")
            PresetLibrary.parseDefinitions("[" + one + "," + one + "]")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parseDefinitions(fullPresetJson(fieldType = "date"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parseDefinitions(fullPresetJson(fieldKey = "Size In Inches"))
        }
        val duplicateFieldKeys = "[{\"key\":\"size\",\"label\":\"Size\",\"type\":\"text\"}," +
            "{\"key\":\"size\",\"label\":\"Size 2\",\"type\":\"text\"}]"
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parseDefinitions(fullPresetJson(fieldsJson = duplicateFieldKeys))
        }
    }

    @Test fun `parseDefinitions rejects missing required fields and out of range gst`() {
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parseDefinitions(fullPresetJson(includeDisplayNoun = false))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parseDefinitions(fullPresetJson(gst = 29))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PresetLibrary.parseDefinitions(fullPresetJson(label = " "))
        }
    }
}
