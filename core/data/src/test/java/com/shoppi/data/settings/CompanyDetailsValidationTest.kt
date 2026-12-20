package com.shoppi.data.settings

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.gst.IndianStates
import org.junit.Test

class CompanyDetailsValidationTest {

    private fun validInput(
        name: String = "Acme Traders",
        gstin: String? = "18ABCDE1234F1ZZ",
        phone: String? = "+91 98765 43210",
        email: String? = "user4@example.com",
        invoicePrefix: String? = "ACME",
        pincode: String? = "380001",
    ): ShopOwnerInput = ShopOwnerInput(
        name = name,
        gstin = gstin,
        phone = phone,
        email = email,
        addressLine1 = "1 Market Street",
        addressLine2 = "Floor 2",
        city = "Ahmedabad",
        state = "Gujarat",
        stateCode = "24",
        pincode = pincode,
        invoicePrefix = invoicePrefix,
        bankName = "HDFC Bank",
        bankAccountHolder = "Acme Traders",
        bankAccountNumber = "50200012345678",
        bankBranch = "Ahmedabad Main",
        bankIfsc = "HDFC0000002",
    )

    @Test
    fun validFullInputPasses() {
        val result = CompanyDetailsValidation.validate(validInput())

        assertThat(result.ok).isTrue()
        assertThat(result.errors).isEmpty()
    }

    @Test
    fun blankOptionalFieldsPass() {
        val result = CompanyDetailsValidation.validate(
            validInput(gstin = "  ", phone = null, email = " ", pincode = "", invoicePrefix = null),
        )

        assertThat(result.ok).isTrue()
        assertThat(result.errors).isEmpty()
    }

    @Test
    fun blankNameFailsWithNameError() {
        val result = CompanyDetailsValidation.validate(validInput(name = "   "))

        assertThat(result.ok).isFalse()
        assertThat(result.errors).containsExactly("name", "Store Name is required.")
    }

    @Test
    fun nameLongerThan120CharsFails() {
        val result = CompanyDetailsValidation.validate(validInput(name = "a".repeat(121)))

        assertThat(result.ok).isFalse()
        assertThat(result.errors)
            .containsExactly("name", "Store Name must be 120 characters or fewer.")
    }

    @Test
    fun gstinFailingPatternFailsWithGstinError() {
        val result = CompanyDetailsValidation.validate(validInput(gstin = "18ABCDE1234F1Z"))

        assertThat(result.ok).isFalse()
        assertThat(result.errors)
            .containsExactly("gstin", "Enter a 15-character GSTIN or leave it blank.")
    }

    @Test
    fun gstinPatternValidButChecksumInvalidPassesBecauseWebValidationIsPatternOnly() {
        // Web ruling (company-details.ts:62,169-172): validateCompanyDetails
        // enforces only GSTIN_PATTERN. The mod-36 checksum helper
        // (indian-states.ts:85) is used solely as a Tally-import warning
        // (parties.ts:186-189). 18ABCDE1234F1Z5 matches the pattern but
        // fails the checksum, so settings validation must accept it.
        assertThat(IndianStates.hasValidGstinChecksum("18ABCDE1234F1Z5")).isFalse()

        val result = CompanyDetailsValidation.validate(validInput(gstin = "18ABCDE1234F1Z5"))

        assertThat(result.ok).isTrue()
        assertThat(result.errors).isEmpty()
    }

    @Test
    fun gstinWithValidChecksumPasses() {
        assertThat(IndianStates.hasValidGstinChecksum("18ABCDE1234F1ZZ")).isTrue()

        val result = CompanyDetailsValidation.validate(validInput(gstin = "18ABCDE1234F1ZZ"))

        assertThat(result.ok).isTrue()
    }

    @Test
    fun lowercaseGstinPassesAfterUppercasing() {
        val result = CompanyDetailsValidation.validate(validInput(gstin = " 18abcde1234f1zz "))

        assertThat(result.ok).isTrue()
    }

    @Test
    fun invalidPhoneFailsWithPhoneError() {
        val result = CompanyDetailsValidation.validate(validInput(phone = "abc"))

        assertThat(result.ok).isFalse()
        assertThat(result.errors)
            .containsExactly("phone", "Enter a valid phone number or leave it blank.")
    }

    @Test
    fun invalidEmailFailsWithEmailError() {
        val result = CompanyDetailsValidation.validate(validInput(email = "not-an-email"))

        assertThat(result.ok).isFalse()
        assertThat(result.errors)
            .containsExactly("email", "Enter a valid e-mail address or leave it blank.")
    }

    @Test
    fun invalidPincodeFailsWithPincodeError() {
        val result = CompanyDetailsValidation.validate(validInput(pincode = "12345"))

        assertThat(result.ok).isFalse()
        assertThat(result.errors)
            .containsExactly("pincode", "Enter a 6-digit pincode or leave it blank.")
    }

    @Test
    fun invoicePrefixLongerThanSixCleanedCharsFails() {
        val result = CompanyDetailsValidation.validate(validInput(invoicePrefix = "ABCDEFG"))

        assertThat(result.ok).isFalse()
        assertThat(result.errors)
            .containsExactly("invoicePrefix", "Use at most 6 letters or digits.")
    }

    @Test
    fun invoicePrefixIsCleanedBeforeLengthCheck() {
        // Web cleans to uppercase A-Z0-9 before the length check
        // (company-details.ts:189), so punctuation does not count.
        assertThat(CompanyDetailsValidation.validate(validInput(invoicePrefix = "in-v!")).ok).isTrue()
        assertThat(CompanyDetailsValidation.validate(validInput(invoicePrefix = "ab-cdefg")).ok)
            .isFalse()
    }

    @Test
    fun allInvalidFieldsReportEveryErrorInWebOrder() {
        val result = CompanyDetailsValidation.validate(
            validInput(
                name = "",
                gstin = "bad",
                phone = "abc",
                email = "bad",
                pincode = "123",
                invoicePrefix = "ABCDEFG",
            ),
        )

        assertThat(result.ok).isFalse()
        assertThat(result.errors.keys)
            .containsExactly("name", "gstin", "phone", "email", "pincode", "invoicePrefix")
            .inOrder()
    }

    @Test
    fun normalizeInvoicePrefixMirrorsWeb() {
        assertThat(CompanyDetailsValidation.normalizeInvoicePrefix(null)).isEqualTo("INV")
        assertThat(CompanyDetailsValidation.normalizeInvoicePrefix("  ")).isEqualTo("INV")
        assertThat(CompanyDetailsValidation.normalizeInvoicePrefix(" - ")).isEqualTo("INV")
        assertThat(CompanyDetailsValidation.normalizeInvoicePrefix(" ac-me ")).isEqualTo("ACME")
        assertThat(CompanyDetailsValidation.normalizeInvoicePrefix("abcdefg")).isEqualTo("ABCDEF")
    }
}
