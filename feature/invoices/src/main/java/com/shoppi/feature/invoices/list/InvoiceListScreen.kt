package com.shoppi.feature.invoices.list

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.shoppiListImePadding
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Matches the shell/DS medium breakpoint (ShoppiShell.kt, catalog). */
internal val InvoiceMediumBreakpoint = 600.dp

private val invoiceDateDisplayFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d-MMM-yy", Locale.ENGLISH)

/**
 * Strict ISO invoice date (yyyy-MM-dd, as stored) rendered as
 * d-Mon-yy (web list/editor display). Unparseable values read back
 * verbatim rather than being guessed at.
 */
internal fun formatInvoiceDate(iso: String): String =
    try {
        LocalDate.parse(iso, DateTimeFormatter.ISO_LOCAL_DATE)
            .format(invoiceDateDisplayFormatter)
    } catch (e: Exception) {
        iso
    }

/** Derived-status pill label (spec Dv10): text always accompanies color. */
internal fun paymentStatusLabel(status: PaymentStatus): String = when (status) {
    PaymentStatus.PAID -> "Paid"
    PaymentStatus.PARTIAL -> "Partial"
    PaymentStatus.UNPAID -> "Unpaid"
}

internal fun invoiceStatusTone(status: PaymentStatus): ShoppiBadgeTone = when (status) {
    PaymentStatus.PAID -> ShoppiBadgeTone.Success
    PaymentStatus.PARTIAL -> ShoppiBadgeTone.Warning
    PaymentStatus.UNPAID -> ShoppiBadgeTone.Error
}

internal fun invoiceStatusIcon(status: PaymentStatus) = when (status) {
    PaymentStatus.PAID -> ShoppiIcons.Check
    PaymentStatus.PARTIAL -> ShoppiIcons.Info
    PaymentStatus.UNPAID -> ShoppiIcons.Error
}

/**
 * Invoice list screen (spec section 12.1, web invoice list parity):
 * search over the repository list query, All/Paid/Partial/Unpaid
 * status chips, paging rows (invoice number, date, buyer, grand
 * total, balance + derived-status pill with icon and text), a
 * prominent New invoice action, and a Continue/Discard resume
 * banner when a draft exists. Empty states distinguish "no
 * invoices yet" from "no matches for the current search/filter".
 * No CSV action (web parity).
 *
 * [onNewInvoice] carries resumeDraft: false for a fresh invoice
 * (New invoice button), true from the draft banner's Continue.
 */
@Composable
fun InvoiceListScreen(
    state: InvoiceListUiState,
    pagingItems: LazyPagingItems<InvoiceListRow>,
    onOpenInvoice: (String) -> Unit,
    onNewInvoice: (resumeDraft: Boolean) -> Unit,
    onDiscardDraft: () -> Unit,
    onQueryChange: (String) -> Unit,
    onStatusChange: (PaymentStatus?) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isTablet = maxWidth >= InvoiceMediumBreakpoint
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
                    text = "Invoices",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).testTag("invoicesTitle"),
                )
                ShoppiButton(
                    text = "New invoice",
                    onClick = { onNewInvoice(false) },
                    leadingIcon = ShoppiIcons.Add,
                    modifier = Modifier.testTag("newInvoiceButton"),
                )
            }

            ShoppiSearchField(
                value = state.query,
                onValueChange = onQueryChange,
                placeholder = "Search by invoice number, buyer or contact\u2026",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium)
                    .testTag("invoiceSearchField"),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = ShoppiSpacing.medium),
            ) {
                InvoiceStatusChip(
                    label = "All",
                    selected = state.status == null,
                    icon = null,
                    onClick = { onStatusChange(null) },
                    modifier = Modifier.testTag("statusChipAll"),
                )
                InvoiceStatusChip(
                    label = paymentStatusLabel(PaymentStatus.PAID),
                    selected = state.status == PaymentStatus.PAID,
                    icon = ShoppiIcons.Check,
                    onClick = { onStatusChange(PaymentStatus.PAID) },
                    modifier = Modifier.testTag("statusChipPaid"),
                )
                InvoiceStatusChip(
                    label = paymentStatusLabel(PaymentStatus.PARTIAL),
                    selected = state.status == PaymentStatus.PARTIAL,
                    icon = ShoppiIcons.Info,
                    onClick = { onStatusChange(PaymentStatus.PARTIAL) },
                    modifier = Modifier.testTag("statusChipPartial"),
                )
                InvoiceStatusChip(
                    label = paymentStatusLabel(PaymentStatus.UNPAID),
                    selected = state.status == PaymentStatus.UNPAID,
                    icon = ShoppiIcons.Error,
                    onClick = { onStatusChange(PaymentStatus.UNPAID) },
                    modifier = Modifier.testTag("statusChipUnpaid"),
                )
            }

            if (state.hasDraft) {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium)
                        .testTag("draftBanner"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(ShoppiSpacing.medium),
                    ) {
                        Text(
                            text = "You have an unfinished invoice draft.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        ShoppiOutlinedButton(
                            text = "Discard",
                            onClick = onDiscardDraft,
                            modifier = Modifier.testTag("draftDiscardButton"),
                        )
                        ShoppiButton(
                            text = "Continue",
                            onClick = { onNewInvoice(true) },
                            modifier = Modifier.testTag("draftContinueButton"),
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                InvoiceListContent(
                    state = state,
                    pagingItems = pagingItems,
                    onOpenInvoice = onOpenInvoice,
                )
            }
        }
    }
}

@Composable
private fun InvoiceStatusChip(
    label: String,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        leadingIcon = icon,
        modifier = modifier,
    )
}

@Composable
private fun InvoiceListContent(
    state: InvoiceListUiState,
    pagingItems: LazyPagingItems<InvoiceListRow>,
    onOpenInvoice: (String) -> Unit,
) {
    // Keep the saved position while the returning list has no loaded rows.
    val listState = rememberLazyListState()
    val refresh = pagingItems.loadState.refresh
    when {
        refresh is LoadState.Loading && pagingItems.itemCount == 0 -> {
            ShoppiLoadingState(
                message = "Loading invoices...",
                modifier = Modifier.fillMaxSize(),
            )
        }
        refresh is LoadState.Error && pagingItems.itemCount == 0 -> {
            ShoppiErrorState(
                title = "Failed to load invoices",
                message = "The invoice list could not be loaded. Please try again.",
                onRetry = { pagingItems.refresh() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        pagingItems.itemCount == 0 -> {
            val searching = state.query.isNotBlank() || state.status != null
            ShoppiEmptyState(
                title = if (searching) {
                    "No invoices found matching your search."
                } else {
                    "No invoices yet"
                },
                message = if (searching) {
                    "Try a different search or filter."
                } else {
                    "Invoices you create will appear here."
                },
                modifier = Modifier.fillMaxSize().testTag("invoiceEmptyState"),
            )
        }
        else -> {
            val settled = if (com.shoppi.feature.invoices.BuildConfig.INVOICE_LIST_PERF_PROBES &&
                refresh is LoadState.NotLoading && pagingItems.loadState.append is LoadState.NotLoading
            ) Modifier.semantics {
                testTagsAsResourceId = true
                if (!listState.isScrollInProgress) testTag = "benchmarkListSettled"
            } else Modifier
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.fillMaxSize().shoppiListImePadding().then(settled),
            ) {
                items(
                    count = pagingItems.itemCount,
                    key = pagingItems.itemKey { it.id },
                    contentType = pagingItems.itemContentType { "invoiceRow" },
                ) { index ->
                    val row = pagingItems[index]
                    if (row != null) {
                        InvoiceRow(
                            row = row,
                            onClick = { onOpenInvoice(row.id) },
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
private fun InvoiceRow(
    row: InvoiceListRow,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("invoiceRow-" + row.id),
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
                    text = row.invoiceNo,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = row.buyerName,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = formatInvoiceDate(row.invoiceDateIso),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = Money(row.grandTotalPaise).formatInr(),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (row.balanceDuePaise > 0L) {
                    Text(
                        text = "Balance " + Money(row.balanceDuePaise).formatInr(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ShoppiBadge(
                    text = paymentStatusLabel(row.paymentStatus),
                    tone = invoiceStatusTone(row.paymentStatus),
                    leadingIcon = invoiceStatusIcon(row.paymentStatus),
                    modifier = Modifier
                        .padding(top = ShoppiSpacing.extraSmall)
                        .testTag("statusPill-" + row.id),
                )
            }
        }
    }
}
