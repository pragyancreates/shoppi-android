package com.shoppi.feature.catalog.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTabRow
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.designsystem.theme.ShoppiStockHealthyTextColor
import com.shoppi.designsystem.theme.ShoppiStockLowTextColor
import com.shoppi.designsystem.theme.ShoppiStockOutTextColor
import com.shoppi.feature.catalog.StockStatusPill
import com.shoppi.feature.catalog.hsnDisplayText
import com.shoppi.feature.catalog.modelDisplayText
import com.shoppi.feature.catalog.print.BarcodeLabelPreview
import com.shoppi.model.Money
import com.shoppi.model.catalog.Code128B
import com.shoppi.model.catalog.StockBadge
import com.shoppi.model.catalog.stockBadge

/** Detail price cell: rupees when > 0, else an em dash (web sheet). */
internal fun detailPriceText(paise: Long): String =
    if (paise > 0) Money(paise).formatInr().removeSuffix(".00") else "\u2014"

/** Lifecycle badge label/tone (web StatusBadge.tsx active/discontinued/archived). */
internal fun lifecycleBadge(status: String): Pair<String, ShoppiBadgeTone> = when (status) {
    "discontinued" -> "Discontinued" to ShoppiBadgeTone.Neutral
    "archived" -> "Archived" to ShoppiBadgeTone.Neutral
    else -> "Active" to ShoppiBadgeTone.Info
}

/**
 * Item detail pane (web ItemDetailSheet.tsx parity, native DS layout):
 * header with stock + lifecycle badges and Needs-details/Custom tags,
 * Overview/History tabs, quantity hero, web-parity grid (Model, Brand,
 * Stock Group = category, Supplier, HSN, Selling/Cost, Unit, Reorder
 * Threshold; no description/preset rows), and the barcode block with web
 * inline-edit semantics. Presented as the tablet second pane or the
 * phone full-screen destination by CatalogScreen. Edit/Archive are
 * edit-gated (web PermissionGate edit_item); the barcode preview bars
 * use the shared Task 11 print drawing, and the print action is the
 * onPrintLabel callback CatalogRoute wires to the Print Framework.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ItemDetailPane(
    item: StockItemEntity?,
    categoryName: String,
    supplierName: String? = null,
    movements: List<StockMovementEntity>,
    canEdit: Boolean,
    needsDetails: Boolean,
    isCustom: Boolean,
    isCustomArchived: Boolean,
    detailError: String?,
    adjustSheetOpen: Boolean,
    adjustFieldErrors: Map<String, String>,
    adjustError: String?,
    adjustBusy: Boolean,
    onClose: (() -> Unit)?,
    onEdit: (String) -> Unit,
    onArchiveConfirmed: () -> Unit,
    onBarcodeSave: (String) -> Unit,
    onAdjustRequested: () -> Unit,
    onAdjustSave: (String, String?) -> Unit,
    onAdjustDismiss: () -> Unit,
    onPrintLabel: (List<StockItemEntity>) -> Unit,
    modifier: Modifier = Modifier,
    nameModifier: Modifier = Modifier,
) {
    if (item == null) {
        ShoppiLoadingState(
            message = "Loading...",
            modifier = modifier.fillMaxSize().testTag("detailLoading"),
        )
        return
    }
    val itemId = item.id
    var tabIndex by remember(itemId) { mutableStateOf(0) }
    var archiveOpen by remember(itemId) { mutableStateOf(false) }
    var barcodeEditing by remember(itemId, item.barcode) { mutableStateOf(false) }
    var barcodeDraft by remember(itemId) { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize().testTag("itemDetailPane-" + itemId)) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.fillMaxWidth().padding(bottom = ShoppiSpacing.small),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("detailItemName-" + itemId).then(nameModifier),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    modifier = Modifier.padding(top = ShoppiSpacing.small),
                ) {
                    Box(
                        modifier = Modifier.testTag("detailStockBadge")
                            .semantics(mergeDescendants = true) {},
                    ) {
                        StockStatusPill(badge = stockBadge(item.currentStockMilli, item.reorderPointMilli))
                    }
                    val (lifecycleLabel, lifecycleTone) = lifecycleBadge(item.status)
                    Box(
                        modifier = Modifier.testTag("detailLifecycleBadge")
                            .semantics(mergeDescendants = true) {},
                    ) {
                        ShoppiBadge(text = lifecycleLabel, tone = lifecycleTone)
                    }
                    if (needsDetails) {
                        ShoppiBadge(text = "Needs details", tone = ShoppiBadgeTone.Warning, modifier = Modifier.testTag("detailNeedsBadge"))
                    }
                    if (isCustom) {
                        ShoppiBadge(
                            text = if (isCustomArchived) "Custom (archived)" else "Custom",
                            tone = if (isCustomArchived) ShoppiBadgeTone.Neutral else ShoppiBadgeTone.Info,
                        )
                    }
                }
            }
            if (canEdit) {
                ShoppiIconButton(
                    icon = ShoppiIcons.Edit,
                    contentDescription = "Edit",
                    onClick = { onEdit(itemId) },
                    modifier = Modifier.testTag("detailEditButton-" + itemId),
                )
                ShoppiIconButton(
                    icon = ShoppiIcons.Archive,
                    contentDescription = "Archive",
                    onClick = { archiveOpen = true },
                    modifier = Modifier.testTag("detailArchiveButton-" + itemId),
                )
            }
            if (onClose != null) {
                ShoppiIconButton(
                    icon = ShoppiIcons.Close,
                    contentDescription = "Close",
                    onClick = onClose,
                    modifier = Modifier.testTag("detailCloseButton"),
                )
            }
        }

        detailError?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("detailError").padding(bottom = ShoppiSpacing.small),
            )
        }

        ShoppiTabRow(
            tabs = listOf("Overview", "History"),
            selectedIndex = tabIndex,
            onSelect = { tabIndex = it },
            modifier = Modifier.testTag("detailTabs"),
        )

        if (tabIndex == 0) {
            Column(
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(top = ShoppiSpacing.large),
            ) {
                DetailQuantityHero(item = item)
                if (canEdit && item.isStockTracked) {
                    ShoppiOutlinedButton(
                        text = "Adjust stock",
                        onClick = onAdjustRequested,
                        modifier = Modifier.testTag("detailAdjustStockButton-" + itemId),
                    )
                }
                DetailGrid(item = item, categoryName = categoryName, supplierName = supplierName)
                BarcodeBlock(
                    item = item,
                    canEdit = canEdit,
                    editing = barcodeEditing,
                    draft = barcodeDraft,
                    onDraftChange = { barcodeDraft = it },
                    onStartEdit = { initial ->
                        barcodeDraft = initial
                        barcodeEditing = true
                    },
                    onCancelEdit = { barcodeEditing = false },
                    onSaveEdit = {
                        // Web BarcodeDisplay.saveEdit: the editor closes
                        // either way; only a non-empty trimmed value writes.
                        val trimmed = barcodeDraft.trim()
                        barcodeEditing = false
                        if (trimmed.isNotEmpty()) onBarcodeSave(trimmed)
                    },
                    onPrintLabel = onPrintLabel,
                )
            }
        } else {
            MovementTimeline(
                movements = movements,
                modifier = Modifier.fillMaxSize().padding(top = ShoppiSpacing.medium),
            )
        }
    }

    if (adjustSheetOpen) {
        AdjustStockSheet(
            itemName = item.name,
            currentStockMilli = item.currentStockMilli,
            unit = item.unit,
            fieldErrors = adjustFieldErrors,
            generalError = adjustError,
            busy = adjustBusy,
            onDismiss = onAdjustDismiss,
            onSave = onAdjustSave,
        )
    }

    if (archiveOpen) {
        ShoppiConfirmDialog(
            title = "Archive " + item.name + "?",
            message = "The item will be archived and hidden from the default view.",
            confirmText = "Archive",
            onConfirm = {
                archiveOpen = false
                onArchiveConfirmed()
            },
            onDismiss = { archiveOpen = false },
            modifier = Modifier.testTag("archiveConfirmDialog"),
        )
    }
}

@Composable
private fun DetailQuantityHero(item: StockItemEntity) {
    val badge = stockBadge(item.currentStockMilli, item.reorderPointMilli)
    val color = when (badge) {
        // Text-grade variants (M21 T3): the low-stock amber fails AA as
        // text even at headline size (2.48:1 < 3:1 large-text floor).
        StockBadge.IN -> ShoppiStockHealthyTextColor()
        StockBadge.LOW -> ShoppiStockLowTextColor()
        StockBadge.OUT -> ShoppiStockOutTextColor()
        StockBadge.NEGATIVE -> MaterialTheme.colorScheme.error
    }
    ShoppiCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth().padding(ShoppiSpacing.large),
        ) {
            Text(
                text = "Quantity on Hand",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = formatQuantityTrimmed(item.currentStockMilli),
                style = MaterialTheme.typography.headlineMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.testTag("detailQuantityHero"),
            )
            Text(
                text = item.unit,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DetailGrid(item: StockItemEntity, categoryName: String, supplierName: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        DetailGridRow(label = "Model Number", value = modelDisplayText(item), tag = "detailRowModel", mono = true)
        DetailGridRow(label = "Brand", value = item.brand?.takeIf { it.isNotBlank() } ?: "\u2014", tag = "detailRowBrand")
        DetailGridRow(label = "Stock Group", value = categoryName, tag = "detailRowCategory")
        // Supplier name resolved by the caller (inactive included);
        // missing/tombstoned renders as absence, never a fabricated
        // "Previous supplier" on this read-only surface (spec 7.2).
        DetailGridRow(
            label = "Supplier",
            value = supplierName?.takeIf { it.isNotBlank() } ?: "—",
            tag = "detailRowSupplier",
        )
        DetailGridRow(label = "HSN / SAC Code", value = hsnDisplayText(item), tag = "detailRowHsn", mono = true)
        DetailGridRow(label = "Selling Price", value = detailPriceText(item.sellingPricePaise), tag = "detailRowSellingPrice")
        DetailGridRow(label = "Cost Price", value = detailPriceText(item.costPricePaise), tag = "detailRowCostPrice")
        DetailGridRow(label = "Unit of Measure", value = item.unit, tag = "detailRowUnit")
        DetailGridRow(label = "Reorder Threshold", value = formatQuantityTrimmed(item.reorderPointMilli), tag = "detailRowReorder")
    }
}

@Composable
private fun DetailGridRow(label: String, value: String, tag: String, mono: Boolean = false) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            modifier = Modifier.testTag(tag),
        )
    }
}

@Composable
private fun BarcodeBlock(
    item: StockItemEntity,
    canEdit: Boolean,
    editing: Boolean,
    draft: String,
    onDraftChange: (String) -> Unit,
    onStartEdit: (String) -> Unit,
    onCancelEdit: () -> Unit,
    onSaveEdit: () -> Unit,
    onPrintLabel: (List<StockItemEntity>) -> Unit,
) {
    val barcode = item.barcode?.takeIf { it.isNotBlank() }
    ShoppiCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier.fillMaxWidth().padding(ShoppiSpacing.large),
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Barcode",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (canEdit && barcode != null && !editing) {
                    ShoppiIconButton(
                        icon = ShoppiIcons.Edit,
                        contentDescription = "Edit barcode",
                        onClick = { onStartEdit(barcode) },
                        modifier = Modifier.testTag("editBarcodeButton"),
                    )
                }
            }
            if (editing) {
                ShoppiTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    label = "Barcode",
                    placeholder = "Enter barcode value",
                    modifier = Modifier.fillMaxWidth().testTag("barcodeEditField"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
                    ShoppiIconButton(
                        icon = ShoppiIcons.Check,
                        contentDescription = "Save barcode",
                        onClick = onSaveEdit,
                        modifier = Modifier.testTag("barcodeSaveButton"),
                    )
                    ShoppiIconButton(
                        icon = ShoppiIcons.Close,
                        contentDescription = "Cancel barcode edit",
                        onClick = onCancelEdit,
                    )
                }
            } else if (barcode == null) {
                Text(
                    text = "No barcode assigned",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (canEdit) {
                    ShoppiOutlinedButton(
                        text = "Add Barcode",
                        onClick = { onStartEdit("") },
                        modifier = Modifier.testTag("addBarcodeButton"),
                    )
                }
            } else {
                if (Code128B.isPrintableBarcode(barcode)) {
                    BarcodeLabelPreview(
                        value = barcode,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                            .fillMaxWidth()
                            .height(56.dp)
                            .testTag("barcodePreviewCanvas"),
                    )
                }
                Text(
                    text = barcode,
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().testTag("barcodeValueText"),
                )
            }
            if (barcode != null && !editing) {
                ShoppiOutlinedButton(
                    text = "Print Label",
                    onClick = { onPrintLabel(listOf(item)) },
                    leadingIcon = ShoppiIcons.Print,
                    modifier = Modifier.testTag("printLabelButton"),
                )
            }
        }
    }
}
