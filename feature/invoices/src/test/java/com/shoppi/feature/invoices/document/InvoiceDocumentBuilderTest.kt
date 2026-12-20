package com.shoppi.feature.invoices.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.StoredInvoiceLine
import com.shoppi.model.Money
import org.junit.Test

/**
 * InvoiceDocument builder pins (M12 Task 4, spec section 7):
 * inter/intra tax rows and analysis, POS label, round-off rule,
 * words, seller/buyer/bank blank-segment omission, serial and
 * description wrapping. Fixture shape copied from
 * InvoiceDetailViewModelTest.fixtureDetail().
 */
class InvoiceDocumentBuilderTest {

    private fun storedLine(
        id: String = "line-stored-1",
        description: String = "Samsung Fridge",
        modelNo: String? = "RT28",
        hsnSac: String? = "8418",
        quantityMilli: Long = 3000L,
        unit: String = "Nos",
        rateInclusivePaise: Long = 59000L,
        gstRatePercent: Int = 18,
        discountBps: Int = 0,
        taxableAmountPaise: Long = 100000L,
        cgst: Long = 9000L,
        sgst: Long = 9000L,
        igst: Long = 0L,
        serials: List<String> = listOf("SER1", "SER2"),
        serviceNote: String? = null,
    ) = StoredInvoiceLine(
        id = id,
        position = 1,
        itemId = "item-1",
        description = description,
        modelNo = modelNo,
        hsnSac = hsnSac,
        quantityMilli = quantityMilli,
        unit = unit,
        rateInclusivePaise = rateInclusivePaise,
        gstRatePercent = gstRatePercent,
        discountBps = discountBps,
        taxableAmountPaise = taxableAmountPaise,
        cgstAmountPaise = cgst,
        sgstAmountPaise = sgst,
        igstAmountPaise = igst,
        lineTotalPaise = 118000L,
        serials = serials,
        isStockTracked = true,
        serviceNote = serviceNote,
    )

    private fun fixtureDetail(line: StoredInvoiceLine = storedLine()) = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-1",
            invoiceNo = "INV-2026-001",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 118000L,
            amountPaidPaise = 59000L,
            balanceDuePaise = 59000L,
            paymentStatus = PaymentStatus.PARTIAL,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
            phone = "9800000001",
            address = "12 MG Road",
            gstin = "",
            stateName = "West Bengal",
            stateCode = "19",
            placeOfSupplyName = "West Bengal",
            placeOfSupplyCode = "19",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100000L,
        cgstTotalPaise = 9000L,
        sgstTotalPaise = 9000L,
        igstTotalPaise = 0L,
        roundOffPaise = 0L,
        partyId = "cust-1",
        sellerName = "Test Store",
        sellerGstin = "19ABCDE1234F1Z5",
        sellerAddressLines = listOf("1 Main St", "Park Street", "Kolkata", "West Bengal", "700001"),
        sellerStateName = "West Bengal",
        sellerCity = "Kolkata",
        sellerStateCode = "19",
        sellerPincode = "700001",
        sellerPhone = "03340000000",
        sellerEmail = "store@example.com",
        sellerBankName = "HDFC Bank",
        sellerBankAccountHolder = "",
        sellerBankAccountNumber = "50100123456789",
        sellerBankBranch = "Fort",
        sellerBankIfsc = "HDFC0000002",
        lines = listOf(line),
    )

    @Test fun layoutConstantsArePinned() {
        assertThat(InvoiceLayout.PAGE_WIDTH_PT).isEqualTo(595.28f)
        assertThat(InvoiceLayout.PAGE_HEIGHT_PT).isEqualTo(841.89f)
        assertThat(InvoiceLayout.MARGIN_PT).isEqualTo(36f)
        assertThat(InvoiceLayout.CONTENT_WIDTH_PT).isEqualTo(523.28f)
        val columnSum = InvoiceLayout.COLUMN_SL_WIDTH_PT + InvoiceLayout.COLUMN_DESCRIPTION_WIDTH_PT +
            InvoiceLayout.COLUMN_QUANTITY_WIDTH_PT + InvoiceLayout.COLUMN_RATE_INCL_WIDTH_PT +
            InvoiceLayout.COLUMN_RATE_TAXABLE_WIDTH_PT + InvoiceLayout.COLUMN_PER_WIDTH_PT +
            InvoiceLayout.COLUMN_DISCOUNT_WIDTH_PT + InvoiceLayout.COLUMN_AMOUNT_WIDTH_PT
        // Plan column widths (26+177+58+60+60+30+34+78.28 = 523.28):
        // the Amount column absorbs the 0.28pt remainder so the columns
        // tile the 523.28 content width exactly (Task 5 ruling).
        assertThat(columnSum).isWithin(0.01f).of(523.28f)
        assertThat(InvoiceLayout.DESC_MAX_CHARS).isEqualTo(29)
        assertThat(InvoiceLayout.DETAIL_MAX_CHARS).isEqualTo(32)
        assertThat(InvoiceLayout.SERIAL_MAX_CHARS).isEqualTo(31)
        assertThat(InvoiceLayout.ROW_MIN_HEIGHT_PT).isEqualTo(28f)
        // Fix round 1: two-line header 2x13+12 = 38pt; signature rule 120pt.
        assertThat(InvoiceLayout.ITEMS_HEADER_HEIGHT_PT).isWithin(0.05f).of(38f)
        assertThat(InvoiceLayout.SIGNATURE_RULE_WIDTH_PT).isEqualTo(120f)
        assertThat(InvoiceLayout.LINE_HEIGHT_FACTOR).isEqualTo(1.3f)
    }

    @Test fun intraStateRowsAndAnalysisUseHalvedRateLabel() {
        val doc = buildInvoiceDocument(fixtureDetail())
        assertThat(doc.invoiceNo).isEqualTo("INV-2026-001")
        assertThat(doc.dateLabel).isEqualTo("10-Dec-26")
        assertThat(doc.paymentTermsLabel).isEqualTo("Cash / UPI")
        assertThat(doc.interState).isFalse()
        assertThat(doc.taxableSubtotal).isEqualTo(Money(100000L))
        assertThat(doc.taxRows).containsExactly("CGST" to Money(9000L), "SGST" to Money(9000L)).inOrder()
        assertThat(doc.grandTotal).isEqualTo(Money(118000L))
        assertThat(doc.amountInWords).isEqualTo("INR One Thousand One Hundred Eighty Only")
        assertThat(doc.taxInWords).isEqualTo("INR One Hundred Eighty Only")
        assertThat(doc.roundOff).isNull()
        assertThat(doc.totalQuantityLabel).isEqualTo("3 Nos")
        assertThat(doc.taxAnalysisRows).hasSize(1)
        val row = doc.taxAnalysisRows[0]
        assertThat(row.rateLabel).isEqualTo("9%")
        assertThat(row.taxable).isEqualTo(Money(100000L))
        assertThat(row.cgst).isEqualTo(Money(9000L))
        assertThat(row.sgst).isEqualTo(Money(9000L))
        assertThat(row.igst).isEqualTo(Money.ZERO)
        assertThat(row.totalTax).isEqualTo(Money(18000L))
    }

    @Test fun interStateRowsAndAnalysisUseFullIgstLabel() {
        val line = storedLine(cgst = 0L, sgst = 0L, igst = 18000L)
        val base = fixtureDetail(line)
        val detail = base.copy(
            cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 18000L,
            buyer = base.buyer.copy(stateName = "Maharashtra", stateCode = "27", placeOfSupplyName = "Maharashtra", placeOfSupplyCode = "27"),
        )
        val doc = buildInvoiceDocument(detail)
        assertThat(doc.interState).isTrue()
        assertThat(doc.taxRows).containsExactly("IGST" to Money(18000L))
        assertThat(doc.taxAnalysisRows).hasSize(1)
        val row = doc.taxAnalysisRows[0]
        assertThat(row.rateLabel).isEqualTo("18%")
        assertThat(row.taxable).isEqualTo(Money(100000L))
        assertThat(row.cgst).isEqualTo(Money.ZERO)
        assertThat(row.sgst).isEqualTo(Money.ZERO)
        assertThat(row.igst).isEqualTo(Money(18000L))
        assertThat(row.totalTax).isEqualTo(Money(18000L))
        assertThat(doc.taxInWords).isEqualTo("INR One Hundred Eighty Only")
    }

    @Test fun zeroRatedPlaceOfSupplyInterStateIsIgstWithZeroAmounts() {
        val line = storedLine(gstRatePercent = 0, cgst = 0L, sgst = 0L, igst = 0L)
        val base = fixtureDetail(line)
        val detail = base.copy(
            cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L,
            invoice = base.invoice.copy(grandTotalPaise = 100000L),
            buyer = base.buyer.copy(stateName = "Maharashtra", stateCode = "27", placeOfSupplyName = "Maharashtra", placeOfSupplyCode = "27"),
        )
        val doc = buildInvoiceDocument(detail)
        assertThat(doc.interState).isTrue()
        assertThat(doc.taxRows).containsExactly("IGST" to Money.ZERO)
        assertThat(doc.taxAnalysisRows).hasSize(1)
        assertThat(doc.taxAnalysisRows[0].rateLabel).isEqualTo("0%")
        assertThat(doc.taxAnalysisRows[0].totalTax).isEqualTo(Money.ZERO)
        assertThat(doc.taxInWords).isEqualTo("INR Zero Only")
    }

    @Test fun legacyNullRateRowLabelsDash() {
        val line = storedLine(gstRatePercent = 0, cgst = 0L, sgst = 0L, igst = 0L)
        val doc = buildInvoiceDocument(fixtureDetail(line))
        assertThat(doc.taxAnalysisRows).hasSize(1)
        val row = doc.taxAnalysisRows[0]
        assertThat(row.rateLabel).isEqualTo("\u2014")
        assertThat(row.taxable).isEqualTo(Money(100000L))
        assertThat(row.cgst).isEqualTo(Money(9000L))
        assertThat(row.sgst).isEqualTo(Money(9000L))
    }

    @Test fun roundOffPresentOnlyWhenNonZeroWithSignedValue() {
        val base = fixtureDetail()
        assertThat(buildInvoiceDocument(base).roundOff).isNull()
        val negative = buildInvoiceDocument(base.copy(roundOffPaise = -50L))
        assertThat(negative.roundOff).isEqualTo(Money(-50L))
        assertThat(negative.roundOff?.formatInrPlain()).isEqualTo("-0.50")
        val positive = buildInvoiceDocument(base.copy(roundOffPaise = 25L))
        assertThat(positive.roundOff).isEqualTo(Money(25L))
    }

    @Test fun paymentTermsFallsBackToCashUpiWhenBlank() {
        val base = fixtureDetail()
        assertThat(buildInvoiceDocument(base.copy(paymentTerms = "  ")).paymentTermsLabel).isEqualTo("Cash / UPI")
        assertThat(buildInvoiceDocument(base.copy(paymentTerms = "Net 7")).paymentTermsLabel).isEqualTo("Net 7")
    }

    @Test fun lineCellsAndDetailOrder() {
        val line = storedLine(serviceNote = "Installation included")
        val doc = buildInvoiceDocument(fixtureDetail(line))
        val row = doc.lines[0]
        assertThat(row.index).isEqualTo(0)
        assertThat(row.descriptionLines).containsExactly("Samsung Fridge")
        assertThat(row.detailLines.map { it.text }).containsExactly(
            "Installation included", "Model: RT28", "Serial: SER1, SER2", "HSN/SAC: 8418",
        ).inOrder()
        assertThat(row.detailLines.map { it.style }).containsExactly(
            DocTextStyle.DETAIL, DocTextStyle.DETAIL, DocTextStyle.DETAIL_MONO, DocTextStyle.DETAIL,
        ).inOrder()
        assertThat(row.quantityLabel).isEqualTo("3 Nos")
        assertThat(row.rateInclusiveLabel).isEqualTo("590.00")
        assertThat(row.rateTaxableLabel).isEqualTo("333.33")
        assertThat(row.perLabel).isEqualTo("Nos")
        assertThat(row.discountLabel).isEqualTo("\u2014")
        assertThat(row.amountLabel).isEqualTo("1,000.00")
        assertThat(row.amountPaise).isEqualTo(Money(100000L))
    }

    @Test fun rateTaxableRoundsHalfUpAndDiscountLabelTrims() {
        val line = storedLine(taxableAmountPaise = 100001L, discountBps = 1250)
        val row = buildInvoiceDocument(fixtureDetail(line)).lines[0]
        assertThat(row.rateTaxableLabel).isEqualTo("333.34")
        assertThat(row.discountLabel).isEqualTo("12.5%")
    }

    @Test fun zeroQuantityRateTaxableIsDash() {
        val row = buildInvoiceDocument(fixtureDetail(storedLine(quantityMilli = 0L))).lines[0]
        assertThat(row.rateTaxableLabel).isEqualTo("\u2014")
        assertThat(row.quantityLabel).isEqualTo("0 Nos")
    }

    @Test fun descriptionWrapsWithoutTruncation() {
        val description = "Samsung double door refrigerator with stabilizer free operation"
        val row = buildInvoiceDocument(fixtureDetail(storedLine(description = description))).lines[0]
        assertThat(row.descriptionLines).isNotEmpty()
        assertThat(row.descriptionLines.all { it.length <= InvoiceLayout.DESC_MAX_CHARS }).isTrue()
        assertThat(row.descriptionLines.joinToString(" ")).isEqualTo(description)
    }

    @Test fun overlongDescriptionWordIsHardChunked() {
        val word = "X".repeat(70)
        val row = buildInvoiceDocument(fixtureDetail(storedLine(description = word))).lines[0]
        assertThat(row.descriptionLines.all { it.length <= InvoiceLayout.DESC_MAX_CHARS }).isTrue()
        assertThat(row.descriptionLines.joinToString("")).isEqualTo(word)
    }

    @Test fun serialsWrapInOrderAndHardChunkOverlongSerial() {
        val longSerial = "Y".repeat(40)
        val line = storedLine(serials = listOf("SER1", "SER2", longSerial, "  ", "SER3"))
        val row = buildInvoiceDocument(fixtureDetail(line)).lines[0]
        val serialLines = row.detailLines.filter { it.style == DocTextStyle.DETAIL_MONO }.map { it.text }
        assertThat(serialLines).isNotEmpty()
        assertThat(serialLines.all { it.length <= InvoiceLayout.SERIAL_MAX_CHARS }).isTrue()
        val joined = serialLines.joinToString("")
        assertThat(joined).contains("SER1")
        assertThat(joined).contains("SER2")
        assertThat(joined).contains("SER3")
        val flat = joined.replace("Serial:", "").replace(" ", "")
        assertThat(flat).contains(longSerial)
        assertThat(flat.indexOf("SER1")).isLessThan(flat.indexOf("SER2"))
        assertThat(flat.indexOf("SER2")).isLessThan(flat.indexOf(longSerial))
        assertThat(flat.indexOf(longSerial)).isLessThan(flat.indexOf("SER3"))
    }

    @Test fun sellerLinesPackAddressAndOmitBlankSegments() {
        val doc = buildInvoiceDocument(fixtureDetail())
        assertThat(doc.sellerLines).containsExactly(
            DocLine("TEST STORE", DocTextStyle.NAME),
            DocLine("1 Main St, Park Street", DocTextStyle.BODY),
            DocLine("700001", DocTextStyle.BODY),
            DocLine("KOLKATA", DocTextStyle.BODY),
            DocLine("GSTIN/UIN: 19ABCDE1234F1Z5", DocTextStyle.BODY_BOLD),
            DocLine("State Name : West Bengal, Code : 19", DocTextStyle.BODY),
            DocLine("Contact : 03340000000", DocTextStyle.BODY),
            DocLine("E-Mail : store@example.com", DocTextStyle.BODY),
        ).inOrder()
        val blanked = buildInvoiceDocument(
            fixtureDetail().copy(
                sellerPhone = "", sellerEmail = "", sellerStateName = "", sellerStateCode = "",
                sellerCity = "", sellerPincode = "", sellerAddressLines = listOf("1 Main St"),
            ),
        )
        assertThat(blanked.sellerLines.map { it.text }).containsNoneOf("Contact : ", "E-Mail : ")
        assertThat(blanked.sellerLines.any { it.text.startsWith("State Name") }).isFalse()
        assertThat(blanked.sellerLines).contains(DocLine("GSTIN/UIN: 19ABCDE1234F1Z5", DocTextStyle.BODY_BOLD))
    }

    @Test fun sellerStateOnlySegmentOmitsCode() {
        val doc = buildInvoiceDocument(fixtureDetail().copy(sellerStateCode = ""))
        assertThat(doc.sellerLines.map { it.text }).contains("State Name : West Bengal")
        assertThat(doc.sellerLines.any { it.text.contains("Code :") }).isFalse()
    }

    @Test fun sellerAddressLineEqualToCityKeepsLine1Occurrence() {
        // Repository order is [line1, line2, city, state, pincode]; when
        // line1 text equals the city value, reconstruction must drop the
        // trailing city entry, keep line1 in the packed address, and
        // still render the city from its structured field.
        val detail = fixtureDetail().copy(
            sellerAddressLines = listOf("Kolkata", "Park Street", "Kolkata", "West Bengal", "700001"),
        )
        val doc = buildInvoiceDocument(detail)
        assertThat(doc.sellerLines).containsExactly(
            DocLine("TEST STORE", DocTextStyle.NAME),
            DocLine("Kolkata, Park Street", DocTextStyle.BODY),
            DocLine("700001", DocTextStyle.BODY),
            DocLine("KOLKATA", DocTextStyle.BODY),
            DocLine("GSTIN/UIN: 19ABCDE1234F1Z5", DocTextStyle.BODY_BOLD),
            DocLine("State Name : West Bengal, Code : 19", DocTextStyle.BODY),
            DocLine("Contact : 03340000000", DocTextStyle.BODY),
            DocLine("E-Mail : store@example.com", DocTextStyle.BODY),
        ).inOrder()
    }

    @Test fun buyerLinesIncludePlaceOfSupplyLabel() {
        val doc = buildInvoiceDocument(fixtureDetail())
        assertThat(doc.buyerLines).contains(DocLine("Place of Supply : West Bengal (19)", DocTextStyle.BODY))
        assertThat(doc.buyerLines).contains(DocLine("State Name : West Bengal, Code : 19", DocTextStyle.BODY))
        assertThat(doc.buyerLines).contains(DocLine("Contact : 9800000001", DocTextStyle.BODY))
        assertThat(doc.buyerLines.first()).isEqualTo(DocLine("Buyer (Bill to)", DocTextStyle.LABEL))
        assertThat(doc.buyerLines.any { it.text.startsWith("GSTIN") }).isFalse()
    }

    @Test fun walkInBuyerHasNameOnlyAndBlankBankIsEmpty() {
        val base = fixtureDetail()
        val detail = base.copy(
            buyer = base.buyer.copy(name = "Cash Customer", phone = "", address = "", gstin = "", stateName = "", stateCode = "", placeOfSupplyName = "", placeOfSupplyCode = ""),
            sellerBankName = "", sellerBankAccountHolder = "", sellerBankAccountNumber = "",
            sellerBankBranch = "", sellerBankIfsc = "", sellerPhone = "", sellerEmail = "",
        )
        val doc = buildInvoiceDocument(detail)
        assertThat(doc.buyerLines).containsExactly(
            DocLine("Buyer (Bill to)", DocTextStyle.LABEL),
            DocLine("Cash Customer", DocTextStyle.NAME),
        ).inOrder()
        assertThat(doc.bankLines).isEmpty()
    }

    @Test fun bankHolderFallsBackToSellerNameAndBranchIfscBothSegments() {
        val doc = buildInvoiceDocument(fixtureDetail())
        assertThat(doc.bankLines.first()).isEqualTo(DocLine("Company's Bank Details", DocTextStyle.BODY_BOLD))
        assertThat(doc.bankLines).contains(DocLine("A/c Holder's Name: TEST STORE", DocTextStyle.BODY_BOLD))
        assertThat(doc.bankLines).contains(DocLine("Bank Name : HDFC Bank", DocTextStyle.BODY))
        assertThat(doc.bankLines).contains(DocLine("A/c No. : 50100123456789", DocTextStyle.DETAIL_MONO))
        assertThat(doc.bankLines).contains(DocLine("Branch & IFS Code : Fort / HDFC0000002", DocTextStyle.BODY))
        assertThat(doc.signatureSellerName).isEqualTo("Test Store")
    }

    @Test fun intraFivePercentSlabLabelsHalvedRate() {
        val line = storedLine(gstRatePercent = 5, cgst = 2500L, sgst = 2500L, igst = 0L)
        val base = fixtureDetail(line)
        val doc = buildInvoiceDocument(base.copy(cgstTotalPaise = 2500L, sgstTotalPaise = 2500L))
        assertThat(doc.interState).isFalse()
        assertThat(doc.taxAnalysisRows[0].rateLabel).isEqualTo("2.5%")
    }

    @Test fun buyerGstinLineIsBoldWhenPresent() {
        val base = fixtureDetail()
        val doc = buildInvoiceDocument(base.copy(buyer = base.buyer.copy(gstin = "19ABCDE1234F1Z5")))
        assertThat(doc.buyerLines).contains(DocLine("GSTIN/UIN: 19ABCDE1234F1Z5", DocTextStyle.BODY_BOLD))
    }

    @Test fun bankBranchIfscSingleSegmentCases() {
        val base = fixtureDetail()
        val branchOnly = buildInvoiceDocument(base.copy(sellerBankIfsc = ""))
        assertThat(branchOnly.bankLines.map { it.text }).contains("Branch & IFS Code : Fort")
        assertThat(branchOnly.bankLines.any { it.text.contains(" / ") }).isFalse()
        val ifscOnly = buildInvoiceDocument(base.copy(sellerBankBranch = ""))
        assertThat(ifscOnly.bankLines.map { it.text }).contains("Branch & IFS Code : HDFC0000002")
    }
}