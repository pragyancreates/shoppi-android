
package com.shoppi.model.preset

/**
 * Missing preset inputs for an item, mirroring web missingFields
 * (src/lib/presets/validation.ts:145-155): the model number first
 * (when the preset has one, it was not waived, and it is blank),
 * then blank attribute fields in preset declaration order.
 */
fun presetMissingFields(
    preset: PresetDefinition,
    attributes: Map<String, PresetAttributeValue>,
    modelNo: String?,
    modelNoNotApplicable: Boolean,
): List<String> {
    val missing = mutableListOf<String>()
    if (preset.hasModelNo && !modelNoNotApplicable && modelNo.isNullOrBlank()) {
        missing.add("modelNo")
    }
    for (field in preset.fields) {
        if (isMissingAttribute(attributes[field.key])) {
            missing.add(field.key)
        }
    }
    return missing
}

/** The subset of [presetMissingFields] that drives the badge; web missingKeyFields (validation.ts:158-161). */
fun presetMissingKeyFields(
    preset: PresetDefinition,
    attributes: Map<String, PresetAttributeValue>,
    modelNo: String?,
    modelNoNotApplicable: Boolean,
): List<String> {
    val keyFields = preset.keyFields.toSet()
    return presetMissingFields(preset, attributes, modelNo, modelNoNotApplicable)
        .filter { keyFields.contains(it) }
}

/**
 * The "Needs details" predicate, verbatim from web needsDetailsFor
 * (src/lib/presets/validation.ts:173-181; audit 04 section 1.6):
 * true when the item is flagged for review, or any preset key field
 * is missing, or a required model number was neither entered nor
 * waived. Legacy items without a preset flag only via the review
 * flag. Optional (non-key) fields never flag an item.
 */
fun needsDetails(
    preset: PresetDefinition?,
    attrs: Map<String, PresetAttributeValue>,
    modelNo: String?,
    modelNoNotApplicable: Boolean,
    needsReviewFlag: Boolean,
): Boolean {
    if (needsReviewFlag) return true
    if (preset == null) return false
    if (presetMissingKeyFields(preset, attrs, modelNo, modelNoNotApplicable).isNotEmpty()) return true
    return preset.modelNoRequired && !modelNoNotApplicable && modelNo.isNullOrBlank()
}

/**
 * Web isBlank (validation.ts:137-142) over the typed value: absent
 * and blank text are missing; numbers are finite by construction
 * (a milli Long cannot be non-finite) and booleans are never blank,
 * so Number(0) and Bool(false) both count as present.
 */
private fun isMissingAttribute(value: PresetAttributeValue?): Boolean = when (value) {
    null -> true
    is PresetAttributeValue.Text -> value.value.isBlank()
    is PresetAttributeValue.Number -> false
    is PresetAttributeValue.Bool -> false
}
