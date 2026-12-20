package com.shoppi.feature.parties.suppliers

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
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing

/**
 * Supplier create/edit sheet (spec section 5.2): DS adaptive
 * sheet with the exact web field set/order (Name *, Contact
 * Person, Email, Phone, Address multiline, City, State select,
 * GSTIN, Payment Terms, Lead Time (days), Minimum Order Qty,
 * Notes multiline, Active supplier switch with the web helper
 * copy). Decimal keyboard on min-order-qty, numeric on lead
 * time. Failures render inside the sheet; the ViewModel closes
 * the sheet on success before any snackbar effect.
 */
@Composable
fun SupplierFormSheet(
    form: SupplierFormUi,
    onDraftChange: (SupplierFormDraft) -> Unit,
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
        Column(modifier = Modifier.fillMaxWidth().testTag("supplierFormSheet")) {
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
                        text = if (isCreate) "New Supplier" else "Edit Supplier",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("supplierFormTitle"),
                    )
                    Text(
                        text = if (isCreate) {
                            "Add a new supplier to the directory."
                        } else {
                            "Update supplier details."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                ShoppiTextField(
                    value = draft.name,
                    onValueChange = { onDraftChange(draft.copy(name = it)) },
                    label = "Name *",
                    modifier = Modifier.fillMaxWidth().testTag("supplierNameField"),
                    isError = errors["name"] != null,
                    supportingText = errors["name"],
                    enabled = !form.busy,
                )
                ShoppiTextField(
                    value = draft.contactName,
                    onValueChange = { onDraftChange(draft.copy(contactName = it)) },
                    label = "Contact Person",
                    modifier = Modifier.fillMaxWidth().testTag("supplierContactField"),
                    enabled = !form.busy,
                )
                ShoppiTextField(
                    value = draft.email,
                    onValueChange = { onDraftChange(draft.copy(email = it)) },
                    label = "Email",
                    modifier = Modifier.fillMaxWidth().testTag("supplierEmailField"),
                    isError = errors["email"] != null,
                    supportingText = errors["email"],
                    enabled = !form.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                )
                ShoppiTextField(
                    value = draft.phone,
                    onValueChange = { onDraftChange(draft.copy(phone = it)) },
                    label = "Phone",
                    modifier = Modifier.fillMaxWidth().testTag("supplierPhoneField"),
                    enabled = !form.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
                ShoppiTextField(
                    value = draft.address,
                    onValueChange = { onDraftChange(draft.copy(address = it)) },
                    label = "Address",
                    modifier = Modifier.fillMaxWidth().testTag("supplierAddressField"),
                    enabled = !form.busy,
                    singleLine = false,
                )
                ShoppiTextField(
                    value = draft.city,
                    onValueChange = { onDraftChange(draft.copy(city = it)) },
                    label = "City",
                    modifier = Modifier.fillMaxWidth().testTag("supplierCityField"),
                    enabled = !form.busy,
                )

                val stateOptions = supplierStateOptions(draft)
                ShoppiDropdownField(
                    value = draft.selectedStateOption(stateOptions),
                    onSelect = { option ->
                        onDraftChange(draft.withStateSelected(option))
                    },
                    options = stateOptions,
                    optionLabel = { option ->
                        when (option) {
                            SupplierStateOption.NoState -> "No state"
                            is SupplierStateOption.Canonical ->
                                "${option.state.name} (${option.state.code})"
                            is SupplierStateOption.Preserved -> option.name
                        }
                    },
                    label = "State",
                    modifier = Modifier.fillMaxWidth().testTag("supplierStateField"),
                    enabled = !form.busy,
                )
                ShoppiTextField(
                    value = draft.gstin,
                    onValueChange = { onDraftChange(draft.copy(gstin = it)) },
                    label = "GSTIN",
                    modifier = Modifier.fillMaxWidth().testTag("supplierGstinField"),
                    enabled = !form.busy,
                )
                ShoppiTextField(
                    value = draft.paymentTerms,
                    onValueChange = { onDraftChange(draft.copy(paymentTerms = it)) },
                    label = "Payment Terms",
                    modifier = Modifier.fillMaxWidth().testTag("supplierPaymentTermsField"),
                    enabled = !form.busy,
                )
                ShoppiTextField(
                    value = draft.leadTimeDaysRaw,
                    onValueChange = { onDraftChange(draft.copy(leadTimeDaysRaw = it)) },
                    label = "Lead Time (days)",
                    modifier = Modifier.fillMaxWidth().testTag("supplierLeadTimeField"),
                    isError = errors["leadTimeDays"] != null,
                    supportingText = errors["leadTimeDays"],
                    enabled = !form.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                ShoppiTextField(
                    value = draft.minOrderQtyRaw,
                    onValueChange = { onDraftChange(draft.copy(minOrderQtyRaw = it)) },
                    label = "Minimum Order Qty",
                    modifier = Modifier.fillMaxWidth().testTag("supplierMinOrderQtyField"),
                    isError = errors["minOrderQty"] != null,
                    supportingText = errors["minOrderQty"],
                    enabled = !form.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                ShoppiTextField(
                    value = draft.notes,
                    onValueChange = { onDraftChange(draft.copy(notes = it)) },
                    label = "Notes",
                    modifier = Modifier.fillMaxWidth().testTag("supplierNotesField"),
                    enabled = !form.busy,
                    singleLine = false,
                )

                ShoppiSwitchRow(
                    text = "Active supplier",
                    checked = draft.isActive,
                    onCheckedChange = { checked ->
                        onDraftChange(draft.copy(isActive = checked))
                    },
                    modifier = Modifier.fillMaxWidth().testTag("supplierActiveSwitch"),
                    enabled = !form.busy,
                    supportingText = "Inactive suppliers stay on purchase history " +
                        "but are hidden from new orders.",
                )

                form.generalError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("supplierFormError"),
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
                    modifier = Modifier.testTag("supplierCancelButton"),
                    enabled = !form.busy,
                )
                ShoppiButton(
                    text = when {
                        form.busy -> "Saving..."
                        isCreate -> "Create Supplier"
                        else -> "Save Changes"
                    },
                    onClick = onSave,
                    modifier = Modifier.testTag("supplierSaveButton"),
                    enabled = !form.busy,
                )
            }
        }
    }
}