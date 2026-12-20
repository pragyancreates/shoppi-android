package com.shoppi.feature.purchaseorders.document

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * PO layout-plan goldens (M16 Task 11) with hand arithmetic.
 * Daybook-cloned A4 metrics (DaybookLayout): page 595.28x841.89,
 * margin 36, content 523.28; title 24, meta floor 68, table header
 * 20, row min 16, line height 10.4, allowance 1.15 x 5 printed cells;
 * rows bottom = 841.89-36-24 = 781.89.
 *
 * PO columns (Item | SKU/Model | Qty Ordered | Unit Cost | Line
 * Total) tile the content width exactly:
 * 195.28 + 120 + 68 + 70 + 70 = 523.28 (Item absorbs the 0.28
 * remainder, InvoiceLayout precedent). Wrap caps =
 * floor(width / (fontSize x 0.60)): item floor(195.28/4.5) = 43,
 * sku floor(120/4.5) = 26 (body 7.5pt); qty floor(68/4.8) = 14,
 * unit cost / line total floor(70/4.8) = 14 (money 8pt).
 *
 * Row height = max(16, lines x 10.4 + 5 x 1.15): 1 line = 16.15,
 * 2 lines = 26.55, 12 lines = 130.55, 62 lines = 650.55.
 *
 * First rows top = MARGIN + firstHeaderHeightPt (148 at the 68pt
 * meta floor: 36+24+68+20); continuation rows top =
 * MARGIN + TITLE + TABLE_HEADER = 80 (brief pin; no period band).
 *
 * Page-1 short-row capacity: 781.89-148 = 633.89 ->
 * floor(633.89/16.15) = 39 rows (39x16.15 = 629.85, bottom 777.85;
 * a 40th would end at 794.0). Continuation capacity:
 * 781.89-80 = 701.89.
 */
class PurchaseOrderLayoutPlanTest {

    private fun printLine(
        itemName: String = "Widget",
        skuOrModel: String = "SKU-1",
        quantityOrderedDisplay: String = "2",
        unitCostDisplay: String = "₹10.00",
        lineTotalDisplay: String = "₹20.00",
    ): POPrintLine = POPrintLine(
        itemName = itemName,
        skuOrModel = skuOrModel,
        quantityOrderedDisplay = quantityOrderedDisplay,
        unitCostDisplay = unitCostDisplay,
        lineTotalDisplay = lineTotalDisplay,
    )

    private fun document(
        companyName: String = "Shoppi Traders",
        companyAddressRows: List<String> = listOf("12 MG Road"),
        companyGstin: String? = null,
        companyPhone: String? = null,
        companyState: String? = "Assam",
        createdDisplay: String = "Dec 14, 2026",
        expectedDisplay: String? = null,
        lines: List<POPrintLine> = listOf(printLine()),
        notes: String? = null,
        totalCostPaise: Long = 0L,
        totalDisplay: String = "₹0.00",
    ): PurchaseOrderDocument = PurchaseOrderDocument(
        companyName = companyName,
        companyAddressRows = companyAddressRows,
        companyGstin = companyGstin,
        companyPhone = companyPhone,
        companyState = companyState,
        poNumber = "PO/7",
        statusLabel = "Submitted",
        supplierName = "Asha Suppliers",
        createdDisplay = createdDisplay,
        expectedDisplay = expectedDisplay,
        lines = lines,
        totalCostPaise = totalCostPaise,
        totalDisplay = totalDisplay,
        notes = notes,
        generatedDisplay = "Dec 14, 2026 1:30 PM",
    )

    /** Short line: every cell fits one line at its cap (class KDoc). */
    private fun shortLines(count: Int): List<POPrintLine> = List(count) { printLine() }

    /**
     * Long-meta fixture: company name wraps to 2 lines at the
     * 10pt/260pt cap (43 chars: line 1 "Mahatma Gandhi Road
     * Wholesale Textiles" = 38 chars, "Private" would make 46 > 43,
     * so "Private Limited" takes line 2) and the first packed
     * address row is one 109-char token wrapping to 3 lines at the
     * 8pt/260pt cap (54 chars: 54+54+1), plus two more packed rows
     * (3-row packed address per brief). Token shape keeps the hand
     * count exact (daybook long-meta pin precedent).
     */
    private fun longMetaDocument(lines: List<POPrintLine>): PurchaseOrderDocument = document(
        companyName = "Mahatma Gandhi Road Wholesale Textiles Private Limited",
        companyAddressRows = listOf("B".repeat(109), "12 MG Road", "Assam"),
        companyGstin = "18ABCDE1234F1Z5",
        companyPhone = "03340000000",
        expectedDisplay = "Dec 20, 2026",
        lines = lines,
    )

    @Test
    fun a4ConstantsAndColumnWidthsTileContentWidth() {
        assertThat(PurchaseOrderLayout.PAGE_WIDTH_PT).isWithin(0.01f).of(595.28f)
        assertThat(PurchaseOrderLayout.PAGE_HEIGHT_PT).isWithin(0.01f).of(841.89f)
        assertThat(PurchaseOrderLayout.MARGIN_PT).isWithin(0.01f).of(36f)
        // Derived: 595.28 - 2x36 = 523.28.
        assertThat(PurchaseOrderLayout.CONTENT_WIDTH_PT).isWithin(0.01f).of(523.28f)
        assertThat(PurchaseOrderLayout.TITLE_HEIGHT_PT).isWithin(0.01f).of(24f)
        assertThat(PurchaseOrderLayout.META_HEIGHT_PT).isWithin(0.01f).of(68f)
        assertThat(PurchaseOrderLayout.TABLE_HEADER_HEIGHT_PT).isWithin(0.01f).of(20f)
        assertThat(PurchaseOrderLayout.FOOTER_HEIGHT_PT).isWithin(0.01f).of(26f)
        assertThat(PurchaseOrderLayout.TOTALS_HEIGHT_PT).isWithin(0.01f).of(26f)
        // Totals reserve parts (fix round 1 daybook-mirror contract):
        // rule 2 + money line 10.4 + pads 6.8/6.8 = 26, drawn
        // single-line at full content width (never in the 70pt
        // Line Total column at cap 14).
        assertThat(PurchaseOrderLayout.TOTALS_RULE_HEIGHT_PT).isWithin(0.01f).of(2f)
        assertThat(PurchaseOrderLayout.TOTALS_TOP_PAD_PT).isWithin(0.01f).of(6.8f)
        assertThat(PurchaseOrderLayout.TOTALS_BOTTOM_PAD_PT).isWithin(0.01f).of(6.8f)
        // Notes block metrics (fix round 1): 8pt over full content
        // width (cap floor(523.28/4.8) = 109), 4pt pads.
        assertThat(PurchaseOrderLayout.NOTES_FONT_SIZE_PT).isWithin(0.01f).of(8f)
        assertThat(PurchaseOrderLayout.NOTES_WIDTH_PT).isWithin(0.01f).of(523.28f)
        assertThat(PurchaseOrderLayout.NOTES_BLOCK_PAD_PT).isWithin(0.01f).of(4f)
        assertThat(PurchaseOrderLayout.ROW_MIN_HEIGHT_PT).isWithin(0.01f).of(16f)
        assertThat(PurchaseOrderLayout.LINE_HEIGHT_PT).isWithin(0.01f).of(10.4f)
        assertThat(PurchaseOrderLayout.ROW_ALLOWANCE_PT).isWithin(0.01f).of(1.15f)
        assertThat(PurchaseOrderLayout.ROW_ELEMENTS).isEqualTo(5)
        assertThat(PurchaseOrderLayout.BODY_FONT_SIZE_PT).isWithin(0.01f).of(7.5f)
        assertThat(PurchaseOrderLayout.MONEY_FONT_SIZE_PT).isWithin(0.01f).of(8f)

        // Five PO column widths tile the usable width exactly:
        // 195.28 + 120 + 68 + 70 + 70 = 523.28.
        assertThat(PurchaseOrderLayout.ITEM_WIDTH_PT).isWithin(0.01f).of(195.28f)
        assertThat(PurchaseOrderLayout.SKU_MODEL_WIDTH_PT).isWithin(0.01f).of(120f)
        assertThat(PurchaseOrderLayout.QTY_WIDTH_PT).isWithin(0.01f).of(68f)
        assertThat(PurchaseOrderLayout.UNIT_COST_WIDTH_PT).isWithin(0.01f).of(70f)
        assertThat(PurchaseOrderLayout.LINE_TOTAL_WIDTH_PT).isWithin(0.01f).of(70f)
        val widthSum = PurchaseOrderLayout.ITEM_WIDTH_PT +
            PurchaseOrderLayout.SKU_MODEL_WIDTH_PT +
            PurchaseOrderLayout.QTY_WIDTH_PT +
            PurchaseOrderLayout.UNIT_COST_WIDTH_PT +
            PurchaseOrderLayout.LINE_TOTAL_WIDTH_PT
        assertThat(widthSum).isWithin(0.01f).of(PurchaseOrderLayout.CONTENT_WIDTH_PT)

        // Derived tops/bottom: first (baseline) 36+24+68+20 = 148;
        // continuation 36+24+20 = 80; bottom 841.89-36-24 = 781.89.
        assertThat(PurchaseOrderLayout.FIRST_ROWS_TOP_PT).isWithin(0.01f).of(148f)
        assertThat(PurchaseOrderLayout.CONTINUATION_ROWS_TOP_PT).isWithin(0.01f).of(80f)
        assertThat(PurchaseOrderLayout.ROWS_BOTTOM_PT).isWithin(0.01f).of(781.89f)
    }

    @Test
    fun shortMeta_firstHeaderAtFloor68Exact() {
        // Left: name 1x13.0 + "12 MG Road" 1x10.4 = 23.4; right
        // (fix round 1 — Status/Supplier now counted): "Status:
        // Submitted", "Supplier: Asha Suppliers", "Created: Dec
        // 14, 2026" 1 line each at cap 51 -> 3x10.4 = 31.2 (+13
        // offset = 44.2).
        // Meta = max(68, 4+max(23.4, 44.2)+4) = max(68, 52.2) = 68.
        // firstHeader = TITLE + 68 + TABLE_HEADER = 24+68+20 = 112.
        val plan = PurchaseOrderLayoutPlan.compute(document())
        val expected = PurchaseOrderLayout.TITLE_HEIGHT_PT.toDouble() +
            PurchaseOrderLayout.META_HEIGHT_PT.toDouble() +
            PurchaseOrderLayout.TABLE_HEADER_HEIGHT_PT.toDouble()
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01).of(expected)
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01).of(112.0)
        assertThat(plan.document.poNumber).isEqualTo("PO/7")
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsContinuationHeader).isFalse()
        assertThat(plan.pages[0].showsTotal).isTrue()
        assertThat(plan.pages[0].lineIndexes).containsExactly(0).inOrder()
        assertThat(plan.pages[0].lineRowHeightsPt[0]).isWithin(0.01f).of(16.15f)
        // Fix round 1 exposed heights: no notes -> 0; totals 26.
        assertThat(plan.totalsHeightPt).isWithin(0.01f).of(26f)
        assertThat(plan.notesHeightPt).isWithin(0.01f).of(0f)
    }

    @Test
    fun longMeta_expandsFirstHeaderAndReducesPage1Capacity() {
        // Caps derived from Layout constants in-test (brief pin):
        // name floor(260/(10x0.60)) = 43, meta floor(260/(8x0.60))
        // = 54, right floor(245.64/(8x0.60)) = 51.
        fun cap(widthPt: Float, fontSizePt: Float): Int =
            maxOf(1, (widthPt / (fontSizePt * PurchaseOrderLayout.BODY_CHAR_WIDTH_FACTOR)).toInt())
        assertThat(cap(PurchaseOrderLayout.META_LEFT_WIDTH_PT, PurchaseOrderLayout.COMPANY_NAME_FONT_SIZE_PT))
            .isEqualTo(43)
        assertThat(cap(PurchaseOrderLayout.META_LEFT_WIDTH_PT, PurchaseOrderLayout.META_FONT_SIZE_PT))
            .isEqualTo(54)
        assertThat(cap(PurchaseOrderLayout.META_RIGHT_WIDTH_PT, PurchaseOrderLayout.META_FONT_SIZE_PT))
            .isEqualTo(51)
        // Hand arithmetic (name line 13.0, meta line 10.4):
        // - name: 2 lines -> 26.0
        // - address row 1 (109-char token): 3 lines -> 31.2;
        //   rows 2-3: 1 line each -> 10.4 + 10.4
        // - "GSTIN: 18ABCDE1234F1Z5" (22 chars): 1 -> 10.4
        // - "Phone: 03340000000" (18 chars): 1 -> 10.4
        //   left stack = 26.0+31.2+10.4+10.4+10.4+10.4 = 98.8
        // - right (fix round 1 incl. Status/Supplier): "Status:
        //   Submitted", "Supplier: Asha Suppliers", "Created:
        //   Dec 14, 2026", "Expected: Dec 20, 2026" are 1 line
        //   each at cap 51 -> right stack 41.6, +13 offset = 54.6
        //   (still loses to left 98.8; golden conclusion 150.8
        //   unchanged by the right-stack recount)
        // Meta = max(68, 4 + max(98.8, 54.6) + 4) = 106.8;
        // firstHeader = 24 + 106.8 + 20 = 150.8;
        // page-1 rows top = 36 + 150.8 = 186.8.
        // Pagination consequence: page-1 capacity 781.89-186.8 =
        // 595.09 holds 36 short rows (36x16.15 = 581.4, bottom
        // 768.2; a 37th would end rows-only at 784.35 > 781.89),
        // vs 39 rows at the short-meta top 148 (class KDoc). With
        // 37 short lines the final entry moves alone to page 2
        // (top 80: 80+16.15+26 totals = 122.15 <= 781.89).
        val plan = PurchaseOrderLayoutPlan.compute(longMetaDocument(shortLines(37)))
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01).of(150.8)
        assertThat(plan.pages).hasSize(2)
        val first = plan.pages[0]
        assertThat(first.isFirst).isTrue()
        assertThat(first.showsContinuationHeader).isFalse()
        assertThat(first.showsTotal).isFalse()
        assertThat(first.lineIndexes)
            .containsExactlyElementsIn((0..35).toList()).inOrder()
        val dynamicFirstTopPt = PurchaseOrderLayout.MARGIN_PT.toDouble() + plan.firstHeaderHeightPt
        assertThat(dynamicFirstTopPt).isWithin(0.01).of(186.8)
        val firstBottomPt = dynamicFirstTopPt + first.lineRowHeightsPt.sum()
        assertThat(firstBottomPt).isWithin(0.01).of(768.2)
        assertThat(firstBottomPt).isLessThan(PurchaseOrderLayout.ROWS_BOTTOM_PT.toDouble())

        val second = plan.pages[1]
        assertThat(second.isFirst).isFalse()
        assertThat(second.showsContinuationHeader).isTrue()
        assertThat(second.lineIndexes).containsExactly(36).inOrder()
        assertThat(second.showsTotal).isTrue()
        assertThat(plan.pages.flatMap { it.lineIndexes })
            .containsExactlyElementsIn((0..36).toList()).inOrder()
    }

    @Test
    fun fortyLines_twoPagesContinuationHeaderTotalsOnlyOnLastPage() {
        // Short meta (top 148): 39 short rows fill page 1
        // (39x16.15 = 629.85, bottom 777.85 <= 781.89). The 40th
        // line is final: it needs the 26pt totals reserve
        // (148+629.85+16.15+26 = 820.0 > 781.89), so it moves to
        // page 2 (top 80: 80+16.15+26 = 122.15 <= 781.89).
        val plan = PurchaseOrderLayoutPlan.compute(document(lines = shortLines(40)))
        assertThat(plan.pages).hasSize(2)
        val first = plan.pages[0]
        assertThat(first.pageNumber).isEqualTo(1)
        assertThat(first.pageCount).isEqualTo(2)
        assertThat(first.isFirst).isTrue()
        assertThat(first.showsContinuationHeader).isFalse()
        assertThat(first.showsTotal).isFalse()
        assertThat(first.lineIndexes)
            .containsExactlyElementsIn((0..38).toList()).inOrder()
        first.lineRowHeightsPt.forEach { height ->
            assertThat(height).isWithin(0.01f).of(16.15f)
        }
        val second = plan.pages[1]
        assertThat(second.pageNumber).isEqualTo(2)
        assertThat(second.pageCount).isEqualTo(2)
        assertThat(second.isFirst).isFalse()
        assertThat(second.showsContinuationHeader).isTrue()
        assertThat(second.lineIndexes).containsExactly(39).inOrder()
        assertThat(second.showsTotal).isTrue()
        // Every line placed exactly once, in order.
        assertThat(plan.pages.flatMap { it.lineIndexes })
            .containsExactlyElementsIn((0..39).toList()).inOrder()
        // Last-line bottom + totals <= ROWS_BOTTOM on the final page.
        val lastBottomPt = PurchaseOrderLayout.CONTINUATION_ROWS_TOP_PT +
            second.lineRowHeightsPt.sum() + PurchaseOrderLayout.TOTALS_HEIGHT_PT
        assertThat(lastBottomPt).isWithin(0.01f).of(122.15f)
        assertThat(lastBottomPt).isLessThan(PurchaseOrderLayout.ROWS_BOTTOM_PT)
    }

    @Test
    fun skuAndMoneyCaps_wrapCountedNotTruncated() {
        // SKU cap 26: one 27-char token hard-chunks to 2 lines ->
        // 2x10.4+5x1.15 = 26.55. Money cap 14: the 15-char
        // ₹1-crore string hard-chunks to 2 lines -> 26.55.
        val plan = PurchaseOrderLayoutPlan.compute(
            document(
                lines = listOf(
                    printLine(skuOrModel = "S".repeat(27)),
                    printLine(unitCostDisplay = "₹1,00,00,000.00"),
                ),
            ),
        )
        assertThat(plan.pages).hasSize(1)
        val heights = plan.pages[0].lineRowHeightsPt
        assertThat(heights).hasSize(2)
        assertThat(heights[0]).isWithin(0.01f).of(26.55f)
        assertThat(heights[1]).isWithin(0.01f).of(26.55f)
    }

    @Test
    fun emptyDocument_singleFirstPageTotalShownNoContinuation() {
        val plan = PurchaseOrderLayoutPlan.compute(document(lines = emptyList()))
        assertThat(plan.pages).hasSize(1)
        val page = plan.pages[0]
        assertThat(page.isFirst).isTrue()
        assertThat(page.lineIndexes).isEmpty()
        assertThat(page.lineRowHeightsPt).isEmpty()
        assertThat(page.showsContinuationHeader).isFalse()
        assertThat(page.showsTotal).isTrue()
    }

    @Test
    fun pathological500CharItemName_terminatesAndPlacesOnce() {
        // Item cap 43: one 500-char token hard-chunks to 12 lines
        // (43x11 = 473, remainder 27) -> 12x10.4+5.75 = 130.55.
        // Fits page 1 with totals: 148+130.55+26 = 304.55 <= 781.89.
        val plan = PurchaseOrderLayoutPlan.compute(
            document(lines = listOf(printLine(itemName = "A".repeat(500)))),
        )
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].lineIndexes).containsExactly(0).inOrder()
        assertThat(plan.pages[0].lineRowHeightsPt[0]).isWithin(0.01f).of(130.55f)
        assertThat(plan.pages[0].showsTotal).isTrue()
    }

    @Test
    fun singleLineTallerThanFreshPage_isStillPlacedExactlyOnce() {
        // Progress guard (daybook precedent): one 2666-char token
        // at item cap 43 hard-chunks to 62 lines, height
        // 62x10.4+5.75 = 650.55 > first-page capacity 633.89. The
        // plan must still place it exactly once on a fresh page
        // instead of looping forever; totals follow on that page.
        val plan = PurchaseOrderLayoutPlan.compute(
            document(lines = listOf(printLine(itemName = "A".repeat(2666)))),
        )
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].lineIndexes).containsExactly(0).inOrder()
        assertThat(plan.pages[0].lineRowHeightsPt[0]).isWithin(0.01f).of(650.55f)
        assertThat(plan.pages[0].showsTotal).isTrue()
    }

    @Test
    fun longNotes_reservedWithTotals_finalLineMovesNotesWholeOnLastPage() {
        // Fix round 1 (Critical): notes wrap-counted whole.
        // Cap floor(523.28/4.8) = 109: one 500-char token -> 5
        // body lines (109x4 = 436, remainder 64); height =
        // 4 + (1 label + 5) x 10.4 + 4 = 70.4. Final-line reserve
        // = totals 26 + notes 70.4 = 96.4.
        // 34 short lines, short-meta top 148: page 1 takes 33
        // rows (33x16.15 = 532.95). The final line on page 1
        // would need 148+532.95+16.15+96.4 = 793.5 > 781.89, so
        // it moves to page 2 (80+16.15+96.4 = 192.55) with total
        // + notes whole. (Totals-only reserve 26 would have kept
        // it on page 1 at 723.1 and clipped ~70pt of notes past
        // the page in the fixed-anchor PDF — the defect fixed.)
        val plan = PurchaseOrderLayoutPlan.compute(
            document(lines = shortLines(34), notes = "N".repeat(500)),
        )
        assertThat(plan.notesHeightPt).isWithin(0.01f).of(70.4f)
        assertThat(plan.totalsHeightPt).isWithin(0.01f).of(26f)
        assertThat(plan.pages).hasSize(2)
        val first = plan.pages[0]
        assertThat(first.lineIndexes)
            .containsExactlyElementsIn((0..32).toList()).inOrder()
        assertThat(first.showsTotal).isFalse()
        val second = plan.pages[1]
        assertThat(second.isFirst).isFalse()
        assertThat(second.showsContinuationHeader).isTrue()
        assertThat(second.lineIndexes).containsExactly(33).inOrder()
        assertThat(second.showsTotal).isTrue()
        assertThat(plan.pages.flatMap { it.lineIndexes })
            .containsExactlyElementsIn((0..33).toList()).inOrder()
        // Last-row + totals + notes <= ROWS_BOTTOM, whole:
        // 80 + 16.15 + 26 + 70.4 = 192.55.
        val lastBottomPt = PurchaseOrderLayout.CONTINUATION_ROWS_TOP_PT +
            second.lineRowHeightsPt.sum() + plan.totalsHeightPt + plan.notesHeightPt
        assertThat(lastBottomPt).isWithin(0.01f).of(192.55f)
        assertThat(lastBottomPt).isLessThan(PurchaseOrderLayout.ROWS_BOTTOM_PT)
    }

    @Test
    fun emptyDocumentWithLongNotes_singlePageNotesHeightExposed() {
        // Empty-doc case of the same reserve contract: zero rows,
        // total + whole notes on the single first page
        // (148+26+70.4 = 244.4 <= 781.89 for this fixture).
        val plan = PurchaseOrderLayoutPlan.compute(
            document(lines = emptyList(), notes = "N".repeat(500)),
        )
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].lineIndexes).isEmpty()
        assertThat(plan.pages[0].showsTotal).isTrue()
        assertThat(plan.pages[0].showsContinuationHeader).isFalse()
        assertThat(plan.notesHeightPt).isWithin(0.01f).of(70.4f)
        assertThat(plan.totalsHeightPt).isWithin(0.01f).of(26f)
    }

    @Test
    fun croreTotal_singleLineFullWidthContractReserveHolds() {
        // Fix round 1 (Important): totals draw single-line at
        // full content width (cap floor(523.28/4.8) = 109), so
        // the 15-char ₹1-crore total never wraps and the fixed
        // 26pt reserve holds. Contrast: drawn in the 70pt Line
        // Total column (cap 14) it would bill 2 lines ≈ 36.4pt.
        // 37 short lines, short-meta top 148, reserve 26: final
        // line fits page 1 at 148+36x16.15+16.15+26 = 771.55
        // <= 781.89 (a 36.4pt reserve would need 781.95 > bottom
        // and move it — razor-edge contrast, comment only).
        val plan = PurchaseOrderLayoutPlan.compute(
            document(
                lines = shortLines(37),
                totalCostPaise = 1_000_000_000L,
                totalDisplay = "₹1,00,00,000.00",
            ),
        )
        assertThat(plan.totalsHeightPt).isWithin(0.01f).of(26f)
        assertThat(plan.notesHeightPt).isWithin(0.01f).of(0f)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsTotal).isTrue()
        assertThat(plan.pages[0].lineIndexes)
            .containsExactlyElementsIn((0..36).toList()).inOrder()
        val bottomPt = PurchaseOrderLayout.FIRST_ROWS_TOP_PT +
            plan.pages[0].lineRowHeightsPt.sum() + plan.totalsHeightPt
        assertThat(bottomPt).isWithin(0.01f).of(771.55f)
        assertThat(bottomPt).isLessThan(PurchaseOrderLayout.ROWS_BOTTOM_PT)
    }

    @Test
    fun rightStackWins_longExpectedBindsDynamicMeta() {
        // Fix round 1 (Minor 3): Expected branch binding pin.
        // Direct construction (builder-produced expectedDisplay
        // is date-formatted, ≤12 chars like "Dec 20, 2026", so
        // Expected-from-builder is always 1 line at cap 51 and
        // can never bind — this golden pins the branch directly;
        // the Supplier line, free-text from builder too, binds
        // through the same right-stack code path).
        // Left: name 1x13.0 + row 1x10.4 = 23.4.
        // Right: Status/Supplier/Created 1 line each = 31.2;
        // "Expected:" + 300-char token at cap 51 -> "Expected:"
        // line 1, token chunks ceil(300/51) = 6 -> 7 lines =
        // 72.8; right stack = 104.0, +13 offset = 117.0.
        // Meta = max(68, 4+117+4) = 125; firstHeader =
        // 24+125+20 = 169 (right stack wins over left 23.4).
        val plan = PurchaseOrderLayoutPlan.compute(
            document(expectedDisplay = "E".repeat(300)),
        )
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01).of(169.0)
        assertThat(plan.pages).hasSize(1)
        assertThat(plan.pages[0].showsTotal).isTrue()
    }
}
