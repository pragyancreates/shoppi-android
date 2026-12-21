package com.shoppi.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion
import com.shoppi.feature.settings.ReorderField
import com.shoppi.feature.settings.SettingsEvent
import com.shoppi.feature.settings.SettingsSaveState
import com.shoppi.feature.settings.SettingsUiState

/**
 * Reorder Defaults section (web ReorderDefaults.tsx): title, description,
 * field labels, Save/Saving… and Reset to Defaults mirror the web copy.
 * Bounds are validated in the ViewModel per ReorderDefaults.tsx:26
 * (reorderPoint >= 0, leadTimeDays >= 1, safetyMultiplier >= 1,
 * orderQuantity >= 1); the web toast copy "Please fix validation errors"
 * (:27) shows as the inline summary when any field error is present.
 */
@Composable
fun ReorderDefaultsSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    val saving = state.reorderSaveState == SettingsSaveState.Saving

    ShoppiCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Reorder Defaults",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Global defaults applied to new items unless overridden.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            ReorderNumberField(
                label = "Default Reorder Point",
                value = state.reorderPointText,
                onValueChange = {
                    onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.REORDER_POINT, it))
                },
                modifier = Modifier.testTag("reorderPointField"),
                error = state.reorderErrors["reorderPoint"],
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Next,
            )
            ReorderNumberField(
                label = "Default Lead Time (days)",
                value = state.leadTimeDaysText,
                onValueChange = {
                    onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.LEAD_TIME_DAYS, it))
                },
                modifier = Modifier.testTag("leadTimeDaysField"),
                error = state.reorderErrors["leadTimeDays"],
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Next,
            )
            ReorderNumberField(
                label = "Safety Stock Multiplier",
                value = state.safetyMultiplierText,
                onValueChange = {
                    onEvent(
                        SettingsEvent.ReorderFieldChanged(ReorderField.SAFETY_MULTIPLIER, it),
                    )
                },
                modifier = Modifier.testTag("safetyMultiplierField"),
                error = state.reorderErrors["safetyMultiplier"],
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Next,
            )
            ReorderNumberField(
                label = "Default Order Quantity",
                value = state.orderQuantityText,
                onValueChange = {
                    onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.ORDER_QUANTITY, it))
                },
                modifier = Modifier.testTag("orderQuantityField"),
                error = state.reorderErrors["orderQuantity"],
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Done,
            )

            if (state.reorderErrors.isNotEmpty()) {
                Text(
                    text = "Please fix validation errors",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("reorderValidationSummary"),
                )
            }

            val saveError = state.reorderSaveState as? SettingsSaveState.Error
            if (saveError != null) {
                Text(
                    text = saveError.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .shoppiPoliteLiveRegion()
                        .testTag("reorderSaveError"),
                )
            }

            val feedback = state.reorderFeedback
            if (feedback != null) {
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reorderFeedback"),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShoppiButton(
                    text = if (saving) "Saving…" else "Save",
                    onClick = { onEvent(SettingsEvent.ReorderSavePressed) },
                    // A failed load seeds factory values; Save stays
                    // disabled until a later successful load clears the
                    // Error (editing deliberately does not).
                    enabled = !saving &&
                        state.reorderSaveState !is SettingsSaveState.Error,
                    modifier = Modifier.testTag("reorderSaveButton"),
                )
                ShoppiTextButton(
                    text = "Reset to Defaults",
                    onClick = { onEvent(SettingsEvent.ReorderResetPressed) },
                    enabled = !saving,
                    modifier = Modifier.testTag("reorderResetButton"),
                )
            }
        }
    }
}

@Composable
private fun ReorderNumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
    keyboardType: KeyboardType = KeyboardType.Decimal,
    imeAction: ImeAction = ImeAction.Done,
) {
    ShoppiTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier.fillMaxWidth(),
        isError = error != null,
        supportingText = error,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
    )
}
