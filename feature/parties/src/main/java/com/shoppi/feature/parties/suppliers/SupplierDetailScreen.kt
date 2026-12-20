package com.shoppi.feature.parties.suppliers

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.purchase.PurchaseOrderListItem
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDestructiveButton
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSectionHeader
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.SupplierPerformanceMetrics
import com.shoppi.model.purchase.formatPurchaseOrderAmount
import com.shoppi.model.purchase.formatPurchaseOrderDate
import com.shoppi.model.purchase.formatPurchaseOrderDateMillis
import com.shoppi.model.purchase.label
import java.util.Locale

private const val EMPTY_VALUE = "\u2014"

/** Web SupplierLinkedItems cap (SupplierDetailSections.tsx MAX_LINKED). */
const val SUPPLIER_LINKED_ITEMS_SHOWN = 10

/**
 * Performance card formats (web SupplierPerformance.tsx:93-102):
 * avg lead time 0dp half-up ("{x} days"), percents 1dp, em-dash when
 * the metric has no basis. Locale.US pins the decimal separator.
 */
internal fun formatSupplierAvgLeadTime(days: Double): String =
    String.format(Locale.US, "%.0f days", days)

internal fun formatSupplierPercent(percent: Double?): String =
    percent?.let { String.format(Locale.US, "%.1f%%", it) } ?: EMPTY_VALUE

/**
 * Supplier detail pane (spec section 5.2, web
 * SupplierDetailSheet.tsx + SupplierDetailSections.tsx): header
 * name + Active/Inactive status line, the web field grid with
 * em-dash empties ("Name (code)" state line, "Nd" lead time,
 * notes only when present), and the Linked Items section over
 * the any-status universe (count, first 10 rows with the
 * supplier badge variant, "View all in catalog" when count > 10).
 * Actions: Edit / Deactivate|Activate / Delete (admin only),
 * each wired only when its handler is set - no dead buttons.
 * Confirm dialogs render from [confirm] state (delete copy
 * carries the fresh linked-item recount; the purchase-history
 * branch offers Deactivate instead). After Linked Items, the M16
 * rider sections render when supplied: Order History (latest 10,
 * hidden at zero orders, rows not tappable - web parity) and
 * Performance (hidden when [performance] is null; the web
 * not-enough-data copy under 3 received orders).
 */
@Composable
fun SupplierDetailScreen(
    supplier: SupplierListItem?,
    linkedItems: List<StockItemEntity>,
    loading: Boolean,
    error: String?,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
    canManageSuppliers: Boolean = false,
    canDeleteSupplier: Boolean = false,
    onEdit: (() -> Unit)? = null,
    onDeactivate: (() -> Unit)? = null,
    onActivate: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onViewAllInCatalog: () -> Unit = {},
    confirm: SupplierConfirmUi? = null,
    onConfirm: () -> Unit = {},
    onConfirmDismiss: () -> Unit = {},
    onDeactivateInstead: () -> Unit = {},
    orderHistory: List<PurchaseOrderListItem> = emptyList(),
    orderHistoryTotalCount: Int = 0,
    performance: SupplierPerformanceMetrics? = null,
) {
    if (supplier == null) {
        if (loading) {
            ShoppiLoadingState(
                message = "Loading...",
                modifier = modifier.fillMaxSize().testTag("supplierDetailLoading"),
            )
        } else if (error != null) {
            Column(modifier = modifier.fillMaxSize().padding(ShoppiSpacing.large)) {
                DetailHeaderRow(onClose = onClose) {
                    Text(
                        text = "Supplier details",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("supplierDetailError"),
                )
            }
        }
        return
    }

    val context = LocalContext.current
    val addressLine = listOfNotNull(
        supplier.address?.takeIf { it.isNotBlank() },
        supplier.city?.takeIf { it.isNotBlank() },
    ).joinToString(", ").ifEmpty { EMPTY_VALUE }
    val stateLine: String = when {
        !supplier.state.isNullOrBlank() && !supplier.stateCode.isNullOrBlank() ->
            "${supplier.state} (${supplier.stateCode})"
        !supplier.state.isNullOrBlank() -> supplier.state ?: EMPTY_VALUE
        !supplier.stateCode.isNullOrBlank() -> supplier.stateCode ?: EMPTY_VALUE
        else -> EMPTY_VALUE
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = ShoppiSpacing.large),
    ) {
        DetailHeaderRow(onClose = onClose) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = supplier.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("supplierDetailName"),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.padding(top = ShoppiSpacing.small),
                ) {
                    Text(
                        text = if (supplier.isActive) "Active supplier" else "Inactive supplier",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("supplierDetailStatusLine"),
                    )
                    ShoppiBadge(
                        text = if (supplier.isActive) "Active" else "Inactive",
                        tone = if (supplier.isActive) {
                            com.shoppi.designsystem.components.ShoppiBadgeTone.Success
                        } else {
                            com.shoppi.designsystem.components.ShoppiBadgeTone.Neutral
                        },
                        modifier = Modifier
                            .testTag("supplierDetailStatusBadge")
                            .semantics(mergeDescendants = true) {},
                    )
                }
            }
        }

        ShoppiSectionHeader(title = "Details")

        DetailRow(
            label = "Contact Person",
            value = supplier.contactPerson ?: EMPTY_VALUE,
            valueTestTag = "supplierDetailContact",
        )
        DetailRow(
            label = "Email",
            value = supplier.email ?: EMPTY_VALUE,
            valueTestTag = "supplierDetailEmail",
            onClick = supplier.email?.let { email ->
                {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$email")),
                        )
                    } catch (e: ActivityNotFoundException) {
                        // No mail app on this device: the row stays readable.
                    }
                }
            },
        )
        DetailRow(
            label = "Phone",
            value = supplier.phone ?: EMPTY_VALUE,
            valueTestTag = "supplierDetailPhone",
            mono = true,
            onClick = supplier.phone?.let { phone ->
                {
                    try {
                        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                    } catch (e: ActivityNotFoundException) {
                        // No dialer on this device: the row stays readable.
                    }
                }
            },
        )
        DetailRow(
            label = "Status",
            value = if (supplier.isActive) "Active" else "Inactive",
            valueTestTag = "supplierDetailStatus",
        )
        DetailRow(
            label = "Address",
            value = addressLine,
            valueTestTag = "supplierDetailAddress",
        )
        DetailRow(
            label = "State",
            value = stateLine,
            valueTestTag = "supplierDetailState",
        )
        DetailRow(
            label = "GSTIN",
            value = supplier.gstin ?: EMPTY_VALUE,
            valueTestTag = "supplierDetailGstin",
            mono = true,
        )
        DetailRow(
            label = "Payment Terms",
            value = supplier.paymentTerms ?: EMPTY_VALUE,
            valueTestTag = "supplierDetailPaymentTerms",
        )
        DetailRow(
            label = "Lead Time",
            value = supplier.leadTimeDays?.let { "${it}d" } ?: EMPTY_VALUE,
            valueTestTag = "supplierDetailLeadTime",
            mono = true,
        )
        DetailRow(
            label = "Minimum Order Qty",
            value = supplier.minOrderQtyMilli
                ?.let(::formatSupplierStockQuantity) ?: EMPTY_VALUE,
            valueTestTag = "supplierDetailMinOrderQty",
            mono = true,
        )
        supplier.notes?.takeIf { it.isNotBlank() }?.let { notes ->
            DetailRow(
                label = "Notes",
                value = notes,
                valueTestTag = "supplierDetailNotes",
            )
        }

        // Actions (web sheet order: delete affordance when admin,
        // edit when manageable; deactivate/activate is its own
        // confirm here rather than only inside the delete dialog).
        val showEdit = canManageSuppliers && onEdit != null
        val showDeactivate = canManageSuppliers && onDeactivate != null
        val showActivate = canManageSuppliers && onActivate != null
        val showDelete = canDeleteSupplier && onDelete != null
        if (showEdit || showDeactivate || showActivate || showDelete) {
            Column(
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.large),
            ) {
                if (showEdit) {
                    ShoppiButton(
                        text = "Edit",
                        onClick = onEdit,
                        modifier = Modifier.fillMaxWidth().testTag("editSupplierButton"),
                    )
                }
                if (showDeactivate) {
                    ShoppiOutlinedButton(
                        text = "Deactivate",
                        onClick = onDeactivate,
                        modifier = Modifier.fillMaxWidth().testTag("deactivateSupplierButton"),
                    )
                }
                if (showActivate) {
                    ShoppiOutlinedButton(
                        text = "Activate",
                        onClick = onActivate,
                        modifier = Modifier.fillMaxWidth().testTag("activateSupplierButton"),
                    )
                }
                if (showDelete) {
                    ShoppiDestructiveButton(
                        text = "Delete",
                        onClick = onDelete,
                        modifier = Modifier.fillMaxWidth().testTag("deleteSupplierButton"),
                    )
                }
            }
        }

        ShoppiSectionHeader(
            title = "Linked Items (${linkedItems.size})",
            modifier = Modifier.padding(top = ShoppiSpacing.large),
        )
        if (linkedItems.isEmpty()) {
            Text(
                text = "No items from this supplier",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ShoppiSpacing.medium)
                    .testTag("supplierLinkedItemsEmpty"),
            )
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.fillMaxWidth(),
            ) {
                linkedItems.take(SUPPLIER_LINKED_ITEMS_SHOWN).forEach { item ->
                    ShoppiCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("linkedItem-${item.id}"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(ShoppiSpacing.medium)
                                .testTag("linkedItemRow"),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.testTag("linkedItemName-${item.id}"),
                                )
                                Text(
                                    text = item.sku,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("linkedItemSku-${item.id}"),
                                )
                            }
                            Text(
                                text = "${formatSupplierStockQuantity(item.currentStockMilli)} ${item.unit}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.testTag("linkedItemStock-${item.id}"),
                            )
                            SupplierStockBadge(
                                currentMilli = item.currentStockMilli,
                                reorderMilli = item.reorderPointMilli,
                                modifier = Modifier
                                    .testTag("linkedItemBadge-${item.id}")
                                    .semantics(mergeDescendants = true) {},
                            )
                        }
                    }
                }
                if (linkedItems.size > SUPPLIER_LINKED_ITEMS_SHOWN) {
                    ShoppiButton(
                        text = "View all in catalog",
                        onClick = onViewAllInCatalog,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.small)
                            .testTag("viewAllInCatalogButton"),
                    )
                }
            }
        }

        // Supplier rider (M16 Task 10, web SupplierOrderHistory.tsx
        // content parity in native card layout): latest 10 POs, rows
        // deliberately NOT tappable (web parity - no navigation).
        if (orderHistoryTotalCount > 0) {
            ShoppiSectionHeader(
                title = "Order History ($orderHistoryTotalCount)",
                modifier = Modifier.padding(top = ShoppiSpacing.large),
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.fillMaxWidth(),
            ) {
                orderHistory.forEach { item ->
                    ShoppiCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("supplierOrderHistoryRow-${item.id}"),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                            modifier = Modifier.padding(ShoppiSpacing.medium),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                            ) {
                                Text(
                                    text = item.poNumber,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier
                                        .testTag("supplierOrderHistoryPoNumber-${item.id}"),
                                )
                                ShoppiBadge(
                                    text = item.status.label,
                                    tone = supplierPurchaseOrderStatusTone(item.status),
                                    modifier = Modifier
                                        .testTag("supplierOrderHistoryStatus-${item.id}")
                                        .semantics(mergeDescendants = true) {},
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                Text(
                                    text = formatPurchaseOrderAmount(item.totalCostPaise),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier
                                        .testTag("supplierOrderHistoryTotal-${item.id}"),
                                )
                            }
                            Text(
                                text = "${item.itemCount} items",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .testTag("supplierOrderHistoryItems-${item.id}"),
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Expected " +
                                        formatPurchaseOrderDate(item.expectedDeliveryDateIso),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .testTag("supplierOrderHistoryExpected-${item.id}"),
                                )
                                Text(
                                    text = "Created " +
                                        formatPurchaseOrderDateMillis(item.createdAtMillis),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .testTag("supplierOrderHistoryCreated-${item.id}"),
                                )
                            }
                        }
                    }
                }
                if (orderHistoryTotalCount > SUPPLIER_ORDER_HISTORY_SHOWN) {
                    Text(
                        text = "Showing $SUPPLIER_ORDER_HISTORY_SHOWN of " +
                            "$orderHistoryTotalCount orders",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("supplierOrderHistoryFooter"),
                    )
                }
            }
        }

        // Performance (web SupplierPerformance.tsx): hidden at zero
        // POs (performance null); not-enough-data copy under 3
        // received; else the four metric cards in a 2x2 grid.
        performance?.let { metrics ->
            ShoppiSectionHeader(
                title = "Performance",
                modifier = Modifier.padding(top = ShoppiSpacing.large),
            )
            val avgLeadTimeDays = metrics.avgLeadTimeDays
            if (avgLeadTimeDays == null) {
                Text(
                    text = "Not enough data to calculate performance.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = ShoppiSpacing.medium)
                        .testTag("supplierPerformanceNotEnoughData"),
                )
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SupplierPerformanceMetricCard(
                            label = "Avg Lead Time",
                            value = formatSupplierAvgLeadTime(avgLeadTimeDays),
                            valueTestTag = "supplierPerformanceAvgLeadTime",
                            modifier = Modifier.weight(1f),
                        )
                        SupplierPerformanceMetricCard(
                            label = "Fulfillment Accuracy",
                            value = formatSupplierPercent(metrics.fulfillmentAccuracyPercent),
                            valueTestTag = "supplierPerformanceFulfillment",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SupplierPerformanceMetricCard(
                            label = "Received Orders",
                            value = metrics.receivedOrderCount.toString(),
                            valueTestTag = "supplierPerformanceReceived",
                            modifier = Modifier.weight(1f),
                        )
                        SupplierPerformanceMetricCard(
                            label = "On-Time Delivery",
                            value = formatSupplierPercent(metrics.onTimeRatePercent),
                            valueTestTag = "supplierPerformanceOnTime",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    // Confirm dialogs compose over the detail (state-owned).
    confirm?.let { dialog ->
        val message = buildString {
            append(supplierConfirmMessage(dialog.action, dialog.linkedItemCount))
            dialog.errorMessage?.let { error ->
                append("\n\n")
                append(error)
            }
        }
        // Web pin: the history-error branch swaps the dialog's
        // confirm action to Deactivate instead of Delete.
        ShoppiConfirmDialog(
            title = supplierConfirmTitle(dialog.action, supplier.name),
            message = message,
            confirmText = when {
                dialog.historyBlocked && !dialog.busy -> "Deactivate instead"
                dialog.busy && dialog.action == SupplierConfirmAction.DELETE -> "Deleting..."
                dialog.busy && dialog.action == SupplierConfirmAction.DEACTIVATE ->
                    "Deactivating..."
                dialog.busy -> "Activating..."
                else -> supplierConfirmButtonText(dialog.action)
            },
            onConfirm = if (dialog.historyBlocked && !dialog.busy) {
                onDeactivateInstead
            } else {
                onConfirm
            },
            onDismiss = onConfirmDismiss,
            destructive = dialog.action == SupplierConfirmAction.DELETE && !dialog.historyBlocked,
            modifier = Modifier.testTag("supplierConfirmDialog"),
        )
    }
}

/** DS badge tones per PO status (PO list precedent, web status classes). */
private fun supplierPurchaseOrderStatusTone(status: PurchaseOrderStatus): ShoppiBadgeTone =
    when (status) {
        PurchaseOrderStatus.SUBMITTED -> ShoppiBadgeTone.Warning
        PurchaseOrderStatus.RECEIVED -> ShoppiBadgeTone.Success
        PurchaseOrderStatus.CANCELLED -> ShoppiBadgeTone.Neutral
    }

@Composable
private fun SupplierPerformanceMetricCard(
    label: String,
    value: String,
    valueTestTag: String,
    modifier: Modifier = Modifier,
) {
    ShoppiCard(modifier = modifier) {
        Column(modifier = Modifier.padding(ShoppiSpacing.medium)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .padding(top = ShoppiSpacing.extraSmall)
                    .testTag(valueTestTag),
            )
        }
    }
}

@Composable
private fun DetailHeaderRow(
    onClose: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        modifier = Modifier.fillMaxWidth().padding(bottom = ShoppiSpacing.small),
    ) {
        content()
        if (onClose != null) {
            ShoppiIconButton(
                icon = ShoppiIcons.Close,
                contentDescription = "Close supplier details",
                onClick = onClose,
                modifier = Modifier.testTag("supplierDetailCloseButton"),
            )
        }
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    valueTestTag: String,
    mono: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = ShoppiSpacing.small)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            color = if (onClick != null) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier
                .testTag(valueTestTag)
                .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        )
    }
}