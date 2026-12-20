package com.shoppi.feature.daybook.document

/**
 * A4 layout metrics for the Daybook document (M15 Task 9): the single
 * metric table consumed by [DaybookLayoutPlan] now and by both
 * renderers in Task 10, so preview and PDF can never invent independent
 * geometry (M12-M14 settled stack).
 *
 * Web source of truth, read read-only at
 * `Shoppi v-1.01/src/lib/daybook-pdf.ts`: A4 595.28x841.89, margin 36,
 * content width = page - 2xmargin (:27-30); title 24, meta 68, table
 * header 20, fixed row 16, totals 78 (:32-36); first rows top =
 * margin+title+meta+table header, continuation rows top =
 * margin+title+2x table header (a 20pt period band plus the table
 * header), rows bottom = (page height - margin) - 24 (:39-42); column
 * x (:44-50): date +6, type +55, voucher +105, party +179,
 * particulars +275, debit right +456, credit right at content-4.
 *
 * Deliberate Android deviations from the web writer (spec Dv9 / brief,
 * M12 Dv4 unified-content ruling): web rows are fixed 16pt single
 * lines with ellipsis `fit()` truncation and a narrower 0.52 char-width
 * factor; Android wrap-counts every cell at the shared M12-M14 0.60
 * factor instead, so nothing is ever truncated or clipped. Column
 * widths therefore keep the web `fit()` geometry — next column start
 * minus the 2pt gap the web reserves (:180-184) — with particulars
 * ending 2pt before the fixed 70pt debit money column (the M14
 * fixed-money-column precedent replacing web's dynamic narration
 * reserve, :78-83). The money cap is then floor(70/(8x0.60)) = 14
 * chars for both money columns. Row heights are wrap-counted:
 * `max(ROW_MIN_HEIGHT_PT, maxCellLines x LINE_HEIGHT_PT +
 * ROW_ELEMENTS x ROW_ALLOWANCE_PT)`, where the 1.15pt allowance is the
 * M13/M14 per-element rounding reserve (7 printed cells per row).
 */
object DaybookLayout {
    const val PAGE_WIDTH_PT: Float = 595.28f
    const val PAGE_HEIGHT_PT: Float = 841.89f
    const val MARGIN_PT: Float = 36f
    // Derived: 595.28 - 2x36 = 523.28 (web CONTENT_WIDTH, :30).
    const val CONTENT_WIDTH_PT: Float = PAGE_WIDTH_PT - 2f * MARGIN_PT

    const val TITLE_HEIGHT_PT: Float = 24f
    // Minimum meta baseline only (68pt): DaybookLayoutPlan computes
    // the dynamic meta height from the drawn letterhead strings
    // (floored here) and carries it in DaybookPlan.firstHeaderHeightPt
    // = TITLE + meta + TABLE_HEADER; see DaybookLayoutPlan.metaHeightPt.
    const val META_HEIGHT_PT: Float = 68f
    const val TABLE_HEADER_HEIGHT_PT: Float = 20f
    const val CONTINUATION_PERIOD_HEIGHT_PT: Float = 20f
    const val FOOTER_HEIGHT_PT: Float = 26f
    const val TOTALS_HEIGHT_PT: Float = 78f
    const val ROW_MIN_HEIGHT_PT: Float = 16f
    const val LINE_HEIGHT_PT: Float = 10.4f
    const val ROW_ALLOWANCE_PT: Float = 1.15f
    const val ROW_ELEMENTS: Int = 7

    // Column text-start x (web :44-50), as absolute page coordinates.
    const val DATE_X_PT: Float = MARGIN_PT + 6f
    const val TYPE_X_PT: Float = MARGIN_PT + 55f
    const val VOUCHER_X_PT: Float = MARGIN_PT + 105f
    const val PARTY_X_PT: Float = MARGIN_PT + 179f
    const val PARTICULARS_X_PT: Float = MARGIN_PT + 275f
    const val DEBIT_RIGHT_X_PT: Float = MARGIN_PT + 456f
    const val CREDIT_RIGHT_X_PT: Float = MARGIN_PT + CONTENT_WIDTH_PT - 4f

    /** Fixed money-column width for both right-aligned money cells. */
    const val MONEY_COLUMN_WIDTH_PT: Float = 70f

    /**
     * 2pt gap the web `fit()` reserves before the next column start
     * (:180-184, e.g. date fit width TYPE_X-DATE_X-2).
     */
    const val COLUMN_GAP_PT: Float = 2f

    // Text column widths derived from the x constants above (web fit
    // widths :180-184): date 47, type 48, voucher 72, party 94,
    // particulars (492-70)-311-2 = 109. Wrap char caps at body 7.5pt
    // are floor(width/4.5): type 10 / voucher 16 / party 20 /
    // particulars 24 (see DaybookLayoutPlan). DATE_WIDTH_PT is retained
    // for renderer column geometry only: per controller ruling T9-a
    // the date cell budgets exactly 1 line and is drawn single-line,
    // never wrap-counted at its arithmetic cap 10.
    const val DATE_WIDTH_PT: Float = TYPE_X_PT - DATE_X_PT - COLUMN_GAP_PT
    const val TYPE_WIDTH_PT: Float = VOUCHER_X_PT - TYPE_X_PT - COLUMN_GAP_PT
    const val VOUCHER_WIDTH_PT: Float = PARTY_X_PT - VOUCHER_X_PT - COLUMN_GAP_PT
    const val PARTY_WIDTH_PT: Float = PARTICULARS_X_PT - PARTY_X_PT - COLUMN_GAP_PT
    const val PARTICULARS_WIDTH_PT: Float =
        (DEBIT_RIGHT_X_PT - MONEY_COLUMN_WIDTH_PT) - PARTICULARS_X_PT - COLUMN_GAP_PT

    const val TITLE_FONT_SIZE_PT: Float = 12f
    // Web first-header company name is drawn at 10pt (:154).
    const val COMPANY_NAME_FONT_SIZE_PT: Float = 10f
    const val META_FONT_SIZE_PT: Float = 8f
    const val HEADER_FONT_SIZE_PT: Float = 7.5f
    const val BODY_FONT_SIZE_PT: Float = 7.5f
    const val MONEY_FONT_SIZE_PT: Float = 8f

    /** Shared M12-M14 body char-width factor for wrap caps. */
    const val BODY_CHAR_WIDTH_FACTOR: Float = 0.60f

    // Derived rows area (web :39-42): 148 / 100 / 781.89. The 24pt below
    // ROWS_BOTTOM is the web reserve (OUTER_BOTTOM-24); the footer is
    // drawn beneath it. FIRST_ROWS_TOP_PT is the baseline first rows
    // top at the 68pt minimum meta; the plan's dynamic first rows top
    // is MARGIN + DaybookPlan.firstHeaderHeightPt (equal to this
    // constant only when the computed meta stays at the baseline).
    const val FIRST_ROWS_TOP_PT: Float =
        MARGIN_PT + TITLE_HEIGHT_PT + META_HEIGHT_PT + TABLE_HEADER_HEIGHT_PT
    const val CONTINUATION_ROWS_TOP_PT: Float =
        MARGIN_PT + TITLE_HEIGHT_PT + CONTINUATION_PERIOD_HEIGHT_PT + TABLE_HEADER_HEIGHT_PT
    const val ROWS_BOTTOM_PT: Float = PAGE_HEIGHT_PT - MARGIN_PT - 24f
}
