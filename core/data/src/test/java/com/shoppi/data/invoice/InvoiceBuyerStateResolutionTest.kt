package com.shoppi.data.invoice

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.gst.InvoiceTaxPolicy
import com.shoppi.model.gst.buyerGstinBlocksSave
import com.shoppi.model.gst.invoiceTaxPolicyFromStates
import org.junit.Test

/**
 * Host-runnable assertions for the single buyer-state resolution used by
 * [InvoiceRepository.saveInvoice]. The end-to-end cases live in the
 * androidTest suite (device gate); these pin the shared resolver so the
 * persistence/party fallout is observable without a device.
 */
class InvoiceBuyerStateResolutionTest {

    @Test
    fun gstinStateIsUsedForBothTaxPolicyAndPersistedBuyerFields() {
        val resolved = resolveInvoiceBuyerState(
            buyerStateName = "",
            buyerStateCode = "",
            buyerGstin = "27AAAAA0000A1Z5",
            companyStateName = "West Bengal",
            companyStateCode = "19",
        )

        assertThat(resolved.stateName).isEqualTo("Maharashtra")
        assertThat(resolved.stateCode).isEqualTo("27")
        assertThat(invoiceTaxPolicyFromStates(resolved.taxStates))
            .isEqualTo(InvoiceTaxPolicy.INTER)
    }

    @Test
    fun blankBuyerStateFallsBackToCompanyState() {
        val resolved = resolveInvoiceBuyerState(
            buyerStateName = "  ",
            buyerStateCode = "",
            buyerGstin = "",
            companyStateName = "West Bengal",
            companyStateCode = "23",
        )

        assertThat(resolved.stateName).isEqualTo("West Bengal")
        assertThat(resolved.stateCode).isEqualTo("23")
        assertThat(invoiceTaxPolicyFromStates(resolved.taxStates))
            .isEqualTo(InvoiceTaxPolicy.INTRA)
    }

    @Test
    fun explicitBuyerStateBeatsGstinAndCompanyFallback() {
        val resolved = resolveInvoiceBuyerState(
            buyerStateName = "Karnataka",
            buyerStateCode = "29",
            buyerGstin = "27AAAAA0000A1Z5",
            companyStateName = "West Bengal",
            companyStateCode = "19",
        )

        assertThat(resolved.stateName).isEqualTo("Karnataka")
        assertThat(resolved.stateCode).isEqualTo("29")
        assertThat(invoiceTaxPolicyFromStates(resolved.taxStates))
            .isEqualTo(InvoiceTaxPolicy.INTER)
    }

    @Test
    fun malformedGstinStillBlocksTaxPolicyDespiteCompanyFallback() {
        val resolved = resolveInvoiceBuyerState(
            buyerStateName = "",
            buyerStateCode = "",
            buyerGstin = "not-a-gstin",
            companyStateName = "West Bengal",
            companyStateCode = "19",
        )

        assertThat(resolved.stateName).isEqualTo("West Bengal")
        assertThat(resolved.stateCode).isEqualTo("19")
        assertThat(buyerGstinBlocksSave(resolved.taxStates)).isTrue()
        assertThat(invoiceTaxPolicyFromStates(resolved.taxStates))
            .isEqualTo(InvoiceTaxPolicy.BLOCKED)
    }
}
