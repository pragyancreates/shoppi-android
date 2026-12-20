package com.shoppi.feature.dashboard.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.shoppiHeading
import com.shoppi.designsystem.components.shoppiListImePadding
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion

/**
 * Global search screen (M18 spec 5.9): DS search field
 * (autofocused) over permission-shaped sections in the order
 * Items, Customers, Invoices, Suppliers, Purchase Orders,
 * Pages, Actions. Zero-hit sections are omitted; a non-blank
 * query with zero total hits shows the whole-screen web
 * palette copy. Taps only emit [SearchNavigation] - the :app
 * translator (Task 8) owns real navigation.
 */
@Composable
fun GlobalSearchScreen(
    viewModel: GlobalSearchViewModel,
    onNavigate: (SearchNavigation) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .shoppiListImePadding(),
    ) {
        ShoppiSearchField(
            value = query,
            onValueChange = viewModel::onQueryChange,
            placeholder = "Search",
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .testTag("global-search-field")
                .focusRequester(focusRequester),
        )
        if (state.showNoResults) {
            Text(
                text = "No items match your query.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 24.dp)
                    .testTag("search-no-results")
                    .shoppiPoliteLiveRegion(),
            )
        } else {
            if (state.items.isNotEmpty()) {
                SearchSectionHeader("Items")
                state.items.forEach { item ->
                    SearchResultRow(
                        primary = item.name,
                        secondary = item.sku,
                        tag = "search-item-" + item.id,
                        onClick = { onNavigate(SearchNavigation.OpenItem(item.id)) },
                    )
                }
            }
            if (state.customers.isNotEmpty()) {
                SearchSectionHeader("Customers")
                state.customers.forEach { customer ->
                    SearchResultRow(
                        primary = customer.name,
                        secondary = customer.phone.orEmpty(),
                        tag = "search-customer-" + customer.id,
                        onClick = { onNavigate(SearchNavigation.OpenCustomer(customer.id)) },
                    )
                }
            }
            if (state.invoices.isNotEmpty()) {
                SearchSectionHeader("Invoices")
                state.invoices.forEach { invoice ->
                    SearchResultRow(
                        primary = invoice.number,
                        secondary = invoice.partyName,
                        tag = "search-invoice-" + invoice.id,
                        onClick = { onNavigate(SearchNavigation.OpenInvoice(invoice.id)) },
                    )
                }
            }
            if (state.suppliers.isNotEmpty()) {
                SearchSectionHeader("Suppliers")
                state.suppliers.forEach { supplier ->
                    SearchResultRow(
                        primary = supplier.name,
                        secondary = supplier.phone.orEmpty(),
                        tag = "search-supplier-" + supplier.id,
                        onClick = { onNavigate(SearchNavigation.OpenSupplier(supplier.id)) },
                    )
                }
            }
            if (state.purchaseOrders.isNotEmpty()) {
                SearchSectionHeader("Purchase Orders")
                state.purchaseOrders.forEach { purchaseOrder ->
                    SearchResultRow(
                        primary = purchaseOrder.poNumber,
                        secondary = purchaseOrder.supplierName,
                        tag = "search-po-" + purchaseOrder.id,
                        onClick = {
                            onNavigate(SearchNavigation.OpenPurchaseOrder(purchaseOrder.id))
                        },
                    )
                }
            }
            if (state.pages.isNotEmpty()) {
                SearchSectionHeader("Pages")
                state.pages.forEach { page ->
                    SearchResultRow(
                        primary = page.label,
                        secondary = "",
                        tag = "search-page-" + page.name,
                        onClick = { onNavigate(SearchNavigation.OpenPage(page)) },
                    )
                }
            }
            if (state.actions.isNotEmpty()) {
                SearchSectionHeader("Actions")
                state.actions.forEach { action ->
                    SearchResultRow(
                        primary = action.label,
                        secondary = "",
                        tag = "search-action-" + action.name,
                        onClick = { onNavigate(SearchNavigation.PerformAction(action)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchSectionHeader(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
            .shoppiHeading(),
    )
}

@Composable
private fun SearchResultRow(
    primary: String,
    secondary: String,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button, onClickLabel = "Open", onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Column {
            Text(text = primary, style = MaterialTheme.typography.bodyLarge)
            if (secondary.isNotEmpty()) {
                Text(
                    text = secondary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
