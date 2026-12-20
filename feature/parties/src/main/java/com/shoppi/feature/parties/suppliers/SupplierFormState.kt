package com.shoppi.feature.parties.suppliers

import com.shoppi.data.party.SupplierInput
import com.shoppi.data.party.SupplierListItem
import com.shoppi.model.Quantity
import com.shoppi.model.gst.IndianState
import com.shoppi.model.gst.IndianStates
import java.math.BigDecimal

/**
 * Supplier create/edit form state (spec section 5.2), mirroring
 * web SupplierFormSheet.tsx (zod messages verbatim: "Name is
 * required", "Invalid email", "Must be a whole number",
 * "Must be 0 or more", "Must be 365 or less") and
 * SupplierFormFields.tsx (blank numerics stay null, never 0;
 * state select with preserved non-canonical value).
 *
 * Numeric fields are carried as raw typed text: blank means null.
 * An unparseable minimum-order text reports the plan-pinned
 * Android message "Enter a valid number." (web's number input
 * makes NaN unreachable there, so the zod "Must be 0 or more"
 * would be wrong for it); a parseable negative still reports
 * "Must be 0 or more" like web.
 */
data class SupplierFormDraft(
    val name: String = "",
    val contactName: String = "",
    val email: String = "",
    val phone: String = "",
    val address: String = "",
    val city: String = "",
    val state: String = "",
    val stateCode: String = "",
    val gstin: String = "",
    val paymentTerms: String = "",
    val notes: String = "",
    val leadTimeDaysRaw: String = "",
    val minOrderQtyRaw: String = "",
    val isActive: Boolean = true,
)

/**
 * One open supplier form in [SuppliersUiState]: create when
 * [partyId] is null, edit when set. [wasActive] is the stored
 * active flag captured when the form opened; the repository
 * splits activation flips (setSupplierActive) from field updates,
 * so a changed switch is applied after the field save.
 * Failures render inside the sheet (field errors under their
 * fields, sheet-level failures as [generalError]); storage
 * exceptions land here via the ViewModel handler, never a crash.
 */
data class SupplierFormUi(
    val partyId: String? = null,
    val draft: SupplierFormDraft = SupplierFormDraft(),
    val wasActive: Boolean = true,
    val busy: Boolean = false,
    val fieldErrors: Map<String, String> = emptyMap(),
    val generalError: String? = null,
    val submitAttempted: Boolean = false,
)

const val SUPPLIER_NAME_REQUIRED_MESSAGE = "Name is required"
const val SUPPLIER_INVALID_EMAIL_MESSAGE = "Invalid email"
const val SUPPLIER_LEAD_WHOLE_MESSAGE = "Must be a whole number"
const val SUPPLIER_LEAD_MIN_MESSAGE = "Must be 0 or more"
const val SUPPLIER_LEAD_MAX_MESSAGE = "Must be 365 or less"
const val SUPPLIER_MIN_ORDER_MIN_MESSAGE = "Must be 0 or more"
const val SUPPLIER_MIN_ORDER_INVALID_MESSAGE = "Enter a valid number."

const val MAX_SUPPLIER_LEAD_TIME_DAYS = 365

// Same pattern as PartyRepository.validateSupplier and the
// existing Android email checks; the messages stay web verbatim.
private val SUPPLIER_EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

/** Parsed lead days: null when blank or unparseable/out of range shape. */
internal fun parseSupplierLeadTimeDays(raw: String): Int? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val value = trimmed.toBigDecimalOrNull() ?: return null
    if (value.stripTrailingZeros().scale() > 0) return null
    return try {
        value.toInt()
    } catch (e: Exception) {
        null
    }
}

/** Parsed minimum order quantity: null when blank or unparseable. */
internal fun parseSupplierMinOrderQty(raw: String): Quantity? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return Quantity.parse(trimmed)
}

fun validateSupplierDraft(draft: SupplierFormDraft): Map<String, String> {
    val errors = LinkedHashMap<String, String>()
    if (draft.name.trim().isEmpty()) {
        errors["name"] = SUPPLIER_NAME_REQUIRED_MESSAGE
    }
    val email = draft.email.trim()
    if (email.isNotEmpty() && !SUPPLIER_EMAIL_PATTERN.matches(email)) {
        errors["email"] = SUPPLIER_INVALID_EMAIL_MESSAGE
    }
    val leadRaw = draft.leadTimeDaysRaw.trim()
    if (leadRaw.isNotEmpty()) {
        val lead = leadRaw.toBigDecimalOrNull()
        when {
            lead == null || lead.stripTrailingZeros().scale() > 0 ->
                errors["leadTimeDays"] = SUPPLIER_LEAD_WHOLE_MESSAGE
            lead.signum() < 0 ->
                errors["leadTimeDays"] = SUPPLIER_LEAD_MIN_MESSAGE
            lead.compareTo(BigDecimal.valueOf(MAX_SUPPLIER_LEAD_TIME_DAYS.toLong())) > 0 ->
                errors["leadTimeDays"] = SUPPLIER_LEAD_MAX_MESSAGE
        }
    }
    val minRaw = draft.minOrderQtyRaw.trim()
    if (minRaw.isNotEmpty()) {
        val parsed = minRaw.toBigDecimalOrNull()
        when {
            parsed == null -> errors["minOrderQty"] = SUPPLIER_MIN_ORDER_INVALID_MESSAGE
            parsed.signum() < 0 -> errors["minOrderQty"] = SUPPLIER_MIN_ORDER_MIN_MESSAGE
            Quantity.parse(minRaw) == null ->
                errors["minOrderQty"] = SUPPLIER_MIN_ORDER_INVALID_MESSAGE
        }
    }
    return errors
}

/**
 * The draft as repository input. Fields are carried as typed:
 * PartyRepository trims them, stores blank optionals as null,
 * derives the stored state_code (spec B5), maps blank numerics
 * to null, and starts new suppliers active (the ViewModel flips
 * via setSupplierActive when the draft switch is off).
 */
fun SupplierFormDraft.toSupplierInput(): SupplierInput = SupplierInput(
    name = name,
    contactName = contactName,
    email = email,
    phone = phone,
    address = address,
    city = city,
    state = state,
    stateCode = stateCode,
    gstin = gstin,
    paymentTerms = paymentTerms,
    notes = notes,
    leadTimeDays = parseSupplierLeadTimeDays(leadTimeDaysRaw),
    minOrderQty = parseSupplierMinOrderQty(minOrderQtyRaw),
)

/** Stored milli quantity as editable raw text (5_000 -> "5", 2_500 -> "2.5"). */
internal fun minOrderQtyRawFromMilli(milli: Long): String =
    BigDecimal.valueOf(milli).movePointLeft(3).stripTrailingZeros().toPlainString()

/** The stored supplier as an editable draft for the edit form. */
fun supplierDraftFromItem(item: SupplierListItem): SupplierFormDraft = SupplierFormDraft(
    name = item.name,
    contactName = item.contactPerson.orEmpty(),
    email = item.email.orEmpty(),
    phone = item.phone.orEmpty(),
    address = item.address.orEmpty(),
    city = item.city.orEmpty(),
    state = item.state.orEmpty(),
    stateCode = item.stateCode.orEmpty(),
    gstin = item.gstin.orEmpty(),
    paymentTerms = item.paymentTerms.orEmpty(),
    notes = item.notes.orEmpty(),
    leadTimeDaysRaw = item.leadTimeDays?.toString().orEmpty(),
    minOrderQtyRaw = item.minOrderQtyMilli?.let(::minOrderQtyRawFromMilli).orEmpty(),
    isActive = item.isActive,
)

/**
 * State select options (web SupplierFormFields.tsx grammar):
 * "No state" first, then the current non-canonical state
 * preserved as its own option when not canonical, then every
 * canonical [IndianStates.all] entry.
 */
sealed interface SupplierStateOption {
    data object NoState : SupplierStateOption

    data class Canonical(val state: IndianState) : SupplierStateOption

    data class Preserved(val name: String) : SupplierStateOption
}

fun supplierStateOptions(draft: SupplierFormDraft): List<SupplierStateOption> {
    val options = mutableListOf<SupplierStateOption>(SupplierStateOption.NoState)
    val current = draft.state.trim()
    if (current.isNotEmpty() && IndianStates.codeForState(current) == null) {
        options += SupplierStateOption.Preserved(current)
    }
    options += IndianStates.all.map { SupplierStateOption.Canonical(it) }
    return options
}

/**
 * Apply a state selection to the draft (spec B5, web
 * SupplierFormFields.tsx onValueChange): "No state" clears both
 * state and carried code (never a stale preserved code), a
 * canonical state sets its derived code, and keeping the
 * preserved non-canonical value keeps its carried code.
 */
fun SupplierFormDraft.withStateSelected(option: SupplierStateOption): SupplierFormDraft =
    when (option) {
        SupplierStateOption.NoState -> copy(state = "", stateCode = "")
        is SupplierStateOption.Canonical -> copy(
            state = option.state.name,
            stateCode = option.state.code,
        )
        is SupplierStateOption.Preserved -> copy(
            state = option.name,
            stateCode = stateCode,
        )
    }

/** The option matching the draft's current state, for the dropdown. */
fun SupplierFormDraft.selectedStateOption(
    options: List<SupplierStateOption>,
): SupplierStateOption {
    val current = state.trim()
    if (current.isEmpty()) return SupplierStateOption.NoState
    return options.firstOrNull { option ->
        when (option) {
            SupplierStateOption.NoState -> false
            is SupplierStateOption.Canonical -> option.state.name == current
            is SupplierStateOption.Preserved -> option.name == current
        }
    } ?: SupplierStateOption.NoState
}