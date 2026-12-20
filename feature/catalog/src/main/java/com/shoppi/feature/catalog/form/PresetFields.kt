package com.shoppi.feature.catalog.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import java.util.Locale

/**
 * Preset attribute fields (web PresetFields.tsx): only the selected
 * preset's declared fields render, no field is required, and clearing
 * a control removes its key. Values stay raw strings ("" absent); a
 * boolean is stored as "true"/"false" text so T1 validation sees the
 * same raw forms web sends.
 */
@Composable
fun PresetFields(
    preset: PresetDefinition,
    valuesRaw: Map<String, String>,
    errors: Map<String, String>,
    onValueChange: (key: String, rawValue: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (preset.fields.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
    ) {
        Text(
            text = preset.label + " details",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        preset.fields.forEach { field ->
            PresetFieldControl(
                field = field,
                rawValue = valuesRaw[field.key],
                error = errors["attributes." + field.key],
                onValueChange = { raw -> onValueChange(field.key, raw) },
            )
        }
    }
}

@Composable
private fun PresetFieldControl(
    field: PresetFieldDef,
    rawValue: String?,
    error: String?,
    onValueChange: (String?) -> Unit,
) {
    val present = rawValue != null
    Column(modifier = Modifier.fillMaxWidth()) {
        when (field.type) {
            PresetFieldType.SELECT -> {
                val emptyLabel = "Select " + field.label.lowercase(Locale.ROOT)
                val options = listOf("") + field.options
                ShoppiDropdownField(
                    value = rawValue ?: "",
                    onSelect = { selected ->
                        onValueChange(selected.takeIf { it.isNotEmpty() })
                    },
                    options = options,
                    optionLabel = { option -> if (option.isEmpty()) emptyLabel else option },
                    label = field.label,
                    modifier = Modifier.fillMaxWidth().testTag("presetField-" + field.key),
                    placeholder = emptyLabel,
                )
            }
            PresetFieldType.BOOLEAN -> {
                Text(text = field.label, style = MaterialTheme.typography.bodyLarge)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.padding(top = ShoppiSpacing.extraSmall)
                        .testTag("presetField-" + field.key),
                ) {
                    if (present && rawValue == "true") {
                        ShoppiButton(
                            text = "Yes",
                            onClick = { onValueChange("true") },
                            modifier = Modifier.testTag("presetField-" + field.key + "-yes"),
                        )
                    } else {
                        ShoppiOutlinedButton(
                            text = "Yes",
                            onClick = { onValueChange("true") },
                            modifier = Modifier.testTag("presetField-" + field.key + "-yes"),
                        )
                    }
                    if (present && rawValue == "false") {
                        ShoppiButton(
                            text = "No",
                            onClick = { onValueChange("false") },
                            modifier = Modifier.testTag("presetField-" + field.key + "-no"),
                        )
                    } else {
                        ShoppiOutlinedButton(
                            text = "No",
                            onClick = { onValueChange("false") },
                            modifier = Modifier.testTag("presetField-" + field.key + "-no"),
                        )
                    }
                    if (present) {
                        ShoppiTextButton(
                            text = "Clear",
                            onClick = { onValueChange(null) },
                            modifier = Modifier.testTag("presetField-" + field.key + "-clear"),
                        )
                    } else {
                        Text(
                            text = "Not set",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            PresetFieldType.NUMBER -> {
                ShoppiTextField(
                    value = rawValue ?: "",
                    onValueChange = { onValueChange(it.takeIf { text -> text.isNotEmpty() }) },
                    label = field.label,
                    modifier = Modifier.fillMaxWidth().testTag("presetField-" + field.key),
                    isError = error != null,
                    supportingText = error ?: field.unit,
                    placeholder = field.placeholder,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
            PresetFieldType.TEXT -> {
                ShoppiTextField(
                    value = rawValue ?: "",
                    onValueChange = { onValueChange(it.takeIf { text -> text.isNotEmpty() }) },
                    label = field.label,
                    modifier = Modifier.fillMaxWidth().testTag("presetField-" + field.key),
                    isError = error != null,
                    supportingText = error,
                    placeholder = field.placeholder,
                )
            }
        }
        if (field.type == PresetFieldType.SELECT || field.type == PresetFieldType.BOOLEAN) {
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("error-attributes." + field.key),
                )
            }
        }
    }
}