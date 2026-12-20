package com.shoppi.model.dashboard

/**
 * Global search result rows (M18 Task 7, spec 5.9): one shape per
 * searchable section, each section capped at 8 by the repository
 * queries. Display strings only - navigation ids ride along for
 * the shell translator (Task 8).
 */
data class SearchItemResult(
    val id: String,
    val name: String,
    val sku: String,
)

data class SearchCustomerResult(
    val id: String,
    val name: String,
    val phone: String?,
)

data class SearchInvoiceResult(
    val id: String,
    val number: String,
    val partyName: String,
)

data class SearchSupplierResult(
    val id: String,
    val name: String,
    val phone: String?,
)

data class SearchPoResult(
    val id: String,
    val poNumber: String,
    val supplierName: String,
)

/** Per-section capped results of one global-search query. */
data class GlobalSearchResults(
    val items: List<SearchItemResult>,
    val customers: List<SearchCustomerResult>,
    val invoices: List<SearchInvoiceResult>,
    val suppliers: List<SearchSupplierResult>,
    val purchaseOrders: List<SearchPoResult>,
)