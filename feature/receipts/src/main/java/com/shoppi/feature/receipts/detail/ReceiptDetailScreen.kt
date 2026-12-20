package com.shoppi.feature.receipts.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDestructiveButton
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.receipts.list.ReceiptMediumBreakpoint
import com.shoppi.feature.receipts.list.formatReceiptDate
import com.shoppi.model.Money
import com.shoppi.model.receipt.DebtKind

/**
 * Receipt detail screen (M13 spec section 8): receipt number and
 * date, the customer snapshot (name/phone), the amount box with
 * mode/note rows when present, and the allocations table
 * (Applied to | Amount) with a Total applied footer. Invoice
 * allocation rows tap through [onOpenInvoice]; opening rows are
 * plain. Print / Share fires [onPrintReceipt] with the receipt
 * id (the host binds the M13 document preview in Task 9).
 * Reverse is visible only when the ViewModel reports the
 * REVERSE_RECEIPT right and confirms before reversing; a
 * successful reverse reports the restored summary once via
 * [onReversed] (host pops to the list and snackbars it) and a
 * failure renders in-sheet.
 */
@Composable
fun ReceiptDetailScreen(
    viewModel: ReceiptDetailViewModel,
    onPrintReceipt: (String) -> Unit,
    onOpenInvoice: (String) -> Unit,
    onReversed: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val detail = state.detail

    LaunchedEffect(state.reversedRestored) {
        state.reversedRestored?.let { restored ->
            onReversed(reverseSuccessMessage(restored))
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenPadding = if (maxWidth >= ReceiptMediumBreakpoint) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }
        when {
            state.loading && detail == null -> {
                ShoppiLoadingState(
                    message = "Loading receipt...",
                    modifier = Modifier.fillMaxSize().testTag("receiptDetailLoading"),
                )
            }
            state.notFound || detail == null -> {
                if (state.loadError != null) {
                    ShoppiErrorState(
                        title = "Failed to load receipt",
                        message = state.loadError.orEmpty(),
                        onRetry = { viewModel.retry() },
                        modifier = Modifier.fillMaxSize().testTag("receiptDetailLoadError"),
                    )
                } else {
                    ShoppiEmptyState(
                        title = "Receipt not found",
                        message = "This receipt may have been deleted.",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(screenPadding)
                            .testTag("receiptDetailNotFound"),
                    )
                }
            }
            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = screenPadding),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.medium),
                    ) {
                        ShoppiTextButton(
                            text = "Back",
                            onClick = onBack,
                            modifier = Modifier.testTag("receiptBackButton"),
                        )
                        Text(
                            text = detail.receiptNo,
                            style = MaterialTheme.typography.titleLarge,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ShoppiButton(
                            text = "Print / Share",
                            onClick = { onPrintReceipt(detail.id) },
                            leadingIcon = ShoppiIcons.Print,
                            modifier = Modifier
                                .padding(start = ShoppiSpacing.small)
                                .testTag("receiptPrintButton"),
                        )
                    }

                    Text(
                        text = formatReceiptDate(detail.receiptDateIso),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
                    )

                    if (state.reverseError != null) {
                        ShoppiCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = ShoppiSpacing.medium)
                                .testTag("receiptReverseError"),
                        ) {
                            Text(
                                text = state.reverseError.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(ShoppiSpacing.medium),
                            )
                        }
                    }

                    DetailSectionCard(
                        title = "Customer",
                        tag = "receiptCustomerBlock",
                    ) {
                        Text(
                            text = detail.partyName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (!detail.partyPhone.isNullOrBlank()) {
                            Text(
                                text = detail.partyPhone.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    DetailSectionCard(title = "Amount") {
                        Text(
                            text = "Amount received",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = Money(detail.amountPaise).formatInr(),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = ShoppiSpacing.small),
                        )
                        if (detail.paymentMode.isNotBlank()) {
                            DetailLabelRow(label = "Mode", value = detail.paymentMode)
                        }
                        if (!detail.note.isNullOrBlank()) {
                            DetailLabelRow(label = "Note", value = detail.note.orEmpty())
                        }
                    }

                    AllocationsCard(
                        detail = detail,
                        onOpenInvoice = onOpenInvoice,
                    )

                    if (state.canReverse) {
                        ShoppiDestructiveButton(
                            text = "Reverse receipt",
                            onClick = { viewModel.requestReverse() },
                            enabled = !state.reversing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = ShoppiSpacing.medium, bottom = ShoppiSpacing.large)
                                .testTag("reverseReceiptButton"),
                        )
                    } else {
                        Column(modifier = Modifier.padding(bottom = ShoppiSpacing.large)) {}
                    }
                }
            }
        }
    }

    if (state.showReverseConfirm) {
        ShoppiConfirmDialog(
            title = "Reverse receipt",
            message = "This receipt will be reversed and the amounts will be " +
                "restored to the outstanding dues. This cannot be undone.",
            confirmText = "Reverse receipt",
            onConfirm = { viewModel.confirmReverse() },
            onDismiss = { viewModel.dismissReverseConfirm() },
            modifier = Modifier.testTag("reverseConfirmDialog"),
            destructive = true,
        )
    }
}

@Composable
private fun AllocationsCard(
    detail: ReceiptDetail,
    onOpenInvoice: (String) -> Unit,
) {
    val totalApplied = detail.allocations.sumOf { it.amountPaise }
    DetailSectionCard(title = "Allocations") {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Applied to",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "Amount",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
        detail.allocations.forEachIndexed { index, allocation ->
            val label = if (allocation.kind == DebtKind.OPENING) {
                "Opening balance"
            } else {
                allocation.invoiceNo.orEmpty()
            }
            val invoiceId = allocation.invoiceId
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("receiptAllocRow-" + index)
                    .then(
                        if (invoiceId != null) {
                            Modifier.clickable { onOpenInvoice(invoiceId) }
                        } else {
                            Modifier
                        },
                    )
                    .padding(vertical = ShoppiSpacing.small),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (invoiceId != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = Money(allocation.amountPaise).formatInr(),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ShoppiSpacing.small)
                .testTag("receiptTotalApplied"),
        ) {
            Text(
                text = "Total applied",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = Money(totalApplied).formatInr(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun DetailLabelRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = ShoppiSpacing.small),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun DetailSectionCard(
    title: String,
    tag: String? = null,
    content: @Composable () -> Unit,
) {
    val tagged = if (tag != null) {
        Modifier.fillMaxWidth().padding(top = ShoppiSpacing.medium).testTag(tag)
    } else {
        Modifier.fillMaxWidth().padding(top = ShoppiSpacing.medium)
    }
    ShoppiCard(modifier = tagged) {
        Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = ShoppiSpacing.small),
            )
            content()
        }
    }
}
