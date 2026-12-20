package com.shoppi.feature.parties.customers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiDatePickerDialog
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private fun isoDateToUtcMillis(iso: String): Long? = try {
    LocalDate.parse(iso).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
} catch (e: Exception) {
    null
}

private fun utcMillisToIsoDate(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()

/**
 * Opening-debt editor sheet (spec section 6, web
 * OpeningDebtDialog.tsx copy): gross amount (decimal keyboard),
 * as-of date (ISO text edited directly or via the Material 3
 * DatePickerDialog composed here - no DS date field exists), and
 * an optional note. The already-paid notice block renders only
 * when amount was already received against opening debt
 * (structurally absent pre-M13). Failures render inside the
 * sheet; the ViewModel closes it on success, then refreshes,
 * then emits the snackbar effect.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpeningDebtSheet(
    state: OpeningDebtUi,
    customerName: String,
    openingPaidPaise: Long,
    onGrossChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onNoteChange: (String) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDatePicker by remember { mutableStateOf(false) }
    ShoppiAdaptiveSheet(
        onDismiss = { if (!state.busy) onClose() },
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth().testTag("openingDebtSheet")) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = ShoppiSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
            ) {
                Column {
                    Text(
                        text = "Edit opening debt",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("openingDebtTitle"),
                    )
                    Text(
                        text = if (customerName.isNotBlank()) {
                            "Enter the total opening balance for $customerName, " +
                                "including any amount already received. Only the unpaid " +
                                "part remains as debt, and opening debt is paid before invoices."
                        } else {
                            "Enter the total opening balance, including any amount " +
                                "already received. Only the unpaid part remains as debt, " +
                                "and opening debt is paid before invoices."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (openingPaidPaise > 0) {
                    ShoppiCard(
                        modifier = Modifier.fillMaxWidth().testTag("openingDebtAlreadyPaid"),
                    ) {
                        Text(
                            text = "Already paid ${formatOutstandingPaise(openingPaidPaise)}. " +
                                "Enter the full opening balance including this amount; " +
                                "the remainder stays as outstanding debt.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(ShoppiSpacing.medium),
                        )
                    }
                }

                ShoppiTextField(
                    value = state.grossRaw,
                    onValueChange = onGrossChange,
                    label = "Gross opening balance (\u20B9) *",
                    modifier = Modifier.fillMaxWidth().testTag("openingDebtGrossField"),
                    isError = state.fieldErrors["gross"] != null,
                    supportingText = state.fieldErrors["gross"],
                    enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )

                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ShoppiTextField(
                        value = state.dateIso,
                        onValueChange = onDateChange,
                        label = "As-of date *",
                        modifier = Modifier.weight(1f).testTag("openingDebtDateField"),
                        isError = state.fieldErrors["date"] != null,
                        supportingText = state.fieldErrors["date"],
                        enabled = !state.busy,
                    )
                    ShoppiTextButton(
                        text = "Choose date",
                        onClick = { showDatePicker = true },
                        modifier = Modifier.testTag("openingDebtDatePickerButton"),
                        enabled = !state.busy,
                    )
                }

                ShoppiTextField(
                    value = state.note,
                    onValueChange = onNoteChange,
                    label = "Note (optional)",
                    modifier = Modifier.fillMaxWidth().testTag("openingDebtNoteField"),
                    enabled = !state.busy,
                    placeholder = "e.g. Balance carried forward from Tally",
                )

                state.generalError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("openingDebtError"),
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = ShoppiSpacing.medium),
            ) {
                Spacer(modifier = Modifier.weight(1f))
                ShoppiOutlinedButton(
                    text = "Cancel",
                    onClick = onClose,
                    modifier = Modifier.testTag("openingDebtCancelButton"),
                    enabled = !state.busy,
                )
                ShoppiButton(
                    text = if (state.busy) "Saving..." else "Save opening debt",
                    onClick = onSave,
                    modifier = Modifier.testTag("openingDebtSaveButton"),
                    enabled = !state.busy,
                )
            }
        }
    }

    if (showDatePicker) {
        val initialMillis = isoDateToUtcMillis(state.dateIso)
            ?: isoDateToUtcMillis(LocalDate.now().toString())
            ?: 0L
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialMillis,
        )
        ShoppiDatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            onDateChange(utcMillisToIsoDate(millis))
                        }
                        showDatePicker = false
                    },
                    modifier = Modifier.testTag("openingDebtDateConfirmButton"),
                ) {
                    Text(text = "OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(text = "Cancel")
                }
            },
            modifier = Modifier.testTag("openingDebtDatePickerDialog"),
        ) {
            DatePicker(state = datePickerState)
        }
    }
}
