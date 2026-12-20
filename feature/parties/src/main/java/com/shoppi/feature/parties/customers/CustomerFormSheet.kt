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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing

/**
 * Standalone customer create/edit sheet (spec section 5.1,
 * deviation Dv1): DS adaptive sheet with ShoppiTextFields using
 * the web buyer/supplier field grammar (Name *, Phone, Email,
 * Address multiline, City, State select, GSTIN). Failures render
 * inside the sheet (field errors under their fields, sheet-level
 * failures as [CustomerFormUi.generalError]); the ViewModel
 * closes the sheet on success before any snackbar effect.
 */
@Composable
fun CustomerFormSheet(
    form: CustomerFormUi,
    onDraftChange: (CustomerFormDraft) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val draft = form.draft
    val errors = form.fieldErrors
    val isCreate = form.partyId == null
    ShoppiAdaptiveSheet(
        onDismiss = { if (!form.busy) onClose() },
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth().testTag("customerFormSheet")) {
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
                        text = if (isCreate) "New customer" else "Edit customer",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("customerFormTitle"),
                    )
                    Text(
                        text = if (isCreate) {
                            "Add a new customer to the directory."
                        } else {
                            "Update customer details."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                ShoppiTextField(
                    value = draft.name,
                    onValueChange = { onDraftChange(draft.copy(name = it)) },
                    label = "Name *",
                    modifier = Modifier.fillMaxWidth().testTag("customerNameField"),
                    isError = errors["name"] != null,
                    supportingText = errors["name"],
                    enabled = !form.busy,
                )
                ShoppiTextField(
                    value = draft.phone,
                    onValueChange = { onDraftChange(draft.copy(phone = it)) },
                    label = "Phone",
                    modifier = Modifier.fillMaxWidth().testTag("customerPhoneField"),
                    enabled = !form.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
                ShoppiTextField(
                    value = draft.email,
                    onValueChange = { onDraftChange(draft.copy(email = it)) },
                    label = "Email",
                    modifier = Modifier.fillMaxWidth().testTag("customerEmailField"),
                    isError = errors["email"] != null,
                    supportingText = errors["email"],
                    enabled = !form.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                )
                ShoppiTextField(
                    value = draft.address,
                    onValueChange = { onDraftChange(draft.copy(address = it)) },
                    label = "Address",
                    modifier = Modifier.fillMaxWidth().testTag("customerAddressField"),
                    enabled = !form.busy,
                    singleLine = false,
                )
                ShoppiTextField(
                    value = draft.city,
                    onValueChange = { onDraftChange(draft.copy(city = it)) },
                    label = "City",
                    modifier = Modifier.fillMaxWidth().testTag("customerCityField"),
                    enabled = !form.busy,
                )

                val stateOptions = customerStateOptions(draft)
                ShoppiDropdownField(
                    value = draft.selectedStateOption(stateOptions),
                    onSelect = { option ->
                        onDraftChange(draft.withStateSelected(option))
                    },
                    options = stateOptions,
                    optionLabel = { option ->
                        when (option) {
                            CustomerStateOption.NoState -> "No state"
                            is CustomerStateOption.Canonical ->
                                "${option.state.name} (${option.state.code})"
                            is CustomerStateOption.Preserved -> option.name
                        }
                    },
                    label = "State",
                    modifier = Modifier.fillMaxWidth().testTag("customerStateField"),
                    enabled = !form.busy,
                )
                ShoppiTextField(
                    value = draft.gstin,
                    onValueChange = { onDraftChange(draft.copy(gstin = it)) },
                    label = "GSTIN",
                    modifier = Modifier.fillMaxWidth().testTag("customerGstinField"),
                    enabled = !form.busy,
                )

                form.generalError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("customerFormError"),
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
                    modifier = Modifier.testTag("customerCancelButton"),
                    enabled = !form.busy,
                )
                ShoppiButton(
                    text = when {
                        form.busy -> "Saving..."
                        isCreate -> "Create customer"
                        else -> "Save changes"
                    },
                    onClick = onSave,
                    modifier = Modifier.testTag("customerSaveButton"),
                    enabled = !form.busy,
                )
            }
        }
    }
}
