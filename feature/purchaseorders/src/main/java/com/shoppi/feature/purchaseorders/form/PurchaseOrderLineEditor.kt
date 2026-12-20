package com.shoppi.feature.purchaseorders.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.Quantity
import com.shoppi.model.purchase.PurchaseOrderFormLine
import com.shoppi.model.purchase.formatPurchaseOrderAmount
import com.shoppi.model.purchase.purchaseOrderLineTotalPaise
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import java.math.BigDecimal

/**
 * PO lines editor (M16 Task 8, spec Dv10; web
 * `PurchaseOrderLineEditor.tsx` content, native layout): the
 * item picker on top (adds/increments — no "New item" shortcut,
 * Dv13), then one card per line with item name + sku/model,
 * quantity and unit-cost text fields (live-parsed into the VM's
 * milli/paise state; see the VM text adapters for the sentinel
 * mapping), the live line total, and a remove button. The
 * grand total (stored-consistent sum of rounded lines, Dv7)
 * closes the block when lines exist.
 *
 * Field text is sheet-local per line (seeded from the VM value,
 * re-synced when the VM value changes while the field is not
 * focused — picker increments — and normalized on blur).
 */
@Composable
fun PurchaseOrderLineEditor(
    lines: List<PurchaseOrderFormLine>,
    itemDisplays: Map<String, ItemDisplay>,
    totalPaise: Long,
    viewModel: PurchaseOrderFormViewModel,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    barcodeDetector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        modifier = modifier,
    ) {
        Text(
            text = "Items *",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )

        PurchaseOrderItemPicker(
            viewModel = viewModel,
            onItemPicked = { item -> viewModel.onAddItem(item) },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            barcodeDetector = barcodeDetector,
            cameraAccessProvider = cameraAccessProvider,
        )

        if (lines.isEmpty()) {
            Text(
                text = "Search or scan a code to add an item.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ShoppiSpacing.small)
                    .testTag("purchaseOrderLinesEmptyHint"),
            )
        } else {
            lines.forEachIndexed { index, line ->
                PurchaseOrderLineCard(
                    line = line,
                    index = index,
                    display = itemDisplays[line.id],
                    enabled = enabled,
                    onQuantityTextChange = viewModel::onQuantityTextChange,
                    onUnitCostTextChange = viewModel::onUnitCostTextChange,
                    onRemoveLine = viewModel::onRemoveLine,
                )
            }

            Row(
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Total: ",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = formatPurchaseOrderAmount(totalPaise),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("purchaseOrderFormTotal"),
                )
            }
        }
    }
}

@Composable
private fun PurchaseOrderLineCard(
    line: PurchaseOrderFormLine,
    index: Int,
    display: ItemDisplay?,
    enabled: Boolean,
    onQuantityTextChange: (String, String) -> Unit,
    onUnitCostTextChange: (String, String) -> Unit,
    onRemoveLine: (String) -> Unit,
) {
    ShoppiCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = display?.name ?: "Item",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.testTag("purchaseOrderLineName-" + index),
                    )
                    Text(
                        // Web: known item -> sku + model suffix
                        // (or the no-model suffix whenever the
                        // model is absent); unknown -> itemId
                        // (PurchaseOrderLineEditor.tsx:109-110).
                        text = display?.let { known ->
                            (known.sku?.takeIf { it.isNotBlank() } ?: line.itemId) +
                                (known.modelNo?.takeIf { it.isNotBlank() }
                                    ?.let { " \u00b7 $it" }
                                    ?: " \u00b7 No model number")
                        } ?: line.itemId,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("purchaseOrderLineSubtitle-" + index),
                    )
                }
                ShoppiIconButton(
                    icon = ShoppiIcons.Close,
                    contentDescription = "Remove line item",
                    onClick = { onRemoveLine(line.id) },
                    enabled = enabled,
                    modifier = Modifier
                        .testTag("purchaseOrderLineRemove-" + index),
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                verticalAlignment = Alignment.Top,
            ) {
                QuantityLineField(
                    line = line,
                    index = index,
                    enabled = enabled,
                    onTextChange = { text -> onQuantityTextChange(line.id, text) },
                    modifier = Modifier.weight(1f),
                )
                UnitCostLineField(
                    line = line,
                    index = index,
                    enabled = enabled,
                    onTextChange = { text -> onUnitCostTextChange(line.id, text) },
                    modifier = Modifier.weight(1f),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Total",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        // The -1 unparseable-cost sentinel renders blank,
                        // never a negative line total.
                        text = if (line.unitCostPaise < 0L) {
                            ""
                        } else {
                            formatPurchaseOrderAmount(
                                purchaseOrderLineTotalPaise(
                                    line.quantityOrderedMilli,
                                    line.unitCostPaise,
                                ),
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.testTag("purchaseOrderLineTotal-" + index),
                    )
                }
            }
        }
    }
}

@Composable
private fun QuantityLineField(
    line: PurchaseOrderFormLine,
    index: Int,
    enabled: Boolean,
    onTextChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by remember(line.id) {
        mutableStateOf(Quantity(line.quantityOrderedMilli).formatTrimmed())
    }
    var focused by remember(line.id) { mutableStateOf(false) }
    LaunchedEffect(line.quantityOrderedMilli) {
        if (!focused) {
            text = Quantity(line.quantityOrderedMilli).formatTrimmed()
        }
    }
    ShoppiTextField(
        value = text,
        onValueChange = { value ->
            text = value
            onTextChange(value)
        },
        label = "Qty",
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
            .onFocusChanged { focusState ->
                focused = focusState.isFocused
                if (!focusState.isFocused) {
                    text = Quantity(line.quantityOrderedMilli).formatTrimmed()
                }
            }
            .testTag("purchaseOrderLineQty-" + index),
    )
}

@Composable
private fun UnitCostLineField(
    line: PurchaseOrderFormLine,
    index: Int,
    enabled: Boolean,
    onTextChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by remember(line.id) {
        mutableStateOf(unitCostTextFieldValue(line.unitCostPaise))
    }
    var focused by remember(line.id) { mutableStateOf(false) }
    LaunchedEffect(line.unitCostPaise) {
        if (!focused) {
            text = unitCostTextFieldValue(line.unitCostPaise)
        }
    }
    ShoppiTextField(
        value = text,
        onValueChange = { value ->
            text = value
            onTextChange(value)
        },
        label = "Unit cost",
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
            .onFocusChanged { focusState ->
                focused = focusState.isFocused
                if (!focusState.isFocused) {
                    text = unitCostTextFieldValue(line.unitCostPaise)
                }
            }
            .testTag("purchaseOrderLineCost-" + index),
    )
}

/**
 * Display text for a unit-cost value. `-1` is the unparseable-text
 * sentinel (validation reports "Unit cost cannot be negative.");
 * it renders blank instead of "-0.01" and is excluded from totals.
 */
internal fun unitCostTextFieldValue(paise: Long): String =
    if (paise < 0L) "" else paiseToRupeesText(paise)

/** Plain rupees text (no grouping/symbol) that round-trips the cost parser. */
private fun paiseToRupeesText(paise: Long): String =
    BigDecimal.valueOf(paise).movePointLeft(2).toPlainString()
