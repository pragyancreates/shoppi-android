package com.shoppi.feature.ledgers.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.ledger.LedgerHistoryRow
import com.shoppi.data.ledger.LedgerOpenInvoice
import com.shoppi.data.ledger.LedgerReceiptHistoryRow
import com.shoppi.data.ledger.LedgerSaleHistoryRow
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSectionHeader
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.ledgers.list.LedgerMediumBreakpoint
import com.shoppi.model.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Verbatim Dv7 import banner (`CustomerLedgerDetail.tsx` IMPORT_NOTE). */
internal const val LEDGER_IMPORT_BANNER_TEXT =
    "Imported history is shown for reference. Only new credit sales, receipts, " +
        "and opening debt affect the debt total."

// Money display mirrors the parties outstanding formatter
// (CustomerBadges.kt formatOutstandingPaise): Money.formatInr
// (Indian-grouped ₹) with whole-rupee trimming. Duplicated
// locally because feature modules never depend on each other.
internal fun formatLedgerPaise(paise: Long): String =
    Money(paise).formatInr().removeSuffix(".00")

// Date display mirrors the receipts list formatter
// (ReceiptListScreen.kt formatReceiptDate): strict ISO in,
// d-MMM-yy out, raw text on parse failure. Duplicated locally
// (house precedent — no shared formatter).
private val ledgerDateDisplayFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d-MMM-yy", Locale.ENGLISH)

internal fun formatLedgerDate(iso: String): String =
    try {
        LocalDate.parse(iso, DateTimeFormatter.ISO_LOCAL_DATE)
            .format(ledgerDateDisplayFormatter)
    } catch (e: Exception) {
        iso
    }

// Derived-status pill mapping mirrors the parties purchase-history
// helpers (CustomerDetailScreen.kt purchaseHistoryStatusLabel/Tone/Icon):
// text always accompanies color. Duplicated locally (features never
// depend on each other).
internal fun ledgerStatusLabel(status: PaymentStatus): String = when (status) {
    PaymentStatus.PAID -> "Paid"
    PaymentStatus.PARTIAL -> "Partial"
    PaymentStatus.UNPAID -> "Unpaid"
}

internal fun ledgerStatusTone(status: PaymentStatus): ShoppiBadgeTone = when (status) {
    PaymentStatus.PAID -> ShoppiBadgeTone.Success
    PaymentStatus.PARTIAL -> ShoppiBadgeTone.Warning
    PaymentStatus.UNPAID -> ShoppiBadgeTone.Error
}

internal fun ledgerStatusIcon(status: PaymentStatus) = when (status) {
    PaymentStatus.PAID -> ShoppiIcons.Check
    PaymentStatus.PARTIAL -> ShoppiIcons.Info
    PaymentStatus.UNPAID -> ShoppiIcons.Error
}

/**
 * Ledger detail screen (M14 spec section 6; web parity
 * `CustomerLedgerDetail.tsx` + `src/lib/ledger-filters.ts`
 * `buildLedgerHistoryRows` (166-219)): customer header,
 * outstanding card (Opening due / Invoice due / Total outstanding
 * from the delegated summary, with the opening date·note lines),
 * the open-invoices block (hidden when empty), the Receive /
 * Statement / Edit opening debt actions, and the merged
 * Sale/Receipt history (25/page, newest first from the
 * repository order). Sale rows tap to the invoice detail and
 * receipt rows to the receipt detail via the host callbacks;
 * the import banner shows iff any row in the current paging
 * snapshot is imported (Dv7).
 *
 * There is **no running balance** (web parity, spec Dv14): rows
 * show their own amounts/dues only.
 *
 * Not-found renders a plain DS empty state with no retry —
 * mirroring the parties null-summary handling and the receipts/
 * invoices detail precedent (their error states carry the retry;
 * a missing customer has nothing to retry into).
 */
@Composable
fun LedgerDetailScreen(
    viewModel: LedgerDetailViewModel,
    onOpenReceive: (String) -> Unit,
    onOpenStatement: (String) -> Unit,
    onEditOpeningDebt: (String) -> Unit,
    onOpenInvoice: (String) -> Unit,
    onOpenReceipt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val historyItems = viewModel.history.collectAsLazyPagingItems()

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenPadding = if (maxWidth >= LedgerMediumBreakpoint) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = screenPadding),
        ) {
            when (val current = state) {
                LedgerDetailUiState.Loading -> {
                    ShoppiLoadingState(
                        message = "Loading ledger...",
                        modifier = Modifier.fillMaxSize().testTag("ledgerDetailLoading"),
                    )
                }
                LedgerDetailUiState.NotFound -> {
                    ShoppiEmptyState(
                        title = "Customer not found",
                        message = "This customer may have been deleted.",
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("ledgerDetailNotFound"),
                    )
                }
                is LedgerDetailUiState.Error -> {
                    // Mirrors the ShoppiErrorState composition; the
                    // retry button carries its own tag here because
                    // the DS error state exposes no tag seam for it.
                    Column(
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxSize().padding(ShoppiSpacing.large),
                    ) {
                        Text(
                            text = "Failed to load ledger",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = current.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ShoppiButton(
                            text = "Retry",
                            onClick = { viewModel.retry() },
                            modifier = Modifier.testTag("ledgerDetailRetry"),
                        )
                    }
                }
                is LedgerDetailUiState.Loaded -> {
                    LedgerDetailContent(
                        loaded = current,
                        historyItems = historyItems,
                        onOpenReceive = onOpenReceive,
                        onOpenStatement = onOpenStatement,
                        onEditOpeningDebt = onEditOpeningDebt,
                        onOpenInvoice = onOpenInvoice,
                        onOpenReceipt = onOpenReceipt,
                    )
                }
            }
        }
    }
}

@Composable
private fun LedgerDetailContent(
    loaded: LedgerDetailUiState.Loaded,
    historyItems: androidx.paging.compose.LazyPagingItems<LedgerHistoryRow>,
    onOpenReceive: (String) -> Unit,
    onOpenStatement: (String) -> Unit,
    onEditOpeningDebt: (String) -> Unit,
    onOpenInvoice: (String) -> Unit,
    onOpenReceipt: (String) -> Unit,
) {
    val summary = loaded.summary
    val partyId = loaded.partyId
    // Dv7: the banner renders iff any row in the current paging
    // snapshot is imported (web parity — evaluated per snapshot;
    // peek reads only already-loaded items without triggering loads).
    val showImportBanner = (0 until historyItems.itemCount)
        .any { historyItems.peek(it)?.imported == true }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Column(modifier = Modifier.padding(top = ShoppiSpacing.medium)) {
                Text(
                    text = summary.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("ledgerDetailName"),
                )
                summary.phone?.let { phone ->
                    Text(
                        text = phone,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            ShoppiSectionHeader(
                title = "Outstanding",
                modifier = Modifier.padding(top = ShoppiSpacing.medium),
            )
            OutstandingCard(summary = summary)
        }

        if (loaded.openInvoices.isNotEmpty()) {
            item {
                ShoppiSectionHeader(
                    title = "Open invoices",
                    modifier = Modifier.padding(top = ShoppiSpacing.medium),
                )
            }
            item {
                ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
                        loaded.openInvoices.forEachIndexed { index, invoice ->
                            if (index > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(vertical = ShoppiSpacing.small),
                                )
                            }
                            OpenInvoiceRow(invoice = invoice)
                        }
                    }
                }
            }
        }

        item {
            Column(
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.medium),
            ) {
                if (loaded.canReceivePayment) {
                    ShoppiButton(
                        text = "Receive payment",
                        onClick = { onOpenReceive(partyId) },
                        modifier = Modifier.fillMaxWidth().testTag("ledgerReceiveButton"),
                    )
                }
                ShoppiOutlinedButton(
                    text = "Statement",
                    onClick = { onOpenStatement(partyId) },
                    modifier = Modifier.fillMaxWidth().testTag("ledgerStatementButton"),
                )
                if (loaded.canEditOpeningDebt) {
                    ShoppiOutlinedButton(
                        text = "Edit opening debt",
                        onClick = { onEditOpeningDebt(partyId) },
                        modifier = Modifier.fillMaxWidth().testTag("ledgerEditOpeningDebtButton"),
                    )
                }
            }
        }

        item {
            ShoppiSectionHeader(
                title = "History",
                modifier = Modifier.padding(top = ShoppiSpacing.medium),
            )
            if (showImportBanner) {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.small)
                        .testTag("ledgerImportBanner"),
                ) {
                    Text(
                        text = LEDGER_IMPORT_BANNER_TEXT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(ShoppiSpacing.medium),
                    )
                }
            }
        }

        val refresh = historyItems.loadState.refresh
        when {
            refresh is LoadState.Loading && historyItems.itemCount == 0 -> {
                item {
                    ShoppiLoadingState(
                        message = "Loading history...",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            refresh is LoadState.Error && historyItems.itemCount == 0 -> {
                item {
                    ShoppiErrorState(
                        title = "Failed to load history",
                        message = "The history could not be loaded. Please try again.",
                        onRetry = { historyItems.refresh() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            historyItems.itemCount == 0 -> {
                item {
                    ShoppiEmptyState(
                        title = "No history yet",
                        message = "No sales or receipts for this customer yet.",
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ledgerHistoryEmpty"),
                    )
                }
            }
            else -> {
                items(
                    count = historyItems.itemCount,
                    key = historyItems.itemKey { it.id },
                    contentType = historyItems.itemContentType { row ->
                        when (row) {
                            is LedgerSaleHistoryRow -> "ledgerSaleRow"
                            is LedgerReceiptHistoryRow -> "ledgerReceiptRow"
                        }
                    },
                ) { index ->
                    when (val row = historyItems[index]) {
                        is LedgerSaleHistoryRow -> {
                            LedgerSaleHistoryRowView(
                                row = row,
                                onOpenInvoice = onOpenInvoice,
                            )
                        }
                        is LedgerReceiptHistoryRow -> {
                            LedgerReceiptHistoryRowView(
                                row = row,
                                onOpenReceipt = onOpenReceipt,
                            )
                        }
                        null -> Unit
                    }
                }
            }
        }

        val append = historyItems.loadState.append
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
                        onRetry = { historyItems.retry() },
                    )
                }
            }
            append is LoadState.NotLoading &&
                append.endOfPaginationReached && historyItems.itemCount > 0 -> {
                item {
                    ShoppiPaginationFooter(state = ShoppiPaginationState.EndReached)
                }
            }
        }
    }
}

/**
 * Outstanding card mirroring the parties customer-detail
 * composition: Opening due / Invoice due / Total outstanding
 * rows from the summary, then the opening date·note lines when
 * stored (`"Opening balance as of $date"` and the note, parties
 * rendering).
 */
@Composable
private fun OutstandingCard(
    summary: CustomerDebtSummary,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier.padding(ShoppiSpacing.large),
        ) {
            OutstandingRow(
                label = "Opening due",
                amountPaise = summary.openingDuePaise,
                amountTestTag = "ledgerOpeningDue",
            )
            OutstandingRow(
                label = "Invoice due",
                amountPaise = summary.invoiceDebtPaise,
                amountTestTag = "ledgerInvoiceDue",
            )
            HorizontalDivider()
            OutstandingRow(
                label = "Total outstanding",
                amountPaise = summary.totalDebtPaise,
                amountTestTag = "ledgerOutstandingTotal",
                emphasized = true,
            )
            if (summary.openingBalanceDate != null || summary.openingBalanceNote != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ledgerOpeningLine"),
                ) {
                    summary.openingBalanceDate?.let { date ->
                        Text(
                            text = "Opening balance as of $date",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    summary.openingBalanceNote?.let { note ->
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OutstandingRow(
    label: String,
    amountPaise: Long,
    amountTestTag: String,
    emphasized: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = if (emphasized) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.bodyMedium
            },
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = formatLedgerPaise(amountPaise),
            style = if (emphasized) {
                MaterialTheme.typography.titleMedium
            } else {
                MaterialTheme.typography.bodyLarge
            },
            fontFamily = FontFamily.Monospace,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.testTag(amountTestTag),
        )
    }
}

/** One open invoice (web outstanding row): number, date, Total / Paid / Due amounts. */
@Composable
private fun OpenInvoiceRow(
    invoice: LedgerOpenInvoice,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        modifier = modifier
            .fillMaxWidth()
            .testTag("ledgerOpenInvoice-" + invoice.invoiceId)
            .padding(vertical = ShoppiSpacing.small),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = invoice.invoiceNo,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = formatLedgerDate(invoice.dateIso),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OpenInvoiceAmount(
            label = "Total",
            amountPaise = invoice.grandTotalPaise,
            testTag = "ledgerOpenInvoiceTotal-" + invoice.invoiceId,
        )
        OpenInvoiceAmount(
            label = "Paid",
            amountPaise = invoice.paidPaise,
            testTag = "ledgerOpenInvoicePaid-" + invoice.invoiceId,
        )
        OpenInvoiceAmount(
            label = "Due",
            amountPaise = invoice.duePaise,
            emphasized = true,
            testTag = "ledgerOpenInvoiceDue-" + invoice.invoiceId,
        )
    }
}

@Composable
private fun OpenInvoiceAmount(
    label: String,
    amountPaise: Long,
    testTag: String,
    emphasized: Boolean = false,
) {
    Column(horizontalAlignment = Alignment.End) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = formatLedgerPaise(amountPaise),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.testTag(testTag),
        )
    }
}

/**
 * Sale history row (web parity): invoice number, date, grand
 * total, the derived status badge when present, the due amount
 * when due > 0 and not imported, and the `Imported` badge for
 * reference-only imported rows (which never carry dues/status,
 * Dv7). Taps through to the invoice detail.
 */
@Composable
private fun LedgerSaleHistoryRowView(
    row: LedgerSaleHistoryRow,
    onOpenInvoice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(
        onClick = { onOpenInvoice(row.id) },
        modifier = modifier
            .fillMaxWidth()
            .testTag("historyRow-" + row.id),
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
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = formatLedgerDate(row.dateIso),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = formatLedgerPaise(row.grandTotalPaise),
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                )
                if (row.imported) {
                    ShoppiBadge(
                        text = "Imported",
                        tone = ShoppiBadgeTone.Neutral,
                        modifier = Modifier
                            .padding(top = ShoppiSpacing.extraSmall)
                            .testTag("historyImported-" + row.id),
                    )
                } else {
                    row.paymentStatus?.let { status ->
                        ShoppiBadge(
                            text = ledgerStatusLabel(status),
                            tone = ledgerStatusTone(status),
                            leadingIcon = ledgerStatusIcon(status),
                            modifier = Modifier
                                .padding(top = ShoppiSpacing.extraSmall)
                                .testTag("historyStatus-" + row.id),
                        )
                    }
                    if (row.duePaise > 0L) {
                        Text(
                            text = formatLedgerPaise(row.duePaise) + " due",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(top = ShoppiSpacing.extraSmall)
                                .testTag("historyDue-" + row.id),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Receipt history row (web parity): receipt number, date,
 * amount, mode (omitted when blank), note when present, and the
 * allocation labels joined `"Applied to …"`. Taps through to
 * the receipt detail.
 */
@Composable
private fun LedgerReceiptHistoryRowView(
    row: LedgerReceiptHistoryRow,
    onOpenReceipt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(
        onClick = { onOpenReceipt(row.id) },
        modifier = modifier
            .fillMaxWidth()
            .testTag("historyRow-" + row.id),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.medium),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = row.receiptNo,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = formatLedgerDate(row.dateIso),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = formatLedgerPaise(row.amountPaise),
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (row.paymentMode.isNotBlank()) {
                Text(
                    text = row.paymentMode,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
                )
            }
            row.note?.takeIf { it.isNotBlank() }?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
                )
            }
            if (row.allocations.isNotEmpty()) {
                Text(
                    text = "Applied to " + row.allocations.joinToString(", ") { it.label },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = ShoppiSpacing.extraSmall)
                        .testTag("historyApplied-" + row.id),
                )
            }
        }
    }
}
