package com.shoppi.feature.receipts.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptDetailAllocation
import com.shoppi.model.receipt.DebtKind
import org.junit.Test

/**
 * ReceiptLayoutPlan pagination pins (M13 Task 8, spec section 9 + Dv15).
 * Block-height arithmetic (ReceiptLayout constants, line heights =
 * fontSize x 1.3): company name 10pt = 13pt/line in a 215pt column
 * (cap floor(215/6) = 35 chars); address/contact 7.5pt = 9.75pt/line in
 * 215pt (cap 47); No./Date 8pt = 10.4pt/line in 130pt (cap 27);
 * received label 7.5pt = 9.75 in the 347.53pt inner width (cap 77);
 * customer name 10pt = 13 in inner width (cap 57); customer phone and
 * Mode/Note 8pt = 10.4 in inner width (cap 72). Block vertical padding
 * 6pt per side; header section gap 6pt between present sections.
 *
 * Baseline fixture header: left stack = name 13 + address 9.75 +
 * contact (GSTIN only) 9.75 = 32.5; right stack = No.+Date 2x10.4 = 20.8;
 * letterhead block = max(32.5, 20.8) + 12 = 44.5. Received block = label
 * 9.75 + name 13 + phone 10.4 = 33.15. Amount box = 12 + 12pt line 15.6 +
 * words 1x9.75 (7.5pt, "INR One Thousand Only" fits cap 77) = 37.35.
 * Meta = Mode line 10.4 (note null). Gaps 3x6 = 18. First header below
 * the title = 44.5 + 33.15 + 37.35 + 10.4 + 18 = 143.4; headerHeightPt
 * (title included, M12 precedent) = 22 + 143.4 = 165.4.
 * First rows top = 30 + 165.4 + 16 (table header) = 211.4; rows bottom
 * = 595.28 - 30 - 22 = 543.28; page-1 space = 331.88 (floor(331.88/16)
 * = 20 rows), space-with-signature = 239.88 (floor = 14 rows).
 * Continuation rows top = 30 + 22 + 30 + 16 = 98; space = 445.28
 * (27 rows), space-with-signature = 353.28 (22 rows).
 */
class ReceiptLayoutPlanTest {

    private fun baselineDocument(
        allocations: List<ReceiptAllocationRow> = listOf(
            ReceiptAllocationRow("Opening balance", 50_000L),
            ReceiptAllocationRow("INV/2026/001", 50_000L),
        ),
    ) = ReceiptDocument(
        companyName = "Test Store",
        companyAddressRows = listOf("1 Main St"),
        companyGstin = "18ABCDE1234F1Z5",
        companyPhone = null,
        companyEmail = null,
        customerName = "Asha Traders",
        customerPhone = "9800000001",
        receiptNo = "RCPT/20261213/001",
        dateLabel = "13-Dec-26",
        amountPaise = 100_000L,
        amountInWords = "INR One Thousand Only",
        paymentMode = "Cash",
        note = null,
        allocations = allocations,
        appliedTotalPaise = 100_000L,
    )

    private fun allocations(count: Int): List<ReceiptAllocationRow> =
        (1..count).map { ReceiptAllocationRow("INV/2026/${it.toString().padStart(3, '0')}", 1_000L) }

    @Test fun a5ConstantsAndDerivedContentWidth() {
        assertThat(ReceiptLayout.PAGE_WIDTH_PT).isWithin(0.01f).of(419.53f)
        assertThat(ReceiptLayout.PAGE_HEIGHT_PT).isWithin(0.01f).of(595.28f)
        assertThat(ReceiptLayout.MARGIN_PT).isWithin(0.01f).of(30f)
        // Content width derived: 419.53 - 2x30 = 359.53.
        assertThat(ReceiptLayout.CONTENT_WIDTH_PT).isWithin(0.01f).of(359.53f)
        assertThat(ReceiptLayout.TITLE_HEIGHT_PT).isWithin(0.01f).of(22f)
        assertThat(ReceiptLayout.CONTINUATION_HEADER_HEIGHT_PT).isWithin(0.01f).of(30f)
        assertThat(ReceiptLayout.TABLE_HEADER_HEIGHT_PT).isWithin(0.01f).of(16f)
        assertThat(ReceiptLayout.ALLOCATION_ROW_HEIGHT_PT).isWithin(0.01f).of(16f)
        assertThat(ReceiptLayout.SIGNATURE_HEIGHT_PT).isWithin(0.01f).of(92f)
        assertThat(ReceiptLayout.FOOTER_HEIGHT_PT).isWithin(0.01f).of(22f)
        assertThat(RECEIPT_FOOTER_TEXT).isEqualTo("This is a receipt, not a tax invoice.")
    }

    @Test fun smallReceiptFitsOnePageWithExactBlockHeights() {
        val plan = ReceiptLayoutPlan.calculate(baselineDocument())
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(165.4f)
        assertThat(plan.amountWordsFontSizePt).isWithin(0.01f).of(7.5f)
        assertThat(plan.amountWordsLines).containsExactly("INR One Thousand Only").inOrder()
        assertThat(plan.pages).hasSize(1)
        val page = plan.pages[0]
        assertThat(page.pageNumber).isEqualTo(1)
        assertThat(page.pageCount).isEqualTo(1)
        assertThat(page.isFirst).isTrue()
        assertThat(page.allocationIndexes).containsExactly(0, 1).inOrder()
        // Short labels stay at the fixed 16pt row height.
        assertThat(page.allocationRowHeightsPt).containsExactly(16f, 16f).inOrder()
        assertThat(page.showsTableHeader).isTrue()
        assertThat(page.showsSignature).isTrue()
    }

    @Test fun emptyAllocationsYieldSingleSignaturePageWithoutTableHeader() {
        val plan = ReceiptLayoutPlan.calculate(baselineDocument(allocations = emptyList()))
        assertThat(plan.pages).hasSize(1)
        val page = plan.pages[0]
        assertThat(page.isFirst).isTrue()
        assertThat(page.allocationIndexes).isEmpty()
        assertThat(page.showsTableHeader).isFalse()
        assertThat(page.showsSignature).isTrue()
    }

    @Test fun thirtyFourAllocationsPaginateWithContinuationHeaderAndSignatureOnlyLast() {
        // Page 1: remaining 34x16 = 544 > space 331.88, take 20 rows.
        // Page 2: 14 rows (224) <= space-with-signature 353.28, all taken
        // with the signature block reserved on this final page only.
        val plan = ReceiptLayoutPlan.calculate(baselineDocument(allocations = allocations(34)))
        assertThat(plan.pages).hasSize(2)
        val first = plan.pages[0]
        assertThat(first.pageNumber).isEqualTo(1)
        assertThat(first.pageCount).isEqualTo(2)
        assertThat(first.isFirst).isTrue()
        assertThat(first.allocationIndexes).containsExactlyElementsIn((0..19).toList()).inOrder()
        assertThat(first.showsTableHeader).isTrue()
        assertThat(first.showsSignature).isFalse()
        val second = plan.pages[1]
        assertThat(second.pageNumber).isEqualTo(2)
        assertThat(second.pageCount).isEqualTo(2)
        assertThat(second.isFirst).isFalse()
        assertThat(second.allocationIndexes).containsExactlyElementsIn((20..33).toList()).inOrder()
        assertThat(second.showsTableHeader).isTrue()
        assertThat(second.showsSignature).isTrue()
    }

    @Test fun rowsFittingPageWithoutSignatureReserveStayOffFinalPage() {
        // 45 rows: page 1 takes 20. Page 2 remaining 25x16 = 400 fits the
        // 445.28 space but not the 353.28 signature-reserved space, so it
        // takes floor(353.28/16) = 22 rows and leaves 3 for page 3, where
        // the signature lands. (Web planReceiptPages keep-rows branch.)
        val plan = ReceiptLayoutPlan.calculate(baselineDocument(allocations = allocations(45)))
        assertThat(plan.pages).hasSize(3)
        assertThat(plan.pages[0].allocationIndexes).hasSize(20)
        assertThat(plan.pages[1].allocationIndexes).containsExactlyElementsIn((20..41).toList()).inOrder()
        assertThat(plan.pages[1].showsSignature).isFalse()
        assertThat(plan.pages[2].allocationIndexes).containsExactlyElementsIn((42..44).toList()).inOrder()
        assertThat(plan.pages[2].showsSignature).isTrue()
        assertThat(plan.pages.map { it.pageCount }).containsExactly(3, 3, 3).inOrder()
    }

    @Test fun wrapped64CharLabelsPaginateSoSignatureNeverOverlapsFooter() {
        // Final-review I1: a 64-char label (manual invoice numbers may
        // run to 64 chars) wraps at the allocation label cap
        // floor(239.53 / (8 x 0.60)) = 49 chars to 2 lines, so each row
        // budgets max(16, 2 x 8 x 1.3) = 20.8pt instead of 16pt.
        // Continuation shape: 22 rows would fill the signature reserve
        // at 16pt (22 x 16 = 352 <= 353.28) but not at 20.8pt
        // (22 x 20.8 = 457.6 > 445.28 page space), so the plan must
        // paginate rather than crowd the signature into the footer.
        // Page 1: floor(331.88 / 20.8) = 15 rows. Page 2 (continuation,
        // 22 remaining): floor(445.28 / 20.8) = 21 rows, no signature.
        // Page 3: the last row with the signature reserved whole.
        val label = "A".repeat(64)
        assertThat(label).hasLength(64)
        val allocations = List(37) { ReceiptAllocationRow(label, 1_000L) }
        val plan = ReceiptLayoutPlan.calculate(baselineDocument(allocations = allocations))
        assertThat(plan.pages).hasSize(3)
        assertThat(plan.pages[0].allocationIndexes)
            .containsExactlyElementsIn((0..14).toList()).inOrder()
        assertThat(plan.pages[1].allocationIndexes)
            .containsExactlyElementsIn((15..35).toList()).inOrder()
        assertThat(plan.pages[2].allocationIndexes).containsExactly(36).inOrder()
        assertThat(plan.pages.flatMap { it.allocationIndexes })
            .containsExactlyElementsIn((0..36).toList()).inOrder()
        assertThat(plan.pages.map { it.showsSignature })
            .containsExactly(false, false, true).inOrder()
        plan.pages.forEach { page ->
            assertThat(page.allocationRowHeightsPt).hasSize(page.allocationIndexes.size)
            page.allocationRowHeightsPt.forEach { height ->
                assertThat(height).isWithin(0.01f).of(20.8f)
            }
        }
        // Every page's rows (+ signature reserve on the final page)
        // end at or before the rows bottom above the footer.
        val rowsBottomPt = ReceiptLayout.PAGE_HEIGHT_PT - ReceiptLayout.MARGIN_PT -
            ReceiptLayout.FOOTER_HEIGHT_PT
        val firstRowsTopPt = ReceiptLayout.MARGIN_PT + plan.headerHeightPt +
            ReceiptLayout.TABLE_HEADER_HEIGHT_PT
        val continuationRowsTopPt = ReceiptLayout.MARGIN_PT + ReceiptLayout.TITLE_HEIGHT_PT +
            ReceiptLayout.CONTINUATION_HEADER_HEIGHT_PT + ReceiptLayout.TABLE_HEADER_HEIGHT_PT
        plan.pages.forEach { page ->
            val rowsTopPt = if (page.isFirst) firstRowsTopPt else continuationRowsTopPt
            val bottomPt = rowsTopPt + page.allocationRowHeightsPt.sum() +
                if (page.showsSignature) ReceiptLayout.SIGNATURE_HEIGHT_PT else 0f
            assertThat(bottomPt).isLessThan(rowsBottomPt)
        }
        // Final page exactly: 98 + 20.8 + 92 = 210.8 <= 543.28.
        val last = plan.pages.last()
        val lastBottomPt = continuationRowsTopPt + last.allocationRowHeightsPt.sum() +
            ReceiptLayout.SIGNATURE_HEIGHT_PT
        assertThat(lastBottomPt).isWithin(0.01f).of(210.8f)
    }

    @Test fun longCompanyNameAndAddressWrapIntoComputedHeader() {
        // M12 final-review regression pin: no fixed 190pt first header.
        // Packed address row 1 = "42 Long Landmark Street Road, Near
        // Central Railway Station" (58 chars) wraps at cap 47 to 2 lines;
        // company name (36 chars) wraps at cap 35 to 2 lines. Left stack
        // = 26 + 19.5 + 9.75 (row 2) + 9.75 (contact) = 65; letterhead
        // block = 65 + 12 = 77 (baseline 44.5, delta +32.5).
        // headerHeightPt = 165.4 + 32.5 = 197.9. Pagination stays valid:
        // first rows top = 30 + 197.9 + 16 = 243.9; 2 rows + signature
        // need 243.9 + 32 + 92 = 367.9 <= rows bottom 543.28.
        val detail = ReceiptDetail(
            id = "rcpt-1",
            receiptNo = "RCPT/20261213/001",
            receiptDateIso = "2026-12-13",
            partyId = "cust-1",
            partyName = "Asha Traders",
            partyPhone = "9800000001",
            amountPaise = 100_000L,
            paymentMode = "Cash",
            note = null,
            allocations = listOf(
                ReceiptDetailAllocation(DebtKind.OPENING, null, null, 50_000L),
                ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", "INV/2026/001", 50_000L),
            ),
        )
        val doc = ReceiptDocumentBuilder.build(
            detail = detail,
            companyName = "Sharma General Provision Store House",
            companyAddressLines = listOf(
                "42 Long Landmark Street Road",
                "Near Central Railway Station",
                "700001",
            ),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = null,
            companyEmail = null,
        )
        val plan = ReceiptLayoutPlan.calculate(doc)
        assertThat(doc.companyAddressRows[0].length).isEqualTo(58)
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(197.9f)
        assertThat(plan.headerHeightPt - 165.4f).isWithin(0.05f).of(32.5f)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].allocationIndexes).containsExactly(0, 1).inOrder()
        assertThat(plan.pages[0].showsSignature).isTrue()
        val lastPageBottomPt = ReceiptLayout.MARGIN_PT + plan.headerHeightPt +
            ReceiptLayout.TABLE_HEADER_HEIGHT_PT +
            plan.pages[0].allocationIndexes.size * ReceiptLayout.ALLOCATION_ROW_HEIGHT_PT +
            ReceiptLayout.SIGNATURE_HEIGHT_PT
        assertThat(lastPageBottomPt)
            .isLessThan(ReceiptLayout.PAGE_HEIGHT_PT - ReceiptLayout.MARGIN_PT - ReceiptLayout.FOOTER_HEIGHT_PT)
    }

    @Test fun longCustomerNameWrapsIntoComputedHeader() {
        // Seven 8-char words (62 chars) at the inner-width 10pt cap 57:
        // six words fill line 1 (53 chars), the seventh wraps. Received
        // block grows by one 13pt line: headerHeightPt = 165.4 + 13 = 178.4.
        val longName = List(7) { "Customer" }.joinToString(" ")
        val plan = ReceiptLayoutPlan.calculate(baselineDocument().copy(customerName = longName))
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(178.4f)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsSignature).isTrue()
    }

    @Test fun longAmountWordsShrinkThenWrapToThirdLineNeverTruncated() {
        // 50 "Crore" words (299 chars). Caps at inner width 347.53:
        // 7.5pt 77, 7.0pt 82, 6.5pt 89, 6.0pt 96, 5.5pt 105 chars. Even at
        // 5.5pt a line holds 17 words (101 chars), so greedy wrap needs
        // 3 lines (17/17/16) — the words grow the amount box instead of
        // being fit()-truncated (Dv15). Box = 12 + 15.6 + 3x7.15 = 49.05;
        // headerHeightPt = 165.4 - 9.75 + 21.45 = 177.1.
        val words = List(50) { "Crore" }.joinToString(" ")
        val plan = ReceiptLayoutPlan.calculate(baselineDocument().copy(amountInWords = words))
        assertThat(plan.amountWordsFontSizePt).isWithin(0.01f).of(5.5f)
        assertThat(plan.amountWordsLines).hasSize(3)
        assertThat(plan.amountWordsLines.joinToString(" ")).isEqualTo(words)
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(177.1f)
        assertThat(plan.pages).hasSize(1)
    }

    @Test fun amountWordsShrinkStepsFitTwoLinesBeforeWrappingFurther() {
        // 36 "Word" words (179 chars): at 7.5pt (cap 77, 15 words/line)
        // and 7.0pt (cap 82, 16/line) greedy wrap needs 3 lines; at 6.5pt
        // (cap 89, 18 words = 89 chars exactly) it fits 2 lines, so the
        // plan stops at 6.5pt with nothing dropped.
        val words = List(36) { "Word" }.joinToString(" ")
        val plan = ReceiptLayoutPlan.calculate(baselineDocument().copy(amountInWords = words))
        assertThat(plan.amountWordsFontSizePt).isWithin(0.01f).of(6.5f)
        assertThat(plan.amountWordsLines).hasSize(2)
        assertThat(plan.amountWordsLines.joinToString(" ")).isEqualTo(words)
    }

    @Test fun amountWordsFittingTwoLinesStayAtFullSize() {
        // 30 "Word" words (149 chars) fit 2 greedy lines at cap 77
        // (15 words = 74 chars per line), so no shrink happens.
        val words = List(30) { "Word" }.joinToString(" ")
        val plan = ReceiptLayoutPlan.calculate(baselineDocument().copy(amountInWords = words))
        assertThat(plan.amountWordsFontSizePt).isWithin(0.01f).of(7.5f)
        assertThat(plan.amountWordsLines).hasSize(2)
        assertThat(plan.amountWordsLines.joinToString(" ")).isEqualTo(words)
    }

    @Test fun emptyModeAndNoteRowsOmittedFromHeaderHeight() {
        // Baseline meta = one Mode line (10.4) + its section gap (6).
        // Both absent: headerHeightPt = 165.4 - 10.4 - 6 = 149.0.
        val plan = ReceiptLayoutPlan.calculate(baselineDocument().copy(paymentMode = null))
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(149.0f)
        assertThat(plan.pages).hasSize(1)
    }

    @Test fun noteRowAddsItsOwnWrappedLine() {
        // Baseline + one Note line (10.4) at the same section (no extra
        // gap): headerHeightPt = 165.4 + 10.4 = 175.8.
        val plan = ReceiptLayoutPlan.calculate(baselineDocument().copy(note = "Paid"))
        assertThat(plan.headerHeightPt).isWithin(0.05f).of(175.8f)
        assertThat(plan.pages).hasSize(1)
    }
}
