
package com.shoppi.model.preset

import com.shoppi.model.Quantity
import java.util.Locale

/** Result of normalizing one attribute value: either a value or a web-worded error. */
data class NormalizedAttribute(
    val value: PresetAttributeValue?,
    val error: String?,
)

/**
 * Normalized outcome of validateItemDraft, mirroring web
 * ItemValidationResult.normalized (src/lib/presets/validation.ts:124-128).
 * [errors] is keyed by "name", "modelNo", or "attributes.<fieldKey>".
 * For a legacy (null) preset [attributes] is empty: legacy attributes
 * are preserved by callers, never rewritten from this result.
 */
data class PresetItemValidationResult(
    val errors: Map<String, String>,
    val name: String,
    val brand: String,
    val modelNo: String?,
    val modelNoNotApplicable: Boolean,
    val attributes: Map<String, PresetAttributeValue>,
) {
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Half-filled custom preset editor field; mirrors the web
 * Partial<PresetField> draft (custom-preset-validation.ts:26-37),
 * with the web type strings mapped to [PresetFieldType].
 */
data class CustomPresetFieldDraft(
    val key: String?,
    val label: String?,
    val type: PresetFieldType?,
    val unit: String? = null,
    val options: List<String>? = null,
    val placeholder: String? = null,
)

/** Custom preset editor input; mirrors web CustomPresetDraft with GST as a percent int. */
data class CustomPresetDraftInput(
    val label: String?,
    val categoryId: String?,
    val fields: List<CustomPresetFieldDraft>,
    val defaultHsn: String?,
    val defaultGstPercent: Int?,
    val defaultUnit: String?,
    val defaultIsStockTracked: Boolean = true,
    val hasModelNo: Boolean = false,
)

/**
 * Web preset validation ports: validateItemDraft
 * (src/lib/presets/validation.ts:102-129), the preset-flow wrapper
 * rules in validateDraft (src/lib/preset-item-form.ts:178-202), and
 * validateCustomPreset (src/lib/presets/custom-preset-validation.ts).
 * Error strings mirror the web messages verbatim.
 */
object PresetValidation {

    /** Web MAX_TEXT_LENGTH (validation.ts:9). */
    const val MAX_TEXT_LENGTH = 120

    /** Web NAME_MODEL_ERROR (validation.ts:12). */
    const val NAME_MODEL_ERROR = "Name must not contain the model number"

    /** Web CUSTOM_PRESET_MAX_FIELDS (custom-preset-validation.ts:8). */
    const val CUSTOM_PRESET_MAX_FIELDS = 12

    /** Web CUSTOM_PRESET_MAX_LABEL (custom-preset-validation.ts:9). */
    const val CUSTOM_PRESET_MAX_LABEL = 60

    /** Web CUSTOM_PRESET_MIN_OPTIONS (custom-preset-validation.ts:10). */
    const val CUSTOM_PRESET_MIN_OPTIONS = 2

    /** Web CUSTOM_PRESET_MAX_OPTIONS (custom-preset-validation.ts:11). */
    const val CUSTOM_PRESET_MAX_OPTIONS = 20

    /** Item columns a preset attribute would collide with (custom-preset-validation.ts:20). */
    val RESERVED_FIELD_KEYS: Set<String> = setOf("brand", "model_no", "modelno", "name", "sku")

    /**
     * Canonical stored form of a field key; port of web
     * normalizePresetFieldKey (custom-preset-validation.ts:55-62):
     * lowercase, trim, non [a-z0-9] runs become underscores, edge
     * underscores stripped, sliced to 40 chars.
     */
    fun normalizePresetFieldKey(value: String): String =
        value.lowercase(Locale.ROOT).trim()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)

    /**
     * Normalize a typed attribute value against its field, applying
     * the web normalizeField rules (validation.ts:61-95): values are
     * trimmed, blank means absent, text longer than 120 trimmed
     * chars errors, numbers must be non-negative, selects must be
     * exact (case-sensitive) option members, and booleans accept
     * the web string forms. A Text value for any field type goes
     * through the raw string rules first, mirroring web form drafts
     * where every value arrives as a string.
     */
    fun normalizeField(field: PresetFieldDef, value: PresetAttributeValue?): NormalizedAttribute {
        if (value == null) return NormalizedAttribute(null, null)
        return when (value) {
            is PresetAttributeValue.Text -> normalizeRawField(field, value.value)
            is PresetAttributeValue.Number -> when (field.type) {
                PresetFieldType.NUMBER ->
                    if (value.value.milli < 0) {
                        NormalizedAttribute(null, "Enter a valid " + field.label)
                    } else {
                        NormalizedAttribute(value, null)
                    }
                PresetFieldType.TEXT -> NormalizedAttribute(null, "Enter a valid " + field.label)
                PresetFieldType.SELECT, PresetFieldType.BOOLEAN ->
                    NormalizedAttribute(null, "Choose a valid " + field.label)
            }
            is PresetAttributeValue.Bool -> when (field.type) {
                PresetFieldType.BOOLEAN -> NormalizedAttribute(value, null)
                PresetFieldType.TEXT, PresetFieldType.NUMBER ->
                    NormalizedAttribute(null, "Enter a valid " + field.label)
                PresetFieldType.SELECT -> NormalizedAttribute(null, "Choose a valid " + field.label)
            }
        }
    }

    /**
     * Normalize a raw string draft value, porting web normalizeField
     * over string inputs (validation.ts:61-95). Numbers parse through
     * [Quantity.parse], so values finer than milli precision (more
     * than 3 decimal places) are rejected where web would accept a
     * floating point result; the platform quantity type cannot
     * represent them.
     */
    fun normalizeRawField(field: PresetFieldDef, raw: String?): NormalizedAttribute {
        if (raw == null) return NormalizedAttribute(null, null)
        return when (field.type) {
            PresetFieldType.BOOLEAN -> {
                val text = raw.trim().lowercase(Locale.ROOT)
                when {
                    text.isEmpty() -> NormalizedAttribute(null, null)
                    text == "yes" || text == "true" || text == "1" ->
                        NormalizedAttribute(PresetAttributeValue.Bool(true), null)
                    text == "no" || text == "false" || text == "0" ->
                        NormalizedAttribute(PresetAttributeValue.Bool(false), null)
                    else -> NormalizedAttribute(null, "Choose a valid " + field.label)
                }
            }
            PresetFieldType.NUMBER -> {
                val text = raw.trim()
                if (text.isEmpty()) {
                    NormalizedAttribute(null, null)
                } else {
                    val quantity = Quantity.parse(text)
                    if (quantity == null) {
                        NormalizedAttribute(null, "Enter a valid " + field.label)
                    } else {
                        NormalizedAttribute(PresetAttributeValue.Number(quantity), null)
                    }
                }
            }
            PresetFieldType.SELECT -> {
                val text = raw.trim()
                if (text.isEmpty()) {
                    NormalizedAttribute(null, null)
                } else if (!field.options.contains(text)) {
                    NormalizedAttribute(null, "Choose a valid " + field.label)
                } else {
                    NormalizedAttribute(PresetAttributeValue.Text(text), null)
                }
            }
            PresetFieldType.TEXT -> {
                val text = raw.trim()
                if (text.isEmpty()) {
                    NormalizedAttribute(null, null)
                } else if (text.length > MAX_TEXT_LENGTH) {
                    NormalizedAttribute(
                        null,
                        field.label + " must be " + MAX_TEXT_LENGTH + " characters or fewer",
                    )
                } else {
                    NormalizedAttribute(PresetAttributeValue.Text(text), null)
                }
            }
        }
    }

    /**
     * Validate an item draft against a preset, or the legacy rules
     * when [preset] is null. Name is always required (trimmed). The
     * model is required only when the preset requires it and it was
     * not waived; a preset without a model field forces the model to
     * null and not-applicable. The clean-name rule (name must not
     * contain the model as a whole token) applies in the preset flow
     * only; legacy items are exempt (preset-item-form.ts:173-194).
     * Undeclared attributes are dropped from the normalized result.
     */
    fun validateItemDraft(
        preset: PresetDefinition?,
        name: String?,
        brand: String?,
        modelNo: String?,
        modelNoNotApplicable: Boolean,
        attributes: Map<String, PresetAttributeValue>,
    ): PresetItemValidationResult {
        val errors = LinkedHashMap<String, String>()
        val trimmedName = name?.trim().orEmpty()
        val trimmedBrand = brand?.trim().orEmpty()
        val effectiveNotApplicable = modelNoNotApplicable || (preset != null && !preset.hasModelNo)
        val effectiveModelNo = if (effectiveNotApplicable) {
            null
        } else {
            modelNo?.trim()?.takeIf { it.isNotEmpty() }
        }

        val normalizedAttributes = LinkedHashMap<String, PresetAttributeValue>()
        if (preset != null) {
            for (field in preset.fields) {
                val normalized = normalizeField(field, attributes[field.key])
                if (normalized.error != null) {
                    errors["attributes." + field.key] = normalized.error
                } else if (normalized.value != null) {
                    normalizedAttributes[field.key] = normalized.value
                }
            }
        }

        if (trimmedName.isEmpty()) {
            errors["name"] = "Name is required"
        }
        if (preset != null && preset.modelNoRequired && !effectiveNotApplicable && effectiveModelNo == null) {
            errors["modelNo"] = "Model number is required"
        }
        if (
            preset != null && trimmedName.isNotEmpty() && effectiveModelNo != null &&
            containsModelAsWholeToken(trimmedName, effectiveModelNo)
        ) {
            errors["name"] = NAME_MODEL_ERROR
        }

        return PresetItemValidationResult(
            errors = errors,
            name = trimmedName,
            brand = trimmedBrand,
            modelNo = effectiveModelNo,
            modelNoNotApplicable = effectiveNotApplicable,
            attributes = normalizedAttributes,
        )
    }

    /** Delegates to the top-level [needsDetails] predicate for discoverability on this object. */
    fun needsDetails(
        preset: PresetDefinition?,
        attrs: Map<String, PresetAttributeValue>,
        modelNo: String?,
        modelNoNotApplicable: Boolean,
        needsReviewFlag: Boolean,
    ): Boolean = com.shoppi.model.preset.needsDetails(
        preset = preset,
        attrs = attrs,
        modelNo = modelNo,
        modelNoNotApplicable = modelNoNotApplicable,
        needsReviewFlag = needsReviewFlag,
    )

    /**
     * Validate the custom preset editor input, returning web-worded
     * messages (custom-preset-validation.ts validateCustomPreset):
     * label required and at most 60 chars, category required, GST
     * between 0 and 28, default unit required, 1-12 fields, and per
     * field: label required, canonical snake_case unique
     * non-reserved keys, a valid type, and 2-20 non-blank options
     * for selects. Blank HSN is allowed and never errors.
     */
    fun validateCustomPresetInput(input: CustomPresetDraftInput): List<String> {
        val errors = mutableListOf<String>()

        val label = input.label?.trim().orEmpty()
        if (label.isEmpty()) {
            errors.add("Label is required")
        } else if (label.length > CUSTOM_PRESET_MAX_LABEL) {
            errors.add("Label must be " + CUSTOM_PRESET_MAX_LABEL + " characters or fewer")
        }

        if (input.categoryId.isNullOrBlank()) {
            errors.add("Category is required")
        }

        val gst = input.defaultGstPercent
        if (gst == null || gst < 0 || gst > 28) {
            errors.add("GST must be between 0 and 28")
        }

        if (input.defaultUnit.isNullOrBlank()) {
            errors.add("Default unit is required")
        }

        val fields = input.fields
        if (fields.isEmpty()) {
            errors.add("Add at least one field")
        } else if (fields.size > CUSTOM_PRESET_MAX_FIELDS) {
            errors.add("Use at most " + CUSTOM_PRESET_MAX_FIELDS + " fields")
        }

        val seenKeys = mutableSetOf<String>()
        for (field in fields) {
            validateCustomPresetField(field, seenKeys, errors)
        }

        return errors
    }

    private fun validateCustomPresetField(
        field: CustomPresetFieldDraft,
        seenKeys: MutableSet<String>,
        errors: MutableList<String>,
    ) {
        if (field.label.isNullOrBlank()) {
            errors.add("Field label is required")
        }

        val key = field.key?.trim().orEmpty()
        if (key.isEmpty()) {
            errors.add("Field key is required")
        } else {
            val normalized = normalizePresetFieldKey(key)
            when {
                normalized.isEmpty() || normalized != key ->
                    errors.add("Use lowercase letters, numbers, and underscores")
                RESERVED_FIELD_KEYS.contains(normalized) ->
                    errors.add("\"" + key + "\" is reserved for an item column")
                seenKeys.contains(normalized) ->
                    errors.add("Field keys must be unique")
                else -> seenKeys.add(normalized)
            }
        }

        val type = field.type
        if (type == null) {
            errors.add("Choose text, number, select, or yes/no")
            return
        }

        if (type == PresetFieldType.SELECT) {
            val options = field.options ?: emptyList()
            if (options.size < CUSTOM_PRESET_MIN_OPTIONS || options.size > CUSTOM_PRESET_MAX_OPTIONS) {
                errors.add(
                    "Add " + CUSTOM_PRESET_MIN_OPTIONS + "–" + CUSTOM_PRESET_MAX_OPTIONS + " options",
                )
            } else if (options.any { it.isBlank() }) {
                errors.add("Options cannot be blank")
            }
        }
    }

    /**
     * True when [name] contains [modelNo] as a whole token (web
     * containsModel, validation.ts:23-28): a case-insensitive,
     * literal match bounded by start/end or a non [a-z0-9] character.
     */
    private fun containsModelAsWholeToken(name: String, modelNo: String): Boolean {
        val haystack = name.lowercase(Locale.ROOT)
        val needle = modelNo.lowercase(Locale.ROOT)
        if (needle.isEmpty()) return false
        var fromIndex = 0
        while (true) {
            val index = haystack.indexOf(needle, fromIndex)
            if (index < 0) return false
            val beforeOk = index == 0 || !isAsciiLetterOrDigit(haystack[index - 1])
            val afterIndex = index + needle.length
            val afterOk = afterIndex >= haystack.length || !isAsciiLetterOrDigit(haystack[afterIndex])
            if (beforeOk && afterOk) return true
            fromIndex = index + 1
        }
    }

    private fun isAsciiLetterOrDigit(char: Char): Boolean =
        (char in 'a'..'z') || (char in '0'..'9')
}
