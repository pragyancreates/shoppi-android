package com.shoppi.feature.invoices.document

/**
 * Shared A4 layout metrics for invoice documents (M12 Task 4):
 * the single metric table consumed by the document builder's wrap
 * estimates, the layout plan (Task 5) and both renderers (Tasks 6-7),
 * so preview and PDF can never invent independent geometry.
 *
 * Values pinned by the M12 plan Global Constraints: A4
 * 595.28x841.89pt, 36pt margins (content width 523.28pt), eight item
 * columns totalling 523.28pt (Amount absorbs the 0.28pt remainder,
 * Task 5 ruling), Geist font sizes,
 * line-height factor 1.3, row minimum height 28pt, and conservative
 * char-width
 * estimates (0.60 x fontSize body / 0.62 mono).
 */
object InvoiceLayout {
    const val PAGE_WIDTH_PT: Float = 595.28f
    const val PAGE_HEIGHT_PT: Float = 841.89f
    const val MARGIN_PT: Float = 36f
    const val CONTENT_WIDTH_PT: Float = 523.28f

    const val COLUMN_SL_WIDTH_PT: Float = 26f
    const val COLUMN_DESCRIPTION_WIDTH_PT: Float = 177f
    const val COLUMN_QUANTITY_WIDTH_PT: Float = 58f
    const val COLUMN_RATE_INCL_WIDTH_PT: Float = 60f
    const val COLUMN_RATE_TAXABLE_WIDTH_PT: Float = 60f
    const val COLUMN_PER_WIDTH_PT: Float = 30f
    const val COLUMN_DISCOUNT_WIDTH_PT: Float = 34f
    // 78.28f (not the plan's 78f): absorbs the 0.28pt remainder so the
    // eight columns tile the 523.28pt content width exactly (Task 5).
    const val COLUMN_AMOUNT_WIDTH_PT: Float = 78.28f

    const val TITLE_FONT_SIZE_PT: Float = 16f
    const val NAME_FONT_SIZE_PT: Float = 12f
    const val BODY_FONT_SIZE_PT: Float = 10f
    const val LABEL_FONT_SIZE_PT: Float = 9f
    const val DETAIL_FONT_SIZE_PT: Float = 9f
    const val TABLE_FONT_SIZE_PT: Float = 10f
    const val ANALYSIS_FONT_SIZE_PT: Float = 9f
    const val FOOTER_FONT_SIZE_PT: Float = 9f
    const val GRAND_FONT_SIZE_PT: Float = 12f

    const val ROW_MIN_HEIGHT_PT: Float = 28f
    const val LINE_HEIGHT_FACTOR: Float = 1.3f
    const val BODY_CHAR_WIDTH_FACTOR: Float = 0.60f
    const val MONO_CHAR_WIDTH_FACTOR: Float = 0.62f

    // Wrap estimates (floors), plan ruling R2:
    // description at TABLE 10pt body in the 177pt column: 177 / (10 x 0.60) = 29.5 -> 29.
    const val DESC_MAX_CHARS: Int = 29
    // Detail lines at DETAIL 9pt body in the 177pt column: 177 / (9 x 0.60) = 32.7 -> 32.
    const val DETAIL_MAX_CHARS: Int = 32
    // Serial lines at DETAIL 9pt mono in the 177pt column: 177 / (9 x 0.62) = 31.7 -> 31.
    const val SERIAL_MAX_CHARS: Int = 31

    // Block-height constants (pinned in Task 5, plan ruling R3): every
    // boxed block (title band, seller/meta, buyer, items header,
    // continuation band) carries BLOCK_VERTICAL_PADDING_PT of top and
    // bottom padding around line-count x (fontSize x 1.3) text stacks.
    const val BLOCK_VERTICAL_PADDING_PT: Float = 6f

    // TAX INVOICE band: TITLE 16pt line (20.8pt) + 2x6 padding = 32.8pt.
    const val TITLE_BAND_HEIGHT_PT: Float =
        TITLE_FONT_SIZE_PT * LINE_HEIGHT_FACTOR + 2f * BLOCK_VERTICAL_PADDING_PT
    // Continuation band: LABEL 9pt line (11.7pt) + 2x6 padding = 23.7pt.
    const val CONTINUATION_BAND_HEIGHT_PT: Float =
        LABEL_FONT_SIZE_PT * LINE_HEIGHT_FACTOR + 2f * BLOCK_VERTICAL_PADDING_PT
    // Items header row (Fix round 1, controller ruling): two TABLE
    // 10pt lines (2 x 13pt = 26pt) + 2x6 padding = 38pt. At the pinned
    // column widths the short labels (Sl.No, Rate (Incl. of Tax),
    // Disc.%) wrap to two lines (web uses explicit breaks for the
    // same labels), so the honest plan height is two lines, not one;
    // renderers draw the header at exactly this height, unclipped.
    const val ITEMS_HEADER_HEIGHT_PT: Float =
        2f * TABLE_FONT_SIZE_PT * LINE_HEIGHT_FACTOR + 2f * BLOCK_VERTICAL_PADDING_PT

    // Meta block beside the seller box: Invoice No. / Dated / Mode-Terms.
    const val META_LINE_COUNT: Int = 3

    // Gap between consecutive summary sections (spec section 7 items 5-9).
    const val SUMMARY_SECTION_GAP_PT: Float = 6f
    // Blank signing space between the "for {seller}" line and the
    // signature rule / Authorised Signatory line in the footer column.
    const val SIGNATURE_SPACE_PT: Float = 36f
    // Width of the signature rule above "Authorised Signatory" in the
    // footer column (web min-w-[120px]); lifted here (Fix round 1) so
    // the preview and PDF share one rule width.
    const val SIGNATURE_RULE_WIDTH_PT: Float = 120f

    // Summary wrap estimates (floors), same char-width model as above:
    // half-content column at BODY 10pt: 261.64 / (10 x 0.60) = 43.6 -> 43.
    const val HALF_CONTENT_BODY_MAX_CHARS: Int = 43
    // Full content width at BODY 10pt: 523.28 / (10 x 0.60) = 87.2 -> 87.
    const val FULL_CONTENT_BODY_MAX_CHARS: Int = 87
}