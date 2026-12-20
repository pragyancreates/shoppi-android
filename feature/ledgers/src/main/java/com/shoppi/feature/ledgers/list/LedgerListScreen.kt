package com.shoppi.feature.ledgers.list

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.shoppi.data.ledger.LedgerHeaderTotals
import com.shoppi.data.ledger.LedgerListRow
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Money
import com.shoppi.model.ledger.LedgerQuery
import com.shoppi.model.ledger.LedgerTypeFilter

/** Matches the shell/DS medium breakpoint (ShoppiShell.kt, receipts). */
internal val LedgerMediumBreakpoint = 600.dp

/**
 * Ledger list screen (M14 spec section 5; web parity in
 * `src/routes/app.ledgers.tsx`: columns Name/Phone, Sales
 * `count · ₹total`, Receipts `count · ₹total`, Debt ₹;
 * chips All / Sales only / Receipt only / Both per
 * `src/lib/ledger-filters.ts` `buildLedgerFilterSpec`, plus a
 * With-debt-only toggle; search by name or phone).
 *
 * Header: title `Ledgers` only (no subtitle is rendered) plus
 * the PCL-0030 quiet totals box (spec Dv14), hidden until
 * loaded. The box carries the Dv4 header totals (customer
 * count, total debt and debtor count), computed over all live
 * customers and independent of the search/chips/debt-only
 * filters and of paging. The box is HIDDEN while
 * [LedgerListViewModel.headerTotals] is null (loading) so no
 * misleading zero totals render.
 *
 * Money renders via [Money.formatInr] (Indian-grouped ₹) exactly
 * as the receipts/invoices lists do. Row tap opens the ledger
 * detail as a full screen — a presentation deviation from the
 * web's inline expansion (spec section 5), logic parity kept.
 * No pull-to-refresh: the receipts list screen has none, so
 * none is invented here.
 */
@Composable
fun LedgerListScreen(
    viewModel: LedgerListViewModel,
    onOpenLedger: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val headerTotals by viewModel.headerTotals.collectAsStateWithLifecycle()
    val pagingItems = viewModel.items.collectAsLazyPagingItems()

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isTablet = maxWidth >= LedgerMediumBreakpoint
        val screenPadding = if (isTablet) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = screenPadding),
        ) {
            Text(
                text = "Ledgers",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(top = ShoppiSpacing.medium)
                    .testTag("ledgersTitle"),
            )

            headerTotals?.let { totals ->
                LedgerHeaderTotalsBox(totals = totals)
            }

            ShoppiSearchField(
                value = query.search,
                onValueChange = viewModel::onSearchChange,
                placeholder = "Search name or phone...",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium)
                    .testTag("ledgerSearchField"),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = ShoppiSpacing.medium),
            ) {
                LedgerTypeChip(
                    label = "All",
                    selected = query.filter == LedgerTypeFilter.ALL,
                    onClick = { viewModel.onFilterChange(LedgerTypeFilter.ALL) },
                    modifier = Modifier.testTag("ledgerChipAll"),
                )
                LedgerTypeChip(
                    label = "Sales only",
                    selected = query.filter == LedgerTypeFilter.SALES_ONLY,
                    onClick = { viewModel.onFilterChange(LedgerTypeFilter.SALES_ONLY) },
                    modifier = Modifier.testTag("ledgerChipSalesOnly"),
                )
                LedgerTypeChip(
                    label = "Receipt only",
                    selected = query.filter == LedgerTypeFilter.RECEIPT_ONLY,
                    onClick = { viewModel.onFilterChange(LedgerTypeFilter.RECEIPT_ONLY) },
                    modifier = Modifier.testTag("ledgerChipReceiptOnly"),
                )
                LedgerTypeChip(
                    label = "Both",
                    selected = query.filter == LedgerTypeFilter.BOTH,
                    onClick = { viewModel.onFilterChange(LedgerTypeFilter.BOTH) },
                    modifier = Modifier.testTag("ledgerChipBoth"),
                )
            }

            ShoppiSwitchRow(
                text = "With debt only",
                checked = query.debtOnly,
                onCheckedChange = viewModel::onDebtOnlyChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ledgerDebtOnlyToggle"),
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                LedgerListContent(
                    query = query,
                    pagingItems = pagingItems,
                    onOpenLedger = onOpenLedger,
                )
            }
        }
    }
}

/**
 * Quiet header totals box (PCL-0030 hint; web `app.ledgers.tsx`
 * totals box copy: "Total outstanding" + customers-with-debt
 * line). Values are the Dv4 filter-independent header totals.
 */
@Composable
private fun LedgerHeaderTotalsBox(
    totals: LedgerHeaderTotals,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = ShoppiSpacing.medium)
            .testTag("ledgerHeaderTotals"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.medium),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = totals.customerCount.toString() + " customers",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "Total outstanding",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = Money(totals.totalDebtPaise).formatInr(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("ledgerHeaderDebt"),
                )
                Text(
                    text = totals.debtorCount.toString() + " with debt",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("ledgerHeaderDebtors"),
                )
            }
        }
    }
}

@Composable
private fun LedgerTypeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
private fun LedgerListContent(
    query: LedgerQuery,
    pagingItems: LazyPagingItems<LedgerListRow>,
    onOpenLedger: (String) -> Unit,
) {
    val refresh = pagingItems.loadState.refresh
    when {
        refresh is LoadState.Loading && pagingItems.itemCount == 0 -> {
            ShoppiLoadingState(
                message = "Loading ledgers...",
                modifier = Modifier.fillMaxSize(),
            )
        }
        refresh is LoadState.Error && pagingItems.itemCount == 0 -> {
            ShoppiErrorState(
                title = "Failed to load ledgers",
                message = "The ledger list could not be loaded. Please try again.",
                onRetry = { pagingItems.refresh() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        pagingItems.itemCount == 0 -> {
            val filtering = query.search.isNotBlank() ||
                query.filter != LedgerTypeFilter.ALL ||
                query.debtOnly
            ShoppiEmptyState(
                title = if (filtering) {
                    "No customers match these filters."
                } else {
                    "No customers yet"
                },
                message = if (filtering) {
                    "Try a different search or filter."
                } else {
                    "Customer ledgers will appear here."
                },
                modifier = Modifier.fillMaxSize().testTag("ledgerEmptyState"),
            )
        }
        else -> {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    count = pagingItems.itemCount,
                    key = pagingItems.itemKey { it.partyId },
                    contentType = pagingItems.itemContentType { "ledgerRow" },
                ) { index ->
                    val row = pagingItems[index]
                    if (row != null) {
                        LedgerRow(
                            row = row,
                            onClick = { onOpenLedger(row.partyId) },
                        )
                    }
                }
                val append = pagingItems.loadState.append
                when {
                    append is LoadState.Loading -> {
                        item {
                            ShoppiPaginationFooter(state = ShoppiPaginationState.Loading)
                        }
                    }
                    append is LoadState.Error -> {
                        item {
                            ShoppiPaginationFooter(
                                state = ShoppiPaginationState.Error(),
                                onRetry = { pagingItems.retry() },
                            )
                        }
                    }
                    append is LoadState.NotLoading &&
                        append.endOfPaginationReached && pagingItems.itemCount > 0 -> {
                        item {
                            ShoppiPaginationFooter(state = ShoppiPaginationState.EndReached)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerRow(
    row: LedgerListRow,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("ledgerRow-" + row.partyId),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.medium),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                val phone = row.phone
                if (phone != null) {
                    Text(
                        text = phone,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "Sales " + row.salesCount.toString() + " \u00B7 " +
                        Money(row.salesTotalPaise).formatInr(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Receipts " + row.receiptCount.toString() + " \u00B7 " +
                        Money(row.receiptTotalPaise).formatInr(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = Money(row.totalDebtPaise).formatInr(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (row.totalDebtPaise > 0L) {
                    FontWeight.SemiBold
                } else {
                    FontWeight.Normal
                },
                color = if (row.totalDebtPaise > 0L) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}
