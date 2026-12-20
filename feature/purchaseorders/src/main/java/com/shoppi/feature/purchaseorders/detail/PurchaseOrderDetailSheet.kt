package com.shoppi.feature.purchaseorders.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiDestructiveButton
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.designsystem.theme.ShoppiStockHealthy
import com.shoppi.model.Quantity
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.formatPurchaseOrderAmount
import com.shoppi.model.purchase.formatPurchaseOrderDate
import com.shoppi.model.purchase.formatPurchaseOrderDateMillis
import com.shoppi.model.purchase.isExpectedOverdue
import com.shoppi.model.purchase.label
import com.shoppi.model.purchase.lineReceivedPercent
import kotlinx.coroutines.delay
import java.time.LocalDate

/** How long the cancel outcome snackbar stays up (sheet-local). */
private const val MESSAGE_VISIBLE_MILLIS = 4_000L

/**
 * Purchase-order detail sheet (M16 Task 7, spec Dv5/Dv9/Dv10,
 * web content parity `PurchaseOrderDetailSheet.tsx` +
 * `PurchaseOrderDetailSections.tsx` + `POStatusActions.tsx`;
 * presentation is the native DS adaptive sheet, no web layout
 * copied): PO number + status, supplier, created / expected
 * (overdue emphasis for submitted-overdue orders), received /
 * cancelled timestamps when present, notes when present; Lines
 * with per-line received progress; order total; Receipt History
 * newest-first as assembled by the repository.
 *
 * Actions are staged honestly: Cancel remaining renders iff
 * the state says so (`canManage &&
 * canCancelPurchaseOrder(status)`), Edit renders iff
 * `canManage && canEditPurchaseOrder(status, hasReceipts)`
 * (Task 8), and Receive renders iff
 * `canManage && canReceivePurchaseOrder(status)` (Task 9).
 * Print (Task 12) renders whenever the detail is loaded —
 * web shows Print unconditionally, with no manage/status
 * gate — and opens the document preview sheet over this
 * detail (closing it returns here).
 *
 * The cancel confirm is a plain M3 [AlertDialog], not
 * `ShoppiConfirmDialog`: the DS dialog dismisses synchronously
 * after confirm, but web await semantics close the dialog only
 * on success, so the confirm button here launches the cancel
 * and the dialog closes from state once it succeeds. A failure
 * additionally renders inside the dialog (top window), and the
 * outcome snackbar is a bottom overlay over the weighted scroll
 * viewport — never a sequential sibling a long detail can
 * squeeze to zero height (fix round 1, review Critical).
 *
 * Timestamps discipline (Task 1 review pin): epoch-millis values
 * (created/received/cancelled, receipt dates) render through
 * [formatPurchaseOrderDateMillis]; the date-only expected value
 * through [formatPurchaseOrderDate]. Quantities render through
 * `Quantity(milli).formatTrimmed()`, money through
 * [formatPurchaseOrderAmount].
 */
@Composable
fun PurchaseOrderDetailSheet(
    state: PurchaseOrderDetailUiState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onOpenCancelConfirm: () -> Unit,
    onDismissCancelConfirm: () -> Unit,
    onConfirmCancel: () -> Unit,
    onConsumeMessage: (Long) -> Unit,
    onEdit: (PurchaseOrder) -> Unit,
    onReceive: (PurchaseOrder) -> Unit,
    onPrint: (PurchaseOrder) -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiAdaptiveSheet(
        onDismiss = onDismiss,
        modifier = modifier.testTag("purchaseOrderDetailSheet"),
    ) {
        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ShoppiIconButton(
                icon = ShoppiIcons.Close,
                contentDescription = "Close purchase order details",
                onClick = onDismiss,
                modifier = Modifier.testTag("purchaseOrderDetailCloseButton"),
            )
        }
        // Fix round 1 (review Critical): the scroll viewport gets
        // weight(1f) and the snackbar is a bottom overlay in the
        // same Box, so a long detail can never squeeze/clip the
        // toast to zero height (the sequential-column layout did
        // exactly that — semantics pins passed on an invisible
        // node). The overlay is anchored to the sheet viewport,
        // above the scroll content.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                when (state) {
                    PurchaseOrderDetailUiState.Loading -> {
                        ShoppiLoadingState(
                            message = "Loading purchase order\u2026",
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    PurchaseOrderDetailUiState.NotFound -> {
                        ShoppiEmptyState(
                            title = "Purchase order not found",
                            message = "This purchase order may have been deleted.",
                            icon = ShoppiIcons.Assignment,
                        )
                    }
                    is PurchaseOrderDetailUiState.Error -> {
                        ShoppiErrorState(
                            title = "Couldn't load purchase order",
                            message = state.message,
                            onRetry = onRetry,
                        )
                    }
                    is PurchaseOrderDetailUiState.Loaded -> {
                        PurchaseOrderDetailContent(
                            state = state,
                            onOpenCancelConfirm = onOpenCancelConfirm,
                            onEdit = onEdit,
                            onReceive = onReceive,
                            onPrint = onPrint,
                        )
                    }
                }
            }

            val loaded = state as? PurchaseOrderDetailUiState.Loaded
            val message = loaded?.message
            if (message != null) {
                LaunchedEffect(message.id) {
                    delay(MESSAGE_VISIBLE_MILLIS)
                    onConsumeMessage(message.id)
                }
                ShoppiSnackbar(
                    text = message.text,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium)
                        .testTag("purchaseOrderDetailSnackbar"),
                )
            }
        }
    }

    val loaded = state as? PurchaseOrderDetailUiState.Loaded
    if (loaded != null && loaded.showCancelConfirm) {
        PurchaseOrderCancelDialog(
            state = loaded,
            onDismissCancelConfirm = onDismissCancelConfirm,
            onConfirmCancel = onConfirmCancel,
        )
    }
}

@Composable
private fun PurchaseOrderDetailContent(
    state: PurchaseOrderDetailUiState.Loaded,
    onOpenCancelConfirm: () -> Unit,
    onEdit: (PurchaseOrder) -> Unit,
    onReceive: (PurchaseOrder) -> Unit,
    onPrint: (PurchaseOrder) -> Unit,
) {
    val order = state.purchaseOrder
    // Derived from the local date at composition time and
    // recomputed on every recomposition — but nothing schedules
    // a recomposition at midnight itself, so overdue emphasis
    // can lag a day boundary until the next recomposition
    // (scroll, state change, dismissal/reopen) refreshes it.
    val todayKey = LocalDate.now().toString()
    val overdue = order.status == PurchaseOrderStatus.SUBMITTED &&
        isExpectedOverdue(order.expectedDeliveryDateIso, todayKey)

    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        Column {
            Text(
                text = order.poNumber,
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.testTag("purchaseOrderDetailTitle"),
            )
            Text(
                text = "Purchase order details",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            ShoppiBadge(
                text = order.status.label,
                tone = purchaseOrderStatusTone(order.status),
                modifier = Modifier.testTag("purchaseOrderDetailStatus"),
            )
            if (overdue) {
                ShoppiBadge(
                    text = "Overdue",
                    tone = ShoppiBadgeTone.Error,
                    modifier = Modifier.testTag("purchaseOrderDetailOverdue"),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            // Print whenever loaded (web parity, Task 12): no
            // manage/status gate.
            ShoppiButton(
                text = "Print",
                onClick = { onPrint(order) },
                modifier = Modifier.testTag("purchaseOrderPrintButton"),
            )
            if (state.canEditRemaining) {
                ShoppiButton(
                    text = "Edit",
                    onClick = { onEdit(order) },
                    modifier = Modifier.testTag("purchaseOrderEditButton"),
                )
            }
            if (state.canReceiveRemaining) {
                ShoppiButton(
                    text = "Receive",
                    onClick = { onReceive(order) },
                    modifier = Modifier.testTag("purchaseOrderReceiveButton"),
                )
            }
            if (state.canCancelRemaining) {
                ShoppiDestructiveButton(
                    text = "Cancel remaining",
                    onClick = onOpenCancelConfirm,
                    modifier = Modifier.testTag("purchaseOrderCancelButton"),
                )
            }
        }

        Column {
            Text(
                text = "Supplier",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = order.supplierName.ifEmpty { "\u2014" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.testTag("purchaseOrderDetailSupplier"),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Created",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = formatPurchaseOrderDateMillis(order.createdAtMillis),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("purchaseOrderDetailCreated"),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Expected delivery",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = formatPurchaseOrderDate(order.expectedDeliveryDateIso),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (overdue) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.testTag("purchaseOrderDetailExpected"),
                )
            }
        }

        order.receivedAtMillis?.let { receivedAt ->
            DetailField(
                label = "Received",
                value = formatPurchaseOrderDateMillis(receivedAt),
                valueTag = "purchaseOrderDetailReceived",
            )
        }
        order.cancelledAtMillis?.let { cancelledAt ->
            DetailField(
                label = "Cancelled",
                value = formatPurchaseOrderDateMillis(cancelledAt),
                valueTag = "purchaseOrderDetailCancelled",
            )
        }
        order.notes?.takeIf { it.isNotEmpty() }?.let { notes ->
            DetailField(
                label = "Notes",
                value = notes,
                valueTag = "purchaseOrderDetailNotes",
            )
        }

        HorizontalDivider()

        PurchaseOrderLinesSection(order = order)

        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Total: ",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = formatPurchaseOrderAmount(order.totalCostPaise),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("purchaseOrderDetailTotal"),
            )
        }

        HorizontalDivider()

        PurchaseOrderReceiptsSection(order = order)

        Spacer(modifier = Modifier.height(ShoppiSpacing.medium))
    }
}

@Composable
private fun DetailField(label: String, value: String, valueTag: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag(valueTag),
        )
    }
}

/** Web `PurchaseOrderDetailSections.tsx:28-75` content, native layout. */
@Composable
private fun PurchaseOrderLinesSection(order: PurchaseOrder) {
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        Text(
            text = "Line Items (${order.items.size})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        order.items.forEach { line ->
            PurchaseOrderLineCard(line = line)
        }
    }
}

@Composable
private fun PurchaseOrderLineCard(line: PurchaseOrderLine) {
    val percent = lineReceivedPercent(line)
    val barColor = when {
        percent >= 100 -> ShoppiStockHealthy
        percent > 0 -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    ShoppiCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Column {
                Text(
                    text = line.itemName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = listOfNotNull(
                        line.sku?.takeIf { it.isNotBlank() },
                        line.modelNo?.takeIf { it.isNotBlank() },
                    ).joinToString(" \u00b7 ").ifEmpty { "\u2014" },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("purchaseOrderLineSubtitle-" + line.id),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    color = barColor,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("purchaseOrderLineProgress-" + line.id),
                )
                if (percent >= 100) {
                    Icon(
                        imageVector = ShoppiIcons.Check,
                        contentDescription = null,
                        tint = ShoppiStockHealthy,
                        modifier = Modifier.size(ShoppiSpacing.large),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                LineStat(
                    label = "Ordered",
                    value = Quantity(line.quantityOrderedMilli).formatTrimmed(),
                    valueTag = "purchaseOrderLineOrdered-" + line.id,
                    modifier = Modifier.weight(1f),
                )
                LineStat(
                    label = "Received",
                    value = Quantity(line.quantityReceivedMilli).formatTrimmed(),
                    valueTag = "purchaseOrderLineReceived-" + line.id,
                    modifier = Modifier.weight(1f),
                )
                LineStat(
                    label = "Remaining",
                    value = Quantity(line.remainingMilli).formatTrimmed(),
                    valueTag = "purchaseOrderLineRemaining-" + line.id,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                LineStat(
                    label = "Unit cost",
                    value = formatPurchaseOrderAmount(line.unitCostPaise),
                    valueTag = "purchaseOrderLineUnitCost-" + line.id,
                    modifier = Modifier.weight(1f),
                )
                LineStat(
                    label = "Line total",
                    value = formatPurchaseOrderAmount(line.lineTotalPaise),
                    valueTag = "purchaseOrderLineTotal-" + line.id,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun LineStat(
    label: String,
    value: String,
    valueTag: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.testTag(valueTag),
        )
    }
}

/** Web `PurchaseOrderDetailSections.tsx:77-131` content, native layout. */
@Composable
private fun PurchaseOrderReceiptsSection(order: PurchaseOrder) {
    val lineNameById = order.items.associate { it.id to it.itemName }
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        Text(
            text = "Receipt History (${order.receipts.size})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (order.receipts.isEmpty()) {
            Text(
                text = "No receipts yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            order.receipts.forEach { receipt ->
                ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(ShoppiSpacing.medium),
                        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Receipt #${receipt.receiptNumber}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = formatPurchaseOrderDateMillis(
                                        receipt.createdAtMillis,
                                    ) + " \u00b7 Voucher " +
                                        (receipt.voucherNo ?: "\u2014"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = formatPurchaseOrderAmount(receipt.totalAmountPaise),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        receipt.lines.forEach { line ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(
                                    ShoppiSpacing.small,
                                ),
                            ) {
                                Text(
                                    text = lineNameById[line.purchaseOrderItemId] ?: "Item",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "\u00d7 " +
                                        Quantity(line.quantityMilli).formatTrimmed() +
                                        " \u00b7 " +
                                        formatPurchaseOrderAmount(line.lineTotalPaise),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        receipt.notes?.takeIf { it.isNotEmpty() }?.let { notes ->
                            Text(
                                text = notes,
                                style = MaterialTheme.typography.bodySmall,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Cancel confirmation (web `POStatusActions.tsx:65-89`, spec
 * Dv5 copy verbatim): closes only on success — the caller keeps
 * [PurchaseOrderDetailUiState.Loaded.showCancelConfirm] set
 * while the cancel is in flight or failed.
 */
@Composable
private fun PurchaseOrderCancelDialog(
    state: PurchaseOrderDetailUiState.Loaded,
    onDismissCancelConfirm: () -> Unit,
    onConfirmCancel: () -> Unit,
) {
    val order = state.purchaseOrder
    AlertDialog(
        onDismissRequest = {
            if (!state.cancelling) onDismissCancelConfirm()
        },
        modifier = Modifier.testTag("purchaseOrderCancelDialog"),
        title = { Text(text = "Cancel remaining on " + order.poNumber + "?") },
        text = {
            Column {
                Text(
                    text = if (state.hasReceipts) {
                        "Some stock has already been received. The remaining " +
                            "quantities will be cancelled. Received stock, " +
                            "receipts, and vouchers stay as they are. " +
                            "This cannot be undone."
                    } else {
                        "Nothing has been received yet. This will cancel the " +
                            "purchase order and its remaining quantities. " +
                            "This cannot be undone."
                    },
                )
                // Fix round 1 (review Critical): the dialog is a
                // separate top window over the sheet, so a failed
                // cancel's message must also surface inside it —
                // the sheet snackbar behind the dialog is not
                // visible user feedback.
                state.message
                    ?.takeIf { !it.isCancelSuccess }
                    ?.let { failure ->
                        Spacer(modifier = Modifier.height(ShoppiSpacing.small))
                        Text(
                            text = failure.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("purchaseOrderCancelError"),
                        )
                    }
            }
        },
        confirmButton = {
            ShoppiDestructiveButton(
                text = "Confirm Cancel",
                onClick = onConfirmCancel,
                enabled = !state.cancelling,
                modifier = Modifier.testTag("purchaseOrderCancelConfirmButton"),
            )
        },
        dismissButton = {
            ShoppiTextButton(
                text = "Keep Order",
                onClick = onDismissCancelConfirm,
                enabled = !state.cancelling,
                modifier = Modifier.testTag("purchaseOrderCancelDismissButton"),
            )
        },
        shape = MaterialTheme.shapes.large,
    )
}

/** DS badge tones per PO status (mirrors the list screen mapping). */
private fun purchaseOrderStatusTone(status: PurchaseOrderStatus): ShoppiBadgeTone =
    when (status) {
        PurchaseOrderStatus.SUBMITTED -> ShoppiBadgeTone.Warning
        PurchaseOrderStatus.RECEIVED -> ShoppiBadgeTone.Success
        PurchaseOrderStatus.CANCELLED -> ShoppiBadgeTone.Neutral
    }
