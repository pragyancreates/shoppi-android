
package com.shoppi.app.shell

import com.shoppi.data.user.RolePermissions
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.feature.dashboard.search.SearchActionKind
import com.shoppi.feature.dashboard.search.SearchNavigation
import com.shoppi.feature.dashboard.search.SearchPageKind
import com.shoppi.model.catalog.StockStatusFilter
import kotlinx.serialization.Serializable

enum class ShellNavGroup(val label: String) {
    OVERVIEW("Overview"),
    BILLING_AND_ACCOUNTS("Billing & Accounts"),
    INVENTORY("Inventory"),
    PROCUREMENT_AND_SUPPLIERS("Procurement & Suppliers"),
    MIGRATION_AND_ADMIN("Migration & Admin"),
}

data class VisibleDestinationGroup(
    val group: ShellNavGroup,
    val destinations: List<ShellDestination>,
)

/**
 * Type-safe shell routes. Labels and groups mirror web
 * src/components/layout/sidebar-data.ts navGroups/standaloneLinks;
 * bottom-bar labels mirror src/components/layout/BottomNav.tsx.
 * Display name / role labels come from UserAccountMenu.tsx.
 */
@Serializable
sealed interface ShellDestination {
    val label: String
    val group: ShellNavGroup?
    val requiredPermission: Permission?
    val placeholderText: String
    val bottomBarLabel: String
        get() = label

    @Serializable
    data object Dashboard : ShellDestination {
        override val label = "Dashboard"
        override val group = ShellNavGroup.OVERVIEW
        override val requiredPermission: Permission? = null
        // Placeholder copy retired in M18 Task 8: this text only
        // renders when the shell is composed without a dashboard
        // host (previews/tests); production renders the real
        // dashboard (metrics, needs attention, activity, quick add).
        override val placeholderText =
            "Today's totals, low-stock alerts and recent activity will appear here."
    }

    @Serializable
    data object CreateInvoice : ShellDestination {
        override val label = "Create Invoice"
        override val group = ShellNavGroup.BILLING_AND_ACCOUNTS
        override val requiredPermission: Permission? = Permission.BILLING
        // Placeholder copy retired in M11 Task 10: this text only
        // renders when the shell is composed without an invoices
        // host (previews/tests); production renders list/editor/
        // detail.
        override val placeholderText =
            "Creating invoices, adding lines and sharing bills will be available here."
        override val bottomBarLabel = "Invoice"
    }

    @Serializable
    data object Customers : ShellDestination {
        override val label = "Customers"
        override val group = ShellNavGroup.BILLING_AND_ACCOUNTS
        override val requiredPermission: Permission? = Permission.CUSTOMERS
        // Placeholder copy retired in M10 Task 5: this text only
        // renders when the shell is composed without a customers host
        // (previews/tests); production renders the real directory.
        override val placeholderText =
            "Customer accounts, balances and contact details will be managed here."
    }

    @Serializable
    data object Receipts : ShellDestination {
        override val label = "Receipts"
        override val group = ShellNavGroup.BILLING_AND_ACCOUNTS
        override val requiredPermission: Permission? = Permission.BILLING
        // Placeholder copy retired in M13 Task 7: this text only
        // renders when the shell is composed without a receipts
        // host (previews/tests); production renders the real list.
        override val placeholderText =
            "Receipts for payments received from customers will appear here."
    }

    @Serializable
    data object Daybook : ShellDestination {
        override val label = "Daybook"
        override val group = ShellNavGroup.BILLING_AND_ACCOUNTS
        override val requiredPermission: Permission? = Permission.DAYBOOK
        override val placeholderText =
            "The chronological day book of transactions will appear here."
    }

    @Serializable
    data object Ledgers : ShellDestination {
        override val label = "Ledgers"
        override val group = ShellNavGroup.BILLING_AND_ACCOUNTS
        override val requiredPermission: Permission? = Permission.LEDGERS
        // Placeholder copy retired in M14 Task 9: this text only
        // renders when the shell is composed without a ledgers
        // host (previews/tests); production renders the real list.
        override val placeholderText =
            "Party ledgers and outstanding balances will appear here."
    }

    @Serializable
    data object StockCatalog : ShellDestination {
        override val label = "Stock Catalog"
        override val group = ShellNavGroup.INVENTORY
        override val requiredPermission: Permission? = Permission.CATALOG
        // Placeholder copy retired in M8 Task 12: this text only
        // renders when the shell is composed without a catalog host
        // (previews/tests); production renders the real catalog.
        override val placeholderText =
            "Your stock catalog items and levels will appear here."
        override val bottomBarLabel = "Stock"
    }

    @Serializable
    data object Analytics : ShellDestination {
        override val label = "Analytics"
        override val group = ShellNavGroup.INVENTORY
        override val requiredPermission: Permission? = Permission.VIEW_ANALYTICS
        // Placeholder copy retired in M19 Task 11: this text only
        // renders when the shell is composed without an analytics
        // host (previews/tests); production renders the real
        // stock/movement/supplier reports.
        override val placeholderText =
            "Stock, movement and supplier reports will appear here."
    }

    @Serializable
    data object AiInsights : ShellDestination {
        override val label = "AI Insights"
        override val group = ShellNavGroup.INVENTORY
        override val requiredPermission: Permission? = Permission.VIEW_ANALYTICS
        // Placeholder copy retired in M19 Task 11: this text only
        // renders when the shell is composed without an insights
        // host (previews/tests); production renders demand
        // forecasts, reorder suggestions and anomaly detection.
        override val placeholderText =
            "Demand forecasts and reorder suggestions will appear here."
    }

    @Serializable
    data object Suppliers : ShellDestination {
        override val label = "Suppliers"
        override val group = ShellNavGroup.PROCUREMENT_AND_SUPPLIERS
        override val requiredPermission: Permission? = Permission.SUPPLIERS
        // Placeholder copy retired in M10 Task 7: this text only
        // renders when the shell is composed without a suppliers
        // host (previews/tests); production renders the real
        // directory.
        override val placeholderText =
            "Supplier accounts and balances will be managed here."
    }

    @Serializable
    data object PurchaseOrders : ShellDestination {
        override val label = "Purchase Orders"
        override val group = ShellNavGroup.PROCUREMENT_AND_SUPPLIERS
        override val requiredPermission: Permission? = Permission.PURCHASE_ORDERS
        // Placeholder copy retired in M16 Task 6: this text only
        // renders when the shell is composed without a purchase
        // orders host (previews/tests); production renders the
        // real list.
        override val placeholderText =
            "Purchase orders to suppliers will be created and tracked here."
    }

    @Serializable
    data object TallyImport : ShellDestination {
        override val label = "Tally XML Import"
        override val group = ShellNavGroup.MIGRATION_AND_ADMIN
        // No dedicated tally permission exists in :core:model; web
        // canImportTally is admin-only, so the admin settings gate is
        // the single Android permission source for this entry too.
        override val requiredPermission: Permission? = Permission.MANAGE_SETTINGS
        override val placeholderText =
            "Importing a Tally XML export into Shoppi will be available here."
    }

    @Serializable
    data object Settings : ShellDestination {
        override val label = "Settings"
        override val group = ShellNavGroup.MIGRATION_AND_ADMIN
        override val requiredPermission: Permission? = Permission.MANAGE_SETTINGS
        override val placeholderText =
            "Company settings, users and preferences will be managed here."
    }

    @Serializable
    data object Search : ShellDestination {
        override val label = "Search"
        override val group: ShellNavGroup? = null
        override val requiredPermission: Permission? = null
        // Placeholder copy retired in M18 Task 8: this text only
        // renders when the shell is composed without a search host
        // (previews/tests); production renders global search.
        override val placeholderText =
            "Search across catalog, invoices and vouchers will be available here. Nothing is searched yet."
    }

    @Serializable
    data object Notifications : ShellDestination {
        override val label = "Notifications"
        override val group: ShellNavGroup? = null
        override val requiredPermission: Permission? = null
        // Placeholder copy retired in M18 Task 8: this text only
        // renders when the shell is composed without a notifications
        // host (previews/tests); production renders the notification
        // center.
        override val placeholderText =
            "Shop notifications will appear here when notifications are connected."
    }

    // New Item is no longer a destination (Task 12): the shell routes
    // it to Stock Catalog with a CatalogOpenRequest instead of a
    // placeholder screen. The legacy shoppi://new-item URI still
    // lands on Stock Catalog (see ShoppiShell deep links).
}

object ShellDestinations {
    val sidebarDestinations: List<ShellDestination> = listOf(
        ShellDestination.Dashboard,
        ShellDestination.CreateInvoice,
        ShellDestination.Customers,
        ShellDestination.Receipts,
        ShellDestination.Daybook,
        ShellDestination.Ledgers,
        ShellDestination.StockCatalog,
        ShellDestination.Analytics,
        ShellDestination.AiInsights,
        ShellDestination.Suppliers,
        ShellDestination.PurchaseOrders,
        ShellDestination.TallyImport,
        ShellDestination.Settings,
    )

    val allDestinations: List<ShellDestination> = sidebarDestinations + listOf(
        ShellDestination.Search,
        ShellDestination.Notifications,
    )

    val bottomBarDestinations: List<ShellDestination> = listOf(
        ShellDestination.Dashboard,
        ShellDestination.CreateInvoice,
        ShellDestination.StockCatalog,
        ShellDestination.Daybook,
    )

    fun visibleFor(role: Role?): List<ShellDestination> {
        if (role == null) return emptyList()
        return sidebarDestinations.filter { destination ->
            val permission = destination.requiredPermission
            permission == null || RolePermissions.allows(role, permission)
        }
    }

    fun groupedVisibleFor(role: Role?): List<VisibleDestinationGroup> {
        val visible = visibleFor(role)
        return ShellNavGroup.entries.mapNotNull { group ->
            val inGroup = visible.filter { it.group == group }
            if (inGroup.isEmpty()) null else VisibleDestinationGroup(group, inGroup)
        }
    }
}

/**
 * Permission gate shared by the top-bar title and the gated
 * deep-link routes. A null required permission is open to every
 * role (including while the role is still loading); any other
 * destination needs the loaded role to hold its permission.
 */
fun ShellDestination.isPermittedFor(role: Role?): Boolean =
    isPermittedFor { permission ->
        role != null && RolePermissions.allows(role, permission)
    }

fun ShellDestination.isPermittedFor(hasPermission: (Permission) -> Boolean): Boolean {
    val permission = requiredPermission
    return permission == null || hasPermission(permission)
}

/**
 * Top-bar title: never leaks a gated destination's label before
 * the role has loaded or when the loaded role lacks the required
 * permission; those cases fall back to the Dashboard label. This
 * mirrors the gated routes, which render blank while loading and
 * redirect to Dashboard when not permitted.
 */
fun shellTopBarTitle(destination: ShellDestination, role: Role?): String =
    if (destination.isPermittedFor(role)) destination.label
    else ShellDestination.Dashboard.label
/**
 * One-shot shell-to-catalog open request (M8 Task 12): the shape of
 * the shoppi://stock-catalog?newItem=true&preset=<key>&item=<id>
 * deep link and of the shell New Item / Scan affordances. [nonce]
 * makes repeated identical requests distinguishable so the catalog
 * host consumes each exactly once (repeated New Item taps reopen
 * the form). When [scanCode] is set it wins over [focusSearch]
 * (and over [newItem]/[itemId]) for that request: the catalog
 * exact-resolves the scanned code (M17 spec 5.1). Otherwise
 * [newItem] wins over [itemId] (the form opens; a combined link
 * item is ignored). [stockStatus] seeds the catalog
 * stock-status filter, but only for a plain browse request:
 * it is ignored whenever [scanCode], [focusSearch],
 * [newItem], or [itemId] wins (M18 spec 5.2 card taps /
 * ?status= deep link). [categoryId] seeds the catalog
 * category filter the same plain-browse way, last in the
 * precedence chain after [stockStatus]: ignored whenever any
 * earlier field wins (M19 spec 5.1 category-bar taps).
 */
data class CatalogOpenRequest(
    val newItem: Boolean = false,
    val presetKey: String? = null,
    val itemId: String? = null,
    val focusSearch: Boolean = false,
    val scanCode: String? = null,
    val stockStatus: StockStatusFilter? = null,
    val categoryId: String? = null,
    val nonce: Long = 0L,
)

/**
 * One-shot shell-to-suppliers open request (M10 Task 10, spec
 * B6): the shape of the shoppi://suppliers?supplier=<id> deep
 * link. The type itself lives in :feature:parties beside its
 * consumer (SuppliersViewModel.onOpenRequest) so the feature
 * module needs no :app dependency; this alias keeps it
 * reachable beside CatalogOpenRequest for shell/host call
 * sites. Consumption is idempotent per supplier id.
 */
typealias SuppliersOpenRequest =
    com.shoppi.feature.parties.suppliers.SuppliersOpenRequest

/**
 * One-shot shell-to-invoices open request (M11 Task 10, spec
 * section 12): the shape of the shoppi://invoices?invoice=<id>
 * detail link and the shoppi://create-invoice new-editor link.
 * The type itself lives in :feature:invoices beside its consumer
 * (InvoicesNavHost) so the feature module needs no :app
 * dependency; this alias keeps it reachable beside
 * CatalogOpenRequest for shell/host call sites. Consumption is
 * idempotent per (variant, invoiceId, nonce) in the nav host.
 */
typealias InvoiceOpenRequest =
    com.shoppi.feature.invoices.InvoiceOpenRequest

/**
 * One-shot shell-to-receipts open request (M13 Task 7, spec
 * section 8): the shape of the shoppi://receipts?receipt=<id>
 * detail link and of the customer/invoice-detail "Receive
 * payment" cross-navigation (party prefilled). The type itself
 * lives in :feature:receipts beside its consumer
 * (ReceiptsNavHost) so the feature module needs no :app
 * dependency; this alias keeps it reachable beside
 * InvoiceOpenRequest for shell/host call sites. Consumption is
 * idempotent per (variant, id, nonce) in the nav host.
 */
typealias ReceiptsOpenRequest =
    com.shoppi.feature.receipts.ReceiptsOpenRequest

/**
 * One-shot shell-to-customers open request (M11 Task 10, spec
 * section 12.3): created by the shell when invoice detail asks to
 * view its customer. The type itself lives in :feature:parties
 * beside its consumer (CustomersViewModel.onOpenRequest) so the
 * feature module needs no :app dependency; this alias keeps it
 * reachable beside CatalogOpenRequest for shell/host call sites.
 * Consumption is idempotent per (customerId, nonce).
 */
typealias CustomersOpenRequest =
    com.shoppi.feature.parties.customers.CustomersOpenRequest

/**
 * One-shot shell-to-ledgers open request (M14 Task 9, spec
 * section 9): the shape of the shoppi://ledgers?customer=<id>
 * detail link and of the customer-detail Statement
 * cross-navigation (lands straight on the statement preview).
 * The type itself lives in :feature:ledgers beside its consumer
 * (LedgersNavHost) so the feature module needs no :app
 * dependency; this alias keeps it reachable beside
 * ReceiptsOpenRequest for shell/host call sites. Consumption is
 * idempotent per (variant, partyId, nonce) in the nav host.
 */
typealias LedgersOpenRequest =
    com.shoppi.feature.ledgers.LedgersOpenRequest

/**
 * One-shot shell-to-purchase-orders open request (M16 Task 6,
 * spec sections 5/7): the shape of the
 * shoppi://purchase-orders?po=<id> detail link. The type itself
 * lives in :feature:purchaseorders beside its consumer
 * (PurchaseOrdersNavHost) so the feature module needs no :app
 * dependency; this alias keeps it reachable beside
 * LedgersOpenRequest for shell/host call sites. Consumption is
 * idempotent per (poId, nonce) in the nav host.
 */
typealias PurchaseOrdersOpenRequest =
    com.shoppi.feature.purchaseorders.PurchaseOrdersOpenRequest

/**
 * One-shot dashboard-restock create prefill (M18 Task 5, spec
 * 5.4): the snapshot of a dashboard Create PO tap (supplier +
 * item ids, suggested quantity). The type itself lives in
 * :feature:purchaseorders beside its consumer
 * (PurchaseOrdersNavHost); this alias keeps it reachable beside
 * PurchaseOrdersOpenRequest for shell/host call sites.
 * Consumption is idempotent per (nonce) in the nav host.
 */
typealias PurchaseOrderCreateRequest =
    com.shoppi.feature.purchaseorders.PurchaseOrderCreateRequest

/**
 * Effect of a global-search navigation (M18 Task 8): the pure
 * translator output consumed by the shell, which owns the
 * per-destination nonce counters and navigation (ShoppiShell
 * applySearchNavigation). Requests carry nonce 0 from the
 * translator; the shell stamps the incremented nonce on apply,
 * exactly like its shipped setters. [OpenPurchaseOrderCreate]
 * exists for completeness of the mapping vocabulary; the
 * translator never emits it today (NEW_PO is a plain navigate by
 * design - no prefill data exists, spec 5.9), but the shell
 * application handles it through the create setter if it ever
 * appears.
 */
sealed interface SearchNavigationEffect {

    data class OpenCatalog(val request: CatalogOpenRequest) : SearchNavigationEffect

    data class OpenCustomers(val request: CustomersOpenRequest) : SearchNavigationEffect

    data class OpenSuppliers(val request: SuppliersOpenRequest) : SearchNavigationEffect

    data class OpenInvoices(val request: InvoiceOpenRequest) : SearchNavigationEffect

    data class OpenPurchaseOrders(
        val request: PurchaseOrdersOpenRequest,
    ) : SearchNavigationEffect

    data class OpenPurchaseOrderCreate(
        val request: PurchaseOrderCreateRequest,
    ) : SearchNavigationEffect

    data class NavigateTo(val destination: ShellDestination) : SearchNavigationEffect
}

/**
 * Pure search-navigation translator (M18 spec 5.9, Task 8): maps
 * every [SearchNavigation]
 * the search screen can emit to its shell effect. Pages navigate
 * plainly to their shell destination; actions follow the spec
 * table (NEW_ITEM opens the catalog create form, NEW_INVOICE and
 * NEW_SUPPLIER navigate plainly, NEW_PO navigates plainly to
 * Purchase Orders - the create form opens via the PO list's own
 * affordance, not a create request, since no prefill data
 * exists); entities open their detail request. Exhaustively
 * pinned by SearchNavigationTranslatorTest.
 */
fun translateSearchNavigation(
    nav: com.shoppi.feature.dashboard.search.SearchNavigation,
): SearchNavigationEffect = when (nav) {
    is SearchNavigation.OpenItem ->
        SearchNavigationEffect.OpenCatalog(CatalogOpenRequest(itemId = nav.id))

    is SearchNavigation.OpenCustomer ->
        SearchNavigationEffect.OpenCustomers(CustomersOpenRequest(customerId = nav.id))

    is SearchNavigation.OpenInvoice ->
        SearchNavigationEffect.OpenInvoices(InvoiceOpenRequest(invoiceId = nav.id))

    is SearchNavigation.OpenSupplier ->
        SearchNavigationEffect.OpenSuppliers(SuppliersOpenRequest(supplierId = nav.id))

    is SearchNavigation.OpenPurchaseOrder ->
        SearchNavigationEffect.OpenPurchaseOrders(PurchaseOrdersOpenRequest(poId = nav.id))

    is SearchNavigation.OpenPage ->
        SearchNavigationEffect.NavigateTo(
            when (nav.kind) {
                SearchPageKind.DASHBOARD ->
                    ShellDestination.Dashboard

                SearchPageKind.CREATE_INVOICE ->
                    ShellDestination.CreateInvoice

                SearchPageKind.CUSTOMERS ->
                    ShellDestination.Customers

                SearchPageKind.RECEIPTS ->
                    ShellDestination.Receipts

                SearchPageKind.DAYBOOK ->
                    ShellDestination.Daybook

                SearchPageKind.LEDGERS ->
                    ShellDestination.Ledgers

                SearchPageKind.STOCK_CATALOG ->
                    ShellDestination.StockCatalog

                SearchPageKind.ANALYTICS ->
                    ShellDestination.Analytics

                SearchPageKind.AI_INSIGHTS ->
                    ShellDestination.AiInsights

                SearchPageKind.SUPPLIERS ->
                    ShellDestination.Suppliers

                SearchPageKind.PURCHASE_ORDERS ->
                    ShellDestination.PurchaseOrders

                SearchPageKind.TALLY_IMPORT ->
                    ShellDestination.TallyImport

                SearchPageKind.SETTINGS ->
                    ShellDestination.Settings
            },
        )

    is SearchNavigation.PerformAction ->
        when (nav.kind) {
            SearchActionKind.NEW_ITEM ->
                SearchNavigationEffect.OpenCatalog(CatalogOpenRequest(newItem = true))

            SearchActionKind.NEW_INVOICE ->
                SearchNavigationEffect.NavigateTo(ShellDestination.CreateInvoice)

            SearchActionKind.NEW_PO ->
                SearchNavigationEffect.NavigateTo(ShellDestination.PurchaseOrders)

            SearchActionKind.NEW_SUPPLIER ->
                SearchNavigationEffect.NavigateTo(ShellDestination.Suppliers)
        }
}
/**
 * Shell New Item affordance gate: web Header gates New Item with
 * create_item, so the shell uses CREATE_ITEM semantics (Task 12),
 * consistent with the catalog ViewModel canCreateItem gate. Both
 * current roles hold CREATE_ITEM; a null role (still loading) hides
 * the affordance.
 */
fun newItemVisibleFor(role: Role?): Boolean =
    role != null && RolePermissions.allows(role, Permission.CREATE_ITEM)


