package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Money
import org.junit.Assert.assertThrows
import org.junit.Test

class GstContextTest {
    @Test fun `seller and place in same state are intra`() {
        val intra = resolveTaxContext(TaxContextInput(sellerStateCode = "18", placeOfSupplyCode = "18"))
        assertThat(intra.status).isEqualTo(TaxStatus.INTRA)
        assertThat(intra.interState).isFalse()
        assertThat(intra.sellerState?.name).isEqualTo("Assam")
    }

    @Test fun `seller and place in different states are inter`() {
        val inter = resolveTaxContext(TaxContextInput(sellerStateCode = "18", placeOfSupplyCode = "19"))
        assertThat(inter.status).isEqualTo(TaxStatus.INTER)
        assertThat(inter.interState).isTrue()
        assertThat(inter.placeOfSupply?.name).isEqualTo("West Bengal")
    }

    @Test fun `seller state resolves from GSTIN`() {
        val fromGstin = resolveTaxContext(TaxContextInput(sellerGstin = "18AAAAA0000A1Z5", placeOfSupplyCode = "18"))
        assertThat(fromGstin.sellerState?.code).isEqualTo("18")
    }

    @Test fun `buyer state by name drives place of supply`() {
        val buyerFallback = resolveTaxContext(TaxContextInput(sellerStateCode = "18", buyerState = "West Bengal"))
        assertThat(buyerFallback.buyerState?.code).isEqualTo("19")
        assertThat(buyerFallback.placeOfSupply?.code).isEqualTo("19")
    }

    @Test fun `blank seller state is unknown`() {
        val unknownSeller = resolveTaxContext(
            TaxContextInput(sellerStateCode = "", sellerState = "", sellerGstin = "", placeOfSupplyCode = "19"),
        )
        assertThat(unknownSeller.status).isEqualTo(TaxStatus.UNKNOWN)
        assertThat(unknownSeller.interState).isFalse()
    }

    @Test fun `stored IGST wins over intra place`() {
        val storedIgst = resolveStoredInvoiceTaxContext(
            StoredInvoiceTaxContextInput(
                TaxContextInput(sellerStateCode = "18", placeOfSupplyCode = "18"),
                igstTotal = Money.fromRupees("1800"),
            ),
        )
        assertThat(storedIgst.interState).isTrue()
        assertThat(storedIgst.status).isEqualTo(TaxStatus.INTER)
    }

    @Test fun `stored CGST and SGST win over inter place`() {
        val storedIntra = resolveStoredInvoiceTaxContext(
            StoredInvoiceTaxContextInput(
                TaxContextInput(sellerStateCode = "18", placeOfSupplyCode = "19"),
                cgstTotal = Money.fromRupees("900"),
                sgstTotal = Money.fromRupees("900"),
            ),
        )
        assertThat(storedIntra.interState).isFalse()
        assertThat(storedIntra.status).isEqualTo(TaxStatus.INTRA)
    }

    @Test fun `stored zero heads fall back to place`() {
        val storedZero = resolveStoredInvoiceTaxContext(
            StoredInvoiceTaxContextInput(TaxContextInput(sellerStateCode = "18", placeOfSupplyCode = "19")),
        )
        assertThat(storedZero.interState).isTrue()
    }

    @Test fun `stored IGST wins when CGST is also present`() {
        val stored = resolveStoredInvoiceTaxContext(
            StoredInvoiceTaxContextInput(
                TaxContextInput(sellerStateCode = "18", placeOfSupplyCode = "19"),
                cgstTotal = Money.fromRupees("900"),
                igstTotal = Money.fromRupees("1800"),
            ),
        )
        assertThat(stored.status).isEqualTo(TaxStatus.INTER)
        assertThat(stored.interState).isTrue()
    }

    @Test fun `all blank stored context resolves to nothing`() {
        val blankStored = resolveStoredInvoiceTaxContext(
            StoredInvoiceTaxContextInput(
                TaxContextInput(
                    sellerStateCode = "",
                    sellerState = "",
                    sellerGstin = "",
                    buyerStateCode = "",
                    buyerState = "",
                    buyerGstin = "",
                    placeOfSupplyCode = "",
                    placeOfSupply = "",
                ),
            ),
        )
        assertThat(blankStored.sellerState).isNull()
        assertThat(blankStored.buyerState).isNull()
        assertThat(blankStored.placeOfSupply).isNull()
        assertThat(blankStored.status).isEqualTo(TaxStatus.UNKNOWN)
    }

    @Test fun `GSTIN hint flags state mismatches`() {
        val hint = gstinStateHint(gstin = "19AAAAA0000A1Z5", buyerStateCode = "18", placeOfSupplyCode = "18")
        assertThat(hint.gstinState?.code).isEqualTo("19")
        assertThat(hint.buyerMismatch).isTrue()
        assertThat(hint.placeOfSupplyMismatch).isTrue()
    }

    @Test fun `invalid GSTIN hint has no state and no mismatch`() {
        val invalidHint = gstinStateHint(gstin = "not-a-gstin", buyerStateCode = "18")
        assertThat(invalidHint.gstinState).isNull()
        assertThat(invalidHint.buyerMismatch).isFalse()
        assertThat(invalidHint.placeOfSupplyMismatch).isFalse()
    }

    @Test fun `next place of supply follows buyer unless touched`() {
        assertThat(
            nextPlaceOfSupply(
                currentPlaceOfSupplyCode = "18",
                previousBuyerStateCode = "18",
                nextBuyerStateCode = "19",
                placeOfSupplyTouched = false,
            ),
        ).isEqualTo("19")
        assertThat(
            nextPlaceOfSupply(
                currentPlaceOfSupplyCode = "18",
                previousBuyerStateCode = "18",
                nextBuyerStateCode = "19",
                placeOfSupplyTouched = true,
            ),
        ).isEqualTo("18")
    }

    @Test fun `GST rate labels`() {
        assertThat(gstRateLabel(GstRate(18), interState = false)).isEqualTo("18% (9% + 9%)")
        assertThat(gstRateLabel(GstRate(18), interState = true)).isEqualTo("18% (IGST)")
        assertThat(gstRateLabel(GstRate(5), interState = false)).isEqualTo("5% (2.5% + 2.5%)")
        assertThat(gstRateLabel(GstRate(0), interState = false)).isEqualTo("0% (Exempt)")
        assertThat(gstRateLabel(GstRate(0), interState = true)).isEqualTo("0% (Exempt)")
        assertThat(gstRateLabel(GstRate(28), interState = false)).isEqualTo("28% (14% + 14%)")
        assertThat(gstRateLabel(GstRate(12), interState = true)).isEqualTo("12% (IGST)")
    }

    @Test fun `GstRate only allows the standard slabs`() {
        assertThat(GstRate(0).percent).isEqualTo(0)
        assertThat(GstRate(5).percent).isEqualTo(5)
        assertThat(GstRate(12).percent).isEqualTo(12)
        assertThat(GstRate(18).percent).isEqualTo(18)
        assertThat(GstRate(28).percent).isEqualTo(28)
        assertThrows(IllegalArgumentException::class.java) { GstRate(7) }
        assertThrows(IllegalArgumentException::class.java) { GstRate(-5) }
    }

    @Test fun `policy blocks unresolved seller and buyer states`() {
        assertThat(
            resolveInvoiceTaxPolicy(InvoiceTaxPolicyInput(buyerHasState = false)),
        ).isEqualTo(InvoiceTaxPolicy.BLOCKED)
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(
                    TaxContextInput(sellerStateCode = "18", buyerStateCode = "XX"),
                    buyerHasState = true,
                ),
            ),
        ).isEqualTo(InvoiceTaxPolicy.BLOCKED)
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(
                    TaxContextInput(sellerStateCode = "18", placeOfSupplyCode = "XX"),
                ),
            ),
        ).isEqualTo(InvoiceTaxPolicy.BLOCKED)
    }

    @Test fun `policy uses seller state for a walk-in buyer`() {
        assertThat(
            resolveInvoiceTaxPolicy(InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18"))),
        ).isEqualTo(InvoiceTaxPolicy.INTRA)
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerStateCode = "27"), buyerHasState = true),
            ),
        ).isEqualTo(InvoiceTaxPolicy.INTER)
    }

    @Test fun `policy place of supply drives the tax type`() {
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(
                    TaxContextInput(sellerStateCode = "18", buyerStateCode = "18", placeOfSupplyCode = "27"),
                ),
            ),
        ).isEqualTo(InvoiceTaxPolicy.INTER)
    }

    @Test fun `policy resolves buyer state from a valid GSTIN`() {
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerStateCode = "", buyerGstin = "27AAAAA0000A1Z5")),
            ),
        ).isEqualTo(InvoiceTaxPolicy.INTER)
    }

    @Test fun `malformed buyer GSTIN blocks only as the sole state source`() {
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerStateCode = "", buyerGstin = "not-a-gstin")),
            ),
        ).isEqualTo(InvoiceTaxPolicy.BLOCKED)
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerStateCode = "", buyerGstin = "99AAAAA0000A1Z5")),
            ),
        ).isEqualTo(InvoiceTaxPolicy.BLOCKED)
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerStateCode = "18", buyerGstin = "not-a-gstin")),
            ),
        ).isEqualTo(InvoiceTaxPolicy.INTRA)
        assertThat(
            resolveInvoiceTaxPolicy(
                InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerStateCode = "27", buyerGstin = "not-a-gstin")),
            ),
        ).isEqualTo(InvoiceTaxPolicy.INTER)
    }

    @Test fun `B2C label counts as an absent GSTIN`() {
        assertThat(
            resolveInvoiceTaxPolicy(InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerGstin = "B2C"))),
        ).isEqualTo(InvoiceTaxPolicy.INTRA)

        val b2cStates = resolveInvoiceStates(InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerGstin = "B2C")))
        assertThat(b2cStates.buyerGstinPresent).isFalse()
        assertThat(b2cStates.buyerGstinResolves).isTrue()
        assertThat(b2cStates.buyerGstinState).isNull()
        assertThat(buyerGstinBlocksSave(b2cStates)).isFalse()
    }

    @Test fun `shared resolver reports GSTIN assessment`() {
        val malformedStates = resolveInvoiceStates(
            InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerStateCode = "27", buyerGstin = "garbage")),
        )
        assertThat(malformedStates.buyerGstinPresent).isTrue()
        assertThat(malformedStates.buyerGstinResolves).isFalse()
        assertThat(malformedStates.buyerState?.code).isEqualTo("27")
        assertThat(buyerGstinBlocksSave(malformedStates)).isFalse()

        val gstinOnlyStates = resolveInvoiceStates(
            InvoiceTaxPolicyInput(TaxContextInput(sellerStateCode = "18", buyerGstin = "garbage")),
        )
        assertThat(buyerGstinBlocksSave(gstinOnlyStates)).isTrue()
    }

    @Test fun `policy from resolved states blocks a missing seller`() {
        val states = resolveInvoiceStates(InvoiceTaxPolicyInput(TaxContextInput(placeOfSupplyCode = "19")))
        assertThat(states.sellerState).isNull()
        assertThat(invoiceTaxPolicyFromStates(states)).isEqualTo(InvoiceTaxPolicy.BLOCKED)
    }
}
