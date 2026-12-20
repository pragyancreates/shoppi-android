package com.shoppi.data.catalog

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.settings.PresetLibrary
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import org.junit.Test
import java.io.File

class PresetResolverTest {

    private fun systemPreset(key: String = "television") = PresetDefinition(
        key = key,
        label = "Television",
        displayNoun = "TV",
        shopType = "electronics",
        group = "home_appliances",
        categorySlug = "televisions",
        aliases = listOf("tv"),
        keywords = listOf("led"),
        fields = listOf(
            PresetFieldDef(key = "size_in_inches", label = "Size", type = PresetFieldType.NUMBER, unit = "in"),
        ),
        hasBrand = true,
        hasModelNo = true,
        modelNoRequired = true,
        defaultHsn = "8528",
        defaultGstPercent = 18,
        defaultUnit = "Nos",
        defaultIsStockTracked = true,
        keyFields = listOf("size_in_inches"),
    )

    private fun custom(
        key: String = "custom_my_tv_abc123",
        isActive: Boolean = true,
        deletedAt: Long? = null,
        fieldsJson: String = PresetFieldCodec.encode(
            listOf(
                PresetFieldDef(key = "panel_type", label = "Panel", type = PresetFieldType.SELECT, options = listOf("LED", "OLED")),
                PresetFieldDef(key = "inches", label = "Inches", type = PresetFieldType.NUMBER, unit = "in"),
            ),
        ),
    ) = CompanyCustomPresetEntity(
        id = "custom-1",
        companyId = "company-1",
        key = key,
        label = "My TV",
        basePresetKey = "television",
        fieldsJson = fieldsJson,
        defaultHsn = "",
        defaultGstPercent = 12,
        defaultUnit = "Nos",
        defaultIsStockTracked = false,
        hasModelNo = true,
        categoryId = "cat-1",
        isActive = isActive,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = deletedAt,
    )

    @Test
    fun resolveSystemHitsAndMissesRegistry() {
        val resolver = PresetResolver(listOf(systemPreset()))
        assertThat(resolver.resolveSystem("television")?.key).isEqualTo("television")
        assertThat(resolver.resolveSystem("nope")).isNull()
        assertThat(PresetResolver.resolveSystem(listOf(systemPreset()), "television")?.label).isEqualTo("Television")
    }

    @Test
    fun toDefinitionMapsCustomLikeWebPresetLike() {
        // Web asPresetLike for customs (src/lib/presets/index.ts:73-96):
        // displayNoun=label, hasBrand=true, modelNoRequired=false,
        // aliases/keywords/keyFields empty.
        val definition = PresetResolver(listOf()).toDefinition(custom())
        assertThat(definition.key).isEqualTo("custom_my_tv_abc123")
        assertThat(definition.label).isEqualTo("My TV")
        assertThat(definition.displayNoun).isEqualTo("My TV")
        assertThat(definition.hasBrand).isTrue()
        assertThat(definition.hasModelNo).isTrue()
        assertThat(definition.modelNoRequired).isFalse()
        assertThat(definition.aliases).isEmpty()
        assertThat(definition.keywords).isEmpty()
        assertThat(definition.keyFields).isEmpty()
        assertThat(definition.defaultHsn).isNull()
        assertThat(definition.defaultGstPercent).isEqualTo(12)
        assertThat(definition.defaultIsStockTracked).isFalse()
        assertThat(definition.fields.map { it.key }).containsExactly("panel_type", "inches").inOrder()
        assertThat(definition.fields.first().options).containsExactly("LED", "OLED")
    }

    @Test
    fun presetForPrefersSystemThenCustomIncludingArchived() {
        val resolver = PresetResolver(listOf(systemPreset()))
        val archived = custom(isActive = false)
        assertThat(resolver.presetFor("custom_my_tv_abc123", listOf(archived))?.label).isEqualTo("My TV")
        val colliding = custom(key = "television")
        assertThat(resolver.presetFor("television", listOf(colliding))?.displayNoun).isEqualTo("TV")
        assertThat(resolver.presetFor("missing", listOf(archived))).isNull()
        // Tombstoned customs never resolve, regardless of caller list.
        val tombstoned = custom(key = "custom_gone_abc123", deletedAt = 5L)
        assertThat(resolver.presetFor("custom_gone_abc123", listOf(tombstoned))).isNull()
    }

    @Test
    fun fieldCodecRoundTripsAndToleratesMalformed() {
        val fields = listOf(
            PresetFieldDef(key = "warranty_years", label = "Warranty", type = PresetFieldType.NUMBER),
            PresetFieldDef(key = "smart", label = "Smart", type = PresetFieldType.BOOLEAN, placeholder = "Yes/No"),
        )
        assertThat(PresetFieldCodec.decode(PresetFieldCodec.encode(fields))).isEqualTo(fields)
        assertThat(PresetFieldCodec.decode("not json")).isEmpty()
        assertThat(PresetFieldCodec.decode("[]")).isEmpty()
        assertThat(
            PresetFieldCodec.decode("[{\"key\":\"x\",\"label\":\"X\",\"type\":\"bogus\"},{\"key\":\"y\",\"label\":\"Y\",\"type\":\"text\"}]").map { it.key },
        ).containsExactly("y")
    }

    @Test
    fun defaultPresetKeysForShopTypeMatchesWebDefaults() {
        val candidates = listOf(
            File("src/main/assets/preset-library.json"),
            File("core/data/src/main/assets/preset-library.json"),
        )
        val definitions = PresetLibrary.parseDefinitions(
            candidates.firstOrNull { it.isFile }!!.readText(Charsets.UTF_8),
        )
        // Web defaultGroupKeysForShopType (shop-types.ts:44-48): electronics
        // default groups exclude general_commercial (3 presets).
        assertThat(PresetLibrary.defaultPresetKeysForShopType("electronics", definitions)).hasSize(45)
        assertThat(PresetLibrary.defaultPresetKeysForShopType("grocery", definitions)).hasSize(10)
        assertThat(PresetLibrary.defaultPresetKeysForShopType("pharmacy", definitions)).hasSize(7)
        assertThat(PresetLibrary.defaultPresetKeysForShopType("stationery", definitions)).hasSize(8)
        assertThat(PresetLibrary.defaultPresetKeysForShopType("mixed", definitions)).isEmpty()
        assertThat(PresetLibrary.defaultPresetKeysForShopType(null, definitions)).isEmpty()
        assertThat(PresetLibrary.defaultPresetKeysForShopType("unknown", definitions)).isEmpty()
    }
}