package com.shoppi.feature.invoices

/**
 * One-shot shell-to-invoices open request (spec section 12): the
 * shape of the shoppi://invoices?invoice={invoiceId} deep link
 * (detail variant: [invoiceId] set) and of the pre-existing
 * shoppi://create-invoice deep link (new-editor variant:
 * [openNewEditor] set, landing directly on editor/resume=false -
 * draft resume stays reachable from the list draft banner). The
 * nav host consumes each request exactly once, navigating BEFORE
 * its consume callback clears the shell seed (InvoicesNavHost,
 * suppliers precedent). When both are set the editor wins
 * (catalog newItem precedence); the parser never sets both.
 *
 * [nonce] distinguishes repeated identical requests (the shell
 * bumps it per cross-navigation tap, e.g. re-tapping a purchase-
 * history row for the same invoice) from warm redelivery of the
 * same request object: consumption is idempotent per
 * (variant, invoiceId, nonce). Deep-link seeds carry the default
 * nonce 0 - launch-intent only, the same recorded warm-redelivery
 * limitation as catalog/suppliers.
 */
data class InvoiceOpenRequest(
    val invoiceId: String? = null,
    val openNewEditor: Boolean = false,
    val nonce: Long = 0L,
)
