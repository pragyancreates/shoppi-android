package com.shoppi.model.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ItemMatchTest {
    private data class TestItem(
        override val id: String,
        override val name: String,
        override val modelNo: String? = null,
        override val sku: String? = null,
        override val barcode: String? = null,
        override val isArchived: Boolean = false,
    ) : SearchableItem

    private fun item(
        id: String,
        name: String = id,
        modelNo: String? = null,
        sku: String? = null,
        barcode: String? = null,
        isArchived: Boolean = false,
    ) = TestItem(id, name, modelNo, sku, barcode, isArchived)

    @Test fun `barcode wins over model on case and whitespace normalized code`() {
        val barcodeHit = item("a", barcode = "CODE-1", modelNo = "M-1", sku = "SKU-1")
        val modelHit = item("b", barcode = "OTHER", modelNo = "CODE-1", sku = "SKU-2")

        val result = matchItemByCode(listOf(barcodeHit, modelHit), " code-1 ")

        assertThat(result).isInstanceOf(ItemCodeMatch.Match::class.java)
        assertThat(result.kind).isEqualTo(ItemCodeMatchKind.MATCH)
        assertThat(result.items).containsExactly(barcodeHit)
    }

    @Test fun `barcode stage wins over model and sku yielding multiple`() {
        val allFields = item("a", barcode = "CODE-ALL", modelNo = "CODE-ALL", sku = "CODE-ALL")
        val barcodeOnly = item("b", barcode = "CODE-ALL", modelNo = "M-OTHER", sku = "SKU-OTHER")

        val result = matchItemByCode(listOf(allFields, barcodeOnly), "code-all")

        assertThat(result.kind).isEqualTo(ItemCodeMatchKind.MULTIPLE)
        assertThat(result.items).containsExactly(allFields, barcodeOnly).inOrder()
    }

    @Test fun `model wins over sku when no barcode matches`() {
        val skuHit = item("a", barcode = null, modelNo = null, sku = "CODE-9")
        val modelHit = item("b", barcode = null, modelNo = "code-9", sku = "SKU-9")

        val result = matchItemByCode(listOf(skuHit, modelHit), "CODE-9")

        assertThat(result.kind).isEqualTo(ItemCodeMatchKind.MATCH)
        assertThat(result.items).containsExactly(modelHit)
    }

    @Test fun `model fallback when barcode is null`() {
        val only = item("a", barcode = null, modelNo = "M-9", sku = "SKU-9")

        val result = matchItemByCode(listOf(only), "m-9")

        assertThat(result.kind).isEqualTo(ItemCodeMatchKind.MATCH)
        assertThat(result.items).containsExactly(only)
    }

    @Test fun `sku fallback when barcode and model are null`() {
        val only = item("a", barcode = null, modelNo = null, sku = "SKU-9")

        val result = matchItemByCode(listOf(only), "sku-9")

        assertThat(result.kind).isEqualTo(ItemCodeMatchKind.MATCH)
        assertThat(result.items).containsExactly(only)
    }

    @Test fun `duplicate barcodes are multiple in input order`() {
        val first = item("a", barcode = "DUP", sku = "A")
        val second = item("b", barcode = "DUP", sku = "B")

        val result = matchItemByCode(listOf(first, second), "dup")

        assertThat(result.kind).isEqualTo(ItemCodeMatchKind.MULTIPLE)
        assertThat(result.items).containsExactly(first, second).inOrder()
    }

    @Test fun `stored code values are trimmed and case normalized`() {
        val padded = item("a", barcode = "  CODE-2  ", sku = "S-2")

        val result = matchItemByCode(listOf(padded), "code-2")

        assertThat(result.kind).isEqualTo(ItemCodeMatchKind.MATCH)
        assertThat(result.items).containsExactly(padded)
    }

    @Test fun `empty or whitespace code is none`() {
        val single = item("a", barcode = "X", modelNo = "M", sku = "S")

        assertThat(matchItemByCode(listOf(single), "   ").kind)
            .isEqualTo(ItemCodeMatchKind.NONE)
        assertThat(matchItemByCode(listOf(single), "   ").items).isEmpty()
        assertThat(matchItemByCode(listOf(single), "").kind)
            .isEqualTo(ItemCodeMatchKind.NONE)
    }

    @Test fun `no matching field and empty catalog are none`() {
        val single = item("a", barcode = "X", modelNo = "M", sku = "S")

        val missing = matchItemByCode(listOf(single), "missing")
        assertThat(missing.kind).isEqualTo(ItemCodeMatchKind.NONE)
        assertThat(missing.items).isEmpty()
        assertThat(matchItemByCode(emptyList(), "code-1").kind)
            .isEqualTo(ItemCodeMatchKind.NONE)
    }

    @Test fun `exact name match is case and whitespace normalized`() {
        val fridge = item("item-1", name = "SAMSUNG 253L FRIDGE", modelNo = "RT28T3458", sku = "ITM-1")
        val tv = item("item-2", name = "LG 43 TV", modelNo = "43UR7500", sku = "ITM-2")

        assertThat(findItemsByName(listOf(fridge, tv), " samsung 253l fridge "))
            .containsExactly(fridge)
        assertThat(findItemsByName(listOf(fridge), "SAMSUNG   253L\tFRIDGE"))
            .containsExactly(fridge)
        assertThat(findItemsByName(listOf(fridge), "")).isEmpty()
        assertThat(findItemsByName(listOf(fridge), "samsung")).isEmpty()
    }

    @Test fun `archived items are excluded from name and model matches`() {
        val fridge = item("item-1", name = "SAMSUNG 253L FRIDGE", modelNo = "RT28T3458", sku = "ITM-1")
        val archivedTwin = fridge.copy(id = "item-3", isArchived = true)
        val archivedOnly = item("item-4", name = "LG 43 TV", modelNo = "43UR7500", isArchived = true)

        assertThat(findItemsByName(listOf(fridge, archivedTwin), "samsung 253l fridge"))
            .containsExactly(fridge)
        assertThat(findItemsByName(listOf(archivedOnly), "lg 43 tv")).isEmpty()
        assertThat(findItemsByModel(listOf(fridge, archivedTwin), "rt28t3458"))
            .containsExactly(fridge)
        assertThat(findItemsByModel(listOf(archivedOnly), "43ur7500")).isEmpty()
    }

    @Test fun `duplicate non-archived names all match in input order`() {
        val first = item("item-1", name = "Samsung Fridge")
        val second = item("item-3", name = "  SAMSUNG   FRIDGE ")

        assertThat(findItemsByName(listOf(first, second), "samsung fridge"))
            .containsExactly(first, second)
            .inOrder()
    }

    @Test fun `exact model match is case and whitespace normalized`() {
        val fridge = item("item-1", name = "SAMSUNG 253L FRIDGE", modelNo = "RT28T3458", sku = "ITM-1")
        val tv = item("item-2", name = "LG 43 TV", modelNo = "43UR7500", sku = "ITM-2")
        val spaced = item("item-5", name = "Spaced Model", modelNo = "RT28 T3458")

        assertThat(findItemsByModel(listOf(fridge, tv), " rt28t3458 "))
            .containsExactly(fridge)
        assertThat(findItemsByModel(listOf(spaced), "rt28   t3458"))
            .containsExactly(spaced)
        assertThat(findItemsByModel(listOf(fridge, tv), "")).isEmpty()
        assertThat(findItemsByModel(listOf(fridge.copy(modelNo = null)), "RT28T3458"))
            .isEmpty()
    }

    @Test fun `NBSP and ideographic space match as name and model separators`() {
        val fridge = item("item-1", name = "SAMSUNG\u00A0253L FRIDGE", modelNo = "RT28T3458")
        val tv = item("item-2", name = "LG\u300043 TV", modelNo = "43UR7500")
        val spacedModel = item("item-5", name = "Spaced Model", modelNo = "RT28\u3000T3458")

        assertThat(findItemsByName(listOf(fridge, tv), "samsung 253l fridge"))
            .containsExactly(fridge)
        assertThat(findItemsByName(listOf(fridge, tv), "lg 43 tv"))
            .containsExactly(tv)
        assertThat(findItemsByModel(listOf(spacedModel), "rt28 t3458"))
            .containsExactly(spacedModel)
    }

    @Test fun `leading BOM is treated as trimmable whitespace for names codes and models`() {
        val fridge = item("item-1", name = "SAMSUNG FRIDGE", modelNo = "M-1", barcode = "CODE-1")

        assertThat(findItemsByName(listOf(fridge), "\uFEFFSAMSUNG FRIDGE"))
            .containsExactly(fridge)
        assertThat(findItemsByModel(listOf(fridge), "\uFEFFM-1"))
            .containsExactly(fridge)
        assertThat(matchItemByCode(listOf(fridge), "\uFEFFCODE-1").kind)
            .isEqualTo(ItemCodeMatchKind.MATCH)
    }
}
