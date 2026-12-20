package com.shoppi.feature.invoices.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.StoredInvoiceLine
import org.junit.Test

/**
 * InvoiceLayoutPlan pagination pins (M12 Task 5, spec section 6).
 * Fixtures are built via [buildInvoiceDocument] from hand-built
 * [InvoiceDetail]s (shape copied from InvoiceDocumentBuilderTest).
 *
 * Pinned block-height arithmetic (InvoiceLayout constants, Task 5):
 * line heights = fontSize x 1.3, so BODY/TABLE = 13pt, NAME/GRAND =
 * 15.6pt, LABEL/DETAIL/ANALYSIS/FOOTER = 11.7pt; block vertical
 * padding 6pt per side (12pt per block). Minimal pagination fixture:
 * sellerLines NAME+BODY+BODY_BOLD+BODY = 15.6+13+13+13 = 54.6pt;
 * meta = 3 x 13 = 39pt; seller/meta block = max(54.6, 39)+12 = 66.6pt;
 * title band = 16x1.3+12 = 32.8pt; headerHeightPt = 99.4pt.
 * buyerLines LABEL+NAME = 11.7+15.6 = 27.3pt; buyerHeightPt = 39.3pt.
 * Items header = 2x13+12 = 38pt (Fix round 1: two-line labels at
 * the pinned column widths, ITEMS_HEADER_HEIGHT_PT). First-page
 * items top = 36+99.4+39.3+38 = 212.7pt; bottom12 = 841.89-36 =
 * 805.89pt. Continuation items top = 36 + (9x1.3+12=23.7) + 38 =
 * 97.7pt. Page splits below recomputed with the 38pt header (the
 * extra 13pt per page does not change the 21/9 or summary-only
 * outcomes, but shifts the serial-fragment slices).
 * Summary (minimal fixture, section 7 items 5-9): totals
 * (Total+CGST+SGST)x13 + Grand 15.6 = 54.6; words 2x13 = 26;
 * analysis header 11.7 + (1 row + Total footer)x11.7 + tax words 1x13
 * = 48.1; footer columns max(declaration 13+5x13=78, bank-only
 * signature 13+36+11.7=60.7) = 78; footer note 11.7; gaps 4x6 = 24;
 * total 242.4pt. Declaration text wraps at half-content body chars
 * floor(261.64/6) = 43: sentence 1 = 3 lines, sentence 2 = 2 lines.
 * Amount/tax words wrap at 43 / floor(523.28/6) = 87 chars into
 * 2 / 1 lines for every fixture below.
 */
class InvoiceLayoutPlanTest {

    private fun simpleLine(n: Int) = StoredInvoiceLine(
        id = "line-$n",
        position = n,
        itemId = "item-$n",
        description = "Synthetic line item " + n.toString().padStart(2, '0'),
        modelNo = null,
        hsnSac = null,
        quantityMilli = 1000L,
        unit = "Nos",
        rateInclusivePaise = 11800L,
        gstRatePercent = 18,
        discountBps = 0,
        taxableAmountPaise = 100000L,
        cgstAmountPaise = 9000L,
        sgstAmountPaise = 9000L,
        igstAmountPaise = 0L,
        lineTotalPaise = 118000L,
        serials = emptyList(),
        isStockTracked = false,
        serviceNote = null,
    )

    private fun richLine(n: Int, serials: List<String> = listOf("SER1", "SER2")) = StoredInvoiceLine(
        id = "line-rich-$n",
        position = n,
        itemId = "item-rich-$n",
        description = "Samsung Fridge",
        modelNo = "RT28",
        hsnSac = "8418",
        quantityMilli = 3000L,
        unit = "Nos",
        rateInclusivePaise = 59000L,
        gstRatePercent = 18,
        discountBps = 0,
        taxableAmountPaise = 100000L,
        cgstAmountPaise = 9000L,
        sgstAmountPaise = 9000L,
        igstAmountPaise = 0L,
        lineTotalPaise = 118000L,
        serials = serials,
        isStockTracked = true,
        serviceNote = null,
    )

    /** Minimal header/buyer/bank (walk-in shape pinned in Task 4): see class arithmetic. */
    private fun minimalDetail(lines: List<StoredInvoiceLine>) = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-1",
            invoiceNo = "INV-2026-001",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 118000L * lines.size,
            amountPaidPaise = 0L,
            balanceDuePaise = 118000L * lines.size,
            paymentStatus = PaymentStatus.UNPAID,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
            phone = "",
            address = "",
            gstin = "",
            stateName = "",
            stateCode = "",
            placeOfSupplyName = "",
            placeOfSupplyCode = "",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100000L * lines.size,
        cgstTotalPaise = 9000L * lines.size,
        sgstTotalPaise = 9000L * lines.size,
        igstTotalPaise = 0L,
        roundOffPaise = 0L,
        partyId = "cust-1",
        sellerName = "Test Store",
        sellerGstin = "19ABCDE1234F1Z5",
        sellerAddressLines = listOf("1 Main St"),
        sellerStateName = "West Bengal",
        sellerCity = "",
        sellerStateCode = "19",
        sellerPincode = "",
        sellerPhone = "",
        sellerEmail = "",
        sellerBankName = "",
        sellerBankAccountHolder = "",
        sellerBankAccountNumber = "",
        sellerBankBranch = "",
        sellerBankIfsc = "",
        lines = lines,
    )

    /** Full-content fixture from InvoiceDocumentBuilderTest (rich seller/buyer/bank). */
    private fun richDetail(lines: List<StoredInvoiceLine>) = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-1",
            invoiceNo = "INV-2026-001",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 118000L * lines.size,
            amountPaidPaise = 0L,
            balanceDuePaise = 118000L * lines.size,
            paymentStatus = PaymentStatus.UNPAID,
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
        taxableSubtotalPaise = 100000L * lines.size,
        cgstTotalPaise = 9000L * lines.size,
        sgstTotalPaise = 9000L * lines.size,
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
        lines = lines,
    )

    @Test fun columnsTileContentWidthExactly() {
        // Controller ruling: Amount absorbs the 0.28pt remainder
        // (26+177+58+60+60+30+34+78.28 = 523.28 = content width).
        assertThat(InvoiceLayout.COLUMN_AMOUNT_WIDTH_PT).isEqualTo(78.28f)
        val columnSum = InvoiceLayout.COLUMN_SL_WIDTH_PT + InvoiceLayout.COLUMN_DESCRIPTION_WIDTH_PT +
            InvoiceLayout.COLUMN_QUANTITY_WIDTH_PT + InvoiceLayout.COLUMN_RATE_INCL_WIDTH_PT +
            InvoiceLayout.COLUMN_RATE_TAXABLE_WIDTH_PT + InvoiceLayout.COLUMN_PER_WIDTH_PT +
            InvoiceLayout.COLUMN_DISCOUNT_WIDTH_PT + InvoiceLayout.COLUMN_AMOUNT_WIDTH_PT
        assertThat(columnSum).isWithin(0.01f).of(InvoiceLayout.CONTENT_WIDTH_PT)
    }

    @Test fun oneLineFitsOnePageWithSummary() {
        val doc = buildInvoiceDocument(minimalDetail(listOf(simpleLine(1))))
        val plan = planInvoicePages(doc)
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(99.4f)
        assertThat(plan.buyerHeightPt).isWithin(0.05f).of(39.3f)
        assertThat(plan.summaryHeightPt).isWithin(0.05f).of(242.4f)
        assertThat(plan.pages).hasSize(1)
        val page = plan.pages[0]
        assertThat(page.pageNumber).isEqualTo(1)
        assertThat(page.pageCount).isEqualTo(1)
        assertThat(page.isFirst).isTrue()
        assertThat(page.showsItemsHeader).isTrue()
        assertThat(page.showsSummary).isTrue()
        // Simple row: 1 description line (13pt), no detail lines, floor 28pt.
        assertThat(page.fragments).hasSize(1)
        val fragment = page.fragments[0]
        assertThat(fragment.lineIndex).isEqualTo(0)
        assertThat(fragment.detailFrom).isEqualTo(0)
        assertThat(fragment.detailTo).isEqualTo(0)
        assertThat(fragment.isFirstFragment).isTrue()
        assertThat(fragment.heightPt).isWithin(0.05f).of(28f)
    }

    @Test fun tenSimpleLinesFitOnePage() {
        // 212.7 top + 10x28 rows + 242.4 summary = 735.1 <= 805.89 bottom.
        val doc = buildInvoiceDocument(minimalDetail((1..10).map { simpleLine(it) }))
        val plan = planInvoicePages(doc)
        assertThat(plan.pages).hasSize(1)
        val page = plan.pages[0]
        assertThat(page.showsItemsHeader).isTrue()
        assertThat(page.showsSummary).isTrue()
        assertThat(page.fragments).hasSize(10)
        assertThat(page.fragments.map { it.lineIndex }).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9).inOrder()
        assertThat(page.fragments.all { it.isFirstFragment && it.detailFrom == 0 && it.detailTo == 0 }).isTrue()
        assertThat(page.fragments.all { kotlin.math.abs(it.heightPt - 28f) < 0.05f }).isTrue()
    }

    @Test fun thirtySimpleLinesPaginateToTwoPagesWithExactSplit() {
        // Page 1: space 805.89-212.7 = 593.19; floor(593.19/28) = 21 rows
        // (588pt), remainder 5.19pt fits no further 28pt row. Rows+summary
        // on page 1 would need 212.7+840+242.4 = 1295.1 > 805.89.
        // Page 2: top 97.7 + 9x28 + 242.4 = 592.1 <= 805.89, so the last
        // 9 rows and the summary share page 2.
        val doc = buildInvoiceDocument(minimalDetail((1..30).map { simpleLine(it) }))
        val plan = planInvoicePages(doc)
        assertThat(plan.pages).hasSize(2)
        val first = plan.pages[0]
        assertThat(first.pageNumber).isEqualTo(1)
        assertThat(first.pageCount).isEqualTo(2)
        assertThat(first.isFirst).isTrue()
        assertThat(first.showsItemsHeader).isTrue()
        assertThat(first.showsSummary).isFalse()
        assertThat(first.fragments).hasSize(21)
        val second = plan.pages[1]
        assertThat(second.pageNumber).isEqualTo(2)
        assertThat(second.pageCount).isEqualTo(2)
        assertThat(second.isFirst).isFalse()
        assertThat(second.showsItemsHeader).isTrue()
        assertThat(second.showsSummary).isTrue()
        assertThat(second.fragments.map { it.lineIndex }).containsExactly(21, 22, 23, 24, 25, 26, 27, 28, 29).inOrder()
    }

    @Test fun linesFillingFirstPagePushSummaryToSummaryOnlyPage() {
        // 21 rows fill page 1 (212.7+588 = 800.7 <= 805.89) but rows+summary
        // need 212.7+588+242.4 = 1043.1 > 805.89, so the summary alone
        // takes page 2 with no items header.
        val doc = buildInvoiceDocument(minimalDetail((1..21).map { simpleLine(it) }))
        val plan = planInvoicePages(doc)
        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages[0].fragments).hasSize(21)
        assertThat(plan.pages[0].showsSummary).isFalse()
        val summaryPage = plan.pages[1]
        assertThat(summaryPage.pageNumber).isEqualTo(2)
        assertThat(summaryPage.pageCount).isEqualTo(2)
        assertThat(summaryPage.isFirst).isFalse()
        assertThat(summaryPage.fragments).isEmpty()
        assertThat(summaryPage.showsItemsHeader).isFalse()
        assertThat(summaryPage.showsSummary).isTrue()
    }

    @Test fun serialHeavyLineSplitsIntoFragmentsAcrossPagesWithoutLoss() {
        // 120 serials "SERIAL-0001"..: "Serial: SERIAL-0001" is 19 chars and
        // adding ", SERIAL-0002" reaches 32 > SERIAL_MAX 31, so one serial
        // per detail line. Detail lines = Model 1 + serials 120 + HSN 1 = 122.
        // Page 1 (space 593.19): first fragment max slice floor((593.19-13)/11.7)
        // = 49 lines, height 13+49x11.7 = 586.3 (50 lines would be 598).
        // Page 2 (space 708.19): continuation max slice floor(708.19/11.7) = 60,
        // height 702. Page 3: remaining 13 lines x11.7 = 152.1; with summary
        // 97.7+152.1+242.4 = 492.2 <= 805.89, so it shares page 3 with summary.
        val serials = (1..120).map { "SERIAL-" + it.toString().padStart(4, '0') }
        val doc = buildInvoiceDocument(minimalDetail(listOf(richLine(1, serials))))
        assertThat(doc.lines[0].detailLines).hasSize(122)
        val plan = planInvoicePages(doc)
        assertThat(plan.pages).hasSize(3)
        val fragments = plan.pages.flatMap { it.fragments }
        assertThat(fragments).hasSize(3)
        assertThat(fragments[0].lineIndex).isEqualTo(0)
        assertThat(fragments[0].detailFrom).isEqualTo(0)
        assertThat(fragments[0].detailTo).isEqualTo(49)
        assertThat(fragments[0].isFirstFragment).isTrue()
        assertThat(fragments[0].heightPt).isWithin(0.05f).of(586.3f)
        assertThat(fragments[1].detailFrom).isEqualTo(49)
        assertThat(fragments[1].detailTo).isEqualTo(109)
        assertThat(fragments[1].isFirstFragment).isFalse()
        assertThat(fragments[1].heightPt).isWithin(0.05f).of(702f)
        assertThat(fragments[2].detailFrom).isEqualTo(109)
        assertThat(fragments[2].detailTo).isEqualTo(122)
        assertThat(fragments[2].isFirstFragment).isFalse()
        assertThat(fragments[2].heightPt).isWithin(0.05f).of(152.1f)
        // Every detail line appears exactly once, in order, across fragments.
        val concatenated = fragments.flatMap { doc.lines[0].detailLines.subList(it.detailFrom, it.detailTo) }
        assertThat(concatenated).isEqualTo(doc.lines[0].detailLines)
        assertThat(plan.pages.map { it.pageNumber }).containsExactly(1, 2, 3).inOrder()
        assertThat(plan.pages.map { it.pageCount }).containsExactly(3, 3, 3).inOrder()
        assertThat(plan.pages.map { it.isFirst }).containsExactly(true, false, false).inOrder()
        assertThat(plan.pages.map { it.showsItemsHeader }).containsExactly(true, true, true).inOrder()
        assertThat(plan.pages.map { it.showsSummary }).containsExactly(false, false, true).inOrder()
    }

    @Test fun richTenLinesOverflowToSummaryOnlySecondPage() {
        // Full-content fixture contrast to tenSimpleLinesFitOnePage:
        // seller stack 15.6+7x13 = 106.6, block 118.6, header 151.4;
        // buyer 11.7+15.6+4x13 = 79.3, block 91.3; items top 316.7.
        // Row = description 13 + 3 detail lines x11.7 = 48.1; 10 rows = 481.
        // Summary (bank column 63.7+13+36+11.7 = 124.4 beats declaration 78):
        // 54.6+26+48.1+124.4+11.7+24 = 288.8.
        // 316.7+481+288.8 = 1086.5 > 805.89, but the 10 rows alone fit
        // page 1 (316.7+481 = 797.7), leaving a summary-only page 2.
        val doc = buildInvoiceDocument(richDetail((1..10).map { richLine(it) }))
        val plan = planInvoicePages(doc)
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(151.4f)
        assertThat(plan.buyerHeightPt).isWithin(0.05f).of(91.3f)
        assertThat(plan.summaryHeightPt).isWithin(0.05f).of(288.8f)
        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages[0].fragments).hasSize(10)
        assertThat(plan.pages[0].fragments[0].heightPt).isWithin(0.05f).of(48.1f)
        assertThat(plan.pages[0].showsSummary).isFalse()
        assertThat(plan.pages[1].fragments).isEmpty()
        assertThat(plan.pages[1].showsSummary).isTrue()
        assertThat(plan.pages[1].showsItemsHeader).isFalse()
    }

    @Test fun longSellerAddressAndLongPaymentTermsWrapIntoHeaderAndStayInBounds() {
        // Packed seller row 1 is 58 chars (> 52): at the half-content
        // BODY cap floor(261.64/(10x0.60)) = 43 the greedy wrap packs
        // through "Central" (42 chars) and puts "Railway Station" on
        // line 2, so the row counts 2 lines. Seller stack = NAME 15.6
        // + packed row 1 2x13 + packed row 2 (pincode) 13 + GSTIN 13
        // + State 13 = 80.6pt. Meta: Invoice No. 1 line, Dated 1 line,
        // Mode/Terms line wraps to 3 lines at cap 43 (prefix through
        // "within" fills 38 chars, "thirty" starts line 2 and
        // "dispatch" starts line 3) = 5x13 = 65pt. Header = title
        // 32.8 + max(80.6, 65) + 12 = 125.4pt, exactly one wrapped
        // BODY line (13pt) over the same-structure short-address /
        // short-terms baseline header 32.8 + 67.6 + 12 = 112.4pt
        // (seller stack 15.6+13+13+13+13, meta 3x13). Buyer stays
        // 39.3pt and summary 242.4pt (minimal fixture pins above).
        // Items top = 36 + 125.4 + 39.3 + 38 = 238.7pt; page 1 holds
        // floor((805.89-238.7)/28) = 20 rows (560pt), page 2 holds
        // the last 10 rows with the summary at 97.7+280+242.4 =
        // 620.1pt, inside the 805.89pt bottom bound.
        val longTerms = "Payment within thirty days by bank transfer before dispatch"
        val shortDetail = minimalDetail((1..30).map { simpleLine(it) }).copy(
            sellerAddressLines = listOf("1 Main St", "Park Street", "700001"),
            sellerPincode = "700001",
            paymentTerms = "Cash / UPI",
        )
        val shortPlan = planInvoicePages(buildInvoiceDocument(shortDetail))
        assertThat(shortPlan.headerHeightPt).isWithin(0.05f).of(112.4f)

        val longDetail = shortDetail.copy(
            sellerAddressLines = listOf(
                "42 Long Landmark Street Road",
                "Near Central Railway Station",
                "700001",
            ),
            paymentTerms = longTerms,
        )
        val doc = buildInvoiceDocument(longDetail)
        assertThat(doc.sellerLines[1].text)
            .isEqualTo("42 Long Landmark Street Road, Near Central Railway Station")
        assertThat(doc.sellerLines[1].text.length).isEqualTo(58)
        val plan = planInvoicePages(doc)
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(125.4f)
        assertThat(plan.headerHeightPt - shortPlan.headerHeightPt).isWithin(0.05f).of(13f)
        assertThat(plan.buyerHeightPt).isWithin(0.05f).of(39.3f)
        assertThat(plan.summaryHeightPt).isWithin(0.05f).of(242.4f)
        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages[0].fragments).hasSize(20)
        assertThat(plan.pages[0].showsSummary).isFalse()
        assertThat(plan.pages[1].fragments).hasSize(10)
        assertThat(plan.pages[1].showsItemsHeader).isTrue()
        assertThat(plan.pages[1].showsSummary).isTrue()
        val finalPageBottomPt = (
            InvoiceLayout.MARGIN_PT + InvoiceLayout.CONTINUATION_BAND_HEIGHT_PT +
                InvoiceLayout.ITEMS_HEADER_HEIGHT_PT +
                plan.pages[1].fragments.sumOf { it.heightPt.toDouble() } +
                plan.summaryHeightPt
            ).toFloat()
        assertThat(finalPageBottomPt)
            .isLessThan(InvoiceLayout.PAGE_HEIGHT_PT - InvoiceLayout.MARGIN_PT)
    }

    @Test fun longPaymentTermsWrapIntoMetaHeightWhenMetaTallerThanSeller() {
        // Minimal seller stack 54.6pt (class arithmetic) is shorter
        // than the wrapped meta stack: Mode/Terms line 3 lines at the
        // half-content BODY cap 43 (see test above), meta = 5x13 =
        // 65pt, so header = 32.8 + max(54.6, 65) + 12 = 109.8pt
        // instead of the minimal-fixture pin 99.4pt (meta 3x13 = 39pt
        // would lose to the seller stack).
        val doc = buildInvoiceDocument(
            minimalDetail(listOf(simpleLine(1))).copy(
                paymentTerms = "Payment within thirty days by bank transfer before dispatch",
            ),
        )
        val plan = planInvoicePages(doc)
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(109.8f)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsSummary).isTrue()
    }

    @Test fun longBuyerAddressWrapsAtFullContentBodyCap() {
        // Buyer address of nine 10-char words (98 chars incl. spaces):
        // at the full-content BODY cap floor(523.28/(10x0.60)) = 87
        // eight words fill line 1 exactly (8x10 + 7 spaces) and the
        // ninth wraps to line 2, so buyer = LABEL 11.7 + NAME 15.6 +
        // 2xBODY 26 + padding 12 = 65.3pt (short-address buyer pin
        // shape is 52.3pt with a one-line address).
        val longAddress = List(9) { "ABCDEFGHIJ" }.joinToString(" ")
        val base = minimalDetail(listOf(simpleLine(1)))
        val doc = buildInvoiceDocument(base.copy(buyer = base.buyer.copy(address = longAddress)))
        val plan = planInvoicePages(doc)
        assertThat(plan.buyerHeightPt).isWithin(0.05f).of(65.3f)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsSummary).isTrue()
    }

    @Test fun summaryBlockFitsOneContinuationPageEvenWithManyAnalysisRows() {
        // Spec section 6 bound: the indivisible summary always fits one
        // continuation page. Usable = 841.89-72-23.7 = 746.19pt. Even with
        // 12 analysis rows (far beyond real GST slabs) the block is
        // 242.4 + 11x11.7 = 371.1pt.
        val base = buildInvoiceDocument(minimalDetail(listOf(simpleLine(1))))
        val manyRows = base.copy(taxAnalysisRows = List(12) { base.taxAnalysisRows[0] })
        val plan = planInvoicePages(manyRows)
        assertThat(plan.summaryHeightPt).isWithin(0.05f).of(371.1f)
        val continuationUsable = InvoiceLayout.PAGE_HEIGHT_PT - 2 * InvoiceLayout.MARGIN_PT -
            InvoiceLayout.CONTINUATION_BAND_HEIGHT_PT
        assertThat(plan.summaryHeightPt).isLessThan(continuationUsable)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsSummary).isTrue()
    }

    @Test fun zeroLinesYieldSingleSummaryPage() {
        val doc = buildInvoiceDocument(minimalDetail(emptyList()))
        val plan = planInvoicePages(doc)
        assertThat(plan.pages).hasSize(1)
        val page = plan.pages[0]
        assertThat(page.isFirst).isTrue()
        assertThat(page.fragments).isEmpty()
        assertThat(page.showsSummary).isTrue()
        assertThat(page.showsItemsHeader).isFalse()
    }
}
