package com.shoppi.feature.receipts.list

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.shoppi.data.receipt.ReceiptListItem
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Matches the shell/DS medium breakpoint (ShoppiShell.kt, invoices). */
internal val ReceiptMediumBreakpoint = 600.dp

private val receiptDateDisplayFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d-MMM-yy", Locale.ENGLISH)

/**
 * Strict ISO receipt date (yyyy-MM-dd, as stored) rendered as
 * d-Mon-yy (invoices list display precedent). Unparseable values
 * read back verbatim rather than being guessed at.
 */
internal fun formatReceiptDate(iso: String): String =
    try {
        LocalDate.parse(iso, DateTimeFormatter.ISO_LOCAL_DATE)
            .format(receiptDateDisplayFormatter)
    } catch (e: Exception) {
        iso
    }

/**
 * Receipt list screen (M13 spec section 8): search over receipt
 * number / party name, paging rows (receipt number mono, party
 * name, date, amount, mode chip), newest first from the
 * repository order. A prominent Receive payment action opens the
 * form with the customer picker; the empty state carries the
 * same action. Empty states distinguish "no receipts yet" from
 * "no matches for the current search".
 */
@Composable
fun ReceiptListScreen(
    state: ReceiptListUiState,
    pagingItems: LazyPagingItems<ReceiptListItem>,
    onOpenReceipt: (String) -> Unit,
    onReceivePayment: () -> Unit,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isTablet = maxWidth >= ReceiptMediumBreakpoint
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                Text(
                    text = "Receipts",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).testTag("receiptsTitle"),
                )
                ShoppiButton(
                    text = "Receive payment",
                    onClick = onReceivePayment,
                    leadingIcon = ShoppiIcons.Add,
                    modifier = Modifier.testTag("receivePaymentButton"),
                )
            }

            ShoppiSearchField(
                value = state.query,
                onValueChange = onQueryChange,
                placeholder = "Search by receipt number or customer\u2026",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium)
                    .testTag("receiptSearchField"),
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                ReceiptListContent(
                    state = state,
                    pagingItems = pagingItems,
                    onOpenReceipt = onOpenReceipt,
                    onReceivePayment = onReceivePayment,
                )
            }
        }
    }
}

@Composable
private fun ReceiptListContent(
    state: ReceiptListUiState,
    pagingItems: LazyPagingItems<ReceiptListItem>,
    onOpenReceipt: (String) -> Unit,
    onReceivePayment: () -> Unit,
) {
    val refresh = pagingItems.loadState.refresh
    when {
        refresh is LoadState.Loading && pagingItems.itemCount == 0 -> {
            ShoppiLoadingState(
                message = "Loading receipts...",
                modifier = Modifier.fillMaxSize(),
            )
        }
        refresh is LoadState.Error && pagingItems.itemCount == 0 -> {
            ShoppiErrorState(
                title = "Failed to load receipts",
                message = "The receipt list could not be loaded. Please try again.",
                onRetry = { pagingItems.refresh() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        pagingItems.itemCount == 0 -> {
            val searching = state.query.isNotBlank()
            ShoppiEmptyState(
                title = if (searching) {
                    "No receipts found matching your search."
                } else {
                    "No receipts yet"
                },
                message = if (searching) {
                    "Try a different search."
                } else {
                    "Payments received from customers will appear here."
                },
                actionText = "Receive payment",
                onAction = onReceivePayment,
                modifier = Modifier.fillMaxSize().testTag("receiptEmptyState"),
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
                    key = pagingItems.itemKey { it.id },
                    contentType = pagingItems.itemContentType { "receiptRow" },
                ) { index ->
                    val row = pagingItems[index]
                    if (row != null) {
                        ReceiptRow(
                            row = row,
                            onClick = { onOpenReceipt(row.id) },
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
private fun ReceiptRow(
    row: ReceiptListItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("receiptRow-" + row.id),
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
                    text = row.receiptNo,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = row.partyName,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = formatReceiptDate(row.receiptDateIso),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = Money(row.amountPaise).formatInr(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                ShoppiBadge(
                    text = row.paymentMode,
                    tone = ShoppiBadgeTone.Neutral,
                    modifier = Modifier
                        .padding(top = ShoppiSpacing.extraSmall)
                        .testTag("modeChip-" + row.id),
                )
            }
        }
    }
}
