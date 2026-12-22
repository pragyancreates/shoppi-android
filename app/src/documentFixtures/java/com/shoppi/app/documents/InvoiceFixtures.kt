package com.shoppi.app.documents

import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.StoredInvoiceLine

internal class InvoiceFixtures {
    /**
     * Intra-state fixture (West Bengal seller and buyer): three
     * 18%-GST lines -- a refrigerator with model/serials/HSN, a
     * discounted washing machine (10%) and an installation service
     * line -- with bank details, round-off -0.50, grand total
     * taxable 800,000 + CGST/SGST 72,000 each - 50 round-off
     * = 943,950 paise. Amounts are sized so every mono rate /
     * amount label stays on one line in these baselines at Geist
     * Mono's measured 0.600em advance (rate labels <= 8 chars,
     * grand label <= 10 chars including the rupee prefix). Wider
     * labels wrap inside their row in both renderers
     * (post-Task-7) instead of overflowing or clipping, so the
     * modest amounts here keep single-line baseline cells; they
     * are not a width limit.
     * Shape mirrors InvoiceDocumentBuilderTest.
     */
    fun intraDetail() = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-101",
            invoiceNo = "INV-2026-101",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 943_950L,
            amountPaidPaise = 400_000L,
            balanceDuePaise = 543_950L,
            paymentStatus = PaymentStatus.PARTIAL,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
            phone = "9800011122",
            address = "12 MG Road, Kolkata",
            gstin = "19AAECA5678F1Z9",
            stateName = "West Bengal",
            stateCode = "19",
            placeOfSupplyName = "West Bengal",
            placeOfSupplyCode = "19",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 800_000L,
        cgstTotalPaise = 72_000L,
        sgstTotalPaise = 72_000L,
        igstTotalPaise = 0L,
        roundOffPaise = -50L,
        partyId = "cust-1",
        sellerName = "Sharma Electronics",
        sellerGstin = "19AAKCS1234F1Z5",
        sellerAddressLines = listOf("42 Park Street", "Near New Market", "Kolkata", "West Bengal", "700016"),
        sellerStateName = "West Bengal",
        sellerCity = "Kolkata",
        sellerStateCode = "19",
        sellerPincode = "700016",
        sellerPhone = "03322223333",
        sellerEmail = "user9@example.com",
        sellerBankName = "HDFC Bank",
        sellerBankAccountHolder = "Ramesh Sharma",
        sellerBankAccountNumber = "50100234567890",
        sellerBankBranch = "Park Street",
        sellerBankIfsc = "HDFC0000002",
        lines = listOf(
            storedLine(
                id = "stored-1",
                position = 1,
                description = "Samsung Double Door Refrigerator",
                modelNo = "RT28T5021S8",
                hsnSac = "8418",
                quantityMilli = 1_000L,
                rateInclusivePaise = 649_000L,
                taxableAmountPaise = 550_000L,
                cgst = 49_500L,
                sgst = 49_500L,
                lineTotalPaise = 649_000L,
                serials = listOf("SER1001", "SER1002"),
            ),
            storedLine(
                id = "stored-2",
                position = 2,
                description = "LG Front Load Washing Machine",
                modelNo = "FHM1408ANW",
                hsnSac = "8450",
                quantityMilli = 2_000L,
                discountBps = 1_000,
                rateInclusivePaise = 118_000L,
                taxableAmountPaise = 200_000L,
                cgst = 18_000L,
                sgst = 18_000L,
                lineTotalPaise = 236_000L,
                serials = listOf("LG2026A001"),
            ),
            storedLine(
                id = "stored-3",
                position = 3,
                description = "Installation and Demo Service",
                modelNo = null,
                hsnSac = "9983",
                quantityMilli = 1_000L,
                rateInclusivePaise = 59_000L,
                taxableAmountPaise = 50_000L,
                cgst = 4_500L,
                sgst = 4_500L,
                lineTotalPaise = 59_000L,
                serials = emptyList(),
                isStockTracked = false,
                serviceNote = "Installation included",
            ),
        ),
    )

    /**
     * Inter-state (IGST) variant of [intraDetail]: same lines and
     * totals with CGST/SGST folded into IGST per line, and a
     * Maharashtra buyer (state and place of supply 27) against the
     * West Bengal seller.
     */
    fun interDetail(): InvoiceDetail {
        val intra = intraDetail()
        return intra.copy(
            invoice = intra.invoice.copy(
                id = "inv-102",
                invoiceNo = "INV-2026-102",
                invoiceDateIso = "2026-12-11",
                buyerName = "Deccan Home Appliances",
            ),
            buyer = intra.buyer.copy(
                name = "Deccan Home Appliances",
                phone = "9820011122",
                address = "45 FC Road, Pune",
                gstin = "27AAKCA5678F1Z9",
                stateName = "Maharashtra",
                stateCode = "27",
                placeOfSupplyName = "Maharashtra",
                placeOfSupplyCode = "27",
            ),
            cgstTotalPaise = 0L,
            sgstTotalPaise = 0L,
            igstTotalPaise = 144_000L,
            lines = intra.lines.map { line ->
                line.copy(
                    cgstAmountPaise = 0L,
                    sgstAmountPaise = 0L,
                    igstAmountPaise = line.cgstAmountPaise + line.sgstAmountPaise,
                )
            },
        )
    }

    fun storedLine(
        id: String,
        position: Int,
        description: String,
        modelNo: String?,
        hsnSac: String?,
        quantityMilli: Long,
        rateInclusivePaise: Long,
        discountBps: Int = 0,
        taxableAmountPaise: Long,
        cgst: Long,
        sgst: Long,
        lineTotalPaise: Long,
        serials: List<String>,
        isStockTracked: Boolean = true,
        serviceNote: String? = null,
    ) = StoredInvoiceLine(
        id = id,
        position = position,
        itemId = "item-$position",
        description = description,
        modelNo = modelNo,
        hsnSac = hsnSac,
        quantityMilli = quantityMilli,
        unit = "Nos",
        rateInclusivePaise = rateInclusivePaise,
        gstRatePercent = 18,
        discountBps = discountBps,
        taxableAmountPaise = taxableAmountPaise,
        cgstAmountPaise = cgst,
        sgstAmountPaise = sgst,
        igstAmountPaise = 0L,
        lineTotalPaise = lineTotalPaise,
        serials = serials,
        isStockTracked = isStockTracked,
        serviceNote = serviceNote,
    )
}
