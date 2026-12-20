package com.shoppi.feature.parties.customers

import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.CustomerInput
import com.shoppi.model.gst.IndianState
import com.shoppi.model.gst.IndianStates
import java.math.BigDecimal

/**
 * Standalone customer create/edit form state (spec section 5.1,
 * section 8-Dv1): web has no standalone customer form (creation
 * happens inside invoice save), so the field grammar is borrowed
 * from the web invoice buyer fields and the supplier form
 * (src/components/suppliers/SupplierFormFields.tsx,
 * SupplierFormSheet.tsx): name required, email valid-or-empty, all
 * other text free, and state carried with its code (spec B5).
 * Validation messages are the web strings verbatim, mirroring the
 * Task 3 PartyRepository messages.
 */
data class CustomerFormDraft(
    val name: String = "",
    val phone: String = "",
    val email: String = "",
    val address: String = "",
    val city: String = "",
    val state: String = "",
    val stateCode: String = "",
    val gstin: String = "",
)

/**
 * One open customer form in [CustomersUiState]: create when
 * [partyId] is null, edit when set. Errors render inside the
 * sheet: [fieldErrors] holds per-field copy (local validation
 * after a submit attempt, then repository field errors) and
 * [generalError] holds sheet-level failures (permission, not
 * found, storage). Storage exceptions from the repository
 * propagate (no STORAGE kind, Task 3 ruling) and land here as
 * [generalError] via the ViewModel handler - never a crash.
 */
data class CustomerFormUi(
    val partyId: String? = null,
    val draft: CustomerFormDraft = CustomerFormDraft(),
    val busy: Boolean = false,
    val fieldErrors: Map<String, String> = emptyMap(),
    val generalError: String? = null,
    val submitAttempted: Boolean = false,
)

// Same pattern as PartyRepository.validateCustomer and the
// existing Android email checks (feature/settings,
// feature/onboarding); the messages stay the web zod strings
// ("Name is required" / "Invalid email").
private val CUSTOMER_EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

fun validateCustomerDraft(draft: CustomerFormDraft): Map<String, String> {
    val errors = LinkedHashMap<String, String>()
    if (draft.name.trim().isEmpty()) {
        errors["name"] = "Name is required"
    }
    val email = draft.email.trim()
    if (email.isNotEmpty() && !CUSTOMER_EMAIL_PATTERN.matches(email)) {
        errors["email"] = "Invalid email"
    }
    return errors
}

/**
 * The draft as repository input. Fields are carried as typed:
 * PartyRepository trims them, stores blank optionals as null,
 * and derives the stored state_code (canonical code for a
 * canonical state, the carried code for a preserved
 * non-canonical state, null for no state - spec B5).
 */
fun CustomerFormDraft.toCustomerInput(): CustomerInput = CustomerInput(
    name = name,
    phone = phone,
    email = email,
    address = address,
    city = city,
    state = state,
    stateCode = stateCode,
    gstin = gstin,
)

/** The stored customer as an editable draft for the edit form. */
fun customerDraftFromSummary(summary: CustomerDebtSummary): CustomerFormDraft =
    CustomerFormDraft(
        name = summary.name,
        phone = summary.phone.orEmpty(),
        email = summary.email.orEmpty(),
        address = summary.address.orEmpty(),
        city = summary.city.orEmpty(),
        state = summary.state.orEmpty(),
        stateCode = summary.stateCode.orEmpty(),
        gstin = summary.gstin.orEmpty(),
    )

/**
 * State select options (web SupplierFormFields.tsx grammar):
 * "No state" first, then the customer's current non-canonical
 * state preserved as its own option when it is not canonical,
 * then every canonical [IndianStates.all] entry.
 */
sealed interface CustomerStateOption {
    data object NoState : CustomerStateOption

    data class Canonical(val state: IndianState) : CustomerStateOption

    data class Preserved(val name: String) : CustomerStateOption
}

fun customerStateOptions(draft: CustomerFormDraft): List<CustomerStateOption> {
    val options = mutableListOf<CustomerStateOption>(CustomerStateOption.NoState)
    val current = draft.state.trim()
    if (current.isNotEmpty() && IndianStates.codeForState(current) == null) {
        options += CustomerStateOption.Preserved(current)
    }
    options += IndianStates.all.map { CustomerStateOption.Canonical(it) }
    return options
}

/**
 * Apply a state selection to the draft (spec B5, web
 * SupplierFormFields.tsx onValueChange): "No state" clears both
 * state and carried code (never a stale preserved code), a
 * canonical state sets its derived code, and keeping the
 * preserved non-canonical value keeps its carried code.
 */
fun CustomerFormDraft.withStateSelected(option: CustomerStateOption): CustomerFormDraft =
    when (option) {
        CustomerStateOption.NoState -> copy(state = "", stateCode = "")
        is CustomerStateOption.Canonical -> copy(
            state = option.state.name,
            stateCode = option.state.code,
        )
        is CustomerStateOption.Preserved -> copy(
            state = option.name,
            stateCode = stateCode,
        )
    }

/** The option matching the draft's current state, for the dropdown. */
fun CustomerFormDraft.selectedStateOption(
    options: List<CustomerStateOption>,
): CustomerStateOption {
    val current = state.trim()
    if (current.isEmpty()) return CustomerStateOption.NoState
    return options.firstOrNull { option ->
        when (option) {
            CustomerStateOption.NoState -> false
            is CustomerStateOption.Canonical -> option.state.name == current
            is CustomerStateOption.Preserved -> option.name == current
        }
    } ?: CustomerStateOption.NoState
}

/**
 * Gross opening-balance prefill as a plain decimal rupee string:
 * opening_due + opening_paid (web lib/receipts.ts
 * defaultOpeningBalance - the dialog edits the gross value, so
 * receipts already applied are never silently written off).
 * Each term is floored at 0 like the web helper; paise are whole,
 * so no sub-paise rounding is needed. 150000 paise renders "1500".
 */
fun openingDebtGrossRaw(openingDuePaise: Long, openingPaidPaise: Long): String {
    val grossPaise = maxOf(openingDuePaise, 0L) + maxOf(openingPaidPaise, 0L)
    return BigDecimal.valueOf(grossPaise)
        .movePointLeft(2)
        .stripTrailingZeros()
        .toPlainString()
}
