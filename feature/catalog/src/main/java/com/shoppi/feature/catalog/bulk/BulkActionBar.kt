package com.shoppi.feature.catalog.bulk

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.model.party.SupplierLookupEntry
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing

/**
 * Bulk partial-success toast text (web app.catalog.tsx
 * handleBulkUpdate): "Updated X of Y item(s); Z failed", plus
 * ". " + deduped messages joined with "; " when any exist. Android
 * ItemResult failures carry the messages the web surfaced as
 * per-item warnings; the composition is identical.
 */
internal fun bulkResultMessage(updated: Int, total: Int, messages: List<String>): String {
    val failed = total - updated
    val base = "Updated $updated of $total item" + (if (total == 1) "" else "s") +
        "; $failed failed"
    val warnings = messages.distinct().joinToString("; ")
    return if (warnings.isNotEmpty()) "$base. $warnings" else base
}

/**
 * Bulk action bar (web BulkActionBar.tsx): selected count, Category,
 * Supplier (active only, C8/M10 parity), Status, Print Labels and
 * Deselect All.
 *
 * Appearance animation is caller-owned (CatalogScreen wraps this in
 * AnimatedVisibility with ShoppiMotion tokens).
 */
@Composable
internal fun BulkActionBar(
    selectedCount: Int,
    busy: Boolean,
    onCategory: () -> Unit,
    onSupplier: () -> Unit,
    onStatus: () -> Unit,
    onPrintLabels: () -> Unit,
    onDeselectAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = ShoppiSpacing.small,
        modifier = modifier.testTag("bulkActionBar"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier
                .fillMaxWidth()
                .padding(ShoppiSpacing.medium),
        ) {
            Text(
                text = "$selectedCount item" + (if (selectedCount == 1) "" else "s") + " selected",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bulkCountText"),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShoppiOutlinedButton(
                    text = "Category",
                    onClick = onCategory,
                    enabled = !busy,
                    modifier = Modifier.testTag("bulkCategoryButton"),
                )
                ShoppiOutlinedButton(
                    text = "Supplier",
                    onClick = onSupplier,
                    enabled = !busy,
                    modifier = Modifier.testTag("bulkSupplierButton"),
                )
                ShoppiOutlinedButton(
                    text = "Status",
                    onClick = onStatus,
                    enabled = !busy,
                    modifier = Modifier.testTag("bulkStatusButton"),
                )
                ShoppiOutlinedButton(
                    text = "Print Labels",
                    onClick = onPrintLabels,
                    leadingIcon = ShoppiIcons.Print,
                    modifier = Modifier.testTag("bulkPrintButton"),
                )
                ShoppiTextButton(
                    text = "Deselect All",
                    onClick = onDeselectAll,
                    enabled = !busy,
                    modifier = Modifier.testTag("bulkDeselectButton"),
                )
            }
        }
    }
}

/** Web bulk status options (BulkActionBar.tsx STATUS_OPTIONS). */
internal val bulkStatusOptions: List<Pair<String, String>> = listOf(
    "active" to "Active",
    "discontinued" to "Discontinued",
    "archived" to "Archived",
)

/**
 * Bulk category picker (DS dialog; web uses an inline select).
 * Lists every live category including Uncategorized; tapping an
 * option applies immediately, mirroring the web select behaviour.
 */
@Composable
internal fun BulkCategoryDialog(
    categories: List<CategoryEntity>,
    onSelect: (CategoryEntity) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(text = "Category") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                categories.forEach { category ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = ShoppiSpacing.extraLarge * 2)
                            .clickable { onSelect(category) }
                            .testTag("bulkCategory-" + category.id)
                            .padding(vertical = ShoppiSpacing.small),
                    ) {
                        Text(
                            text = category.name,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            ShoppiTextButton(text = "Cancel", onClick = onDismiss)
        },
        shape = MaterialTheme.shapes.large,
    )
}

/**
 * Bulk supplier picker (web BulkActionBar onUpdateSupplier): only
 * ACTIVE suppliers, mirroring web `suppliers.filter(s => s.isActive)`.
 */
@Composable
internal fun BulkSupplierDialog(
    suppliers: List<SupplierLookupEntry>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(text = "Supplier") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                suppliers.filter { it.isActive }.forEach { supplier ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = ShoppiSpacing.extraLarge * 2)
                            .clickable { onSelect(supplier.id) }
                            .testTag("bulkSupplier-" + supplier.id)
                            .padding(vertical = ShoppiSpacing.small),
                    ) {
                        Text(text = supplier.name, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { ShoppiTextButton(text = "Cancel", onClick = onDismiss) },
        shape = MaterialTheme.shapes.large,
    )
}

/** Bulk status picker (Active / Discontinued / Archived, web labels). */
@Composable
internal fun BulkStatusDialog(
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(text = "Status") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            ) {
                bulkStatusOptions.forEach { (value, label) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = ShoppiSpacing.extraLarge * 2)
                            .clickable { onSelect(value) }
                            .testTag("bulkStatus-" + value)
                            .padding(vertical = ShoppiSpacing.small),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            ShoppiTextButton(text = "Cancel", onClick = onDismiss)
        },
        shape = MaterialTheme.shapes.large,
    )
}
