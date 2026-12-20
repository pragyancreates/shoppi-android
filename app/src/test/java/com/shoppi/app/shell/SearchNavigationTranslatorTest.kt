package com.shoppi.app.shell

import com.google.common.truth.Truth.assertThat
import com.shoppi.feature.dashboard.search.SearchActionKind
import com.shoppi.feature.dashboard.search.SearchNavigation
import com.shoppi.feature.dashboard.search.SearchPageKind
import org.junit.Test

/**
 * Exhaustive pin for the Task-8 search translator (M18 plan): every
 * SearchPageKind (13) and SearchActionKind (4) plus the five entity
 * variants map to the exact effect. Requests carry nonce 0 here;
 * the shell application owns the incremented nonce (it owns the
 * per-destination counters), so equality holds on defaults.
 */
class SearchNavigationTranslatorTest {

    @Test
    fun everyPageKindMapsToItsShellDestination() {
        val expected = mapOf(
            SearchPageKind.DASHBOARD to ShellDestination.Dashboard,
            SearchPageKind.CREATE_INVOICE to ShellDestination.CreateInvoice,
            SearchPageKind.CUSTOMERS to ShellDestination.Customers,
            SearchPageKind.RECEIPTS to ShellDestination.Receipts,
            SearchPageKind.DAYBOOK to ShellDestination.Daybook,
            SearchPageKind.LEDGERS to ShellDestination.Ledgers,
            SearchPageKind.STOCK_CATALOG to ShellDestination.StockCatalog,
            SearchPageKind.ANALYTICS to ShellDestination.Analytics,
            SearchPageKind.AI_INSIGHTS to ShellDestination.AiInsights,
            SearchPageKind.SUPPLIERS to ShellDestination.Suppliers,
            SearchPageKind.PURCHASE_ORDERS to ShellDestination.PurchaseOrders,
            SearchPageKind.TALLY_IMPORT to ShellDestination.TallyImport,
            SearchPageKind.SETTINGS to ShellDestination.Settings,
        )
        assertThat(SearchPageKind.entries).hasSize(13)
        assertThat(expected.keys).containsExactlyElementsIn(SearchPageKind.entries.toList())
        expected.forEach { (kind, destination) ->
            assertThat(translateSearchNavigation(SearchNavigation.OpenPage(kind)))
                .isEqualTo(SearchNavigationEffect.NavigateTo(destination))
        }
    }

    @Test
    fun everyActionKindMapsPerSpec() {
        assertThat(SearchActionKind.entries).hasSize(4)
        assertThat(translateSearchNavigation(SearchNavigation.PerformAction(SearchActionKind.NEW_ITEM)))
            .isEqualTo(SearchNavigationEffect.OpenCatalog(CatalogOpenRequest(newItem = true)))
        assertThat(translateSearchNavigation(SearchNavigation.PerformAction(SearchActionKind.NEW_INVOICE)))
            .isEqualTo(SearchNavigationEffect.NavigateTo(ShellDestination.CreateInvoice))
        // NEW_PO is a plain navigate by design: no prefill data exists,
        // the create form opens via the PO list's own affordance.
        assertThat(translateSearchNavigation(SearchNavigation.PerformAction(SearchActionKind.NEW_PO)))
            .isEqualTo(SearchNavigationEffect.NavigateTo(ShellDestination.PurchaseOrders))
        assertThat(translateSearchNavigation(SearchNavigation.PerformAction(SearchActionKind.NEW_SUPPLIER)))
            .isEqualTo(SearchNavigationEffect.NavigateTo(ShellDestination.Suppliers))
    }

    @Test
    fun entityVariantsMapToOpenRequests() {
        assertThat(translateSearchNavigation(SearchNavigation.OpenItem("item-1")))
            .isEqualTo(SearchNavigationEffect.OpenCatalog(CatalogOpenRequest(itemId = "item-1")))
        assertThat(translateSearchNavigation(SearchNavigation.OpenCustomer("cust-1")))
            .isEqualTo(
                SearchNavigationEffect.OpenCustomers(
                    CustomersOpenRequest(customerId = "cust-1"),
                ),
            )
        assertThat(translateSearchNavigation(SearchNavigation.OpenInvoice("inv-1")))
            .isEqualTo(
                SearchNavigationEffect.OpenInvoices(InvoiceOpenRequest(invoiceId = "inv-1")),
            )
        assertThat(translateSearchNavigation(SearchNavigation.OpenSupplier("sup-1")))
            .isEqualTo(
                SearchNavigationEffect.OpenSuppliers(SuppliersOpenRequest(supplierId = "sup-1")),
            )
        assertThat(translateSearchNavigation(SearchNavigation.OpenPurchaseOrder("po-1")))
            .isEqualTo(
                SearchNavigationEffect.OpenPurchaseOrders(
                    PurchaseOrdersOpenRequest(poId = "po-1"),
                ),
            )
    }
}