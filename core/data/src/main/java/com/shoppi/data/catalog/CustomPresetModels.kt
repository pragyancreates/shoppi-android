package com.shoppi.data.catalog

import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.model.preset.PresetFieldDef

/**
 * Create/clone input for a company custom preset, mirroring web
 * CustomPresetInput (src/lib/company-presets.ts:40-50) with the web
 * `defaultGst` percent renamed to [defaultGstPercent] (T1 convention).
 * [categoryId] is required by validation and must name a live category
 * of the company (web editor requires an existing category; the write
 * layer at src/lib/company-preset-writes.ts:14-28 then trims the label,
 * stores a blank HSN as null, and defaults a blank unit to "Nos" —
 * the unit fallback is unreachable here because validation rejects a
 * blank unit first, mirroring the web editor's validate-before-save).
 */
data class CustomPresetInput(
    val label: String,
    val basePresetKey: String?,
    val fields: List<PresetFieldDef>,
    val defaultHsn: String?,
    val defaultGstPercent: Int,
    val defaultUnit: String,
    val defaultIsStockTracked: Boolean,
    val hasModelNo: Boolean,
    val categoryId: String,
)

/**
 * Edit patch with web Partial<CustomPresetInput> semantics
 * (src/lib/company-preset-writes.ts:33-48): a null field is untouched,
 * only present fields are applied, and the preset key/company never
 * change (there is deliberately no key field). Two deliberate clear
 * signals, recorded: a present blank [defaultHsn] clears the stored
 * HSN to null (web patch stores `trim() || null`), and a present blank
 * [basePresetKey] clears provenance to null. A present blank
 * [categoryId]/[label]/[defaultUnit] fails merged re-validation with
 * the web messages instead of reaching the write-layer fallbacks.
 * `isActive` is not patchable (web patch has no such key); archive and
 * restore own it.
 */
data class CustomPresetPatch(
    val label: String? = null,
    val basePresetKey: String? = null,
    val fields: List<PresetFieldDef>? = null,
    val defaultHsn: String? = null,
    val defaultGstPercent: Int? = null,
    val defaultUnit: String? = null,
    val defaultIsStockTracked: Boolean? = null,
    val hasModelNo: Boolean? = null,
    val categoryId: String? = null,
)

/**
 * Result of a custom-preset mutation, following [ItemResult]/[CatalogResult]
 * conventions. [Failure.errors] carries every web validation message;
 * [Failure.message] is the first of them.
 */
sealed interface CustomPresetResult {
    data class Success(val preset: CompanyCustomPresetEntity) : CustomPresetResult

    data class Failure(
        val reason: CatalogFailure,
        val message: String,
        val errors: List<String> = emptyList(),
    ) : CustomPresetResult
}