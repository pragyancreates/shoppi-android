package com.shoppi.data.settings

import java.util.Locale

/**
 * Outcome of CompanyDetailsValidation.validate, mirroring the web
 * CompanyDetailsValidation result shape ({ ok, errors }) from
 * src/lib/company-details.ts:45-48. errors preserves the web check
 * order: name, gstin, phone, email, pincode, invoicePrefix.
 */
data class ValidationResult(
    val ok: Boolean,
    val errors: Map<String, String>,
)

/**
 * Pure validation of shop-owner details, copied rule-for-rule from the
 * web validateCompanyDetails (src/lib/company-details.ts:160-195).
 * No Android dependencies, so it is JVM unit-testable.
 *
 * GSTIN ruling: the web settings validation is PATTERN-ONLY. It checks
 * the pattern at company-details.ts:62 after trim+uppercase
 * (company-details.ts:169-172) and never calls the mod-36 checksum
 * helper hasValidGstinChecksum (src/lib/indian-states.ts:85-96),
 * whose only caller is the Tally import organizer as a severity
 * "warning" kept-for-review check
 * (src/lib/tally-import/organizer/parties.ts:186-189). A pattern-valid
 * GSTIN with a bad check digit therefore passes here, exactly as on web.
 *
 * Bank fields carry no validation on web (saveCompanyBankDetails in
 * src/lib/company-settings.ts:78-96 applies textOrNull only), and none
 * is invented here.
 */
object CompanyDetailsValidation {

    const val COMPANY_NAME_MAX_LENGTH = 120
    const val INVOICE_PREFIX_MAX_LENGTH = 6

    private val gstinPattern = Regex("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$")
    private val emailPattern = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    private val phonePattern = Regex("^[+()\\-\\s0-9]{6,20}$")
    private val pincodePattern = Regex("^[0-9]{6}$")

    fun validate(input: ShopOwnerInput): ValidationResult {
        val errors = linkedMapOf<String, String>()

        val name = clean(input.name)
        if (name.isEmpty()) {
            errors["name"] = "Store Name is required."
        } else if (name.length > COMPANY_NAME_MAX_LENGTH) {
            errors["name"] = "Store Name must be ${COMPANY_NAME_MAX_LENGTH} characters or fewer."
        }

        val gstin = clean(input.gstin).uppercase(Locale.ROOT)
        if (gstin.isNotEmpty() && !gstinPattern.matches(gstin)) {
            errors["gstin"] = "Enter a 15-character GSTIN or leave it blank."
        }

        val phone = clean(input.phone)
        if (phone.isNotEmpty() && !phonePattern.matches(phone)) {
            errors["phone"] = "Enter a valid phone number or leave it blank."
        }

        val email = clean(input.email)
        if (email.isNotEmpty() && !emailPattern.matches(email)) {
            errors["email"] = "Enter a valid e-mail address or leave it blank."
        }

        val pincode = clean(input.pincode)
        if (pincode.isNotEmpty() && !pincodePattern.matches(pincode)) {
            errors["pincode"] = "Enter a 6-digit pincode or leave it blank."
        }

        val rawPrefix = cleanInvoicePrefixChars(input.invoicePrefix)
        if (rawPrefix.length > INVOICE_PREFIX_MAX_LENGTH) {
            errors["invoicePrefix"] = "Use at most ${INVOICE_PREFIX_MAX_LENGTH} letters or digits."
        }

        return ValidationResult(ok = errors.isEmpty(), errors = errors)
    }

    /**
     * Web normalizeInvoicePrefix (company-details.ts:124-133):
     * uppercase A-Z0-9 only, at most six characters, blank falls back
     * to "INV".
     */
    fun normalizeInvoicePrefix(value: String?): String {
        val cleaned = cleanInvoicePrefixChars(value).take(INVOICE_PREFIX_MAX_LENGTH)
        return cleaned.ifEmpty { "INV" }
    }

    private fun clean(value: String?): String = value?.trim().orEmpty()

    private fun cleanInvoicePrefixChars(value: String?): String =
        clean(value).uppercase(Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }
}
