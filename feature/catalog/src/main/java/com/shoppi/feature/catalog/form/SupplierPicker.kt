package com.shoppi.feature.catalog.form

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.shoppi.data.party.SupplierListItem
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.model.party.SupplierLookupEntry
import java.util.Locale

/** One picker row: raw select value, visible label, resolved supplier id. */
data class SupplierPickerOption(
    val rawValue: String,
    val label: String,
    val supplierId: String?,
)

/**
 * Preferred-supplier picker options (web SupplierSelect.tsx verbatim
 * semantics, M10 spec section 7.1): "No supplier" (empty raw value,
 * null id) first, then active suppliers name-asc, then a stored id
 * with no matching record as "Previous supplier" (never silently
 * falling back to "No supplier"), then the currently-selected
 * inactive supplier labelled "(inactive)". Inactive non-selected
 * suppliers are never offered, and no name is ever fabricated.
 */
fun supplierPickerOptions(
    suppliers: List<SupplierLookupEntry>,
    selectedId: String?,
): List<SupplierPickerOption> {
    val currentRecord = selectedId?.let { id -> suppliers.firstOrNull { it.id == id } }
    val options = mutableListOf(SupplierPickerOption("", "No supplier", null))
    options += suppliers
        .filter { it.isActive }
        .sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }, { it.id }))
        .map { SupplierPickerOption(it.id, it.name, it.id) }
    if (selectedId != null && currentRecord == null) {
        options += SupplierPickerOption(selectedId, "Previous supplier", selectedId)
    }
    if (currentRecord != null && !currentRecord.isActive) {
        options += SupplierPickerOption(
            currentRecord.id, currentRecord.name + " (inactive)", currentRecord.id,
        )
    }
    return options
}

/** Directory rows to picker/resolution entries (id/name/active only). */
fun List<SupplierListItem>.toSupplierLookupEntries(): List<SupplierLookupEntry> =
    map { SupplierLookupEntry(id = it.partyId, name = it.name, isActive = it.isActive) }

@Composable
fun SupplierPicker(
    suppliers: List<SupplierLookupEntry>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = remember(suppliers, selectedId) {
        supplierPickerOptions(suppliers, selectedId)
    }
    ShoppiDropdownField(
        value = options.firstOrNull { it.supplierId == selectedId },
        onSelect = { option -> onSelect(option.supplierId) },
        options = options,
        optionLabel = { it.label },
        label = "Preferred supplier",
        modifier = modifier,
        placeholder = "No supplier",
    )
}
