package com.shoppi.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.shoppi.data.settings.CategoryWithCount
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDestructiveButton
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiListItem
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.feature.settings.CategoryEditorState
import com.shoppi.feature.settings.SettingsEvent
import com.shoppi.feature.settings.SettingsUiState

/**
 * Categories section (web CategoryManager.tsx parity): empty copy and the
 * "N categories" count line mirror the web; rows show the name (truncated
 * past 50 chars like the web) plus the honest repository item count
 * ("0 items" until M8 items exist). Add/Edit open the adaptive-sheet
 * editor (bottom sheet compact, side panel expanded - the M7 production
 * host for ShoppiAdaptiveSheet); blank/duplicate errors come from the
 * repository result verbatim and keep the sheet open. Delete (inside the
 * editor, since the locked icon set has no trash glyph) asks through the
 * destructive confirm dialog with web CategoryManager.tsx copy: linked
 * items become uncategorized (or none are linked). The repository really
 * reassigns linked stock items and custom presets to Uncategorized in the
 * same transaction, so claiming no unlinking would be wrong.
 */
@Composable
fun CategoriesSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    val categories = state.categories
    val editor = state.categoryEditor

    if (categories.isEmpty() && editor == null) {
        ShoppiEmptyState(
            title = "No categories yet",
            message = "Categories help organize your inventory items.",
            icon = ShoppiIcons.Inventory2,
            actionText = "Add Category",
            onAction = { onEvent(SettingsEvent.CategoryAddPressed) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("categoriesEmptyState"),
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "${categories.size} categories",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("categoriesCount"),
                )
                ShoppiButton(
                    text = "Add Category",
                    onClick = { onEvent(SettingsEvent.CategoryAddPressed) },
                    leadingIcon = ShoppiIcons.Add,
                    modifier = Modifier.testTag("addCategoryButton"),
                )
            }

            ShoppiCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("categoriesCard"),
            ) {
                Column {
                    categories.forEachIndexed { index, item ->
                        CategoryRow(
                            item = item,
                            onClick = {
                                onEvent(SettingsEvent.CategoryEditPressed(item.category.id))
                            },
                        )
                        if (index < categories.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (editor != null) {
        CategoryEditorSheet(editor = editor, onEvent = onEvent)
    }

    val deleteTarget = state.categoryDeleteTarget
    if (deleteTarget != null) {
        ShoppiConfirmDialog(
            title = "Delete \"${displayCategoryName(deleteTarget.category.name)}\"?",
            message = run {
                val base = categoryDeleteDescription(deleteTarget.itemCount)
                state.categoryDeleteError?.let { error -> base + "\n\n" + error } ?: base
            },
            confirmText = "Delete",
            onConfirm = { onEvent(SettingsEvent.CategoryDeleteConfirmed) },
            onDismiss = { onEvent(SettingsEvent.CategoryDeleteDismissed) },
            destructive = true,
            modifier = Modifier.testTag("categoryDeleteDialog"),
        )
    }
}

@Composable
private fun CategoryRow(
    item: CategoryWithCount,
    onClick: () -> Unit,
) {
    ShoppiListItem(
        title = displayCategoryName(item.category.name),
        trailingText = categoryItemCountText(item.itemCount),
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("categoryRow-${item.category.id}"),
    )
}

@Composable
private fun CategoryEditorSheet(
    editor: CategoryEditorState,
    onEvent: (SettingsEvent) -> Unit,
) {
    ShoppiAdaptiveSheet(
        onDismiss = { onEvent(SettingsEvent.CategoryEditorDismissed) },
    ) {
        val editingId = editor.editingCategoryId
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                text = if (editingId == null) "Add Category" else "Edit Category",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("categoryEditorTitle"),
            )
            ShoppiTextField(
                value = editor.draftName,
                onValueChange = { onEvent(SettingsEvent.CategoryNameChanged(it)) },
                label = "Category name",
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("categoryNameField"),
                isError = editor.error != null,
                supportingText = editor.error,
                placeholder = "Category name…",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { onEvent(SettingsEvent.CategorySavePressed) },
                ),
            )
            ShoppiButton(
                text = if (editor.saving) "Saving…" else "Save",
                onClick = { onEvent(SettingsEvent.CategorySavePressed) },
                enabled = !editor.saving,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("saveCategoryButton"),
            )
            ShoppiTextButton(
                text = "Cancel",
                onClick = { onEvent(SettingsEvent.CategoryEditorDismissed) },
                modifier = Modifier.testTag("cancelCategoryButton"),
            )
            if (editingId != null) {
                ShoppiDestructiveButton(
                    text = "Delete category",
                    onClick = { onEvent(SettingsEvent.CategoryDeletePressed(editingId)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("deleteCategoryButton"),
                )
            }
        }
    }
}

/** Web row truncation (CategoryManager.tsx:122): past 50 chars shows "…". */
private fun displayCategoryName(name: String): String =
    if (name.length > 50) name.slice(0 until 50) + "…" else name

/** Web badge count text (CategoryManager.tsx:123). */
private fun categoryItemCountText(count: Int): String =
    if (count == 1) "1 item" else "$count items"

/** Web delete-dialog description (CategoryManager.tsx:157-160). */
private fun categoryDeleteDescription(count: Int): String {
    val linked = if (count > 0) {
        "${categoryItemCountText(count)} use this category — they will become uncategorized."
    } else {
        "This category has no linked items."
    }
    return "$linked This action cannot be undone."
}
