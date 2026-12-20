package com.shoppi.feature.catalog.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Quantity

/**
 * Adjust-stock sheet (M9 Task 6): outcome state is hoisted in the
 * ViewModel (ItemFormSheet precedent), so failures render inside
 * the sheet as field errors / a general banner while it stays open;
 * the text drafts are local rememberSaveable state. The new-stock
 * draft reseeds from the current stock whenever it changes.
 */
@Composable
internal fun AdjustStockSheet(
    itemName: String,
    currentStockMilli: Long,
    unit: String,
    fieldErrors: Map<String, String>,
    generalError: String?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var newStockText by rememberSaveable(currentStockMilli) {
        mutableStateOf(formatQuantityTrimmed(currentStockMilli))
    }
    var reasonText by rememberSaveable { mutableStateOf("") }

    ShoppiAdaptiveSheet(
        onDismiss = onDismiss,
        modifier = modifier.testTag("adjustStockSheet"),
    ) {
        Text(
            text = "Adjust stock",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier.fillMaxWidth().padding(top = ShoppiSpacing.medium),
        ) {
            Text(
                text = itemName + " \u2014 current stock " +
                    formatQuantityTrimmed(currentStockMilli) + " " + unit,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val newStockError = fieldErrors["currentStock"]
            ShoppiTextField(
                value = newStockText,
                onValueChange = { newStockText = it },
                label = "New stock",
                isError = newStockError != null,
                supportingText = newStockError,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().testTag("adjustNewStockField"),
            )
            Quantity.parse(newStockText.trim())?.let { parsed ->
                Text(
                    text = "\u2192 " + formatQuantityTrimmed(parsed.milli) + " (" +
                        formatSignedQuantityText(parsed.milli - currentStockMilli) + ")",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("adjustDeltaPreview"),
                )
            }
            val noteError = fieldErrors["note"]
            ShoppiTextField(
                value = reasonText,
                onValueChange = { reasonText = it },
                label = "Reason (optional)",
                isError = noteError != null,
                supportingText = noteError,
                modifier = Modifier.fillMaxWidth().testTag("adjustReasonField"),
            )
            generalError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("adjustErrorText"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                ShoppiOutlinedButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    enabled = !busy,
                    modifier = Modifier.weight(1f).testTag("adjustCancelButton"),
                )
                ShoppiButton(
                    text = "Save",
                    onClick = {
                        onSave(newStockText, reasonText.takeIf { it.isNotBlank() })
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f).testTag("adjustSaveButton"),
                )
            }
        }
    }
}
