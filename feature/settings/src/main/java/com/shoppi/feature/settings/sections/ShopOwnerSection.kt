package com.shoppi.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shoppi.data.settings.ShopOwnerInput
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.feature.settings.SettingsEvent
import com.shoppi.feature.settings.SettingsSaveState
import com.shoppi.feature.settings.SettingsUiState
import com.shoppi.feature.settings.ShopOwnerField
import com.shoppi.model.gst.IndianState
import com.shoppi.model.gst.IndianStates
import java.util.Locale

/**
 * Shop Owner & Seller Profile section (web ShopOwnerSettings +
 * CompanyDetailsForm/settings mode + CompanyDetailsFields +
 * CompanyAddressFields). Field order, labels, placeholders, hints, and
 * keyboards mirror the web form; the live preview lines mirror
 * SellerHeaderPreview exactly (uppercase name, formatted address only
 * when non-blank, GSTIN/UIN line only when a GSTIN exists). The web
 * single "Branch & IFSC" field maps to the split Android
 * bankBranch/bankIfsc columns, so the form exposes Branch and IFSC
 * fields with the web placeholder split between them.
 */
@Composable
fun ShopOwnerSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    val company = state.company ?: return
    val errors = state.fieldErrors

    ShoppiCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Shop Owner & Seller Profile",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "These details appear as the \"Billed By (Seller)\" on GST " +
                        "invoices and PDF printouts. A blank GSTIN prints no GSTIN line.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            ShopOwnerTextField(
                label = "Store Name *",
                value = company.name,
                onValueChange = { onEvent(SettingsEvent.FieldChanged(ShopOwnerField.NAME, it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("storeNameField"),
                error = errors["name"],
                placeholder = "M/S MAHANTA ELECTRONICS & APPLIANCES",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "GSTIN / UIN (optional)",
                value = company.gstin.orEmpty(),
                onValueChange = {
                    onEvent(
                        SettingsEvent.FieldChanged(
                            ShopOwnerField.GSTIN,
                            it.uppercase(Locale.ROOT),
                        ),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("gstinField"),
                error = errors["gstin"],
                placeholder = "18ABCDE1235B1Z6",
                hint = gstinHint(company) ?: "Leave blank if you are not registered. Blank prints no GSTIN line.",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "Phone",
                value = company.phone.orEmpty(),
                onValueChange = { onEvent(SettingsEvent.FieldChanged(ShopOwnerField.PHONE, it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("phoneField"),
                error = errors["phone"],
                placeholder = "+91 98765 43210",
                keyboardType = KeyboardType.Phone,
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "Address line 1",
                value = company.addressLine1.orEmpty(),
                onValueChange = {
                    onEvent(SettingsEvent.FieldChanged(ShopOwnerField.ADDRESS_LINE_1, it))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("addressLine1Field"),
                placeholder = "BOKO, VILL. DAKUWAPARA",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "Address line 2",
                value = company.addressLine2.orEmpty(),
                onValueChange = {
                    onEvent(SettingsEvent.FieldChanged(ShopOwnerField.ADDRESS_LINE_2, it))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("addressLine2Field"),
                placeholder = "Shop / building",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "City / District",
                value = company.city.orEmpty(),
                onValueChange = { onEvent(SettingsEvent.FieldChanged(ShopOwnerField.CITY, it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cityField"),
                placeholder = "KAMRUP",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "Pincode",
                value = company.pincode.orEmpty(),
                onValueChange = {
                    onEvent(
                        SettingsEvent.FieldChanged(
                            ShopOwnerField.PINCODE,
                            it.filter { c -> c.isDigit() }.take(6),
                        ),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pincodeField"),
                error = errors["pincode"],
                placeholder = "781123",
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Next,
            )
            StateFields(company = company, onEvent = onEvent)
            ShopOwnerTextField(
                label = "E-mail",
                value = company.email.orEmpty(),
                onValueChange = { onEvent(SettingsEvent.FieldChanged(ShopOwnerField.EMAIL, it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("emailField"),
                error = errors["email"],
                placeholder = "store@example.com",
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "Invoice prefix",
                value = company.invoicePrefix.orEmpty(),
                onValueChange = {
                    onEvent(
                        SettingsEvent.FieldChanged(
                            ShopOwnerField.INVOICE_PREFIX,
                            it.uppercase(Locale.ROOT),
                        ),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("invoicePrefixField"),
                error = errors["invoicePrefix"],
                placeholder = "MEA",
                hint = "1–6 letters/digits. Numbers print as PREFIX/YYYYMMDD/NNN.",
                imeAction = ImeAction.Done,
            )

            SellerHeaderPreview(company = company)

            HorizontalDivider()

            Text(
                text = "Bank account details (printed on the invoice)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            ShopOwnerTextField(
                label = "Account Holder",
                value = company.bankAccountHolder.orEmpty(),
                onValueChange = {
                    onEvent(SettingsEvent.FieldChanged(ShopOwnerField.BANK_ACCOUNT_HOLDER, it))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bankAccountHolderField"),
                placeholder = "M/S MAHANTA ELECTRONICS & APPLIANCES",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "Bank Name",
                value = company.bankName.orEmpty(),
                onValueChange = {
                    onEvent(SettingsEvent.FieldChanged(ShopOwnerField.BANK_NAME, it))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bankNameField"),
                placeholder = "STATE BANK OF INDIA",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "Account Number",
                value = company.bankAccountNumber.orEmpty(),
                onValueChange = {
                    onEvent(SettingsEvent.FieldChanged(ShopOwnerField.BANK_ACCOUNT_NUMBER, it))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bankAccountNumberField"),
                placeholder = "50200012345678",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "Branch",
                value = company.bankBranch.orEmpty(),
                onValueChange = {
                    onEvent(SettingsEvent.FieldChanged(ShopOwnerField.BANK_BRANCH, it))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bankBranchField"),
                placeholder = "Boko Branch",
                imeAction = ImeAction.Next,
            )
            ShopOwnerTextField(
                label = "IFSC",
                value = company.bankIfsc.orEmpty(),
                onValueChange = {
                    onEvent(SettingsEvent.FieldChanged(ShopOwnerField.BANK_IFSC, it))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bankIfscField"),
                placeholder = "SBIN0000003",
                imeAction = ImeAction.Done,
            )

            val summary = saveSummary(state)
            if (summary != null) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("saveSummary"),
                )
            }

            val saving = state.saveState == SettingsSaveState.Saving
            ShoppiButton(
                text = when (state.saveState) {
                    SettingsSaveState.Saving -> "Saving…"
                    SettingsSaveState.Saved -> "Saved"
                    else -> "Save shop details"
                },
                onClick = { onEvent(SettingsEvent.SavePressed) },
                enabled = !saving,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("saveShopDetailsButton"),
            )
        }
    }
}

/** Web GSTIN/state mismatch hint (CompanyDetailsFields.tsx:98-101). */
private fun gstinHint(company: ShopOwnerInput): String? {
    val selected = IndianStates.all.firstOrNull { option ->
        option.name.equals(company.state?.trim().orEmpty(), ignoreCase = true)
    } ?: return null
    val gstinCode = IndianStates.gstinStateCode(company.gstin.orEmpty()) ?: return null
    if (gstinCode == selected.code) return null
    val gstinState = IndianStates.stateForCode(gstinCode)
    val gstinStateText = gstinState?.let { " (${it.name})" } ?: ""
    return "GSTIN starts with $gstinCode$gstinStateText, which differs from the " +
        "selected state ${selected.name} (${selected.code})."
}

@Composable
private fun StateFields(
    company: ShopOwnerInput,
    onEvent: (SettingsEvent) -> Unit,
) {
    val stateName = company.state?.trim().orEmpty()
    val selectedState = IndianStates.all.firstOrNull { option ->
        option.name.equals(stateName, ignoreCase = true)
    }
    // Legacy non-canonical state values stay selectable (web keeps the
    // stored name as a SelectItem) until the user picks a canonical one.
    val legacyState = if (selectedState == null && stateName.isNotEmpty()) {
        IndianState(name = stateName, code = company.stateCode.orEmpty())
    } else {
        null
    }
    val options = if (legacyState != null) {
        listOf(legacyState) + IndianStates.all
    } else {
        IndianStates.all
    }
    val canonical = selectedState != null

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ShoppiDropdownField(
            value = selectedState ?: legacyState,
            onSelect = { onEvent(SettingsEvent.StateSelected(it)) },
            options = options,
            optionLabel = { it.name },
            label = "State",
            modifier = Modifier
                .fillMaxWidth()
                .testTag("stateField"),
            placeholder = "Select state",
        )
        ShopOwnerTextField(
            label = "State code",
            value = company.stateCode.orEmpty(),
            onValueChange = {
                onEvent(
                    SettingsEvent.FieldChanged(
                        ShopOwnerField.STATE_CODE,
                        it.filter { c -> c.isDigit() }.take(2),
                    ),
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("stateCodeField"),
            placeholder = if (canonical) "Auto" else "18",
            hint = if (canonical) "Filled from State." else null,
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Next,
            readOnly = canonical,
        )
    }
}

/**
 * Live invoice-header preview (SellerHeaderPreview.tsx): uppercase store
 * name (or the web placeholder text when blank), formatted address only
 * when non-blank, and GSTIN/UIN line only when a GSTIN exists.
 */
@Composable
private fun SellerHeaderPreview(company: ShopOwnerInput) {
    ShoppiCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sellerPreview"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Live invoice header preview",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val storeName = company.name.trim()
            Text(
                text = storeName.ifBlank { "Your store name" }.uppercase(Locale.ROOT),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = if (storeName.isEmpty()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.testTag("sellerPreviewName"),
            )
            val address = formatPreviewAddress(company)
            if (address.isNotEmpty()) {
                Text(
                    text = address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("sellerPreviewAddress"),
                )
            }
            val gstin = company.gstin?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (gstin.isNotEmpty()) {
                Text(
                    text = "GSTIN/UIN: $gstin",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("sellerPreviewGstin"),
                )
            }
        }
    }
}

/**
 * Structured-parts address formatting mirroring web formatCompanyAddress
 * (company-details.ts:95-124) as the onboarding preview already does:
 * non-blank parts joined with ", ", duplicates dropped, and the
 * state-only shape "State - Pincode" when nothing else is present.
 */
private fun formatPreviewAddress(company: ShopOwnerInput): String {
    val parts = mutableListOf<String>()
    fun push(raw: String?) {
        val part = raw?.trim().orEmpty()
        if (part.isEmpty()) return
        val needle = part.lowercase(Locale.ROOT)
        if (parts.any { it.lowercase(Locale.ROOT) == needle }) return
        parts += part
    }
    push(company.addressLine1)
    push(company.addressLine2)
    push(company.city)
    val stateName = company.state?.trim().orEmpty()
    val pincode = company.pincode?.trim().orEmpty()
    if (stateName.isNotEmpty() && pincode.isNotEmpty() && parts.isEmpty()) {
        parts += stateName + " - " + pincode
    } else {
        push(stateName)
        push(pincode)
    }
    return parts.joinToString(", ")
}

/** First validation message in web field order, else the save error. */
private fun saveSummary(state: SettingsUiState): String? {
    val saveError = state.saveState as? SettingsSaveState.Error
    if (saveError != null) return saveError.message
    val orderedKeys = listOf("name", "gstin", "phone", "email", "pincode", "invoicePrefix")
    return orderedKeys.firstNotNullOfOrNull { state.fieldErrors[it] }
}

@Composable
private fun ShopOwnerTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
    placeholder: String = "",
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    readOnly: Boolean = false,
) {
    ShoppiTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        modifier = modifier.fillMaxWidth(),
        isError = error != null,
        supportingText = error ?: hint,
        readOnly = readOnly,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        placeholder = placeholder.ifEmpty { null },
    )
}
