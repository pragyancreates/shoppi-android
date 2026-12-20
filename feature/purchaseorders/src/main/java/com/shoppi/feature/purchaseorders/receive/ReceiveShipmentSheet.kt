package com.shoppi.feature.purchaseorders.receive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Quantity
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.ReceiveRequest
import com.shoppi.model.purchase.formatPurchaseOrderAmount
import kotlinx.coroutines.delay

/** How long a receive-local failure toast stays up (form precedent). */
private const val RECEIVE_MESSAGE_VISIBLE_MILLIS = 4_000L

/**
 * Partial-receive sheet (M16 Task 9, spec Dv6/Dv10 receive
 * portion; web content parity `ReceiveShipmentSheet.tsx`,
 * presentation native M3 — no web layout copied): per-line
 * quantity fields defaulting to each line's remaining
 * (zero-remaining lines disabled), unit cost + ordered /
 * received / remaining shown read-only, the live
 * `buildReceiveRequest` verdict (error text under the form, or
 * the receiving total), shipment notes, and the
 * "Confirm receipt" / "Receiving…" action — disabled while the
 * request is an error or a confirm is in flight.
 *
 * Failure discipline mirrors web await semantics: a repository
 * failure keeps the sheet open (dismissal is blocked while
 * submitting), shows the repository message under the form,
 * and toasts it via a bottom overlay over the weighted scroll
 * viewport (Task 7 clipped-toast lesson) — the VM retains the
 * idempotency key for the in-sheet retry.
 */
@Composable
fun ReceiveShipmentSheet(
    viewModel: ReceiveShipmentViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val state = uiState ?: return

    var message by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var messageSeq by remember { mutableLongStateOf(0L) }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            // Close is the nav host's signal (success toast +
            // detail reload); only failure toasts render here.
            if (event is ReceiveShipmentEvent.Toast) {
                messageSeq++
                message = messageSeq to event.message
            }
        }
    }

    val order = state.purchaseOrder
    val submitting = state.submitting

    ShoppiAdaptiveSheet(
        onDismiss = { if (!submitting) onDismiss() },
        modifier = modifier.testTag("purchaseOrderReceiveSheet"),
    ) {
        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ShoppiIconButton(
                icon = ShoppiIcons.Close,
                contentDescription = "Close receive shipment",
                onClick = onDismiss,
                enabled = !submitting,
                modifier = Modifier.testTag("purchaseOrderReceiveCloseButton"),
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            ) {
                Column {
                    Text(
                        text = "Receive shipment \u2014 " + order.poNumber,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("purchaseOrderReceiveTitle"),
                    )
                    Text(
                        text = "Enter how much of each remaining quantity " +
                            "you are receiving.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
                        modifier = Modifier.testTag("purchaseOrderReceiveSupplier"),
                    )
                }

                order.items.forEach { line ->
                    ReceiveLineCard(
                        line = line,
                        quantityText = state.quantityTexts[line.id]
                            ?: Quantity(line.remainingMilli).formatTrimmed(),
                        enabled = line.remainingMilli > 0 && !submitting,
                        onQuantityTextChange = { text ->
                            viewModel.onQuantityTextChange(line.id, text)
                        },
                    )
                }

                ShoppiTextField(
                    value = state.notes,
                    onValueChange = viewModel::onNotesChange,
                    label = "Shipment notes",
                    placeholder = "Optional notes about this shipment...",
                    enabled = !submitting,
                    singleLine = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("purchaseOrderReceiveNotesField"),
                )

                val failure = state.failureMessage
                val request = state.request
                when {
                    failure != null -> {
                        Text(
                            text = failure,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("purchaseOrderReceiveError"),
                        )
                    }
                    request is ReceiveRequest.Error -> {
                        Text(
                            text = request.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("purchaseOrderReceiveError"),
                        )
                    }
                    request is ReceiveRequest.Ok -> {
                        Row(
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Receiving total: ",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = formatPurchaseOrderAmount(request.totalPaise),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("purchaseOrderReceiveTotal"),
                            )
                        }
                    }
                }
            }

            val currentMessage = message
            if (currentMessage != null) {
                LaunchedEffect(currentMessage.first) {
                    delay(RECEIVE_MESSAGE_VISIBLE_MILLIS)
                    message = null
                }
                ShoppiSnackbar(
                    text = currentMessage.second,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium)
                        .testTag("purchaseOrderReceiveSnackbar"),
                )
            }
        }

        ShoppiButton(
            text = if (submitting) "Receiving\u2026" else "Confirm receipt",
            onClick = viewModel::confirm,
            enabled = state.request is ReceiveRequest.Ok && !submitting,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ShoppiSpacing.medium)
                .testTag("purchaseOrderReceiveConfirmButton"),
        )
    }
}

@Composable
private fun ReceiveLineCard(
    line: PurchaseOrderLine,
    quantityText: String,
    enabled: Boolean,
    onQuantityTextChange: (String) -> Unit,
) {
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
                        text = line.itemName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    val subtitle = listOfNotNull(
                        line.sku?.takeIf { it.isNotBlank() },
                        line.modelNo?.takeIf { it.isNotBlank() },
                    ).joinToString(" \u00b7 ")
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                ShoppiTextField(
                    value = quantityText,
                    onValueChange = onQuantityTextChange,
                    label = "Receiving",
                    enabled = enabled,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .width(128.dp)
                        .testTag("purchaseOrderReceiveQty-" + line.id),
                )
            }
            Text(
                text = "Ordered " + Quantity(line.quantityOrderedMilli).formatTrimmed() +
                    " \u00b7 Already received " +
                    Quantity(line.quantityReceivedMilli).formatTrimmed() +
                    " \u00b7 Remaining " + Quantity(line.remainingMilli).formatTrimmed(),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("purchaseOrderReceiveLineInfo-" + line.id),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Unit cost ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = formatPurchaseOrderAmount(line.unitCostPaise),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.testTag("purchaseOrderReceiveUnitCost-" + line.id),
                )
            }
        }
    }
}
