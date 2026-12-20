package com.shoppi.feature.receipts.document

/**
 * Shared A5 layout metrics for receipt documents (M13 Task 8): the
 * single metric table consumed by the layout plan and both renderers
 * (Task 9), so preview and PDF can never invent independent geometry.
 *
 * Page/block values are the web A5 receipt metrics
 * (`src/lib/receipt-pdf.ts`, spec section 9): A5 419.53x595.28pt,
 * 30pt margins, title bar 22, continuation header 30, table header 16,
 * allocation row 16, signature block 92 reserved on the final page,
 * footer 22. The web fixed 190pt first header is deliberately absent
 * (Dv15): the first header height is computed by [ReceiptLayoutPlan]
 * from wrap-counted lines. Font sizes mirror the web A5 first header
 * (company name 10, address/contact 7.5, meta 8, received label 7.5,
 * customer name 10, phone/mode/note 8, amount 12, words 7.5 shrinking
 * to 5.5); line-height and char-width factors follow M12
 * [com.shoppi.feature.invoices.document.InvoiceLayout].
 */
object ReceiptLayout {
    const val PAGE_WIDTH_PT: Float = 419.53f
    const val PAGE_HEIGHT_PT: Float = 595.28f
    const val MARGIN_PT: Float = 30f
    // Derived: 419.53 - 2x30 = 359.53.
    const val CONTENT_WIDTH_PT: Float = PAGE_WIDTH_PT - 2f * MARGIN_PT

    const val TITLE_HEIGHT_PT: Float = 22f
    // Fixed band under the title on continuation pages (30pt), then the
    // table header repeats below it (web CONTINUATION_HEADER_HEIGHT).
    const val CONTINUATION_HEADER_HEIGHT_PT: Float = 30f
    const val TABLE_HEADER_HEIGHT_PT: Float = 16f
    const val ALLOCATION_ROW_HEIGHT_PT: Float = 16f
    // Signature block (applied-total footer + For/Authorised lines)
    // reserved whole on the final page, never split (web SIGNATURE_HEIGHT).
    const val SIGNATURE_HEIGHT_PT: Float = 92f
    const val FOOTER_HEIGHT_PT: Float = 22f

    // Web first-header geometry: 6pt inner offset from each margin.
    const val INNER_PADDING_PT: Float = 6f
    // Derived: 359.53 - 2x6 = 347.53 (received/customer/amount/meta width).
    const val INNER_WIDTH_PT: Float = CONTENT_WIDTH_PT - 2f * INNER_PADDING_PT
    // Web letterhead columns: company fit width 215, receipt meta 130.
    const val COMPANY_COLUMN_WIDTH_PT: Float = 215f
    const val META_COLUMN_WIDTH_PT: Float = 130f

    const val COMPANY_NAME_FONT_SIZE_PT: Float = 10f
    const val COMPANY_ADDRESS_FONT_SIZE_PT: Float = 7.5f
    const val CONTACT_FONT_SIZE_PT: Float = 7.5f
    const val META_FONT_SIZE_PT: Float = 8f
    const val RECEIVED_LABEL_FONT_SIZE_PT: Float = 7.5f
    const val CUSTOMER_NAME_FONT_SIZE_PT: Float = 10f
    const val CUSTOMER_PHONE_FONT_SIZE_PT: Float = 8f
    const val AMOUNT_FONT_SIZE_PT: Float = 12f
    const val MODE_NOTE_FONT_SIZE_PT: Float = 8f
    const val TABLE_FONT_SIZE_PT: Float = 8f
    const val TABLE_HEADER_FONT_SIZE_PT: Float = 7.5f
    const val SIGNATURE_FONT_SIZE_PT: Float = 8.5f
    const val FOOTER_FONT_SIZE_PT: Float = 7f

    // Renderer-only metrics (Task 9, web receipt-pdf.ts A5 geometry):
    // title text 11pt, continuation header 9pt, page label 7.5pt,
    // signature total amount 9pt, "Authorised Signatory" 7.5pt.
    const val TITLE_FONT_SIZE_PT: Float = 11f
    const val CONTINUATION_FONT_SIZE_PT: Float = 9f
    const val FOOTER_PAGE_FONT_SIZE_PT: Float = 7.5f
    const val SIGNATURE_TOTAL_AMOUNT_FONT_SIZE_PT: Float = 9f
    const val SIGNATURE_LABEL_FONT_SIZE_PT: Float = 7.5f
    // Allocation label fit width (web: contentWidth - 120).
    const val ALLOCATION_LABEL_WIDTH_PT: Float = CONTENT_WIDTH_PT - 120f
    // Signature rule width right-aligned above the label (web: 110).
    const val SIGNATURE_RULE_WIDTH_PT: Float = 110f

    // Amount-words shrink steps (web renderAmountWords): 7.5 down to
    // 5.5pt in 0.5pt steps; below that the words wrap, never truncate.
    const val AMOUNT_WORDS_MAX_FONT_SIZE_PT: Float = 7.5f
    const val AMOUNT_WORDS_MIN_FONT_SIZE_PT: Float = 5.5f
    const val AMOUNT_WORDS_STEP_PT: Float = 0.5f

    // Same char-width/line model as M12 InvoiceLayout.
    const val LINE_HEIGHT_FACTOR: Float = 1.3f
    const val BODY_CHAR_WIDTH_FACTOR: Float = 0.60f

    // Block-height constants (M12 precedent): boxed blocks carry this
    // vertical padding per side; stacked header sections are separated
    // by one gap between present sections.
    const val BLOCK_VERTICAL_PADDING_PT: Float = 6f
    const val HEADER_SECTION_GAP_PT: Float = 6f
}
