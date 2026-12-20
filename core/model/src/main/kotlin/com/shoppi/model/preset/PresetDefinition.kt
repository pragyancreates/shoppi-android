
package com.shoppi.model.preset

import java.util.Locale

/** Mirrors PresetFieldType in web src/lib/presets/types.ts:20. */
enum class PresetFieldType {
    TEXT,
    NUMBER,
    SELECT,
    BOOLEAN,
}

/**
 * One attribute definition on a preset; mirrors web PresetField
 * (src/lib/presets/types.ts:23-30). No field is ever required.
 * [options] is empty for non-select fields and [unit]/[placeholder]
 * are null when the web definition omits them.
 */
data class PresetFieldDef(
    val key: String,
    val label: String,
    val type: PresetFieldType,
    val unit: String? = null,
    val options: List<String> = emptyList(),
    val placeholder: String? = null,
)

/**
 * Field-for-field port of web Preset (src/lib/presets/types.ts:55-75).
 * Two deliberate renames/shapes: web defaultGst (a percent number) is
 * [defaultGstPercent], and a blank web defaultHsn is stored as null
 * instead of an empty string (the registry asset never emits blank).
 */
data class PresetDefinition(
    val key: String,
    val label: String,
    val displayNoun: String,
    val shopType: String,
    val group: String,
    val categorySlug: String,
    val aliases: List<String>,
    val keywords: List<String>,
    val fields: List<PresetFieldDef>,
    val hasBrand: Boolean,
    val hasModelNo: Boolean,
    val modelNoRequired: Boolean,
    val defaultHsn: String?,
    val defaultGstPercent: Int,
    val defaultUnit: String,
    val defaultIsStockTracked: Boolean,
    val keyFields: List<String>,
)

private fun presetSearchTerms(preset: PresetDefinition): List<String> =
    listOf(preset.label, preset.displayNoun) + preset.aliases + preset.keywords

private fun tokenizePresetTerm(value: String): List<String> =
    value.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

/**
 * Preset picker search over label, display noun, aliases, and keywords,
 * following the web token rules (src/lib/presets/index.ts:160-168):
 * queries shorter than four characters must equal whole tokens, while
 * longer queries match as substrings. Group and shop-type labels are
 * never searched (M8 spec and Plan 07 Task 1); note the web matcher
 * additionally includes group/shop-type labels for queries of four or
 * more characters (index.ts:139-145,167), which this port deliberately
 * omits per the spec wording. Input (registry) order is preserved;
 * enabled-first ranking is a picker concern layered on top.
 */
fun searchPresets(query: String, presets: List<PresetDefinition>): List<PresetDefinition> {
    val normalizedQuery = query.trim().lowercase(Locale.ROOT)
    if (normalizedQuery.isEmpty()) return presets
    if (normalizedQuery.length < 4) {
        return presets.filter { preset ->
            val tokens = presetSearchTerms(preset).flatMap { tokenizePresetTerm(it) }.toSet()
            normalizedQuery.split(Regex("\\s+")).filter { it.isNotEmpty() }.all { tokens.contains(it) }
        }
    }
    return presets.filter { preset ->
        presetSearchTerms(preset).joinToString(" ").lowercase(Locale.ROOT).contains(normalizedQuery)
    }
}
