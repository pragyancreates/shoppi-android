package com.shoppi.feature.invoices.editor

import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.CustomerDirectoryRow
import com.shoppi.model.gst.GstRate
import com.shoppi.model.gst.TaxLineResult
import com.shoppi.model.gst.TaxSummaryRow
import com.shoppi.model.search.SearchableItem

/** Payment-term choices (web CreateInvoiceDialog; repository validates the same set). */
val INVOICE_PAYMENT_TERMS: List<String> = listOf("Cash", "Cash / UPI", "Bank / UPI")

const val DEFAULT_INVOICE_PAYMENT_TERMS = "Cash / UPI"

/**
 * Catalog item projection for editor fills (M11 Task 7). Money is
 * paise; [gstRatePercent] is the item's RAW percent (a catalog
 * 1500bp item arrives as 15 and stays non-slab until the user
 * fixes it, spec section 8). Implements [SearchableItem] so the
 * core name/model/code matchers run over it directly; the catalog
 * candidate set already excludes archived rows, and [isArchived]
 * keeps the autolink exclusion explicit for test doubles.
 */
data class CatalogItemSummary(
    override val id: String,
    override val name: String,
    override val modelNo: String? = null,
    override val sku: String? = null,
    override val barcode: String? = null,
    val sellingPricePaise: Long = 0,
    val costPricePaise: Long = 0,
    val hsnSac: String? = null,
    val gstRatePercent: Int = 18,
    val unit: String = "Nos",
    val isStockTracked: Boolean = true,
    override val isArchived: Boolean = false,
) : SearchableItem

/**
 * One editable draft line (brief shape). Text fields stay textual
 * (quantity/rate/discount) so invalid input can exist in state and
 * surface as a line error instead of being coerced away;
 * [gstRateIsSlab] is derived from the raw percent.
 */
data class InvoiceDraftLine(
    val key: String,
    val itemId: String?,
    val description: String,
    val modelNo: String,
    val hsnSac: String,
    val quantityText: String,
    val unit: String,
    val rateText: String,
    val gstRatePercent: Int,
    val discountPercentText: String,
    val serials: List<String>,
    val isStockTracked: Boolean,
    val isService: Boolean,
    val serviceNote: String,
) {
    val gstRateIsSlab: Boolean get() = gstRatePercent in GstRate.ALLOWED

    companion object {
        /** Web blankDraftLine defaults (CreateInvoiceDialog.tsx). */
        fun blank(key: String): InvoiceDraftLine = InvoiceDraftLine(
            key = key,
            itemId = null,
            description = "",
            modelNo = "",
            hsnSac = "",
            quantityText = "1",
            unit = "Nos",
            rateText = "",
            gstRatePercent = 18,
            discountPercentText = "",
            serials = emptyList(),
            isStockTracked = false,
            isService = false,
            serviceNote = "",
        )
    }
}

/** Save lifecycle (brief shape; field keys documented on the ViewModel). */
sealed interface InvoiceSaveOutcome {
    data object Idle : InvoiceSaveOutcome
    data object Saving : InvoiceSaveOutcome
    data class Saved(val invoiceId: String, val message: String) : InvoiceSaveOutcome
    data class Conflict(val message: String) : InvoiceSaveOutcome
    data class Failed(val message: String, val fieldErrors: Map<String, String>) : InvoiceSaveOutcome
}

/**
 * Live totals preview from the core tax engine (spec section 8:
 * preview == repository recomputation). When [computable] is false
 * at least one line cannot be priced (bad qty/rate/discount or a
 * non-slab GST rate) and the money fields stay zero; the field
 * errors carry the reasons.
 */
data class InvoiceTotalsPreview(
    val exceedsLimit: Boolean = false,
    val computable: Boolean = false,
    val taxablePaise: Long = 0,
    val cgstPaise: Long = 0,
    val sgstPaise: Long = 0,
    val igstPaise: Long = 0,
    val grandTotalPaise: Long = 0,
    val roundOffPaise: Long = 0,
    val interState: Boolean = false,
    val rateSummary: List<TaxSummaryRow> = emptyList(),
    val lineResults: List<TaxLineResult> = emptyList(),
    val amountInWords: String = "",
    val amountPaidPaise: Long = 0,
    val balanceDuePaise: Long = 0,
    val paymentStatus: PaymentStatus = PaymentStatus.UNPAID,
)

/**
 * Full editor state (M11 Task 7). Money/quantity entry is textual;
 * [totals], [gstinWarning] and [fieldErrors] are recomputed by the
 * ViewModel on every mutation ([fieldErrors] is live validation —
 * the UI gates its display on [validationTouched], set on the
 * first save attempt, web validateInvoiceDraft parity).
 * [similarCustomer] is the best-ranked combobox match when it is
 * only a fuzzy SIMILAR hit (the amber banner); [codeMessage]
 * carries the last code-entry miss.
 */
data class InvoiceEditorUiState(
    val invoiceNoText: String = "",
    val invoiceDateText: String = "",
    val paymentTerms: String = DEFAULT_INVOICE_PAYMENT_TERMS,
    val buyerName: String = "",
    val selectedPartyId: String? = null,
    val selectedCustomerName: String? = null,
    val buyerPhone: String = "",
    val buyerAddress: String = "",
    val buyerGstin: String = "",
    val buyerStateName: String = "",
    val buyerStateCode: String = "",
    val placeOfSupplyName: String = "",
    val placeOfSupplyCode: String = "",
    val placeOfSupplyTouched: Boolean = false,
    val customerSuggestions: List<CustomerDirectoryRow> = emptyList(),
    /** Transient catalog-panel search (Task 8 fix round 1): query + cache suggestions. */
    val catalogSearchQuery: String = "",
    val catalogSearchSuggestions: List<CatalogItemSummary> = emptyList(),
    val similarCustomer: CustomerDebtSummary? = null,
    val customerStateWarning: String? = null,
    val lines: List<InvoiceDraftLine> = listOf(InvoiceDraftLine.blank("line-1")),
    val ambiguityCandidates: Map<String, List<CatalogItemSummary>> = emptyMap(),
    val dropdownSuggestions: Map<String, List<CatalogItemSummary>> = emptyMap(),
    val payLater: Boolean = false,
    val amountPaidNowText: String = "",
    val outcome: InvoiceSaveOutcome = InvoiceSaveOutcome.Idle,
    val validationTouched: Boolean = false,
    val fieldErrors: Map<String, String> = emptyMap(),
    val gstinWarning: String? = null,
    val codeMessage: String? = null,
    val totals: InvoiceTotalsPreview = InvoiceTotalsPreview(),
    /**
     * Transient (never serialized): true once the catalog cache
     * has loaded. Code entry/autolink run synchronously over that
     * cache, so the UI gates the code field on this flag instead
     * of false-missing against an empty cache (Task 8).
     */
    val catalogLoaded: Boolean = false,
    val idempotencyKey: String = "",
    val draftId: String? = null,
)
