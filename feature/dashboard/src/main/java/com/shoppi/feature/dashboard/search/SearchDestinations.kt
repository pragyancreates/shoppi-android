package com.shoppi.feature.dashboard.search

import com.shoppi.model.auth.Permission

/**
 * Search page rows (M18 spec 5.9): one entry per sidebar
 * destination in ShellDestinations.sidebarDestinations order
 * with identical labels and permissions, so the palette Pages
 * section is permission-shaped exactly like the sidebar. The
 * :app translator (Task 8) maps each kind back to its shell
 * destination. TallyImport and Settings ride MANAGE_SETTINGS
 * (the shipped shell gate; no dedicated tally permission).
 */
enum class SearchPageKind(
    val label: String,
    val permission: Permission?,
) {
    DASHBOARD("Dashboard", null),
    CREATE_INVOICE("Create Invoice", Permission.BILLING),
    CUSTOMERS("Customers", Permission.CUSTOMERS),
    RECEIPTS("Receipts", Permission.BILLING),
    DAYBOOK("Daybook", Permission.DAYBOOK),
    LEDGERS("Ledgers", Permission.LEDGERS),
    STOCK_CATALOG("Stock Catalog", Permission.CATALOG),
    ANALYTICS("Analytics", Permission.VIEW_ANALYTICS),
    AI_INSIGHTS("AI Insights", Permission.VIEW_ANALYTICS),
    SUPPLIERS("Suppliers", Permission.SUPPLIERS),
    PURCHASE_ORDERS("Purchase Orders", Permission.PURCHASE_ORDERS),
    TALLY_IMPORT("Tally XML Import", Permission.MANAGE_SETTINGS),
    SETTINGS("Settings", Permission.MANAGE_SETTINGS),
}

/**
 * Search action rows (web palette-actions.tsx port, Export
 * Items CSV dropped per spec Dv10): create-flow shortcuts,
 * each gated by its surface permission.
 */
enum class SearchActionKind(
    val label: String,
    val permission: Permission,
) {
    NEW_ITEM("New Item", Permission.CREATE_ITEM),
    NEW_INVOICE("New Tax Invoice", Permission.BILLING),
    NEW_PO("New Purchase Order", Permission.PURCHASE_ORDERS),
    NEW_SUPPLIER("New Supplier", Permission.SUPPLIERS),
}

/**
 * Navigation emitted by the search screen; consumed by the
 * :app translator (Task 8) into the shipped open-requests and
 * destinations. No navigation happens inside the feature.
 */
sealed interface SearchNavigation {

    data class OpenItem(val id: String) : SearchNavigation

    data class OpenCustomer(val id: String) : SearchNavigation

    data class OpenInvoice(val id: String) : SearchNavigation

    data class OpenSupplier(val id: String) : SearchNavigation

    data class OpenPurchaseOrder(val id: String) : SearchNavigation

    data class OpenPage(val kind: SearchPageKind) : SearchNavigation

    data class PerformAction(val kind: SearchActionKind) : SearchNavigation
}