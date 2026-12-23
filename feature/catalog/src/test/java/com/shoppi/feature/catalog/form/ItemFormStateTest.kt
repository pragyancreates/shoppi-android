package com.shoppi.feature.catalog.form

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.catalog.SupplierInput
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.Quantity
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.PresetAttributeValue
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import org.junit.Test

class ItemFormStateTest {
    @Test fun pricesRoundBeforeRangeCheckAndOnlyBlanksDefaultToZero() {
        val valid = ItemFormDraftState(costPriceRaw = "9999999999999.994", sellingPriceRaw = " ")
        val input = toItemInput(null, valid)
        assertThat(input.costPrice.paise).isEqualTo(999_999_999_999_999L)
        assertThat(input.sellingPrice.paise).isEqualTo(0L)
        for (price in listOf("9999999999999.995", "100000000000000000", "1e2147483647", "9".repeat(500))) {
            val invalid = valid.copy(costPriceRaw = price)
            assertThat(validateItemFormDraft(null, invalid, true)).containsKey("costPrice")
            assertThat(runCatching { toItemInput(null, invalid) }.isFailure).isTrue()
        }
    }


    private val television = PresetDefinition(
        key = "television", label = "Television", displayNoun = "TV",
        shopType = "electronics", group = "home_appliances", categorySlug = "televisions",
        aliases = listOf("tv"), keywords = emptyList(),
        fields = listOf(
            PresetFieldDef("screen_size", "Screen size", PresetFieldType.NUMBER, unit = "inch"),
            PresetFieldDef("panel_type", "Panel type", PresetFieldType.SELECT, options = listOf("OLED", "LCD")),
            PresetFieldDef("wall_mount", "Wall mount", PresetFieldType.BOOLEAN),
            PresetFieldDef("finish", "Finish", PresetFieldType.TEXT),
        ),
        hasBrand = true, hasModelNo = true, modelNoRequired = true,
        defaultHsn = "8517", defaultGstPercent = 18, defaultUnit = "Nos",
        defaultIsStockTracked = true, keyFields = listOf("screen_size"),
    )

    private val service = PresetDefinition(
        key = "installation_service", label = "Installation Service", displayNoun = "Service",
        shopType = "electronics", group = "general_commercial", categorySlug = "services-consumables",
        aliases = emptyList(), keywords = emptyList(), fields = emptyList(),
        hasBrand = false, hasModelNo = false, modelNoRequired = false,
        defaultHsn = null, defaultGstPercent = 28, defaultUnit = "Job",
        defaultIsStockTracked = false, keyFields = emptyList(),
    )

    @Test
    fun gstSlabLabelsMirrorWebGstRateLabel() {
        assertThat(GST_SLABS).containsExactly(0, 5, 12, 18, 28).inOrder()
        assertThat(gstSlabLabel(0)).isEqualTo("0% (Exempt)")
        assertThat(gstSlabLabel(18)).isEqualTo("18% (9% + 9%)")
        assertThat(gstSlabLabel(5)).isEqualTo("5% (2.5% + 2.5%)")
        assertThat(gstSlabLabel(28)).isEqualTo("28% (14% + 14%)")
    }

    @Test
    fun generateItemSkuMatchesWebNewSku() {
        val now = 1_700_000_000_000L
        assertThat(generateItemSku(now)).isEqualTo("STK-" + now.toString(36).uppercase())
    }

    @Test
    fun defaultDraftForTrackedPresetMirrorsWebDefaults() {
        val draft = defaultDraftForPreset(
            preset = television, sku = "STK-X", barcode = "B1",
            reorderPointRaw = "10",
        )
        assertThat(draft.name).isEmpty()
        assertThat(draft.hsnSac).isEqualTo("8517")
        assertThat(draft.gstRatePercent).isEqualTo(18)
        assertThat(draft.unit).isEqualTo("Nos")
        assertThat(draft.currentStockRaw).isEqualTo("1")
        assertThat(draft.reorderPointRaw).isEqualTo("10")
        assertThat(draft.costPriceRaw).isEqualTo("0")
        assertThat(draft.sellingPriceRaw).isEqualTo("0")
        assertThat(draft.isStockTracked).isTrue()
        assertThat(draft.modelNoNotApplicable).isFalse()
        assertThat(draft.sku).isEqualTo("STK-X")
        assertThat(draft.barcode).isEqualTo("B1")
    }

    @Test
    fun defaultDraftForServicePresetIsUntrackedWithZeroStockAndNoModel() {
        val draft = defaultDraftForPreset(
            preset = service, sku = "STK-S", reorderPointRaw = "10",
        )
        assertThat(draft.currentStockRaw).isEqualTo("0")
        assertThat(draft.isStockTracked).isFalse()
        assertThat(draft.modelNoNotApplicable).isTrue()
        assertThat(draft.gstRatePercent).isEqualTo(28)
        assertThat(draft.unit).isEqualTo("Job")
        assertThat(draft.hsnSac).isEmpty()
    }

    @Test
    fun defaultDraftWithoutPresetUsesLegacyDefaults() {
        val draft = defaultDraftForPreset(null, "STK-L", reorderPointRaw = "10")
        assertThat(draft.gstRatePercent).isEqualTo(18)
        assertThat(draft.unit).isEqualTo("Nos")
        assertThat(draft.currentStockRaw).isEqualTo("1")
        assertThat(draft.isStockTracked).isTrue()
    }

    @Test
    fun explicitInitialStockOverridesTrackedDefault() {
        val draft = defaultDraftForPreset(
            preset = television, sku = "STK-X", reorderPointRaw = "10",
            initialCurrentStockRaw = "0",
        )
        assertThat(draft.currentStockRaw).isEqualTo("0")
    }

    @Test
    fun draftFromItemFormatsMoneyStockAndAttributesAsRawStrings() {
        val item = storedItem(
            attributesJson = PresetAttributeCodec.encode(
                mapOf(
                    "screen_size" to PresetAttributeValue.Number(Quantity(55_000)),
                    "panel_type" to PresetAttributeValue.Text("OLED"),
                    "wall_mount" to PresetAttributeValue.Bool(true),
                ),
            ),
        )
        val draft = draftFromItem(item)
        assertThat(draft.name).isEqualTo("Samsung TV")
        assertThat(draft.brand).isEqualTo("Samsung")
        assertThat(draft.modelNo).isEqualTo("QA55")
        assertThat(draft.attributesRaw["screen_size"]).isEqualTo("55")
        assertThat(draft.attributesRaw["panel_type"]).isEqualTo("OLED")
        assertThat(draft.attributesRaw["wall_mount"]).isEqualTo("true")
        assertThat(draft.currentStockRaw).isEqualTo("5")
        assertThat(draft.reorderPointRaw).isEqualTo("2")
        assertThat(draft.costPriceRaw).isEqualTo("1000")
        assertThat(draft.sellingPriceRaw).isEqualTo("1200.5")
        assertThat(draft.gstRatePercent).isEqualTo(18)
        assertThat(draft.hsnSac).isEqualTo("8517")
        assertThat(draft.sku).isEqualTo("SKU-1")
    }

    @Test
    fun validationReportsModelRequiredAndSkipsStockWhenHidden() {
        val draft = ItemFormDraftState(
            name = "Samsung TV", sku = "STK-X",
            costPriceRaw = "0", sellingPriceRaw = "0",
            currentStockRaw = "-3", reorderPointRaw = "-1",
        )
        val errors = validateItemFormDraft(television, draft, validateStock = false)
        assertThat(errors["modelNo"]).isEqualTo("Model number is required")
        assertThat(errors).doesNotContainKey("currentStock")
        assertThat(errors).doesNotContainKey("reorderPoint")

        val withStock = validateItemFormDraft(television, draft, validateStock = true)
        assertThat(withStock["currentStock"]).isEqualTo("Current stock cannot be negative")
        assertThat(withStock["reorderPoint"]).isEqualTo("Reorder point cannot be negative")
    }

    @Test
    fun validationReportsRawPresetFieldErrors() {
        val draft = ItemFormDraftState(
            name = "Samsung TV", modelNo = "QA55", sku = "STK-X",
            attributesRaw = mapOf(
                "screen_size" to "-1",
                "panel_type" to "Plasma",
            ),
        )
        val errors = validateItemFormDraft(television, draft, validateStock = true)
        assertThat(errors["attributes.screen_size"]).isEqualTo("Enter a valid Screen size")
        assertThat(errors["attributes.panel_type"]).isEqualTo("Choose a valid Panel type")
    }

    @Test
    fun validationReportsNumericSkuAndLegacyCategoryErrors() {
        val draft = ItemFormDraftState(
            name = "Legacy", sku = "  ",
            costPriceRaw = "-5", sellingPriceRaw = "abc",
            currentStockRaw = "1", reorderPointRaw = "2",
        )
        val errors = validateItemFormDraft(null, draft, validateStock = true)
        assertThat(errors["costPrice"]).isEqualTo("Cost price cannot be negative")
        assertThat(errors["sellingPrice"]).isEqualTo("Selling price must be a number")
        assertThat(errors["sku"]).isEqualTo("SKU is required")
        assertThat(errors["categoryId"]).isEqualTo("Category is required")
    }

    @Test
    fun toItemInputNormalizesRawAttributesAndSeedsFromDraft() {
        val draft = ItemFormDraftState(
            name = " Samsung TV ", brand = "Samsung", modelNo = "QA55",
            attributesRaw = mapOf(
                "screen_size" to "55",
                "panel_type" to "OLED",
                "wall_mount" to "yes",
                "finish" to " Black ",
            ),
            hsnSac = "8517", gstRatePercent = 18, unit = "Nos",
            currentStockRaw = "5", reorderPointRaw = "2",
            costPriceRaw = "1000", sellingPriceRaw = "1200.50",
            sku = "SKU-9", barcode = " ABC ",
            isStockTracked = true,
        )
        val input = toItemInput(television, draft)
        assertThat(input.name).isEqualTo("Samsung TV")
        assertThat(input.brand).isEqualTo("Samsung")
        assertThat(input.modelNo).isEqualTo("QA55")
        assertThat(input.presetKey).isEqualTo("television")
        assertThat(input.attributes["screen_size"])
            .isEqualTo(PresetAttributeValue.Number(Quantity(55_000)))
        assertThat(input.attributes["panel_type"])
            .isEqualTo(PresetAttributeValue.Text("OLED"))
        assertThat(input.attributes["wall_mount"])
            .isEqualTo(PresetAttributeValue.Bool(true))
        assertThat(input.attributes["finish"]).isEqualTo(PresetAttributeValue.Text("Black"))
        assertThat(input.currentStock).isEqualTo(Quantity(5_000))
        assertThat(input.reorderPoint).isEqualTo(Quantity(2_000))
        assertThat(input.costPrice.paise).isEqualTo(100_000L)
        assertThat(input.sellingPrice.paise).isEqualTo(120_050L)
        assertThat(input.barcode).isEqualTo("ABC")
        assertThat(input.sku).isEqualTo("SKU-9")
        assertThat(input.gstRatePercent).isEqualTo(18)
        assertThat(input.categoryId).isNull()
    }

    @Test
    fun toItemInputForServiceForcesUntrackedAndZeroStock() {
        val draft = ItemFormDraftState(
            name = "Fix tap", sku = "SKU-S1", gstRatePercent = 28, unit = "Job",
            currentStockRaw = "9", reorderPointRaw = "10",
            isStockTracked = true,
        )
        val input = toItemInput(service, draft)
        assertThat(input.isStockTracked).isFalse()
        assertThat(input.currentStock).isEqualTo(Quantity(0))
        assertThat(input.modelNoNotApplicable).isTrue()
        assertThat(input.modelNo).isNull()
    }

    @Test
    fun renameOmitsInventoryAndUnchangedSupplier() {
        val opened = storedItem("{}").copy(currentStockMilli = 10_000, supplierId = "sup-1")
        val draft = draftFromItem(opened).copy(name = "Renamed", currentStockRaw = "10.000")
        val patch = toItemPatch(television, draft, false, false, opened)
        assertThat(patch.name).isEqualTo("Renamed")
        assertThat(patch.currentStock).isNull()
        assertThat(patch.costPrice).isNull()
        assertThat(patch.supplier).isEqualTo(SupplierInput.Omitted)
        val edited = toItemPatch(television, draft.copy(currentStockRaw = "8", costPriceRaw = "42.50"),
            false, false, opened.copy(costPricePaise = 100))
        assertThat(edited.currentStock?.milli).isEqualTo(8_000L)
        assertThat(edited.costPrice?.paise).isEqualTo(4_250L)
        assertThat(edited.opened?.currentStockMilli).isEqualTo(10_000L)
    }

    @Test
    fun toItemPatchSwitchKeepsKeysAndOmitsLegacyAttributes() {
        val draft = ItemFormDraftState(
            name = "Samsung TV", brand = "Samsung", modelNo = "QA55",
            attributesRaw = mapOf("finish" to "Black"),
            hsnSac = "", gstRatePercent = 12, unit = "Nos",
            currentStockRaw = "5", reorderPointRaw = "2",
            costPriceRaw = "0", sellingPriceRaw = "0",
            sku = "SKU-1", barcode = "",
        )
        val fridge = television.copy(
            key = "refrigerator", label = "Refrigerator",
            fields = listOf(PresetFieldDef("finish", "Finish", PresetFieldType.TEXT)),
            modelNoRequired = false,
        )
        val opened = storedItem("{}").copy(barcode = "old", categoryId = "old")
        val patch = toItemPatch(fridge, draft, presetSwitch = true, keepPresetKey = false, opened = opened)
        assertThat(patch.presetKey).isEqualTo("refrigerator")
        assertThat(patch.presetSwitch).isTrue()
        assertThat(patch.attributes).isEqualTo(mapOf("finish" to PresetAttributeValue.Text("Black")))
        assertThat(patch.categoryId).isNull()
        assertThat(patch.barcode).isEqualTo("")

        val legacy = toItemPatch(null, draft.copy(categoryId = "cat-1"), false, true, opened)
        assertThat(legacy.presetKey).isNull()
        assertThat(legacy.attributes).isNull()
        assertThat(legacy.categoryId).isEqualTo("cat-1")
    }

    @Test
    fun draftFromItemSeedsSupplierIdAndMappersRoundTripIt() {
        val stored = storedItem("{}").copy(supplierId = "sup-1")
        val draft = draftFromItem(stored)
        assertThat(draft.supplierId).isEqualTo("sup-1")
        assertThat(toItemInput(television, draft).supplierId).isEqualTo("sup-1")
        val patch = toItemPatch(television, draft, false, false, stored)
        assertThat(patch.supplier).isEqualTo(SupplierInput.Omitted)
    }

    @Test
    fun clearedSupplierSelectionPatchesExplicitNull() {
        val draft = ItemFormDraftState(
            name = "Samsung TV", sku = "SKU-1", supplierId = null,
        )
        assertThat(toItemInput(television, draft).supplierId).isNull()
        val patch = toItemPatch(television, draft, false, false, storedItem("{}").copy(supplierId = "sup-1"))
        assertThat(patch.supplier).isEqualTo(SupplierInput.Explicit(null))
    }

    @Test
    fun filterAttributesToPresetKeepsSharedAndReportsDropped() {
        val (kept, dropped) = filterAttributesToPreset(
            mapOf("screen_size" to "55", "finish" to "Black", "panel_type" to "OLED"),
            television.copy(fields = listOf(PresetFieldDef("finish", "Finish", PresetFieldType.TEXT))),
        )
        assertThat(kept).containsExactly("finish", "Black")
        assertThat(dropped).containsExactly("screen_size", "panel_type").inOrder()
    }

    @Test
    fun suggestItemNameMirrorsWebBrandTitleCasingWithServiceType() {
        assertThat(suggestItemName(television, "SAMSUNG", emptyMap())).isEqualTo("Samsung TV")
        assertThat(suggestItemName(television, "LG", emptyMap())).isEqualTo("LG TV")
        assertThat(suggestItemName(television, "blue star", emptyMap())).isEqualTo("Blue Star TV")
        assertThat(suggestItemName(service, "", mapOf("service_type" to "AMC")))
            .isEqualTo("Service - AMC")
    }

    @Test
    fun reorderPointRawFormatsWholeAndFractionalSettings() {
        assertThat(reorderPointRawFromDouble(10.0)).isEqualTo("10")
        assertThat(reorderPointRawFromDouble(2.5)).isEqualTo("2.5")
        assertThat(reorderPointRawFromDouble(0.0)).isEqualTo("0")
    }

    private fun storedItem(attributesJson: String): StockItemEntity = StockItemEntity(
        id = "item-1", companyId = "company-1", sku = "SKU-1", barcode = null,
        barcodeKey = null, name = "Samsung TV", brand = "Samsung", modelNo = "QA55",
        categoryId = "cat-tv", sourceName = "Samsung TV", hsnSac = "8517",
        gstRateBp = 1800L, unit = "Nos", currentStockMilli = 5_000L,
        reorderPointMilli = 2_000L, costPricePaise = 100_000L,
        sellingPricePaise = 120_050L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = attributesJson, presetKey = "television",
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
}
