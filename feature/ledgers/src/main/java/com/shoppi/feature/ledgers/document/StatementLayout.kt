package com.shoppi.feature.ledgers.document

/**
 * Shared A4 layout metrics for statement documents (M14 Task 7):
 * the single metric table consumed by the layout plan and both
 * renderers (Compose sheet now, PdfDocument in Task 8), so preview
 * and PDF can never invent independent geometry.
 *
 * Page/block values are the web A4 statement content contract
 * (`src/lib/statement-pagination.ts:5-15`, spec B5): A4
 * 595.28x841.89pt, 36pt margins, title bar 24, continuation header
 * 28, table header 18, row 16, opening strip 26, payments header
 * 20, footer 40.7 (stacked composition reserve, derived at
 * [FOOTER_HEIGHT_PT]; web band was 26). The web fixed 128pt
 * first header and 102pt totals
 * heights are deliberately absent (Dv10): both are computed by
 * [StatementLayoutPlan] from wrap-counted lines. Column edges are
 * the web PDF edges (`src/lib/statement-pdf.ts:91-104`): invoices
 * date x+6, invoice-no x+90, Total right x+310, Paid right x+405,
 * right edge x+519.28; payments receipt x+90, mode x+185, applied
 * x+255 — the widths below tile the 523.28pt content width from
 * those edges (6pt left inset, 4pt right inset; the web fit-width
 * reserves of 70pt before the right-aligned money columns become
 * the Total/Amount column widths). Font sizes mirror the M12 roles
 * (table 8, totals 10, footer 7) at the web statement sizes; the
 * line-height/char-width model is the shared M12 one (1.3 / 0.60).
 */
object StatementLayout {
    const val PAGE_WIDTH_PT: Float = 595.28f
    const val PAGE_HEIGHT_PT: Float = 841.89f
    const val MARGIN_PT: Float = 36f
    // Derived: 595.28 - 2x36 = 523.28.
    const val CONTENT_WIDTH_PT: Float = PAGE_WIDTH_PT - 2f * MARGIN_PT

    const val TITLE_HEIGHT_PT: Float = 24f
    // Minimum band under the title on continuation pages (web 28pt:
    // customer name + "As of"); [StatementLayoutPlan] grows it when a
    // long customer name wraps, never shrinks below the web band.
    const val CONTINUATION_HEADER_HEIGHT_PT: Float = 28f
    const val TABLE_HEADER_HEIGHT_PT: Float = 18f
    const val ROW_HEIGHT_PT: Float = 16f
    // Opening-strip minimum (web 26pt); the plan grows it by the
    // wrap-counted label/note lines.
    const val OPENING_HEIGHT_PT: Float = 26f
    // Charged once per page containing payments (web rule).
    const val PAYMENTS_HEADER_HEIGHT_PT: Float = 20f
    // Footer reserve = the stacked bottom-anchored composition
    // every page carries (sheet PageFooter / PDF drawFooter
    // parity), sized here for a present one-line contact:
    // rule 0.75 + contact row (2+2 padding + one 7pt line 9.1 =
    // 13.1) + footer-sentence/page-label row (2+2 + max(9.1,
    // 7.5pt page line 9.75) = 13.75) + tally row (2+2 + 9.1 =
    // 13.1) = 40.7. The plan adjusts per document (absent
    // contact drops its row; a wrapping contact adds 9.1pt per
    // extra line) -- see StatementLayoutPlan's footer reserve.
    // (Web's 26pt band predates the contact line; reserving only
    // 26 let a ~40.7pt footer encroach into packed page bottoms.)
    const val FOOTER_HEIGHT_PT: Float = 40.7f

    // Web inner geometry: 6pt left inset from each margin, right
    // edge at content-4 (statement-pdf.ts:91-104).
    const val INNER_PADDING_PT: Float = 6f
    const val RIGHT_INSET_PT: Float = 4f

    // Invoice table columns tiling 6 + 84 + 150 + 70 + 95 + 114.28 +
    // 4 = 523.28 (date x+6..90, invoice-no fit 150 to x+240, Total
    // column 70 to its right edge x+310, Paid 95 to x+405, Balance
    // Due to the right edge x+519.28).
    const val INVOICE_DATE_WIDTH_PT: Float = 84f
    const val INVOICE_NO_WIDTH_PT: Float = 150f
    const val INVOICE_TOTAL_WIDTH_PT: Float = 70f
    const val INVOICE_PAID_WIDTH_PT: Float = 95f
    const val INVOICE_BALANCE_WIDTH_PT: Float = 114.28f

    // Payments table columns tiling 6 + 84 + 95 + 70 + 194.28 + 70 +
    // 4 = 523.28 (date x+6..90, receipt x+90..185, mode x+185..255,
    // applied-to fit 194.28 to x+449.28, Amount 70 to the right edge).
    const val PAYMENT_DATE_WIDTH_PT: Float = 84f
    const val PAYMENT_RECEIPT_WIDTH_PT: Float = 95f
    const val PAYMENT_MODE_WIDTH_PT: Float = 70f
    const val APPLIED_TO_WIDTH_PT: Float = 194.28f
    const val PAYMENT_AMOUNT_WIDTH_PT: Float = 70f

    // First-header columns (web fit widths: company 300, customer
    // 380, continuation name 330). The As-of column takes the rest
    // of the row: 523.28 - 6 - 300 - 4 = 213.28.
    const val COMPANY_COLUMN_WIDTH_PT: Float = 300f
    const val AS_OF_COLUMN_WIDTH_PT: Float = 213.28f
    const val CUSTOMER_COLUMN_WIDTH_PT: Float = 380f
    const val CONTINUATION_NAME_WIDTH_PT: Float = 330f
    // Continuation As-of column: 523.28 - 6 - 330 - 4 = 183.28.
    const val CONTINUATION_AS_OF_WIDTH_PT: Float = 183.28f

    // Opening strip: label/note column beside a 110pt right-aligned
    // amount (web openingLabelWidth 200 at the left, note starting
    // x+220; the Android strip stacks label over note in one column
    // so neither truncates). 523.28 - 6 - 110 - 4 = 403.28.
    const val OPENING_AMOUNT_WIDTH_PT: Float = 110f
    const val OPENING_TEXT_WIDTH_PT: Float = 403.28f

    // Totals text column: content minus the 6pt inset per side.
    const val TOTALS_TEXT_WIDTH_PT: Float = CONTENT_WIDTH_PT - 2f * INNER_PADDING_PT

    const val TITLE_FONT_SIZE_PT: Float = 12f
    const val COMPANY_NAME_FONT_SIZE_PT: Float = 10f
    const val COMPANY_TEXT_FONT_SIZE_PT: Float = 8f
    const val AS_OF_FONT_SIZE_PT: Float = 8f
    const val CUSTOMER_NAME_FONT_SIZE_PT: Float = 9f
    const val CUSTOMER_TEXT_FONT_SIZE_PT: Float = 8f
    const val CONTINUATION_NAME_FONT_SIZE_PT: Float = 9f
    const val TABLE_HEADER_FONT_SIZE_PT: Float = 7.5f
    const val TABLE_FONT_SIZE_PT: Float = 8f
    const val OPENING_LABEL_FONT_SIZE_PT: Float = 8f
    const val OPENING_NOTE_FONT_SIZE_PT: Float = 7f
    const val PAYMENTS_HEADER_FONT_SIZE_PT: Float = 8f
    const val PAYMENTS_CAPTION_FONT_SIZE_PT: Float = 7f
    const val TOTALS_FONT_SIZE_PT: Float = 8f
    const val TOTALS_TOTAL_FONT_SIZE_PT: Float = 10f
    const val FOOTER_FONT_SIZE_PT: Float = 7f
    const val FOOTER_PAGE_FONT_SIZE_PT: Float = 7.5f

    // Same char-width/line model as M12 InvoiceLayout / M13 receipts.
    const val LINE_HEIGHT_FACTOR: Float = 1.3f
    const val BODY_CHAR_WIDTH_FACTOR: Float = 0.60f

    // Block-height constants (M12/M13 precedent): boxed blocks carry
    // this vertical padding per side; stacked header sections are
    // separated by one gap between present sections.
    const val BLOCK_VERTICAL_PADDING_PT: Float = 6f
    const val HEADER_SECTION_GAP_PT: Float = 6f
}
