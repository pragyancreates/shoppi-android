package com.shoppi.feature.parties.customers

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.shoppi.data.party.CustomerDirectoryRow
import com.shoppi.data.party.CustomerSort
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.ShoppiMotion
import com.shoppi.designsystem.theme.ShoppiSpacing

// Matches the shell/DS medium breakpoint (ShoppiShell.kt, catalog).
private val CustomersMediumBreakpoint = 600.dp

/**
 * Stateful customers route: hoisted state down, callbacks up,
 * snackbar effects collected at scaffold level so they outlive the
 * list/detail panes that triggered them (catalog precedent).
 */
@Composable
fun CustomersRoute(
    viewModel: CustomersViewModel,
    onOpenInvoice: ((invoiceId: String) -> Unit)? = null,
    onReceivePayment: ((partyId: String) -> Unit)? = null,
    onOpenStatement: ((partyId: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // Resume-only invalidation: keep the Pager cache within this VM, but
    // refetch it (and the open detail) when a covered destination returns.
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { }
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pagingItems = viewModel.items.collectAsLazyPagingItems()
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }
    Box(modifier = modifier.fillMaxSize()) {
        CustomerDirectoryScreen(
            state = state,
            pagingItems = pagingItems,
            onEvent = viewModel::onEvent,
            onOpenInvoice = onOpenInvoice,
            onReceivePayment = onReceivePayment,
            onOpenStatement = onOpenStatement,
            modifier = Modifier.fillMaxSize(),
        )
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(ShoppiSpacing.medium),
        ) { data ->
            ShoppiSnackbar(
                text = data.visuals.message,
                actionLabel = data.visuals.actionLabel,
                onAction = { data.performAction() },
            )
        }
    }
}

/**
 * Customer directory screen (spec section 4, web app.customers.tsx
 * copy pins): search over rankCustomers (placeholder verbatim),
 * Name/Balance/Spend/Orders sort chips with direction arrows
 * (Spend descending is the directory default, R6), rows with
 * Similar badge (search only), B2B/B2C badge, sanitized address,
 * phone, Spend + Orders columns, and the derived debt column
 * (web Nil for zero; unchanged by M11). Phone shows the
 * detail full-screen (system back closes it); tablet at/above
 * 600dp shows the list + detail second pane (catalog pattern).
 * Header carries the Task 6 New Customer button (both roles hold
 * CUSTOMERS); the customer form and opening-debt sheets compose
 * here over whichever pane is showing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomerDirectoryScreen(
    state: CustomersUiState,
    pagingItems: LazyPagingItems<CustomerDirectoryRow>,
    onEvent: (CustomersEvent) -> Unit,
    onOpenInvoice: ((invoiceId: String) -> Unit)? = null,
    onReceivePayment: ((partyId: String) -> Unit)? = null,
    onOpenStatement: ((partyId: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // Hoisted so phone list scroll survives the list unmounting
    // while detail is open (catalog precedent).
    val listState = rememberLazyListState()
    // The detail moves between two compositions at 600 dp. Keep its scroll
    // position with the selected customer, not with either presentation.
    val detailScrollState = key(state.selectedId) { rememberScrollState() }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isTablet = maxWidth >= CustomersMediumBreakpoint
        val screenPadding = if (isTablet) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }
        val detailSelected = state.selectedId != null

        if (!isTablet && detailSelected) {
            BackHandler { onEvent(CustomersEvent.DetailClosed) }
        }

        Row(modifier = Modifier.fillMaxSize().padding(horizontal = screenPadding)) {
            Column(
                modifier = Modifier
                    .weight(if (isTablet && detailSelected) 1.4f else 1f)
                    .fillMaxHeight(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium),
                ) {
                    Text(
                        text = "Customers",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f).testTag("customersTitle"),
                    )
                    if (state.canManageCustomers) {
                        ShoppiButton(
                            text = "New Customer",
                            onClick = { onEvent(CustomersEvent.NewCustomerClicked) },
                            modifier = Modifier.testTag("newCustomerButton"),
                        )
                    }
                }
                ShoppiSearchField(
                    value = state.query,
                    onValueChange = { text -> onEvent(CustomersEvent.SearchChanged(text)) },
                    placeholder = "Search by customer name, phone, village\u2026",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium)
                        .testTag("customerSearchField"),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    modifier = Modifier.padding(top = ShoppiSpacing.medium),
                ) {
                    Text(text = "Sort:", style = MaterialTheme.typography.labelMedium)
                    CustomerSortChip(
                        label = "Name",
                        sort = CustomerSort.NAME,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("sortChipName"),
                    )
                    CustomerSortChip(
                        label = "Balance",
                        sort = CustomerSort.BALANCE,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("sortChipBalance"),
                    )
                    CustomerSortChip(
                        label = "Spend",
                        sort = CustomerSort.SPEND,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("sortChipSpend"),
                    )
                    CustomerSortChip(
                        label = "Orders",
                        sort = CustomerSort.ORDERS,
                        state = state,
                        onEvent = onEvent,
                        modifier = Modifier.testTag("sortChipOrders"),
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium),
                ) {
                    CustomerDirectoryContent(
                        state = state,
                        pagingItems = pagingItems,
                        onEvent = onEvent,
                        listState = listState,
                    )
                }
            }

            if (isTablet && detailSelected) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                CustomerDetailScreen(
                    summary = state.detailSummary,
                    loading = state.detailLoading,
                    error = state.detailError,
                    onClose = { onEvent(CustomersEvent.DetailClosed) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = ShoppiSpacing.large),
                    canEditOpeningDebt = state.canEditOpeningDebt,
                    canReceivePayment = state.canReceivePayment,
                    onReceivePayment = onReceivePayment ?: {},
                    onOpenStatement = onOpenStatement ?: {},
                    onEditCustomer = state.detailSummary
                        ?.takeIf { state.canManageCustomers }
                        ?.let { summary ->
                            { onEvent(CustomersEvent.EditCustomerClicked(summary.partyId)) }
                        },
                    onEditOpeningDebt = state.detailSummary
                        ?.takeIf { state.canEditOpeningDebt }
                        ?.let { summary ->
                            { onEvent(CustomersEvent.EditOpeningDebtClicked(summary.partyId)) }
                        },
                    purchaseHistory = state.purchaseHistory,
                    purchaseHistoryLoading = state.purchaseHistoryLoading,
                    purchaseHistoryError = state.purchaseHistoryError,
                    onOpenInvoice = onOpenInvoice,
                    scrollState = detailScrollState,
                )
            }
        }

        if (!isTablet) AnimatedVisibility(
            visible = detailSelected,
            enter = fadeIn(ShoppiMotion.fastEffects()) +
                slideInHorizontally(ShoppiMotion.defaultSpatial()) { it / 8 },
            exit = fadeOut(ShoppiMotion.fastEffects()) +
                slideOutHorizontally(ShoppiMotion.fastSpatial()) { it / 8 },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) {
                CustomerDetailScreen(
                    summary = state.detailSummary,
                    loading = state.detailLoading,
                    error = state.detailError,
                    onClose = { onEvent(CustomersEvent.DetailClosed) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = screenPadding),
                    canEditOpeningDebt = state.canEditOpeningDebt,
                    canReceivePayment = state.canReceivePayment,
                    onReceivePayment = onReceivePayment ?: {},
                    onOpenStatement = onOpenStatement ?: {},
                    onEditCustomer = state.detailSummary
                        ?.takeIf { state.canManageCustomers }
                        ?.let { summary ->
                            { onEvent(CustomersEvent.EditCustomerClicked(summary.partyId)) }
                        },
                    onEditOpeningDebt = state.detailSummary
                        ?.takeIf { state.canEditOpeningDebt }
                        ?.let { summary ->
                            { onEvent(CustomersEvent.EditOpeningDebtClicked(summary.partyId)) }
                        },
                    purchaseHistory = state.purchaseHistory,
                    purchaseHistoryLoading = state.purchaseHistoryLoading,
                    purchaseHistoryError = state.purchaseHistoryError,
                    onOpenInvoice = onOpenInvoice,
                    scrollState = detailScrollState,
                )
            }
        }

        // Task 6 sheets compose over whichever pane is showing;
        // visibility is state-owned (the ViewModel closes a sheet
        // on successful save before any snackbar effect).
        state.customerForm?.let { form ->
            CustomerFormSheet(
                form = form,
                onDraftChange = { draft ->
                    onEvent(CustomersEvent.CustomerDraftChanged(draft))
                },
                onSave = { onEvent(CustomersEvent.CustomerSaveClicked) },
                onClose = { onEvent(CustomersEvent.CustomerFormClosed) },
            )
        }
        state.openingDebt?.let { opening ->
            OpeningDebtSheet(
                state = opening,
                customerName = state.detailSummary?.name.orEmpty(),
                openingPaidPaise = state.detailSummary?.openingPaidPaise ?: 0L,
                onGrossChange = { value ->
                    onEvent(CustomersEvent.OpeningDebtGrossChanged(value))
                },
                onDateChange = { value ->
                    onEvent(CustomersEvent.OpeningDebtDateChanged(value))
                },
                onNoteChange = { value ->
                    onEvent(CustomersEvent.OpeningDebtNoteChanged(value))
                },
                onSave = { onEvent(CustomersEvent.OpeningDebtSaveClicked) },
                onClose = { onEvent(CustomersEvent.OpeningDebtClosed) },
            )
        }
    }
}

@Composable
private fun CustomerSortChip(
    label: String,
    sort: CustomerSort,
    state: CustomersUiState,
    onEvent: (CustomersEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = state.sort == sort
    val arrow = if (!selected) {
        ""
    } else if (state.ascending) {
        " \u2191"
    } else {
        " \u2193"
    }
    ShoppiChip(
        label = label + arrow,
        selected = selected,
        onClick = { onEvent(CustomersEvent.SortClicked(sort)) },
        modifier = modifier,
    )
}

@Composable
private fun CustomerDirectoryContent(
    state: CustomersUiState,
    pagingItems: LazyPagingItems<CustomerDirectoryRow>,
    onEvent: (CustomersEvent) -> Unit,
    listState: androidx.compose.foundation.lazy.LazyListState,
) {
    val refresh = pagingItems.loadState.refresh
    when {
        refresh is LoadState.Loading && pagingItems.itemCount == 0 -> {
            ShoppiLoadingState(
                message = "Loading customers...",
                modifier = Modifier.fillMaxSize(),
            )
        }
        refresh is LoadState.Error && pagingItems.itemCount == 0 -> {
            // Web QueryErrorState copy (app.customers.tsx).
            ShoppiErrorState(
                title = "Failed to load customers",
                message = "The customer list could not be loaded. Please try again.",
                onRetry = { onEvent(CustomersEvent.RefreshRequested) },
                modifier = Modifier.fillMaxSize(),
            )
        }
        pagingItems.itemCount == 0 -> {
            ShoppiEmptyState(
                title = "No customers found matching your search.",
                message = if (state.query.isBlank()) {
                    "The customers you add will appear here."
                } else {
                    "Try a different search."
                },
                modifier = Modifier.fillMaxSize().testTag("customersEmptyState"),
            )
        }
        else -> {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    count = pagingItems.itemCount,
                    key = pagingItems.itemKey { row -> row.summary.partyId },
                ) { index ->
                    pagingItems[index]?.let { row ->
                        CustomerRow(
                            row = row,
                            selected = state.selectedId == row.summary.partyId,
                            onClick = { event ->
                                onEvent(CustomersEvent.CustomerClicked(event))
                            },
                        )
                    }
                }
                when (val append = pagingItems.loadState.append) {
                    is LoadState.Loading -> {
                        item(key = "customersAppendLoading") {
                            ShoppiPaginationFooter(state = ShoppiPaginationState.Loading)
                        }
                    }
                    is LoadState.Error -> {
                        item(key = "customersAppendError") {
                            ShoppiPaginationFooter(
                                state = ShoppiPaginationState.Error(append.error.message),
                                onRetry = { pagingItems.retry() },
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun CustomerRow(
    row: CustomerDirectoryRow,
    selected: Boolean,
    onClick: (String) -> Unit,
) {
    val summary = row.summary
    val partyId = summary.partyId
    ShoppiCard(
        onClick = { onClick(partyId) },
        selected = selected,
        modifier = Modifier.fillMaxWidth().testTag("customerRow-$partyId"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
            modifier = Modifier.padding(ShoppiSpacing.medium),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        Text(
                            text = summary.name,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.testTag("customerName-$partyId"),
                        )
                        if (row.similar) {
                            Box(
                                modifier = Modifier
                                    .testTag("customerSimilarBadge-$partyId")
                                    .semantics(mergeDescendants = true) {},
                            ) {
                                SimilarBadge()
                            }
                        }
                    }
                    summary.phone?.let { phone ->
                        Text(
                            text = phone,
                            style = ShoppiMonoTextStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .testTag("customerTypeBadge-$partyId")
                        .semantics(mergeDescendants = true) {},
                ) {
                    CustomerTypeBadge(gstin = summary.gstin)
                }
            }
            Text(
                text = sanitizeAddress(summary.address),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("customerAddress-$partyId"),
            )
            // Spend/Orders ride above the unchanged Balance
            // (ledger debt) column (M11 Task 9, R6 columns).
            DirectoryMetricRow(
                label = "Spend",
                value = formatOutstandingPaise(summary.spendPaise),
                valueTestTag = "customerSpend-$partyId",
                valueColor = MaterialTheme.colorScheme.onSurface,
            )
            DirectoryMetricRow(
                label = "Orders",
                value = summary.orderCount.toString(),
                valueTestTag = "customerOrders-$partyId",
                valueColor = MaterialTheme.colorScheme.onSurface,
            )
            DirectoryMetricRow(
                label = "Balance",
                value = formatDebtText(summary.totalDebtPaise),
                valueTestTag = "customerDebt-$partyId",
                valueColor = if (summary.totalDebtPaise > 0) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@Composable
private fun DirectoryMetricRow(
    label: String,
    value: String,
    valueTestTag: String,
    valueColor: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = ShoppiMonoTextStyle,
            color = valueColor,
            modifier = Modifier.testTag(valueTestTag),
        )
    }
}
