package com.shoppi.feature.purchaseorders.form

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import com.shoppi.data.party.SupplierListItem
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.shoppiMinTouchTarget
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing

/**
 * Supplier combobox with inline create (M16 Task 8, spec Dv10;
 * web `PurchaseOrderSupplierCombobox.tsx` semantics, native M3
 * presentation): typing filters active suppliers by name
 * (contains, case-insensitive); an exact active name suppresses
 * the Create row; an exact inactive name keeps the query and
 * shows the verbatim inactive hint instead of Create; otherwise
 * `Create '<name>'` creates the supplier name-only through the
 * VM (SUPPLIERS gate inside `PartyRepository.createSupplier`)
 * and the new supplier becomes the selection. Enter picks the
 * first filtered supplier, or runs the same create path — never
 * a form submit. The field shows the selected supplier's name
 * whenever the query is empty (with a clear affordance), and
 * seeds the query from the selection on focus (web parity).
 */
@Composable
fun PurchaseOrderSupplierCombobox(
    suppliers: List<SupplierListItem>,
    selectedSupplierId: String,
    selectedSupplierName: String,
    creatingSupplier: Boolean,
    enabled: Boolean = true,
    onSupplierSelected: (String) -> Unit,
    onCreateSupplier: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    // An externally-driven selection change (inline create
    // success resolving through the VM, not just a tap-select)
    // ends the editing session like web's create/select success
    // (setQuery("") + setFocused(false),
    // PurchaseOrderSupplierCombobox.tsx:113-114): the panel
    // closes and the field shows the selected name.
    LaunchedEffect(selectedSupplierId) {
        query = ""
        focusManager.clearFocus()
    }

    val trimmed = query.trim()
    val selected = suppliers.firstOrNull { it.partyId == selectedSupplierId }
    val displayName = selected?.name ?: selectedSupplierName
    val filtered = if (trimmed.isEmpty()) {
        emptyList()
    } else {
        suppliers.filter {
            it.isActive && it.name.contains(trimmed, ignoreCase = true)
        }
    }
    val hasActiveExact = findActiveExactSupplier(trimmed, suppliers) != null
    val hasInactiveExact = findInactiveExactSupplier(trimmed, suppliers) != null
    // Web `showDropdown = focused && trimmed !== ""`: losing focus
    // closes the options panel. The field still shows the selected
    // supplier's name (or the typed query when nothing is selected),
    // so blurring never clears the selection.
    val showDropdown = focused && trimmed.isNotEmpty()

    fun select(supplierId: String) {
        onSupplierSelected(supplierId)
        query = ""
    }

    fun handleEnter() {
        if (!enabled || creatingSupplier || trimmed.isEmpty()) return
        val first = filtered.firstOrNull()
        if (first != null) {
            select(first.partyId)
            return
        }
        if (!hasActiveExact && !hasInactiveExact) {
            onCreateSupplier(trimmed)
        }
        // An inactive exact name keeps the typed query and hint.
    }

    Column(modifier = modifier) {
        ShoppiTextField(
            // Web inputValue: the typed query while focused (or
            // non-blank), else the selected supplier's name — an
            // emptied query stays empty while focused instead of
            // snapping back to the name.
            value = if (focused || trimmed.isNotEmpty()) query else displayName,
            onValueChange = { query = it },
            label = "Supplier",
            placeholder = "Search or create supplier",
            enabled = enabled && !creatingSupplier,
            trailingIcon = {
                if (selectedSupplierId.isNotBlank() && query.isEmpty()) {
                    IconButton(
                        onClick = { select("") },
                        modifier = Modifier.testTag("purchaseOrderSupplierClear"),
                    ) {
                        Icon(
                            imageVector = ShoppiIcons.Close,
                            contentDescription = "Clear supplier",
                        )
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { handleEnter() }),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focusState ->
                    focused = focusState.isFocused
                    if (focusState.isFocused && query.isEmpty() && displayName.isNotEmpty()) {
                        // Seed the query with the selection so
                        // filtering starts from it (web onFocus).
                        query = displayName
                    }
                }
                .testTag("purchaseOrderSupplierField"),
        )

        if (showDropdown) {
            ShoppiCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ShoppiSpacing.small),
            ) {
                Column(modifier = Modifier.padding(ShoppiSpacing.small)) {
                    filtered.forEach { supplier ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !creatingSupplier) {
                                    select(supplier.partyId)
                                }
                                .shoppiMinTouchTarget()
                                .padding(
                                    horizontal = ShoppiSpacing.small,
                                    vertical = ShoppiSpacing.medium,
                                )
                                .testTag("purchaseOrderSupplierOption-" + supplier.partyId),
                        ) {
                            Text(
                                text = supplier.name,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    if (!hasActiveExact && !hasInactiveExact) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    enabled = enabled && !creatingSupplier,
                                ) {
                                    onCreateSupplier(trimmed)
                                }
                                .shoppiMinTouchTarget()
                                .padding(
                                    horizontal = ShoppiSpacing.small,
                                    vertical = ShoppiSpacing.medium,
                                )
                                .testTag("purchaseOrderSupplierCreate"),
                        ) {
                            Text(
                                text = if (creatingSupplier) {
                                    "Creating supplier\u2026"
                                } else {
                                    "Create '" + trimmed + "'"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (hasInactiveExact) {
                        Text(
                            text = "That supplier is inactive. Reactivate it in " +
                                "Suppliers, or use a different name.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(
                                    horizontal = ShoppiSpacing.small,
                                    vertical = ShoppiSpacing.medium,
                                )
                                .testTag("purchaseOrderSupplierHint"),
                        )
                    }
                }
            }
        }
    }
}