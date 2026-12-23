package com.shoppi.feature.catalog.form

import com.shoppi.data.catalog.HsnInput
import com.shoppi.data.catalog.ItemInput
import com.shoppi.data.catalog.ItemPatch
import com.shoppi.data.catalog.SupplierInput
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.preset.PresetAttributeCodec
import com.shoppi.model.preset.PresetAttributeValue
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetValidation
import java.math.BigDecimal
import java.util.Locale

/** Web GST_RATES (PresetItemPricing.tsx:28): the only form slabs. */
val GST_SLABS: List<Int> = listOf(0, 5, 12, 18, 28)

/**
 * Web gstRateLabel(rate, false) (invoice-gst.ts:237-242): 0 is exempt,
 * other slabs split into CGST/SGST halves.
 */
fun gstSlabLabel(rate: Int): String {
    if (rate == 0) return "0% (Exempt)"
    val whole = BigDecimal(rate).stripTrailingZeros().toPlainString()
    val half = BigDecimal(rate).divide(BigDecimal(2)).stripTrailingZeros().toPlainString()
    return "$whole% ($half% + $half%)"
}

/** Web newSku (ItemFormSheet.tsx:59-61): `STK-<base36Now>`. */
fun generateItemSku(nowMillis: Long): String =
    "STK-" + nowMillis.toString(36).uppercase(Locale.ROOT)

/** Settings reorder default (Double) formatted as a form raw string. */
fun reorderPointRawFromDouble(value: Double): String {
    if (!value.isFinite()) return "10"
    return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
}

/**
 * Flat item form draft: the Android port of web ItemFormDraft
 * (preset-item-form.ts:17-37) with every numeric/attribute value kept
 * as the raw string the owner typed. Raw strings feed T1 validation
 * exactly like web form drafts (validation.ts normalizeField over
 * strings), so typed-value mismatches never become stricter than web.
 * `description` is omitted (web real mode drops it on save) and there
 * is no reorderQuantity (no web column).
 */
data class ItemFormDraftState(
    val name: String = "",
    val brand: String = "",
    val modelNo: String = "",
    val modelNoNotApplicable: Boolean = false,
    val attributesRaw: Map<String, String> = emptyMap(),
    val hsnSac: String = "",
    val gstRatePercent: Int = 18,
    val unit: String = "Nos",
    val currentStockRaw: String = "0",
    val reorderPointRaw: String = "10",
    val costPriceRaw: String = "0",
    val sellingPriceRaw: String = "0",
    val sku: String = "",
    val barcode: String = "",
    val isStockTracked: Boolean = true,
    val categoryId: String = "",
    /** Preferred supplier id, null = none (web draft supplierId). */
    val supplierId: String? = null,
)

/**
 * Fresh create draft (preset-item-form.ts defaultDraftForPreset:74-102)
 * with the recorded reorder deviation: [reorderPointRaw] is the M7
 * settings value, not web's hardcoded 2. GST seeds from
 * preset.defaultGstPercent or 18; HSN seeds from preset.defaultHsn
 * (blank stays blank, never the legacy 8528 for a preset item).
 * Tracked presets start at stock 1, untracked at 0, unless the caller
 * passes an explicit opening stock (PO-style 0).
 */
fun defaultDraftForPreset(
    preset: PresetDefinition?,
    sku: String,
    barcode: String = "",
    reorderPointRaw: String = "10",
    initialCurrentStockRaw: String? = null,
): ItemFormDraftState {
    val isTracked = preset?.defaultIsStockTracked ?: true
    return ItemFormDraftState(
        hsnSac = preset?.defaultHsn ?: "",
        gstRatePercent = preset?.defaultGstPercent ?: 18,
        unit = preset?.defaultUnit?.takeIf { it.isNotBlank() } ?: "Nos",
        currentStockRaw = initialCurrentStockRaw ?: if (isTracked) "1" else "0",
        reorderPointRaw = reorderPointRaw,
        sku = sku,
        barcode = barcode,
        isStockTracked = isTracked,
        modelNoNotApplicable = preset?.let { !it.hasModelNo } ?: false,
    )
}

/** The current item as an editable draft (preset-item-form.ts draftFromItem:105-126). */
fun draftFromItem(item: StockItemEntity): ItemFormDraftState {
    val attrs = PresetAttributeCodec.decodeTolerant(item.attributesJson)
    return ItemFormDraftState(
        name = item.name,
        brand = item.brand ?: "",
        modelNo = item.modelNo ?: "",
        modelNoNotApplicable = item.modelNoNotApplicable,
        attributesRaw = attrs.mapValues { (_, value) -> attributeValueToRaw(value) },
        hsnSac = item.hsnSac ?: "",
        gstRatePercent = (item.gstRateBp / 100L).toInt(),
        unit = item.unit.takeIf { it.isNotBlank() } ?: "Nos",
        currentStockRaw = milliToDecimalString(item.currentStockMilli),
        reorderPointRaw = milliToDecimalString(item.reorderPointMilli),
        costPriceRaw = paiseToRupeesString(item.costPricePaise),
        sellingPriceRaw = paiseToRupeesString(item.sellingPricePaise),
        sku = item.sku,
        barcode = item.barcode ?: "",
        isStockTracked = item.isStockTracked,
        categoryId = item.categoryId,
        supplierId = item.supplierId,
    )
}

fun attributeValueToRaw(value: PresetAttributeValue): String = when (value) {
    is PresetAttributeValue.Text -> value.value
    is PresetAttributeValue.Number -> milliToDecimalString(value.value.milli)
    is PresetAttributeValue.Bool -> value.value.toString()
}

fun milliToDecimalString(milli: Long): String =
    BigDecimal.valueOf(milli).movePointLeft(3).stripTrailingZeros().toPlainString()

fun paiseToRupeesString(paise: Long): String =
    BigDecimal.valueOf(paise).movePointLeft(2).stripTrailingZeros().toPlainString()

/**
 * Keep shared attribute keys on a preset switch (preset-item-form.ts
 * filterAttributesToPreset:133-148): returns kept raw values plus the
 * dropped keys in draft order.
 */
fun filterAttributesToPreset(
    attributesRaw: Map<String, String>,
    preset: PresetDefinition,
): Pair<Map<String, String>, List<String>> {
    val keys = preset.fields.map { it.key }.toSet()
    val kept = LinkedHashMap<String, String>()
    val dropped = mutableListOf<String>()
    for ((key, value) in attributesRaw) {
        if (key in keys) kept[key] = value else dropped += key
    }
    return kept to dropped
}

/** "SAMSUNG" -> "Samsung" (validation.ts titleCaseBrandWord:31-34). */
private fun titleCaseBrandWord(word: String): String {
    if (word.length <= 3 && word.all { it.isLetterOrDigit() || it == '&' } &&
        word == word.uppercase(Locale.ROOT)
    ) {
        return word
    }
    return word.replaceFirstChar { it.uppercase(Locale.ROOT) }.lowercase(Locale.ROOT)
        .replaceFirstChar { it.uppercase(Locale.ROOT) }
}

/**
 * Brand + display noun suggestion (validation.ts suggestItemName:38-51),
 * with the `service_type` suffix a service pick carries.
 */
fun suggestItemName(
    preset: PresetDefinition,
    brand: String,
    attributesRaw: Map<String, String>,
): String {
    val titledBrand = brand.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        .joinToString(" ") { titleCaseBrandWord(it) }
    val base = listOf(titledBrand, preset.displayNoun).filter { it.isNotBlank() }
        .joinToString(" ").trim()
    val serviceType = attributesRaw["service_type"]?.trim().orEmpty()
    return if (serviceType.isNotEmpty()) "$base - $serviceType" else base
}

/** Web numeric draft fields and labels (preset-item-form.ts:152-160). */
private fun numericError(label: String, raw: String, quantity: Boolean): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null // web NumericField: blank becomes 0
    val parsed = try {
        BigDecimal(text)
    } catch (e: NumberFormatException) {
        return "$label must be a number"
    }
    if (parsed.signum() < 0) return "$label cannot be negative"
    if (quantity) {
        val value = Quantity.parse(text) ?: return "$label must be a number"
        if (value.milli > Quantity.MAX_CATALOG_MILLI) return "$label is too large"
    } else if (catalogPrice(text) == null) return "$label is too large"
    return null
}

private fun isPrintableAscii(value: String): Boolean =
    value.all { it.code in 0x20..0x7E }

/** Raw attribute strings as the Text values T1 validation expects. */
fun attributesRawAsText(raw: Map<String, String>): Map<String, PresetAttributeValue> =
    raw.mapValues { PresetAttributeValue.Text(it.value) }

/**
 * Validate the draft (preset-item-form.ts validateDraft:178-202 plus
 * ItemFormSheet.submit sku/category rules). [validateStock] is false
 * when stock fields are hidden (service preset or tracking off), so a
 * hidden value never blocks a save. Keys mirror web error keys.
 */
fun validateItemFormDraft(
    preset: PresetDefinition?,
    draft: ItemFormDraftState,
    validateStock: Boolean,
): Map<String, String> {
    // A preset with no model field never carries a model (web: modelNo
    // becomes undefined before validateItemDraft).
    val effectiveModelNo = if (preset != null && !preset.hasModelNo) null else draft.modelNo
    val result = PresetValidation.validateItemDraft(
        preset = preset,
        name = draft.name,
        brand = draft.brand,
        modelNo = effectiveModelNo,
        modelNoNotApplicable = draft.modelNoNotApplicable,
        attributes = attributesRawAsText(draft.attributesRaw),
    )
    val errors = LinkedHashMap(result.errors)
    numericError("Cost price", draft.costPriceRaw, quantity = false)?.let {
        errors["costPrice"] = it
    }
    numericError("Selling price", draft.sellingPriceRaw, quantity = false)?.let {
        errors["sellingPrice"] = it
    }
    if (validateStock) {
        numericError("Current stock", draft.currentStockRaw, quantity = true)?.let {
            errors["currentStock"] = it
        }
        numericError("Reorder point", draft.reorderPointRaw, quantity = true)?.let {
            errors["reorderPoint"] = it
        }
    }
    if (draft.sku.isBlank()) errors["sku"] = "SKU is required"
    if (preset == null && draft.categoryId.isBlank()) {
        errors["categoryId"] = "Category is required"
    }
    val barcode = draft.barcode.trim()
    if (barcode.isNotEmpty() && !isPrintableAscii(barcode)) {
        errors["barcode"] = "Barcode must contain only printable ASCII characters."
    }
    return errors
}

/** Normalized validation outcome for the mappers (web validateDraft.normalized). */
private fun normalizedFor(
    preset: PresetDefinition?,
    draft: ItemFormDraftState,
): com.shoppi.model.preset.PresetItemValidationResult {
    val effectiveModelNo = if (preset != null && !preset.hasModelNo) null else draft.modelNo
    return PresetValidation.validateItemDraft(
        preset = preset,
        name = draft.name,
        brand = draft.brand,
        modelNo = effectiveModelNo,
        modelNoNotApplicable = draft.modelNoNotApplicable,
        attributes = attributesRawAsText(draft.attributesRaw),
    )
}

private fun parseQuantityOrZero(raw: String): Quantity {
    val text = raw.trim()
    if (text.isEmpty()) return Quantity(0)
    return requireNotNull(Quantity.parse(text)?.takeIf { it.milli <= Quantity.MAX_CATALOG_MILLI })
}

private fun catalogPrice(text: String): Money? =
    runCatching { Money.fromRupees(text) }.getOrNull()?.takeIf { it.paise in 0..Money.MAX_DOCUMENT_PAISE }

private fun parseMoneyOrZero(raw: String): Money {
    val text = raw.trim()
    if (text.isEmpty()) return Money.ZERO
    return requireNotNull(catalogPrice(text))
}

/** Web toSaveData tracking formula (preset-item-form.ts:216-218). */
fun effectiveStockTracked(preset: PresetDefinition?, draft: ItemFormDraftState): Boolean =
    (preset?.defaultIsStockTracked ?: true) && draft.isStockTracked

fun stockFieldsVisible(preset: PresetDefinition?, draft: ItemFormDraftState): Boolean =
    effectiveStockTracked(preset, draft)

/**
 * Draft to create input (toSaveData:208-242): normalized attributes
 * with a preset, raw Text attributes without one; HSN always Explicit
 * (the form sends a string, and blank-with-preset must stay null in
 * the repository); stock clamps through the parsed quantity.
 */
fun toItemInput(preset: PresetDefinition?, draft: ItemFormDraftState): ItemInput {
    val normalized = normalizedFor(preset, draft)
    val tracked = effectiveStockTracked(preset, draft)
    return ItemInput(
        name = normalized.name,
        brand = normalized.brand.takeIf { it.isNotEmpty() },
        modelNo = normalized.modelNo,
        modelNoNotApplicable = normalized.modelNoNotApplicable,
        categoryId = if (preset != null) null else draft.categoryId.takeIf { it.isNotBlank() },
        presetKey = preset?.key,
        attributes = if (preset != null) normalized.attributes else attributesRawAsText(draft.attributesRaw),
        hsn = HsnInput.Explicit(draft.hsnSac),
        gstRatePercent = draft.gstRatePercent,
        unit = draft.unit.trim().takeIf { it.isNotEmpty() }
            ?: preset?.defaultUnit?.takeIf { it.isNotBlank() } ?: "Nos",
        currentStock = if (tracked) parseQuantityOrZero(draft.currentStockRaw) else Quantity(0),
        reorderPoint = if (tracked) parseQuantityOrZero(draft.reorderPointRaw) else null,
        costPrice = parseMoneyOrZero(draft.costPriceRaw),
        sellingPrice = parseMoneyOrZero(draft.sellingPriceRaw),
        isStockTracked = tracked,
        barcode = draft.barcode.trim().takeIf { it.isNotEmpty() },
        sku = draft.sku.trim(),
        supplierId = draft.supplierId,
    )
}

/**
 * Compare against the opening draft, including parsed quantities and prices.
 * Without a preset, attributes are omitted so a
 * legacy item's stored JSON is never rewritten, category is the
 * picked one, and [keepPresetKey] leaves the stored preset key
 * untouched when the item's preset no longer resolves. A blank
 * presetKey clears the preset (ItemPatch convention).
 */
fun toItemPatch(
    preset: PresetDefinition?,
    draft: ItemFormDraftState,
    presetSwitch: Boolean,
    keepPresetKey: Boolean,
    opened: StockItemEntity,
): ItemPatch {
    val normalized = normalizedFor(preset, draft)
    val before = draftFromItem(opened)
    val modelChanged = draft.modelNo != before.modelNo ||
        draft.modelNoNotApplicable != before.modelNoNotApplicable
    return ItemPatch(
        opened = opened,
        name = normalized.name.takeIf { draft.name != before.name },
        brand = normalized.brand.takeIf { draft.brand != before.brand },
        modelNo = normalized.modelNo.orEmpty().takeIf { modelChanged },
        modelNoNotApplicable = normalized.modelNoNotApplicable.takeIf { modelChanged },
        categoryId = draft.categoryId.takeIf { preset == null && it != before.categoryId },
        presetKey = preset?.key.orEmpty().takeIf { presetSwitch && !keepPresetKey },
        attributes = normalized.attributes.takeIf {
            preset != null && (presetSwitch || draft.attributesRaw != before.attributesRaw)
        },
        hsn = HsnInput.Explicit(draft.hsnSac).takeIf { draft.hsnSac != before.hsnSac },
        gstRatePercent = draft.gstRatePercent.takeIf { it != before.gstRatePercent },
        unit = (draft.unit.trim().takeIf { it.isNotEmpty() }
            ?: preset?.defaultUnit?.takeIf { it.isNotBlank() } ?: "Nos").takeIf { draft.unit != before.unit },
        currentStock = draft.currentStockRaw.takeIf { stockFieldsVisible(preset, draft) }
            ?.let(::parseQuantityOrZero)?.takeIf { it.milli != opened.currentStockMilli },
        reorderPoint = draft.reorderPointRaw.takeIf { stockFieldsVisible(preset, draft) }
            ?.let(::parseQuantityOrZero)?.takeIf { it.milli != opened.reorderPointMilli },
        costPrice = parseMoneyOrZero(draft.costPriceRaw).takeIf { it.paise != opened.costPricePaise },
        sellingPrice = parseMoneyOrZero(draft.sellingPriceRaw).takeIf { it.paise != opened.sellingPricePaise },
        isStockTracked = effectiveStockTracked(preset, draft).takeIf { it != before.isStockTracked },
        barcode = draft.barcode.takeIf { it != before.barcode },
        sku = draft.sku.trim().takeIf { it != before.sku },
        supplier = if (draft.supplierId == before.supplierId) SupplierInput.Omitted
            else SupplierInput.Explicit(draft.supplierId),
        presetSwitch = presetSwitch,
    )
}

