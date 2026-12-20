package com.shoppi.feature.catalog.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shoppi.data.catalog.CustomPresetInput
import com.shoppi.data.catalog.CustomPresetPatch
import com.shoppi.data.catalog.CustomPresetResult
import com.shoppi.data.catalog.PresetFieldCodec
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import com.shoppi.model.preset.PresetValidation
import kotlinx.coroutines.launch

/** One editable custom-preset field row (web CustomPresetFieldDraft). */
data class CustomPresetFieldDraftUi(
    val id: String,
    val key: String,
    val label: String,
    val type: PresetFieldType,
    val unit: String,
    val options: String,
    val keyEdited: Boolean = false,
)

/**
 * Split a comma-separated option list (custom-preset-fields.ts
 * splitFieldOptions): blanks are only dropped at the end so an empty
 * middle option still fails validation.
 */
fun splitCustomFieldOptions(value: String, keepBlank: Boolean): List<String> {
    val parts = value.split(",").map { it.trim() }.toMutableList()
    while (parts.isNotEmpty() && parts.last().isEmpty()) parts.removeAt(parts.lastIndex)
    return if (keepBlank) parts else parts.filter { it.isNotEmpty() }
}

/** `Watts (W)` -> `watts_w`, falling back to "field" (custom-preset-fields.ts). */
fun customFieldKeyFor(label: String): String =
    PresetValidation.normalizePresetFieldKey(label).ifEmpty { "field" }

/**
 * Custom preset editor state (web CustomPresetDialog + CustomPresetBasics
 * + CustomPresetFieldsEditor + CustomPresetToggles). Keyed validation
 * mirrors web validateCustomPreset (custom-preset-validation.ts) over
 * the converted field drafts, with T1's messages and limits.
 */
class CustomPresetEditorState(
    val initialCustom: CompanyCustomPresetEntity?,
    private val systemPresets: List<PresetDefinition>,
) {
    val isEdit: Boolean = initialCustom != null

    var label by mutableStateOf(initialCustom?.label ?: "")
    var categoryId by mutableStateOf(initialCustom?.categoryId ?: "")
    var cloneKey by mutableStateOf("")
    var hsn by mutableStateOf(initialCustom?.defaultHsn ?: "")
    var gstRaw by mutableStateOf((initialCustom?.defaultGstPercent ?: 18).toString())
    var unit by mutableStateOf(initialCustom?.defaultUnit ?: "Nos")
    var stockTracked by mutableStateOf(initialCustom?.defaultIsStockTracked ?: true)
    var hasModelNo by mutableStateOf(initialCustom?.hasModelNo ?: false)
    var fields by mutableStateOf(
        initialCustom?.let { presetDraftsFrom(PresetFieldCodec.decode(it.fieldsJson)) }
            ?: emptyList(),
    )
    var keyedErrors by mutableStateOf<Map<String, String>>(emptyMap())
    var formError by mutableStateOf<String?>(null)
    var saving by mutableStateOf(false)
    var confirmArchiveOpen by mutableStateOf(false)
    var currentIsActive by mutableStateOf(initialCustom?.isActive ?: true)
    var editedSinceClone by mutableStateOf(false)
        private set

    private var fieldCounter = fields.size

    private fun nextFieldId(): String = "field-${++fieldCounter}"

    private fun presetDraftsFrom(defs: List<PresetFieldDef>): List<CustomPresetFieldDraftUi> =
        defs.map { def ->
            CustomPresetFieldDraftUi(
                id = nextFieldId(),
                key = def.key,
                label = def.label,
                type = def.type,
                unit = def.unit ?: "",
                options = def.options.joinToString(", "),
                keyEdited = true,
            )
        }

    private fun markEditedSinceClone() {
        if (!isEdit && cloneKey.isNotEmpty()) editedSinceClone = true
    }

    fun updateLabel(value: String) {
        label = value
        markEditedSinceClone()
    }

    fun updateCategoryId(value: String) {
        categoryId = value
    }

    fun updateHsn(value: String) {
        hsn = value
        markEditedSinceClone()
    }

    fun updateGstRaw(value: String) {
        gstRaw = value
        markEditedSinceClone()
    }

    fun updateUnit(value: String) {
        unit = value
        markEditedSinceClone()
    }

    fun updateStockTracked(value: Boolean) {
        stockTracked = value
        markEditedSinceClone()
    }

    fun updateHasModelNo(value: Boolean) {
        hasModelNo = value
        markEditedSinceClone()
    }

    /**
     * Clone-from picker (CustomPresetDialog.applyClone): choosing a
     * source fills label "Copy of {X}", clears the category, copies
     * fields/defaults/toggles; choosing none clears label and fields.
     */
    fun selectClone(key: String) {
        if (key.isEmpty()) {
            cloneKey = ""
            label = ""
            fields = emptyList()
            editedSinceClone = false
            keyedErrors = emptyMap()
            return
        }
        val source = systemPresets.firstOrNull { it.key == key } ?: return
        cloneKey = key
        label = "Copy of ${source.label}"
        categoryId = ""
        hsn = source.defaultHsn ?: ""
        gstRaw = source.defaultGstPercent.toString()
        unit = source.defaultUnit
        fields = presetDraftsFrom(source.fields)
        stockTracked = source.defaultIsStockTracked
        hasModelNo = source.hasModelNo
        editedSinceClone = false
        keyedErrors = emptyMap()
    }

    /** Save routing: an untouched clone goes through cloneFromSystem. */
    fun shouldCloneDirectly(): Boolean =
        !isEdit && cloneKey.isNotEmpty() && !editedSinceClone

    fun addField() {
        if (fields.size >= PresetValidation.CUSTOM_PRESET_MAX_FIELDS) return
        fields = fields + CustomPresetFieldDraftUi(
            id = nextFieldId(), key = "", label = "",
            type = PresetFieldType.TEXT, unit = "", options = "",
        )
        markEditedSinceClone()
    }

    fun removeFieldAt(index: Int) {
        if (index !in fields.indices) return
        fields = fields.filterIndexed { i, _ -> i != index }
        markEditedSinceClone()
    }

    private fun updateFieldAt(index: Int, transform: (CustomPresetFieldDraftUi) -> CustomPresetFieldDraftUi) {
        if (index !in fields.indices) return
        fields = fields.mapIndexed { i, field -> if (i == index) transform(field) else field }
        markEditedSinceClone()
    }

    fun updateFieldLabel(index: Int, value: String) {
        updateFieldAt(index) { field ->
            field.copy(
                label = value,
                key = if (!field.keyEdited && value.trim().isNotEmpty()) {
                    customFieldKeyFor(value)
                } else {
                    field.key
                },
            )
        }
    }

    fun updateFieldKey(index: Int, value: String) {
        updateFieldAt(index) { it.copy(key = value, keyEdited = true) }
    }

    /** Blur normalization (CustomPresetFieldsEditor onBlur). */
    fun normalizeFieldKeyAt(index: Int) {
        if (index !in fields.indices) return
        val normalized = PresetValidation.normalizePresetFieldKey(fields[index].key)
        if (normalized.isNotEmpty() && normalized != fields[index].key) {
            fields = fields.mapIndexed { i, field ->
                if (i == index) field.copy(key = normalized) else field
            }
        }
    }

    fun updateFieldType(index: Int, type: PresetFieldType) {
        updateFieldAt(index) { it.copy(type = type) }
    }

    fun updateFieldUnit(index: Int, value: String) {
        updateFieldAt(index) { it.copy(unit = value) }
    }

    fun updateFieldOptions(index: Int, value: String) {
        updateFieldAt(index) { it.copy(options = value) }
    }

    private fun draftToPresetField(
        draft: CustomPresetFieldDraftUi,
        keepBlankOptions: Boolean,
    ): PresetFieldDef = PresetFieldDef(
        key = PresetValidation.normalizePresetFieldKey(draft.key),
        label = draft.label.trim(),
        type = draft.type,
        unit = if (draft.type == PresetFieldType.NUMBER && draft.unit.trim().isNotEmpty()) {
            draft.unit.trim()
        } else {
            null
        },
        options = if (draft.type == PresetFieldType.SELECT) {
            splitCustomFieldOptions(draft.options, keepBlankOptions)
        } else {
            emptyList()
        },
    )

    /**
     * Keyed validation mirroring web validateCustomPreset over the
     * converted drafts (CustomPresetDialog.save): label/category/GST/
     * unit scalars, 1-12 fields, per-field label/key/type/options.
     */
    fun keyedValidation(): Map<String, String> {
        val errors = LinkedHashMap<String, String>()
        val trimmedLabel = label.trim()
        if (trimmedLabel.isEmpty()) {
            errors["label"] = "Label is required"
        } else if (trimmedLabel.length > PresetValidation.CUSTOM_PRESET_MAX_LABEL) {
            errors["label"] =
                "Label must ${PresetValidation.CUSTOM_PRESET_MAX_LABEL} characters or fewer"
        }
        if (categoryId.isBlank()) errors["categoryId"] = "Category is required"
        val gst = gstRaw.trim().toIntOrNull()
        if (gst == null || gst < 0 || gst > 28) {
            errors["defaultGst"] = "GST must be between 0 and 28"
        }
        if (unit.isBlank()) errors["defaultUnit"] = "Default unit is required"

        val converted = fields.map { draftToPresetField(it, keepBlankOptions = true) }
        if (converted.isEmpty()) {
            errors["fields"] = "Add at least one field"
        } else if (converted.size > PresetValidation.CUSTOM_PRESET_MAX_FIELDS) {
            errors["fields"] = "Use at most ${PresetValidation.CUSTOM_PRESET_MAX_FIELDS} fields"
        }
        val seenKeys = mutableSetOf<String>()
        converted.forEachIndexed { index, field ->
            val prefix = "fields.$index"
            if (field.label.isEmpty()) {
                errors["$prefix.label"] = "Field label is required"
            }
            val key = field.key
            if (key.isEmpty()) {
                errors["$prefix.key"] = "Field key is required"
            } else {
                val normalized = PresetValidation.normalizePresetFieldKey(key)
                when {
                    normalized.isEmpty() || normalized != key ->
                        errors["$prefix.key"] = "Use lowercase letters, numbers, and underscores"
                    PresetValidation.RESERVED_FIELD_KEYS.contains(normalized) ->
                        errors["$prefix.key"] = "\"$key\" is reserved for an item column"
                    seenKeys.contains(normalized) ->
                        errors["$prefix.key"] = "Field keys must be unique"
                    else -> seenKeys.add(normalized)
                }
            }
            if (field.type == PresetFieldType.SELECT) {
                val options = field.options
                if (options.size < PresetValidation.CUSTOM_PRESET_MIN_OPTIONS ||
                    options.size > PresetValidation.CUSTOM_PRESET_MAX_OPTIONS
                ) {
                    errors["$prefix.options"] =
                        "Add ${PresetValidation.CUSTOM_PRESET_MIN_OPTIONS}–${PresetValidation.CUSTOM_PRESET_MAX_OPTIONS} options"
                } else if (options.any { it.isBlank() }) {
                    errors["$prefix.options"] = "Options cannot be blank"
                }
            }
        }
        return errors
    }

    fun validate(): Boolean {
        keyedErrors = keyedValidation()
        return keyedErrors.isEmpty()
    }

    private fun saveFields(): List<PresetFieldDef> =
        fields.map { draftToPresetField(it, keepBlankOptions = false) }

    private fun gstPercentOrFallback(): Int = gstRaw.trim().toIntOrNull() ?: 18

    fun buildInput(): CustomPresetInput = CustomPresetInput(
        label = label.trim(),
        basePresetKey = if (isEdit) {
            initialCustom?.basePresetKey
        } else {
            cloneKey.takeIf { it.isNotEmpty() }
        },
        fields = saveFields(),
        defaultHsn = hsn.trim().takeIf { it.isNotEmpty() },
        defaultGstPercent = gstPercentOrFallback(),
        defaultUnit = unit.trim(),
        defaultIsStockTracked = stockTracked,
        hasModelNo = hasModelNo,
        categoryId = categoryId,
    )

    fun buildPatch(): CustomPresetPatch = CustomPresetPatch(
        label = label,
        basePresetKey = initialCustom?.basePresetKey ?: "",
        fields = saveFields(),
        defaultHsn = hsn,
        defaultGstPercent = gstPercentOrFallback(),
        defaultUnit = unit,
        defaultIsStockTracked = stockTracked,
        hasModelNo = hasModelNo,
        categoryId = categoryId,
    )
}

private fun customFieldTypeLabel(type: PresetFieldType): String = when (type) {
    PresetFieldType.TEXT -> "Text"
    PresetFieldType.NUMBER -> "Number"
    PresetFieldType.SELECT -> "Select"
    PresetFieldType.BOOLEAN -> "Yes / No"
}

/**
 * Custom preset editor sheet (web CustomPresetDialog): create, clone,
 * and edit share this sheet; archive/restore actions live in edit
 * mode with the web confirm copy (usePresetSettings.ts:112-131).
 */
@Composable
fun CustomPresetEditorSheet(
    categories: List<CategoryEntity>,
    systemPresets: List<PresetDefinition>,
    initialCustom: CompanyCustomPresetEntity?,
    onDismiss: () -> Unit,
    onSaved: (CompanyCustomPresetEntity) -> Unit,
    createCustom: suspend (CustomPresetInput) -> CustomPresetResult,
    cloneCustom: suspend (systemKey: String, newLabel: String?, categoryId: String) -> CustomPresetResult,
    updateCustom: suspend (String, CustomPresetPatch) -> CustomPresetResult,
    archiveCustom: suspend (String) -> CustomPresetResult,
    restoreCustom: suspend (String) -> CustomPresetResult,
    modifier: Modifier = Modifier,
) {
    val state = remember(initialCustom?.id, initialCustom?.key) {
        CustomPresetEditorState(initialCustom, systemPresets)
    }
    val scope = rememberCoroutineScope()

    fun doSave() {
        if (state.saving) return
        if (!state.validate()) {
            state.formError = "Fix the highlighted fields before saving."
            return
        }
        state.formError = null
        scope.launch {
            state.saving = true
            val result: CustomPresetResult = when {
                state.isEdit -> updateCustom(initialCustom!!.id, state.buildPatch())
                state.shouldCloneDirectly() -> cloneCustom(
                    state.cloneKey, state.label, state.categoryId,
                )
                else -> createCustom(state.buildInput())
            }
            state.saving = false
            when (result) {
                is CustomPresetResult.Success -> {
                    onSaved(result.preset)
                    onDismiss()
                }
                is CustomPresetResult.Failure -> state.formError = result.message
            }
        }
    }

    ShoppiAdaptiveSheet(onDismiss = onDismiss, modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall)) {
                Text(
                    text = if (state.isEdit) "Edit custom preset" else "Create custom preset",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("customPresetTitle"),
                )
                Text(
                    text = if (state.isEdit) {
                        "Changes apply to new items. Existing items keep their values."
                    } else {
                        "Define the fields your shop asks for. Every field stays optional."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Basics (CustomPresetBasics)
            ShoppiTextField(
                value = state.label,
                onValueChange = state::updateLabel,
                label = "Label *",
                modifier = Modifier.fillMaxWidth().testTag("customPresetLabelField"),
                enabled = !state.saving,
                isError = state.keyedErrors["label"] != null,
                supportingText = state.keyedErrors["label"],
                placeholder = "e.g. Solar Panel",
            )

            Column {
                ShoppiDropdownField(
                    value = categories.firstOrNull { it.id == state.categoryId },
                    onSelect = { selected -> state.updateCategoryId(selected?.id ?: "") },
                    options = categories,
                    optionLabel = { it.name },
                    label = "Category *",
                    modifier = Modifier.fillMaxWidth().testTag("customPresetCategoryField"),
                    enabled = !state.saving,
                    placeholder = "Choose a category",
                )
                state.keyedErrors["categoryId"]?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("error-categoryId"),
                    )
                }
                if (categories.isEmpty()) {
                    Text(
                        text = "Create a category in Settings → Categories first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!state.isEdit) {
                Column {
                    val cloneOptions = listOf("") + systemPresets.map { it.key }
                    ShoppiDropdownField(
                        value = state.cloneKey,
                        onSelect = state::selectClone,
                        options = cloneOptions,
                        optionLabel = { key ->
                            if (key.isEmpty()) {
                                "None — start from scratch"
                            } else {
                                systemPresets.firstOrNull { it.key == key }?.label ?: key
                            }
                        },
                        label = "Clone from (optional)",
                        modifier = Modifier.fillMaxWidth().testTag("customPresetCloneField"),
                        enabled = !state.saving,
                    )
                    Text(
                        text = "Choosing “None — start from scratch” clears the label and fields.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            ShoppiTextField(
                value = state.hsn,
                onValueChange = state::updateHsn,
                label = "Default HSN (optional)",
                modifier = Modifier.fillMaxWidth().testTag("customPresetHsnField"),
                enabled = !state.saving,
                placeholder = "8541",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            ShoppiTextField(
                value = state.gstRaw,
                onValueChange = state::updateGstRaw,
                label = "GST % *",
                modifier = Modifier.fillMaxWidth().testTag("customPresetGstField"),
                enabled = !state.saving,
                isError = state.keyedErrors["defaultGst"] != null,
                supportingText = state.keyedErrors["defaultGst"],
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            ShoppiTextField(
                value = state.unit,
                onValueChange = state::updateUnit,
                label = "Default unit *",
                modifier = Modifier.fillMaxWidth().testTag("customPresetUnitField"),
                enabled = !state.saving,
                isError = state.keyedErrors["defaultUnit"] != null,
                supportingText = state.keyedErrors["defaultUnit"],
                placeholder = "Nos",
            )

            // Toggles (CustomPresetToggles)
            Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall)) {
                ShoppiSwitchRow(
                    text = "Track stock",
                    checked = state.stockTracked,
                    onCheckedChange = state::updateStockTracked,
                    modifier = Modifier.fillMaxWidth().testTag("customPresetTrackStockSwitch"),
                    enabled = !state.saving,
                    supportingText = "Turn off for services. A sale then creates no stock movement.",
                )
                ShoppiSwitchRow(
                    text = "Show model number",
                    checked = state.hasModelNo,
                    onCheckedChange = state::updateHasModelNo,
                    modifier = Modifier.fillMaxWidth().testTag("customPresetHasModelSwitch"),
                    enabled = !state.saving,
                    supportingText = "Optional field. Custom presets never require a model number.",
                )
            }

            // Fields editor (CustomPresetFieldsEditor)
            Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "Fields", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${state.fields.size}/${PresetValidation.CUSTOM_PRESET_MAX_FIELDS} fields · every field stays optional",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ShoppiOutlinedButton(
                        text = "Add field",
                        onClick = state::addField,
                        leadingIcon = ShoppiIcons.Add,
                        modifier = Modifier.testTag("addFieldButton"),
                        enabled = !state.saving &&
                            state.fields.size < PresetValidation.CUSTOM_PRESET_MAX_FIELDS,
                    )
                }
                state.keyedErrors["fields"]?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("error-fields"),
                    )
                }
                if (state.fields.isEmpty()) {
                    Text(
                        text = "Add at least one field, such as Wattage or Panel type.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("customPresetFieldsEmpty"),
                    )
                }
                state.fields.forEachIndexed { index, field ->
                    CustomPresetFieldRow(
                        index = index,
                        field = field,
                        errors = state.keyedErrors,
                        enabled = !state.saving,
                        onLabelChange = { state.updateFieldLabel(index, it) },
                        onKeyChange = { state.updateFieldKey(index, it) },
                        onKeyBlur = { state.normalizeFieldKeyAt(index) },
                        onTypeChange = { state.updateFieldType(index, it) },
                        onUnitChange = { state.updateFieldUnit(index, it) },
                        onOptionsChange = { state.updateFieldOptions(index, it) },
                        onRemove = { state.removeFieldAt(index) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (state.fields.size >= PresetValidation.CUSTOM_PRESET_MAX_FIELDS) {
                    Text(
                        text = "Maximum of ${PresetValidation.CUSTOM_PRESET_MAX_FIELDS} fields reached.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Archive / restore (edit mode only)
            if (state.isEdit && initialCustom != null) {
                if (state.currentIsActive) {
                    ShoppiOutlinedButton(
                        text = "Archive",
                        onClick = { state.confirmArchiveOpen = true },
                        modifier = Modifier.testTag("customPresetArchiveButton"),
                        enabled = !state.saving,
                    )
                } else {
                    ShoppiButton(
                        text = "Restore",
                        onClick = {
                            if (!state.saving) {
                                scope.launch {
                                    state.saving = true
                                    val result = restoreCustom(initialCustom.id)
                                    state.saving = false
                                    when (result) {
                                        is CustomPresetResult.Success ->
                                            state.currentIsActive = true
                                        is CustomPresetResult.Failure ->
                                            state.formError = result.message
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("customPresetRestoreButton"),
                        enabled = !state.saving,
                    )
                }
            }

            state.formError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("customPresetFormError"),
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Spacer(modifier = Modifier.weight(1f))
                ShoppiOutlinedButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    modifier = Modifier.testTag("customPresetCancelButton"),
                    enabled = !state.saving,
                )
                ShoppiButton(
                    text = when {
                        state.saving -> "Saving…"
                        state.isEdit -> "Save changes"
                        else -> "Save preset"
                    },
                    onClick = ::doSave,
                    modifier = Modifier.testTag("customPresetSaveButton"),
                    enabled = !state.saving,
                )
            }
        }
    }

    if (state.confirmArchiveOpen && initialCustom != null) {
        ShoppiConfirmDialog(
            title = "Archive ${initialCustom.label}?",
            message = "Nothing is deleted. The preset is hidden from new items; " +
                "existing items keep their fields and still open. You can restore it later.",
            confirmText = "Archive preset",
            onConfirm = {
                scope.launch {
                    val result = archiveCustom(initialCustom.id)
                    when (result) {
                        is CustomPresetResult.Success -> state.currentIsActive = false
                        is CustomPresetResult.Failure -> state.formError = result.message
                    }
                }
            },
            onDismiss = { state.confirmArchiveOpen = false },
            modifier = Modifier.testTag("archiveCustomPresetDialog"),
            destructive = true,
        )
    }
}

@Composable
private fun CustomPresetFieldRow(
    index: Int,
    field: CustomPresetFieldDraftUi,
    errors: Map<String, String>,
    enabled: Boolean,
    onLabelChange: (String) -> Unit,
    onKeyChange: (String) -> Unit,
    onKeyBlur: () -> Unit,
    onTypeChange: (PresetFieldType) -> Unit,
    onUnitChange: (String) -> Unit,
    onOptionsChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    val prefix = "fields.$index"
    Column(
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        modifier = Modifier.fillMaxWidth().padding(vertical = ShoppiSpacing.small),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            ShoppiTextField(
                value = field.label,
                onValueChange = onLabelChange,
                label = "Field label",
                modifier = Modifier.weight(1f).testTag("customFieldLabel-$index"),
                enabled = enabled,
                isError = errors["$prefix.label"] != null,
                supportingText = errors["$prefix.label"],
                placeholder = "e.g. Wattage",
            )
            Column(modifier = Modifier.width(140.dp).padding(start = ShoppiSpacing.small)) {
                ShoppiDropdownField(
                    value = field.type,
                    onSelect = onTypeChange,
                    options = PresetFieldType.entries,
                    optionLabel = { customFieldTypeLabel(it) },
                    label = "Type",
                    modifier = Modifier.fillMaxWidth().testTag("customFieldType-$index"),
                    enabled = enabled,
                )
            }
            ShoppiOutlinedButton(
                text = "Remove",
                onClick = onRemove,
                modifier = Modifier.padding(start = ShoppiSpacing.small)
                    .testTag("customFieldRemove-$index"),
                enabled = enabled,
            )
        }
        ShoppiTextField(
            value = field.key,
            onValueChange = onKeyChange,
            label = "Key",
            modifier = Modifier.fillMaxWidth()
                .onFocusChanged { focus -> if (!focus.isFocused) onKeyBlur() }
                .testTag("customFieldKey-$index"),
            enabled = enabled,
            isError = errors["$prefix.key"] != null,
            supportingText = errors["$prefix.key"],
            placeholder = "wattage",
        )
        if (field.type == PresetFieldType.NUMBER) {
            ShoppiTextField(
                value = field.unit,
                onValueChange = onUnitChange,
                label = "Unit (optional)",
                modifier = Modifier.fillMaxWidth().testTag("customFieldUnit-$index"),
                enabled = enabled,
                placeholder = "W, litre, kg…",
            )
        }
        if (field.type == PresetFieldType.SELECT) {
            ShoppiTextField(
                value = field.options,
                onValueChange = onOptionsChange,
                label = "Options (comma separated, 2–20)",
                modifier = Modifier.fillMaxWidth().testTag("customFieldOptions-$index"),
                enabled = enabled,
                isError = errors["$prefix.options"] != null,
                supportingText = errors["$prefix.options"],
                placeholder = "Mono, Poly",
            )
        }
    }
}