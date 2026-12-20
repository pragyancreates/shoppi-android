package com.shoppi.feature.daybook.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Money
import com.shoppi.model.daybook.DaybookTotals
import org.junit.Test

/**
 * Daybook layout-plan goldens (M15 Task 9) with hand arithmetic.
 *
 * Geometry (web `src/lib/daybook-pdf.ts`): A4 595.28x841.89, margin 36,
 * content 523.28 (:27-30); title 24, meta 68, table header 20, row min
 * 16, totals 78 (:32-36); first rows top = 36+24+68+20 = 148,
 * continuation rows top = 36+24+20+20 = 100, rows bottom =
 * 841.89-36-24 = 781.89 (:39-42); column x (:44-50): date 42, type 91,
 * voucher 141, party 215, particulars 311, debit right 492,
 * credit right 555.28. First header height = 24+68+20 = 112;
 * continuation header = 24+20+20 = 64.
 *
 * Column widths are the web row `fit()` widths (:180-184: next column
 * start minus 2pt gap), with particulars ending 2pt before the fixed
 * 70pt debit money column: date 91-42-2 = 47, type 141-91-2 = 48,
 * voucher 215-141-2 = 72, party 311-215-2 = 94, particulars
 * (492-70)-311-2 = 109. Wrap char caps = floor(width / (fontSize x
 * 0.60)) at body 7.5pt (denominator 4.5): type floor(48/4.5) = 10,
 * voucher floor(72/4.5) = 16, party floor(94/4.5) = 20, particulars
 * floor(109/4.5) = 24; money at 8pt in 70pt: floor(70/4.8) = 14. The
 * date column's arithmetic cap would be floor(47/4.5) = 10, but the
 * date is not wrap-counted (ruling T9-a, below).
 *
 * Row height = max(16, maxCellLines x 10.4 + 7 x 1.15): 1 line =
 * 10.4+8.05 = 18.45; 2 lines = 20.8+8.05 = 28.85; 3 lines =
 * 31.2+8.05 = 39.25. Blank (null) money sides count as 1 line.
 *
 * Page capacities (rows only, before the last entry's totals reserve):
 * first page 781.89-148 = 633.89 (floor(633.89/18.45) = 34 short rows:
 * 34x18.45 = 627.3, bottom 775.3; a 35th would end at 793.75);
 * continuation 781.89-100 = 681.89. With the 78pt totals reserve the
 * last entry needs bottom+78 <= 781.89 on its page.
 *
 * Fixtures use a 10-char `dateLabel` ("2026-12-14"). Per controller
 * ruling T9-a the date cell is budgeted as exactly 1 line always (see
 * [realisticDisplayDateBudgetsOneLine]): builder display dates are
 * fixed-format 11-char `dd-Mon-yyyy` tokens that would budget 2 lines
 * at cap 10 and force the Task 10 renderer to split dates mid-token;
 * web draws the date single-line. Budget=draw contract: the date is
 * drawn single-line, never wrapped. Every other cell keeps the exact
 * brief formula above.
 */
class DaybookLayoutPlanTest {

    private fun docEntry(
        dateLabel: String = "2026-12-14",
        voucherType: String = "Sales",
        voucherNo: String = "INV/2026/001",
        partyName: String = "Asha Traders",
        particulars: String = "Tax Invoice",
        debitPaise: Long? = 118_000L,
        creditPaise: Long? = null,
        paymentMode: String? = "Cash",
    ): DaybookDocumentEntry = DaybookDocumentEntry(
        dateLabel = dateLabel,
        voucherType = voucherType,
        voucherNo = voucherNo,
        partyName = partyName,
        particulars = particulars,
        debitPaise = debitPaise,
        creditPaise = creditPaise,
        paymentMode = paymentMode,
    )

    private fun document(entries: List<DaybookDocumentEntry>): DaybookDocument =
        DaybookDocument(
            companyName = "Shoppi Traders",
            companyAddressRows = listOf("12 MG Road"),
            companyGstin = null,
            companyPhone = null,
            periodLabel = "beginning to today",
            generatedDateLabel = "2026-12-14",
            entries = entries,
            // The plan never reads document totals; count-only placeholder.
            totals = DaybookTotals(0L, 0L, entries.size),
        )

    /** Short entry: every cell fits one line at its cap (class KDoc). */
    private fun shortEntries(count: Int): List<DaybookDocumentEntry> =
        List(count) { docEntry() }

    /**
     * Long-meta fixture (final-review dynamic-meta pin): company name
     * wraps to 2 lines at the 10pt/260pt cap (43 chars: line 1
     * "Mahatma Gandhi Road Wholesale Textiles" = 39 chars, "Private"
     * would make 47 > 43, so "Private Limited" takes line 2) and the
     * first packed address row is one 109-char token wrapping to 3
     * lines at the 8pt/260pt cap (54 chars: 54+54+1). The single-token
     * row stands for a `packAddressRows`-joined row longer than two
     * cap lines; the token shape keeps the hand count exact, matching
     * the repeat-token pins above.
     */
    private fun longMetaDocument(entries: List<DaybookDocumentEntry>): DaybookDocument =
        DaybookDocument(
            companyName = "Mahatma Gandhi Road Wholesale Textiles Private Limited",
            companyAddressRows = listOf("B".repeat(109), "12 MG Road"),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = "03340000000",
            periodLabel = "2026-12-01 to 2026-12-14",
            generatedDateLabel = "2026-12-14",
            entries = entries,
            totals = DaybookTotals(0L, 0L, entries.size),
        )

    @Test
    fun a4ConstantsColumnGeometryAndDerivedTops() {
        assertThat(DaybookLayout.PAGE_WIDTH_PT).isWithin(0.01f).of(595.28f)
        assertThat(DaybookLayout.PAGE_HEIGHT_PT).isWithin(0.01f).of(841.89f)
        assertThat(DaybookLayout.MARGIN_PT).isWithin(0.01f).of(36f)
        // Derived: 595.28 - 2x36 = 523.28.
        assertThat(DaybookLayout.CONTENT_WIDTH_PT).isWithin(0.01f).of(523.28f)
        assertThat(DaybookLayout.TITLE_HEIGHT_PT).isWithin(0.01f).of(24f)
        assertThat(DaybookLayout.META_HEIGHT_PT).isWithin(0.01f).of(68f)
        assertThat(DaybookLayout.TABLE_HEADER_HEIGHT_PT).isWithin(0.01f).of(20f)
        assertThat(DaybookLayout.CONTINUATION_PERIOD_HEIGHT_PT).isWithin(0.01f).of(20f)
        assertThat(DaybookLayout.FOOTER_HEIGHT_PT).isWithin(0.01f).of(26f)
        assertThat(DaybookLayout.TOTALS_HEIGHT_PT).isWithin(0.01f).of(78f)
        assertThat(DaybookLayout.ROW_MIN_HEIGHT_PT).isWithin(0.01f).of(16f)
        assertThat(DaybookLayout.LINE_HEIGHT_PT).isWithin(0.01f).of(10.4f)
        assertThat(DaybookLayout.ROW_ALLOWANCE_PT).isWithin(0.01f).of(1.15f)
        assertThat(DaybookLayout.ROW_ELEMENTS).isEqualTo(7)
        assertThat(DaybookLayout.MONEY_COLUMN_WIDTH_PT).isWithin(0.01f).of(70f)
        assertThat(DaybookLayout.BODY_FONT_SIZE_PT).isWithin(0.01f).of(7.5f)
        assertThat(DaybookLayout.MONEY_FONT_SIZE_PT).isWithin(0.01f).of(8f)
        assertThat(DaybookLayout.HEADER_FONT_SIZE_PT).isWithin(0.01f).of(7.5f)
        assertThat(DaybookLayout.TITLE_FONT_SIZE_PT).isWithin(0.01f).of(12f)
        assertThat(DaybookLayout.META_FONT_SIZE_PT).isWithin(0.01f).of(8f)

        // Column x from web :44-50 (margin 36 + offsets 6/55/105/179/275,
        // debit right +456, credit right margin+content-4).
        assertThat(DaybookLayout.DATE_X_PT).isWithin(0.01f).of(42f)
        assertThat(DaybookLayout.TYPE_X_PT).isWithin(0.01f).of(91f)
        assertThat(DaybookLayout.VOUCHER_X_PT).isWithin(0.01f).of(141f)
        assertThat(DaybookLayout.PARTY_X_PT).isWithin(0.01f).of(215f)
        assertThat(DaybookLayout.PARTICULARS_X_PT).isWithin(0.01f).of(311f)
        assertThat(DaybookLayout.DEBIT_RIGHT_X_PT).isWithin(0.01f).of(492f)
        assertThat(DaybookLayout.CREDIT_RIGHT_X_PT).isWithin(0.01f).of(555.28f)

        // Widths: next start minus the 2pt web fit gap (particulars ends
        // 2pt before the 70pt debit column at 492-70 = 422).
        assertThat(DaybookLayout.DATE_WIDTH_PT).isWithin(0.01f).of(47f)
        assertThat(DaybookLayout.TYPE_WIDTH_PT).isWithin(0.01f).of(48f)
        assertThat(DaybookLayout.VOUCHER_WIDTH_PT).isWithin(0.01f).of(72f)
        assertThat(DaybookLayout.PARTY_WIDTH_PT).isWithin(0.01f).of(94f)
        assertThat(DaybookLayout.PARTICULARS_WIDTH_PT).isWithin(0.01f).of(109f)

        // Derived tops/bottom (web :39-42).
        assertThat(DaybookLayout.FIRST_ROWS_TOP_PT).isWithin(0.01f).of(148f)
        assertThat(DaybookLayout.CONTINUATION_ROWS_TOP_PT).isWithin(0.01f).of(100f)
        assertThat(DaybookLayout.ROWS_BOTTOM_PT).isWithin(0.01f).of(781.89f)
    }

    @Test
    fun emptyDocument_singleFirstPageZeroRowsTableHeaderAndTotals() {
        val plan = DaybookLayoutPlan.plan(document(emptyList()))
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01f).of(112f)
        assertThat(plan.totalsHeightPt).isWithin(0.01f).of(78f)
        val page = plan.pages[0]
        assertThat(page.pageNumber).isEqualTo(1)
        assertThat(page.pageCount).isEqualTo(1)
        assertThat(page.isFirst).isTrue()
        assertThat(page.entryIndexes).isEmpty()
        assertThat(page.entryRowHeightsPt).isEmpty()
        // Web draws the table header band on every page, even totals-only.
        assertThat(page.showsTableHeader).isTrue()
        assertThat(page.showsTotals).isTrue()
    }

    @Test
    fun singleShortEntry_oneLineHeight18_45WithTotalsOnFirstPage() {
        // All cells 1 line: height = max(16, 1x10.4 + 7x1.15) = 18.45.
        // Fits with totals: 148 + 18.45 + 78 = 244.45 <= 781.89.
        val plan = DaybookLayoutPlan.plan(document(listOf(docEntry())))
        assertThat(plan.pages).hasSize(1)
        val page = plan.pages[0]
        assertThat(page.isFirst).isTrue()
        assertThat(page.entryIndexes).containsExactly(0).inOrder()
        assertThat(page.entryRowHeightsPt).hasSize(1)
        assertThat(page.entryRowHeightsPt[0]).isWithin(0.01f).of(18.45f)
        assertThat(page.showsTableHeader).isTrue()
        assertThat(page.showsTotals).isTrue()
    }

    @Test
    fun blankMoneySides_countAsOneLine() {
        // Null debit and null credit are empty cells: 1 line each, so the
        // row stays at the 1-line height 18.45 like the short entry above.
        val plan = DaybookLayoutPlan.plan(
            document(listOf(docEntry(debitPaise = null, creditPaise = null))),
        )
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].entryRowHeightsPt[0]).isWithin(0.01f).of(18.45f)
    }

    @Test
    fun realisticDisplayDateBudgetsOneLine() {
        // Controller ruling T9-a: the date cell budgets exactly 1 line,
        // always. Builder display dates are fixed-format 11-char tokens
        // ("14-Dec-2026") that exceed the cap-10 date width; wrap-counting
        // them would budget 2 lines (28.85) for every builder row and
        // force the Task 10 renderer to split dates mid-token. Web draws
        // the date single-line; budget=draw contract: date drawn
        // single-line, never wrapped. So with all other cells 1-line the
        // realistic row budgets max(16, 1x10.4 + 7x1.15) = 18.45.
        val realistic = DaybookLayoutPlan.plan(
            document(listOf(docEntry(dateLabel = "14-Dec-2026"))),
        )
        assertThat(realistic.pages[0].entryRowHeightsPt[0]).isWithin(0.01f).of(18.45f)

        // Unconditional: even a long nonstandard pass-through label (the
        // builder's daybookDisplayDate returns garbage input unchanged)
        // budgets 1 line under the ruling. Residual disclosed in the
        // task report; Task 10 draws it single-line too.
        val garbage = DaybookLayoutPlan.plan(
            document(listOf(docEntry(dateLabel = "garbage-date-label-that-is-long"))),
        )
        assertThat(garbage.pages[0].entryRowHeightsPt[0]).isWithin(0.01f).of(18.45f)
    }

    @Test
    fun twoLineParticularsLongPartyAndLongVoucherWrap() {
        val entries = listOf(
            // Particulars cap 24: "Tax Invoice INV/2026/001" is exactly
            // 3+1+7+1+12 = 24 chars (line 1); "to Asha Traders" wraps to
            // line 2 -> 2 lines -> 28.85.
            docEntry(particulars = "Tax Invoice INV/2026/001 to Asha Traders"),
            // Party cap 20: one 41-char token hard-chunks to 3 lines
            // (41 = 20+20+1) -> 3x10.4+8.05 = 39.25.
            docEntry(partyName = "A".repeat(41)),
            // Voucher cap 16: one 23-char token hard-chunks to 2 lines
            // -> 28.85.
            docEntry(voucherNo = "INV-2026-001-EXTRA-LONG"),
        )
        val plan = DaybookLayoutPlan.plan(document(entries))
        assertThat(plan.pages).hasSize(1)
        val heights = plan.pages[0].entryRowHeightsPt
        assertThat(heights).hasSize(3)
        assertThat(heights[0]).isWithin(0.01f).of(28.85f)
        assertThat(heights[1]).isWithin(0.01f).of(39.25f)
        assertThat(heights[2]).isWithin(0.01f).of(28.85f)
        assertThat(plan.pages[0].showsTotals).isTrue()
    }

    @Test
    fun oneCroreMoneyStringWrapsToTwoLinesNotClipped() {
        // Rs 1,00,00,000.00 = 1_000_000_000 paise. Money.formatInr() is
        // 15 chars incl. the rupee sign (1 token); money cap is
        // floor(70/4.8) = 14, so it hard-chunks to 2 lines -> 28.85.
        assertThat(Money(1_000_000_000L).formatInr()).isEqualTo("₹1,00,00,000.00")
        assertThat(Money(1_000_000_000L).formatInr()).hasLength(15)

        val plan = DaybookLayoutPlan.plan(
            document(listOf(docEntry(debitPaise = 1_000_000_000L))),
        )
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].entryRowHeightsPt[0]).isWithin(0.01f).of(28.85f)
    }

    @Test
    fun thirtyFiveShortEntries_forceContinuationTotalsOnlyOnPage2() {
        // Page 1 (top 148): 34 short rows x 18.45 = 627.3, bottom
        // 148+627.3 = 775.3 <= 781.89. The 35th entry is the final one:
        // even rows-only it would end at 793.75 > 781.89, and with the
        // 78pt totals reserve it needs 871.75, so it moves to page 2.
        // Page 2 (continuation top 100): 100 + 18.45 + 78 = 196.45
        // <= 781.89, totals whole on the last page only.
        val plan = DaybookLayoutPlan.plan(document(shortEntries(35)))
        assertThat(plan.pages).hasSize(2)

        val first = plan.pages[0]
        assertThat(first.pageNumber).isEqualTo(1)
        assertThat(first.pageCount).isEqualTo(2)
        assertThat(first.isFirst).isTrue()
        assertThat(first.entryIndexes)
            .containsExactlyElementsIn((0..33).toList()).inOrder()
        assertThat(first.showsTableHeader).isTrue()
        assertThat(first.showsTotals).isFalse()
        first.entryRowHeightsPt.forEach { height ->
            assertThat(height).isWithin(0.01f).of(18.45f)
        }
        // Page 1 ends inside ROWS_BOTTOM: 148 + 34x18.45 = 775.3.
        val firstBottomPt = DaybookLayout.FIRST_ROWS_TOP_PT + first.entryRowHeightsPt.sum()
        assertThat(firstBottomPt).isWithin(0.01f).of(775.3f)
        assertThat(firstBottomPt).isLessThan(DaybookLayout.ROWS_BOTTOM_PT)

        val second = plan.pages[1]
        assertThat(second.pageNumber).isEqualTo(2)
        assertThat(second.pageCount).isEqualTo(2)
        assertThat(second.isFirst).isFalse()
        assertThat(second.entryIndexes).containsExactly(34).inOrder()
        assertThat(second.showsTableHeader).isTrue()
        assertThat(second.showsTotals).isTrue()

        // Every entry exactly once, in order, across pages.
        assertThat(plan.pages.flatMap { it.entryIndexes })
            .containsExactlyElementsIn((0..34).toList()).inOrder()

        // Totals stay whole: last page's last row bottom + 78 <= bottom.
        val lastBottomPt = DaybookLayout.CONTINUATION_ROWS_TOP_PT +
            second.entryRowHeightsPt.sum() + DaybookLayout.TOTALS_HEIGHT_PT
        assertThat(lastBottomPt).isWithin(0.01f).of(196.45f)
        assertThat(lastBottomPt).isLessThan(DaybookLayout.ROWS_BOTTOM_PT)
    }

    @Test
    fun finalEntryReservesTotalsRoom_evenWhenRowsAreaWouldFitIt() {
        // 34 short rows would fill page 1's rows area exactly:
        // 148 + 34x18.45 = 775.3 <= 781.89. But the final entry's
        // placement must leave room for the 78pt totals:
        // 148 + 33x18.45 + 18.45 + 78 = 853.3 > 781.89, so the final
        // entry moves to page 2 (continuation top 100) with the totals.
        val plan = DaybookLayoutPlan.plan(document(shortEntries(34)))
        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages[0].entryIndexes)
            .containsExactlyElementsIn((0..32).toList()).inOrder()
        assertThat(plan.pages[0].showsTotals).isFalse()
        assertThat(plan.pages[1].isFirst).isFalse()
        assertThat(plan.pages[1].entryIndexes).containsExactly(33).inOrder()
        assertThat(plan.pages[1].showsTotals).isTrue()
        assertThat(plan.pages.flatMap { it.entryIndexes })
            .containsExactlyElementsIn((0..33).toList()).inOrder()

        // Invariant on every page: rows bottom (+ totals when shown)
        // never passes ROWS_BOTTOM.
        plan.pages.forEach { page ->
            val topPt = if (page.isFirst) {
                DaybookLayout.FIRST_ROWS_TOP_PT
            } else {
                DaybookLayout.CONTINUATION_ROWS_TOP_PT
            }
            val bottomPt = topPt + page.entryRowHeightsPt.sum() +
                if (page.showsTotals) DaybookLayout.TOTALS_HEIGHT_PT else 0f
            assertThat(bottomPt).isLessThan(DaybookLayout.ROWS_BOTTOM_PT)
        }
    }

    @Test
    fun longMeta_expandsFirstHeaderAndPaginatesPage1FromDynamicTop() {
        // Hand arithmetic (caps: name floor(260/(10x0.60)) = 43 chars,
        // meta floor(260/(8x0.60)) = 54, right floor(245.64/4.8) = 51;
        // line heights: name 10x1.3 = 13.0, meta 8x1.3 = 10.4):
        // - name: 2 lines (see longMetaDocument) -> 2x13.0 = 26.0
        // - address row 1: 3 lines -> 3x10.4 = 31.2; row 2: 1 -> 10.4
        // - "GSTIN: 18ABCDE1234F1Z5" (22 chars): 1 line -> 10.4
        // - "Phone: 03340000000" (18 chars): 1 line -> 10.4
        //   left stack = 26.0+31.2+10.4+10.4+10.4 = 88.4
        // - right: "Period: 2026-12-01 to 2026-12-14" (32 chars) and
        //   "Generated: 14-Dec-2026" (22 chars) are 1 line each at cap
        //   51 -> right stack 20.8, +13pt below-name offset = 33.8
        // Meta = max(68, 4 + max(88.4, 33.8) + 4) = 96.4 (the sheet/PDF
        // top+bottom 4pt stack pads, M12/M14 max-plus-padding shape);
        // firstHeader = 24 + 96.4 + 20 = 140.4 (> fixed 112); first
        // rows top = 36 + 140.4 = 176.4 (vs fixed 148).
        // Pagination: 33 short entries (18.45 each). Page-1 capacity
        // 781.89-176.4 = 605.49 holds 32 rows (32x18.45 = 590.4, bottom
        // 766.8 <= 781.89; a 33rd would end rows-only at 785.25 >
        // 781.89, and the final entry also needs the 78pt totals
        // reserve), so the final entry moves alone to page 2
        // (top 100: 100+18.45+78 = 196.45 <= 781.89) instead of the
        // fixed-148 plan's page-1 squeeze. Page 1 therefore holds
        // fewer rows (32, not 34) and last-row+totals stays inside
        // ROWS_BOTTOM on the final page.
        val plan = DaybookLayoutPlan.plan(longMetaDocument(shortEntries(33)))
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01f).of(140.4f)
        assertThat(plan.pages).hasSize(2)
        val first = plan.pages[0]
        assertThat(first.isFirst).isTrue()
        assertThat(first.entryIndexes)
            .containsExactlyElementsIn((0..31).toList()).inOrder()
        assertThat(first.showsTotals).isFalse()
        val dynamicFirstTopPt = DaybookLayout.MARGIN_PT + plan.firstHeaderHeightPt
        assertThat(dynamicFirstTopPt).isWithin(0.01f).of(176.4f)
        val firstBottomPt = dynamicFirstTopPt + first.entryRowHeightsPt.sum()
        assertThat(firstBottomPt).isWithin(0.01f).of(766.8f)
        assertThat(firstBottomPt).isLessThan(DaybookLayout.ROWS_BOTTOM_PT)

        val second = plan.pages[1]
        assertThat(second.isFirst).isFalse()
        assertThat(second.entryIndexes).containsExactly(32).inOrder()
        assertThat(second.showsTotals).isTrue()
        val lastBottomPt = DaybookLayout.CONTINUATION_ROWS_TOP_PT +
            second.entryRowHeightsPt.sum() + DaybookLayout.TOTALS_HEIGHT_PT
        assertThat(lastBottomPt).isWithin(0.01f).of(196.45f)
        assertThat(lastBottomPt).isLessThan(DaybookLayout.ROWS_BOTTOM_PT)
        assertThat(plan.pages.flatMap { it.entryIndexes })
            .containsExactlyElementsIn((0..32).toList()).inOrder()
    }

    @Test
    fun longRightMeta_winningRightStackIncludesBelowNameOffsetAndPads() {
        // Right-win counterpart: the right column starts one name-line
        // (13pt) below the block top in both renderers, so its billed
        // height is rightStack + 13 + 2x4 pads (renderer
        // DaybookPdfRenderer.drawMetaBlock; sheet MetaBlock right
        // padding-top 13 inside the 4pt-padded row).
        // - left: "Test Store" 1x13.0 + "1 Main St" 1x10.4 = 23.4
        // - Period: "Period:" (7) + one 102-char token at cap 51:
        //   the token hard-chunks 51+51 onto lines 2-3 -> 3 lines
        // - Generated: generatedDateLabel "B"x102 passes through
        //   daybookDisplayDate unchanged (no ISO prefix), so
        //   "Generated:" (10) + the 102-char token likewise -> 3 lines
        //   right stack = 6x10.4 = 62.4; meta = max(68, 4+max(23.4,
        //   62.4+13)+4) = 83.4; firstHeader = 24+83.4+20 = 127.4.
        val doc = DaybookDocument(
            companyName = "Test Store",
            companyAddressRows = listOf("1 Main St"),
            companyGstin = null,
            companyPhone = null,
            periodLabel = "A".repeat(102),
            generatedDateLabel = "B".repeat(102),
            entries = listOf(docEntry()),
            totals = DaybookTotals(0L, 0L, 1),
        )
        val plan = DaybookLayoutPlan.plan(doc)
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01f).of(127.4f)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsTotals).isTrue()
    }

    @Test
    fun singleRowTallerThanFreshPage_isStillPlacedExactlyOnce() {
        // Progress guard disclosure (brief goldens do not cover this):
        // one 1464-char token at particulars cap 24 hard-chunks to
        // 61 lines, height 61x10.4+8.05 = 642.45 > first-page capacity
        // 633.89. The plan must still place it exactly once on a fresh
        // page instead of looping forever (ReceiptLayoutPlan maxOf(1,...)
        // precedent); its totals follow on that same page.
        val plan = DaybookLayoutPlan.plan(
            document(listOf(docEntry(particulars = "A".repeat(1464)))),
        )
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].entryIndexes).containsExactly(0).inOrder()
        assertThat(plan.pages[0].entryRowHeightsPt[0]).isWithin(0.01f).of(642.45f)
        assertThat(plan.pages[0].showsTotals).isTrue()
    }
}
