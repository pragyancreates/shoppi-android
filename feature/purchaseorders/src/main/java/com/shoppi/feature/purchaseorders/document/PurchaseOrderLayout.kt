package com.shoppi.feature.purchaseorders.document

/**
 * A4 layout metrics for the PO document (M16 Task 11): the single
 * metric table consumed by [PurchaseOrderLayoutPlan] now and by both
 * renderers in Task 12, so preview and PDF can never invent
 * independent geometry (M12-M15 settled stack).
 *
 * Values cloned from `DaybookLayout` (M15): A4 595.28x841.89, margin
 * 36, content width = page - 2xmargin = 523.28; title 24, meta
 * floor 68, table header 20, footer 26; row minimum 16, line height
 * 10.4 (= 8pt x 1.3), per-element allowance 1.15; rows bottom =
 * (page height - margin) - 24 (the web reserve below the footer
 * rule); font sizes title 12 / company name 10 / meta 8 / header
 * and body 7.5 / money 8; shared 0.60 body char-width factor for
 * wrap caps. Android wrap-counts every cell (never truncates),
 * where web draws single lines.
 *
 * PO column widths (Item | SKU/Model | Qty Ordered | Unit Cost |
 * Line Total, web `POPrintView.tsx:110-114`) tile the usable width
 * exactly: 195.28 + 120 + 68 + 70 + 70 = 523.28 (Item absorbs the
 * 0.28 remainder, `InvoiceLayout` Amount precedent). Wrap caps at
 * 0.60: item floor(195.28/4.5) = 43 and sku floor(120/4.5) = 26 at
 * body 7.5pt; qty floor(68/4.8) = 14 and both money columns
 * floor(70/4.8) = 14 at money 8pt ([PurchaseOrderLayoutPlan]
 * derives them from these constants).
 *
 * Deviations from the daybook table, per the Task 11 brief:
 * continuation rows top is `MARGIN + TITLE + TABLE_HEADER` = 80
 * (no continuation period band — pages 2+ repeat only the table
 * header), and the totals block is the single-line PO total row
 * (web tfoot :132-141): 2pt rule + one 10.4pt money line + named
 * pads = [TOTALS_HEIGHT_PT] 26, held whole on the final page. Row
 * heights bill [ROW_ELEMENTS] = 5 printed cells (vs daybook's 7).
 *
 * Totals drawing contract (fix round 1, daybook-mirror): the
 * total is drawn **single-line at full content width** — "Total"
 * left, amount right-aligned at the content right edge, both on
 * one money line — never inside the 70pt Line Total column (whose
 * cap-14 wrap would push a ≥15-char amount like
 * `₹1,00,00,000.00` to a second line past the reserve). At full
 * width the money cap is floor(523.28/4.8) = 109 chars, so every
 * builder-produced total fits one line and the fixed
 * [TOTALS_HEIGHT_PT] reserve holds by construction. Task 12 draws
 * within [TOTALS_RULE_HEIGHT_PT] + [TOTALS_TOP_PAD_PT] +
 * [TOTALS_BOTTOM_PAD_PT] exactly.
 *
 * Notes block contract (fix round 1): the optional Notes block
 * (web :144-149) is drawn whole on the final page directly under
 * the totals, at [NOTES_FONT_SIZE_PT] over [NOTES_WIDTH_PT] = full
 * content width (wrap cap floor(523.28/4.8) = 109 chars/line),
 * label line `Notes` plus body lines, with [NOTES_BLOCK_PAD_PT]
 * above and below. The plan wrap-counts it (`notesHeightPt` on
 * the plan) and reserves totals + notes together for the final
 * line, so last-row + totals + notes never pass
 * [ROWS_BOTTOM_PT] in either renderer. Whole-on-last-page is the
 * chosen model (notes never split across pages; bound: a single
 * notes block taller than a fresh final page's capacity is still
 * placed whole once — progress-guard class, disclosed).
 *
 * Header-field placement contract (fix round 1): the title band
 * ([TITLE_HEIGHT_PT] 24) carries exactly one 12pt line (15.6pt ≤
 * 24, verified against [TITLE_FONT_SIZE_PT] ×
 * [LINE_HEIGHT_FACTOR]): `Purchase Order` left, [PurchaseOrderDocument.poNumber]
 * right, single-line, never wrap-counted (builder poNumbers are
 * `PO/<digits>` by numbering, so the line always fits). Status
 * and Supplier are meta-block strings — the plan counts
 * `Status: …` and `Supplier: …` in the right stack (see
 * `PurchaseOrderLayoutPlan.metaHeightPt`), so a long supplier
 * name can expand the dynamic meta height like any other drawn
 * string. No other header text exists outside a counted band.
 *
 * Meta-block widths are pinned here (not private to the plan) so
 * Task 12's sheet/PDF draw at exactly the widths the plan
 * wrap-counts: left column 260pt, right column 245.64pt starting
 * one name-line (13pt) below the stack top, 4pt pad above and
 * below the stacks (daybook meta geometry).
 */
object PurchaseOrderLayout {
    const val PAGE_WIDTH_PT: Float = 595.28f
    const val PAGE_HEIGHT_PT: Float = 841.89f
    const val MARGIN_PT: Float = 36f
    // Derived: 595.28 - 2x36 = 523.28 (usable content width).
    const val CONTENT_WIDTH_PT: Float = PAGE_WIDTH_PT - 2f * MARGIN_PT

    const val TITLE_HEIGHT_PT: Float = 24f
    // Minimum meta height only (68pt): PurchaseOrderLayoutPlan
    // computes the dynamic meta height from the drawn letterhead
    // strings (floored here) and carries it in
    // PurchaseOrderPlan.firstHeaderHeightPt
    // = TITLE + meta + TABLE_HEADER; see the plan's metaHeightPt.
    const val META_HEIGHT_PT: Float = 68f
    const val TABLE_HEADER_HEIGHT_PT: Float = 20f
    const val FOOTER_HEIGHT_PT: Float = 26f
    // Single-line totals row at full content width (see KDoc
    // contract): rule + one money line + named pads, whole and
    // indivisible on the final page only. Derived so the reserve
    // can never drift from its drawn parts:
    // 2 + 10.4 + 6.8 + 6.8 = 26.
    const val TOTALS_RULE_HEIGHT_PT: Float = 2f
    const val TOTALS_TOP_PAD_PT: Float = 6.8f
    const val TOTALS_BOTTOM_PAD_PT: Float = 6.8f
    // TOTALS_HEIGHT_PT derived below, after LINE_HEIGHT_PT.

    // Notes block (see KDoc contract): drawn whole on the final
    // page under the totals; label + body wrap-counted at 8pt
    // over the full content width (cap 109 chars/line).
    const val NOTES_FONT_SIZE_PT: Float = 8f
    const val NOTES_WIDTH_PT: Float = CONTENT_WIDTH_PT
    const val NOTES_BLOCK_PAD_PT: Float = 4f
    const val ROW_MIN_HEIGHT_PT: Float = 16f
    const val LINE_HEIGHT_PT: Float = 10.4f
    const val TOTALS_HEIGHT_PT: Float =
        TOTALS_RULE_HEIGHT_PT + LINE_HEIGHT_PT + TOTALS_TOP_PAD_PT + TOTALS_BOTTOM_PAD_PT
    const val LINE_HEIGHT_FACTOR: Float = 1.3f
    const val ROW_ALLOWANCE_PT: Float = 1.15f
    // Five printed cells per PO row (item/sku/qty/unit/total).
    const val ROW_ELEMENTS: Int = 5

    // Column widths tiling CONTENT_WIDTH_PT exactly (see KDoc).
    const val ITEM_WIDTH_PT: Float = 195.28f
    const val SKU_MODEL_WIDTH_PT: Float = 120f
    const val QTY_WIDTH_PT: Float = 68f
    const val UNIT_COST_WIDTH_PT: Float = 70f
    const val LINE_TOTAL_WIDTH_PT: Float = 70f

    // Column text-start x (absolute page coordinates): each column
    // starts where the previous ends; Qty/Unit Cost/Line Total are
    // right-aligned to their column end (Line Total ends at the
    // content right edge).
    const val ITEM_X_PT: Float = MARGIN_PT
    const val SKU_MODEL_X_PT: Float = ITEM_X_PT + ITEM_WIDTH_PT
    const val QTY_X_PT: Float = SKU_MODEL_X_PT + SKU_MODEL_WIDTH_PT
    const val UNIT_COST_X_PT: Float = QTY_X_PT + QTY_WIDTH_PT
    const val LINE_TOTAL_X_PT: Float = UNIT_COST_X_PT + UNIT_COST_WIDTH_PT
    const val CONTENT_RIGHT_X_PT: Float = MARGIN_PT + CONTENT_WIDTH_PT

    const val TITLE_FONT_SIZE_PT: Float = 12f
    // Web first-header company name is drawn at 10pt (daybook :154).
    const val COMPANY_NAME_FONT_SIZE_PT: Float = 10f
    const val META_FONT_SIZE_PT: Float = 8f
    const val HEADER_FONT_SIZE_PT: Float = 7.5f
    const val BODY_FONT_SIZE_PT: Float = 7.5f
    const val MONEY_FONT_SIZE_PT: Float = 8f

    /** Shared M12-M15 body char-width factor for wrap caps. */
    const val BODY_CHAR_WIDTH_FACTOR: Float = 0.60f

    // Meta-block geometry, shared with both Task 12 renderers so
    // the plan wrap-counts at the exact drawn widths (daybook
    // meta geometry: left fit width 260, right column 245.64
    // starting one name-line below the stack top, 4pt pads).
    const val META_LEFT_WIDTH_PT: Float = 260f
    const val META_RIGHT_WIDTH_PT: Float = 245.64f
    const val META_RIGHT_OFFSET_BELOW_NAME_PT: Float = 13f
    const val META_STACK_PAD_PT: Float = 4f

    // Derived rows area: baseline first rows top 36+24+68+20 = 148
    // (the plan's dynamic first rows top is MARGIN +
    // firstHeaderHeightPt, equal to this constant only when the
    // computed meta stays at the 68pt floor); continuation rows
    // top 36+24+20 = 80; rows bottom 841.89-36-24 = 781.89, the web
    // reserve below which the footer rule is drawn on every page.
    const val FIRST_ROWS_TOP_PT: Float =
        MARGIN_PT + TITLE_HEIGHT_PT + META_HEIGHT_PT + TABLE_HEADER_HEIGHT_PT
    const val CONTINUATION_ROWS_TOP_PT: Float =
        MARGIN_PT + TITLE_HEIGHT_PT + TABLE_HEADER_HEIGHT_PT
    const val ROWS_BOTTOM_PT: Float = PAGE_HEIGHT_PT - MARGIN_PT - 24f
    const val FOOTER_RULE_Y_PT: Float = ROWS_BOTTOM_PT
}
