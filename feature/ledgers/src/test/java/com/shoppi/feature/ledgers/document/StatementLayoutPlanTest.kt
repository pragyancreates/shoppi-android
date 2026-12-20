package com.shoppi.feature.ledgers.document

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * StatementLayoutPlan pagination pins (M14 Task 7, spec section 8/Dv10).
 *
 * Web geometry extracted (`statement-pagination.ts:5-15,33-36`,
 * `statement-pdf.ts:91-104`): A4 margin 36, title 24, continuation
 * header 28, table header 18, row 16, opening strip 26, payments
 * header 20, footer reserve 40.7 (stacked sheet/PDF composition:
 * rule 0.75 + contact row 13.1 + footer/page row 13.75 + tally
 * row 13.1; web band 26 predates the contact line), rowsBottom =
 * 841.89-36-40.7-6 = 759.19 for a one-line-contact document. Android
 * computes the first header and totals heights (never web's fixed
 * 128/102) with the receipt-plan wrap model: line height = fontSize
 * x 1.3, wrap cap = floor(width / (fontSize x 0.60)).
 *
 * Baseline arithmetic (line heights: 10pt=13, 9pt=11.7, 8pt=10.4,
 * 7pt=9.1; block padding 6/side; section gap 6):
 * company block: name 10pt in 300pt (cap 50) 1x13 + address row 8pt
 * (cap 62) 10.4 + GSTIN line 10.4 + contact "phone  email" 10.4 =
 * left 44.2; right "As of 13 Dec 2026" 8pt in 213.28pt (cap 44) 10.4;
 * block = max(44.2, 10.4) + 12 = 56.2. Customer block: "To:", name
 * 9pt in 380pt (cap 70) 11.7 + joined address 8pt (cap 79) 10.4 +
 * phone 10.4 + meta 10.4 = 42.9. First header below the title =
 * 56.2 + 6 + 42.9 = 105.1, so page-1 [StatementPagePlan.headerHeightPt]
 * (title included) = 24 + 105.1 = 129.1. Opening strip: label 8pt in
 * 407.28pt (cap 84) 10.4 + note 7pt (cap 96) 9.1 + 12 padding = 31.5
 * (above the 26 base). Totals (outstanding, no adjustment): 12
 * padding + total row 13 + words 1x10.4 + reference note 9.1 = 44.5.
 *
 * Rounding allowance (Task 10 overflow fix, budget-only: exposed
 * heights above stay true; pagination charges add 1.15pt per
 * independently rounded element -- production-context bound
 * derived in `StatementLayoutPlan` (preview >= 320dp at density
 * >= 2 converts at >= 1.075px/pt, so 0.5px rounds to at most
 * ~0.465pt; the narrower Roborazzi rich baselines are verified
 * visually and excluded from that bound). Baseline element
 * counts: first header
 * = company (2 pads + max(left 4 lines, As-of 1) = 6) + gap 1 +
 * customer 4 lines = 11, plus top-margin/title 2 = 13 elements
 * (14.95pt off page-1 capacity); continuation = 2 pads +
 * max(name 1, As-of 1) = 3, plus 2 = 5 (5.75pt); opening =
 * label 1 + note 1 + 2 pads = 4 (4.6pt); totals = 2 pads + total
 * 1 + words 1 + note 1 = 5 (5.75pt); each table/payments header
 * charge = 1 element (1.15pt); each row = its tallest-cell line
 * count (single-line 16pt row charges 17.15pt; 3-line 31.2pt row
 * charges 34.65pt). Baseline documents carry a one-line footer
 * contact, so their footer reserve is exactly FOOTER_HEIGHT_PT
 * (40.7); absent contact reserves 27.6 (its row dropped).
 */
class StatementLayoutPlanTest {

    private fun baselineDocument(
        opening: StatementOpeningRow? = StatementOpeningRow(
            dateIso = "2026-04-01",
            note = "Opening from notebook",
            amountPaise = 60_000L,
        ),
        invoices: List<StatementInvoiceRow> = emptyList(),
        payments: List<StatementPaymentRow> = emptyList(),
        adjustmentPaise: Long = 0L,
        totalDuePaise: Long = 60_000L,
        amountInWords: String = "INR Six Hundred Only",
        hasOutstanding: Boolean = true,
    ) = StatementDocument(
        asOfIso = "2026-12-13",
        company = StatementCompanyHeader(
            name = "Test Store",
            addressLines = listOf("1 Main St"),
            gstin = "18ABCDE1234F1Z5",
            phone = "0801234567",
            email = "store@example.com",
        ),
        customer = StatementCustomerBlock(
            name = "Asha Traders",
            addressLines = listOf("12 MG Road", "Bengaluru"),
            phone = "9800000001",
            gstin = null,
            stateLine = "Karnataka (KA)",
        ),
        opening = opening,
        invoices = invoices,
        payments = payments,
        adjustmentPaise = adjustmentPaise,
        totalDuePaise = totalDuePaise,
        amountInWords = amountInWords,
        hasOutstanding = hasOutstanding,
    )

    private fun rowsBottomPt(): Float =
        StatementLayout.PAGE_HEIGHT_PT - StatementLayout.MARGIN_PT -
            StatementLayout.FOOTER_HEIGHT_PT - 6f

    @Test fun a4ConstantsAndWebContentContract() {
        assertThat(StatementLayout.PAGE_WIDTH_PT).isWithin(0.01f).of(595.28f)
        assertThat(StatementLayout.PAGE_HEIGHT_PT).isWithin(0.01f).of(841.89f)
        assertThat(StatementLayout.MARGIN_PT).isWithin(0.01f).of(36f)
        // Content width derived: 595.28 - 2x36 = 523.28.
        assertThat(StatementLayout.CONTENT_WIDTH_PT).isWithin(0.01f).of(523.28f)
        assertThat(StatementLayout.TITLE_HEIGHT_PT).isWithin(0.01f).of(24f)
        assertThat(StatementLayout.CONTINUATION_HEADER_HEIGHT_PT).isWithin(0.01f).of(28f)
        assertThat(StatementLayout.TABLE_HEADER_HEIGHT_PT).isWithin(0.01f).of(18f)
        assertThat(StatementLayout.ROW_HEIGHT_PT).isWithin(0.01f).of(16f)
        assertThat(StatementLayout.OPENING_HEIGHT_PT).isWithin(0.01f).of(26f)
        assertThat(StatementLayout.PAYMENTS_HEADER_HEIGHT_PT).isWithin(0.01f).of(20f)
        // Stacked footer composition (rule 0.75 + contact row
        // 13.1 + footer/page row 13.75 + tally row 13.1), not
        // web's 26pt band: 0.75 + 13.1 + 13.75 + 13.1 = 40.7.
        assertThat(StatementLayout.FOOTER_HEIGHT_PT).isWithin(0.01f).of(40.7f)
        // Web column edges relative to the margin (statement-pdf.ts:
        // 91-104): date x+6, invoice x+90, Total right x+310, Paid
        // right x+405, right edge x+519.28; invoice-no fit width
        // 310-70-90 = 150. Payments: receipt x+90, mode x+185, applied
        // x+255, applied-to fit width 519.28-70-255 = 194.28.
        assertThat(StatementLayout.INVOICE_NO_WIDTH_PT).isWithin(0.01f).of(150f)
        assertThat(StatementLayout.APPLIED_TO_WIDTH_PT).isWithin(0.01f).of(194.28f)
    }

    @Test fun openingOnlyDocumentFitsOnePageWithComputedHeaderAndTotals() {
        val plan = planStatementPages(baselineDocument())
        assertThat(plan).hasSize(1)
        val page = plan[0]
        assertThat(page.pageNumber).isEqualTo(1)
        assertThat(page.pageCount).isEqualTo(1)
        assertThat(page.isFirst).isTrue()
        // Computed first header (title included): 24 + 105.1 = 129.1
        // (derivation in the class doc) — never web's fixed 128+24.
        assertThat(page.headerHeightPt).isWithin(0.05f).of(129.1f)
        assertThat(page.showsOpening).isTrue()
        assertThat(page.openingHeightPt).isWithin(0.05f).of(31.5f)
        // Opening-only: no invoices table anywhere (spec Dv10).
        assertThat(page.invoiceIndexes).isEmpty()
        assertThat(page.showsInvoicesHeader).isFalse()
        assertThat(page.paymentIndexes).isEmpty()
        assertThat(page.showsPaymentsHeader).isFalse()
        assertThat(page.showsTotals).isTrue()
        assertThat(page.totalsHeightPt).isWithin(0.05f).of(44.5f)
        // Bottom: (36 + 129.1) + opening 31.5 + totals 44.5 = 241.1,
        // inside rowsBottom 759.19 with the footer band below it.
        val bottomPt = StatementLayout.MARGIN_PT + page.headerHeightPt +
            page.openingHeightPt + page.totalsHeightPt
        assertThat(bottomPt).isWithin(0.05f).of(241.1f)
        assertThat(bottomPt).isLessThan(rowsBottomPt())
    }

    @Test fun zeroDebtDocumentHasNoInvoicesTableAndShowsNoOutstandingAndWords() {
        // Zero debt: no opening, no invoices, no payments. Totals =
        // 12 + no-outstanding row 10.4 + total row 13 + words 10.4 +
        // reference note 9.1 = 54.9 (words always render, even zero).
        val plan = planStatementPages(
            baselineDocument(
                opening = null,
                totalDuePaise = 0L,
                amountInWords = "INR Zero Only",
                hasOutstanding = false,
            ),
        )
        assertThat(plan).hasSize(1)
        val page = plan[0]
        // Review Focus #4 zero-debt shape: NO invoices-table block.
        assertThat(page.invoiceIndexes).isEmpty()
        assertThat(page.showsInvoicesHeader).isFalse()
        assertThat(page.showsOpening).isFalse()
        assertThat(page.openingHeightPt).isWithin(0.01f).of(0f)
        assertThat(page.showsPaymentsHeader).isFalse()
        assertThat(page.showsTotals).isTrue()
        assertThat(page.totalsHeightPt).isWithin(0.05f).of(54.9f)
        // Bottom: (36 + 129.1) + 54.9 = 220.
        val bottomPt = StatementLayout.MARGIN_PT + page.headerHeightPt +
            page.totalsHeightPt
        assertThat(bottomPt).isWithin(0.05f).of(220f)
        assertThat(bottomPt).isLessThan(rowsBottomPt())
    }

    @Test fun adjustmentRowGrowsTotalsBlockByOneLine() {
        // Baseline zero-debt totals 54.9 + adjustment row 10.4 = 65.3.
        val plan = planStatementPages(
            baselineDocument(
                opening = null,
                adjustmentPaise = 2_500L,
                totalDuePaise = 0L,
                amountInWords = "INR Zero Only",
                hasOutstanding = false,
            ),
        )
        assertThat(plan).hasSize(1)
        assertThat(plan[0].totalsHeightPt).isWithin(0.05f).of(65.3f)
    }

    @Test fun richDocumentPaginatesWrapCountedRowsExactlyOnceWithTotalsWholeLast() {
        // 25 invoices, each a single 64-char token. Invoice-no column
        // 150pt at 8pt: cap floor(150/4.8) = 31 chars, so the token
        // hard-chunks to 3 lines and each row budgets
        // max(16, 3 x 10.4) = 31.2pt (Review Focus #5; the plan budget
        // equals the renderer expansion, no tolerance widening).
        val invoices = (1..25).map { i ->
            StatementInvoiceRow(
                id = "inv-$i",
                invoiceNo = "I".repeat(60) + i.toString().padStart(4, '0'),
                dateIso = "2026-12-01",
                totalPaise = 100_000L,
                paidPaise = 10_000L,
                duePaise = 90_000L,
            )
        }
        invoices.forEach { assertThat(it.invoiceNo).hasLength(64) }
        // 8 payments: applied-to joins to "Opening balance, <64-char
        // label>" (81 chars). At the 194.28pt column cap 40 chars the
        // words "Opening"(7) + "balance,"(8) fill line 1 (16 chars),
        // then the 64-char token hard-chunks into 2 more lines:
        // 3 lines, row height max(16, 3 x 10.4) = 31.2pt.
        val appliedLabel = invoices[0].invoiceNo
        val payments = (1..8).map { i ->
            StatementPaymentRow(
                id = "rcpt-$i",
                receiptNo = "RCPT-2026-${i.toString().padStart(3, '0')}",
                dateIso = "2026-12-05",
                mode = "Cash",
                appliedTo = listOf("Opening balance", appliedLabel),
                amountPaise = 5_000L,
            )
        }
        val document = baselineDocument(
            invoices = invoices,
            payments = payments,
            totalDuePaise = 2_310_000L,
            amountInWords = "INR Twenty-Three Thousand One Hundred Only",
        )

        // Pagination charges add the rounding allowance (class
        // doc: 1.15pt/element) on top of true heights, and
        // rowsBottom = 841.89-36-40.7-6 = 759.19 (one-line contact).
        // Page 1: rowsTop = 36 + 129.1 = 165.1, space to rowsBottom
        // = 594.09, less first-header allowance 13 x 1.15 = 14.95
        // -> 579.14 usable. Opening charges 36.1 (31.5 + 4
        // elements), invoices header 19.15 (18 + 1), each 3-line
        // row 34.65 (31.2 + 3): 36.1 + 19.15 + 15 x 34.65 = 575.0
        // fits; a 16th row would reach 609.65 > 579.14, so 15
        // invoices land on page 1.
        // Page 2 (continuation header): top = 36 + 24 + 28 = 88,
        // space 671.19 less continuation allowance 5 x 1.15 =
        // 665.44 usable. Remaining charges: invoices header 19.15
        // + 10 x 34.65 + payments header 21.15 + 8 x 34.65 =
        // 664.0 fits, but the whole totals block (44.5 + 5
        // elements = 50.25) would reach 714.25 > 665.44, so the
        // totals block spills whole to page 3 (totals alone).
        val plan = planStatementPages(document)
        assertThat(plan).hasSize(3)

        val first = plan[0]
        assertThat(first.isFirst).isTrue()
        assertThat(first.headerHeightPt).isWithin(0.05f).of(129.1f)
        assertThat(first.showsOpening).isTrue()
        assertThat(first.openingHeightPt).isWithin(0.05f).of(31.5f)
        assertThat(first.invoiceIndexes)
            .containsExactlyElementsIn((0..14).toList()).inOrder()
        assertThat(first.showsInvoicesHeader).isTrue()
        assertThat(first.paymentIndexes).isEmpty()
        assertThat(first.showsPaymentsHeader).isFalse()
        assertThat(first.showsTotals).isFalse()
        assertThat(first.totalsHeightPt).isWithin(0.01f).of(0f)

        val second = plan[1]
        assertThat(second.pageNumber).isEqualTo(2)
        assertThat(second.pageCount).isEqualTo(3)
        assertThat(second.isFirst).isFalse()
        // Continuation header: title 24 + 28 (name fits one 9pt line:
        // max(28, 11.7 + 12) = 28, the web band).
        assertThat(second.headerHeightPt).isWithin(0.05f).of(52f)
        assertThat(second.showsOpening).isFalse()
        assertThat(second.invoiceIndexes)
            .containsExactlyElementsIn((15..24).toList()).inOrder()
        // Table header repeats on the continuation page while the
        // invoices table continues onto it.
        assertThat(second.showsInvoicesHeader).isTrue()
        assertThat(second.paymentIndexes)
            .containsExactlyElementsIn((0..7).toList()).inOrder()
        // Payments header charged once per payments-bearing page:
        // page 2 here, never on invoice-only page 1.
        assertThat(second.showsPaymentsHeader).isTrue()
        // Totals block whole on the final page only (page 3 here:
        // page 2's charged total 664.0 leaves no room for the
        // 50.25pt totals charge -- see pagination arithmetic).
        assertThat(second.showsTotals).isFalse()
        assertThat(second.totalsHeightPt).isWithin(0.01f).of(0f)

        val third = plan[2]
        assertThat(third.pageNumber).isEqualTo(3)
        assertThat(third.pageCount).isEqualTo(3)
        assertThat(third.isFirst).isFalse()
        assertThat(third.headerHeightPt).isWithin(0.05f).of(52f)
        assertThat(third.showsOpening).isFalse()
        assertThat(third.invoiceIndexes).isEmpty()
        assertThat(third.showsInvoicesHeader).isFalse()
        assertThat(third.paymentIndexes).isEmpty()
        assertThat(third.showsPaymentsHeader).isFalse()
        assertThat(third.showsTotals).isTrue()
        assertThat(third.totalsHeightPt).isWithin(0.05f).of(44.5f)

        // Every invoice/payment exactly once, in document order.
        assertThat(plan.flatMap { it.invoiceIndexes })
            .containsExactlyElementsIn((0..24).toList()).inOrder()
        assertThat(plan.flatMap { it.paymentIndexes })
            .containsExactlyElementsIn((0..7).toList()).inOrder()

        // 64-char wrap heights pinned exactly (no tolerance widening
        // beyond float epsilon): invoices and payments both 31.2pt.
        plan.forEach { page ->
            assertThat(page.invoiceRowHeightsPt).hasSize(page.invoiceIndexes.size)
            page.invoiceRowHeightsPt.forEach { height ->
                assertThat(height).isWithin(0.01f).of(31.2f)
            }
            assertThat(page.paymentRowHeightsPt).hasSize(page.paymentIndexes.size)
            page.paymentRowHeightsPt.forEach { height ->
                assertThat(height).isWithin(0.01f).of(31.2f)
            }
        }

        // Page-1 bottom (true heights): 165.1 + 31.5 + 18 +
        // 15 x 31.2 = 682.6.
        val firstBottomPt = StatementLayout.MARGIN_PT + first.headerHeightPt +
            first.openingHeightPt + StatementLayout.TABLE_HEADER_HEIGHT_PT +
            first.invoiceRowHeightsPt.sum()
        assertThat(firstBottomPt).isWithin(0.05f).of(682.6f)
        assertThat(firstBottomPt).isLessThan(rowsBottomPt())
        // Page-2 bottom (true heights): 88 + 18 + 10 x 31.2 + 20 +
        // 8 x 31.2 = 687.6.
        val secondBottomPt = StatementLayout.MARGIN_PT + second.headerHeightPt +
            StatementLayout.TABLE_HEADER_HEIGHT_PT + second.invoiceRowHeightsPt.sum() +
            StatementLayout.PAYMENTS_HEADER_HEIGHT_PT + second.paymentRowHeightsPt.sum() +
            second.totalsHeightPt
        assertThat(secondBottomPt).isWithin(0.05f).of(687.6f)
        assertThat(secondBottomPt).isLessThan(rowsBottomPt())
        // Final-page bottom: 88 + 44.5 = 132.5, at or before the
        // content bottom above the footer (rowsBottom 759.19 =
        // page - margin - footer reserve 40.7 - 6 gap).
        val lastBottomPt = StatementLayout.MARGIN_PT + third.headerHeightPt +
            third.totalsHeightPt
        assertThat(lastBottomPt).isWithin(0.05f).of(132.5f)
        assertThat(lastBottomPt).isLessThan(rowsBottomPt())
        assertThat(lastBottomPt).isLessThan(
            StatementLayout.PAGE_HEIGHT_PT - StatementLayout.MARGIN_PT -
                StatementLayout.FOOTER_HEIGHT_PT,
        )
    }

    @Test fun packedNormalRowsReservePerRowRoundingAllowance() {
        // Screenshot-fixture shape: 40 single-line 16pt invoice
        // rows (each charges 16 + 1 element = 17.15pt). Baseline
        // one-line contact -> rowsBottom 759.19.
        // Page 1: space 759.19 - 165.1 = 594.09, less first-header
        // allowance 14.95 -> 579.14 usable. Opening charges 36.1,
        // invoices header 19.15: 36.1 + 19.15 + 30 x 17.15 =
        // 569.75 fits; a 31st row would reach 586.9 > 579.14, so
        // 30 rows land on page 1 (without the allowance regime
        // 34 would fit the same space).
        // Page 2: space 759.19 - 88 = 671.19, less continuation
        // allowance 5.75 -> 665.44 usable. Remaining charges:
        // invoices header 19.15 + 10 x 17.15 + totals 50.25 =
        // 240.9 fits whole, so the totals block shares page 2.
        val invoices = (1..40).map { i ->
            StatementInvoiceRow(
                id = "inv-$i",
                invoiceNo = "INV/2026/${i.toString().padStart(3, '0')}",
                dateIso = "2026-12-01",
                totalPaise = 100_000L,
                paidPaise = 10_000L,
                duePaise = 90_000L,
            )
        }
        val plan = planStatementPages(baselineDocument(invoices = invoices))
        assertThat(plan).hasSize(2)

        val first = plan[0]
        assertThat(first.invoiceIndexes)
            .containsExactlyElementsIn((0..29).toList()).inOrder()
        assertThat(first.showsTotals).isFalse()
        // True heights stay 16pt (allowance is budget-only).
        first.invoiceRowHeightsPt.forEach { height ->
            assertThat(height).isWithin(0.01f).of(16f)
        }
        // Page-1 true bottom: 165.1 + 31.5 + 18 + 30 x 16 = 694.6.
        val firstBottomPt = StatementLayout.MARGIN_PT + first.headerHeightPt +
            first.openingHeightPt + StatementLayout.TABLE_HEADER_HEIGHT_PT +
            first.invoiceRowHeightsPt.sum()
        assertThat(firstBottomPt).isWithin(0.05f).of(694.6f)
        assertThat(firstBottomPt).isLessThan(rowsBottomPt())

        val second = plan[1]
        assertThat(second.invoiceIndexes)
            .containsExactlyElementsIn((30..39).toList()).inOrder()
        assertThat(second.showsTotals).isTrue()
        assertThat(second.totalsHeightPt).isWithin(0.05f).of(44.5f)
        // Final-page true bottom: 88 + 18 + 10 x 16 + 44.5 = 310.5.
        val lastBottomPt = StatementLayout.MARGIN_PT + second.headerHeightPt +
            StatementLayout.TABLE_HEADER_HEIGHT_PT + second.invoiceRowHeightsPt.sum() +
            second.totalsHeightPt
        assertThat(lastBottomPt).isWithin(0.05f).of(310.5f)
        assertThat(lastBottomPt).isLessThan(rowsBottomPt())
    }

    @Test fun absentContactReservesSmallerFooterAndFitsOneMoreRow() {
        // No phone/email: footer reserve drops the 13.1pt contact
        // row -> 27.6, rowsBottom = 841.89-36-27.6-6 = 772.29.
        // Header also shrinks (no contact line): company block =
        // max(left 13+10.4+10.4=33.8, As-of 10.4) + 12 = 45.8;
        // first header = 45.8 + 6 + 42.9 = 94.7 below title, so
        // headerHeightPt = 24 + 94.7 = 118.7 and its allowance
        // elements = company (2 + max(3,1) = 5) + gap 1 +
        // customer 4 + margin/title 2 = 12 (13.8pt).
        // Page 1: space 772.29 - (36 + 118.7) = 617.59, less
        // 13.8 -> 603.79 usable. Same charges as the packed test:
        // 36.1 + 19.15 + 31 x 17.15 = 586.9 fits; a 32nd row
        // would reach 604.05 > 603.79 (by 0.26pt), so 31 rows --
        // one more than the contact-bearing packed test's 30.
        val invoices = (1..40).map { i ->
            StatementInvoiceRow(
                id = "inv-$i",
                invoiceNo = "INV/2026/${i.toString().padStart(3, '0')}",
                dateIso = "2026-12-01",
                totalPaise = 100_000L,
                paidPaise = 10_000L,
                duePaise = 90_000L,
            )
        }
        val document = baselineDocument(invoices = invoices).let { doc ->
            doc.copy(company = doc.company.copy(phone = null, email = null))
        }
        val plan = planStatementPages(document)
        assertThat(plan).hasSize(2)
        assertThat(plan[0].headerHeightPt).isWithin(0.05f).of(118.7f)
        assertThat(plan[0].invoiceIndexes)
            .containsExactlyElementsIn((0..30).toList()).inOrder()
        assertThat(plan[1].invoiceIndexes)
            .containsExactlyElementsIn((31..39).toList()).inOrder()
        assertThat(plan[1].showsTotals).isTrue()
    }

    @Test fun croreMoneyCellsBudgetWrappedLine() {
        // Money-cap arithmetic (8pt table font, char width
        // 8 x 0.60 = 4.8pt): Total column 70pt -> cap
        // floor(70 / 4.8) = 14 chars; Paid 95pt -> cap 19;
        // Balance Due 114.28pt -> cap 23; payment Amount 70pt
        // -> cap 14. A 1-crore amount formats (Money.formatInr)
        // as a 15-char single token (rupee sign +
        // "1,00,00,000.00"), so at the 14-char caps it
        // hard-chunks to 2 lines. Row height =
        // max(16, 2 x (8 x 1.3)) = max(16, 20.8) = 20.8pt --
        // above the single-line 16pt row -- and the returned
        // tallest-cell line count (2) charges 2 rounding
        // elements in pagination. Paid (zero) and Due (the same
        // 1-crore string at the 23-char Balance cap) stay at
        // 1 line, as do the date/invoice-no/receipt-no/mode/
        // applied-to cells, so the money cell alone drives both
        // rows to 20.8pt. Existing fixtures are all well under
        // 1 crore (their money strings fit their caps in
        // 1 line), so their heights/pagination are unchanged.
        val crorePaise = 1_000_000_000L // Rs 1,00,00,000.00
        val invoice = StatementInvoiceRow(
            id = "inv-crore",
            invoiceNo = "INV/2026/001",
            dateIso = "2026-12-01",
            totalPaise = crorePaise,
            paidPaise = 0L,
            duePaise = crorePaise,
        )
        val payment = StatementPaymentRow(
            id = "rcpt-crore",
            receiptNo = "RCPT/2026/001",
            dateIso = "2026-12-05",
            mode = "Cash",
            appliedTo = listOf("INV/2026/001"),
            amountPaise = crorePaise,
        )
        val plan = planStatementPages(
            baselineDocument(
                invoices = listOf(invoice),
                payments = listOf(payment),
                totalDuePaise = crorePaise,
                amountInWords = "INR One Crore Only",
            ),
        )
        assertThat(plan).hasSize(1)
        assertThat(plan[0].invoiceRowHeightsPt).hasSize(1)
        assertThat(plan[0].invoiceRowHeightsPt[0]).isWithin(0.01f).of(20.8f)
        assertThat(plan[0].invoiceRowHeightsPt[0])
            .isGreaterThan(StatementLayout.ROW_HEIGHT_PT)
        assertThat(plan[0].paymentRowHeightsPt).hasSize(1)
        assertThat(plan[0].paymentRowHeightsPt[0]).isWithin(0.01f).of(20.8f)
        assertThat(plan[0].paymentRowHeightsPt[0])
            .isGreaterThan(StatementLayout.ROW_HEIGHT_PT)
    }
}
