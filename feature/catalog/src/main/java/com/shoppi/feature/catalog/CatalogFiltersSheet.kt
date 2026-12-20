package com.shoppi.feature.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.model.catalog.StockStatusFilter
import com.shoppi.model.party.SupplierLookupEntry

/** Category dropdown option; the null option is web "All Groups / Categories". */
internal data class CategoryOption(val category: CategoryEntity?) {
    val label: String get() = category?.name ?: "All Groups / Categories"
}

/** Brand dropdown option; the null option is web "All Brands". */
internal data class BrandOption(val brand: String?) {
    val label: String get() = brand ?: "All Brands"
}

/** Web STATUS_OPTIONS labels (CatalogFilters.tsx:24-29). */
internal fun stockStatusLabel(status: StockStatusFilter): String = when (status) {
    StockStatusFilter.ALL -> "All Status"
    StockStatusFilter.IN_STOCK -> "In Stock"
    StockStatusFilter.LOW -> "Low Stock"
    StockStatusFilter.OUT -> "Out of Stock"
}

@Composable
internal fun CategoryDropdown(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = remember(state.categories) {
        listOf(CategoryOption(null)) + state.categories.map { CategoryOption(it) }
    }
    val selected = CategoryOption(
        state.categories.firstOrNull { it.id == state.filters.categoryId },
    )
    ShoppiDropdownField(
        value = selected,
        onSelect = { option -> onEvent(CatalogEvent.CategorySelected(option.category?.id)) },
        options = options,
        optionLabel = { it.label },
        label = "Category",
        modifier = modifier.testTag("categoryFilterField"),
    )
}

@Composable
internal fun BrandDropdown(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = remember(state.brands) {
        listOf(BrandOption(null)) + state.brands.map { BrandOption(it) }
    }
    val selected = BrandOption(state.filters.brand)
    ShoppiDropdownField(
        value = selected,
        onSelect = { option -> onEvent(CatalogEvent.BrandSelected(option.brand)) },
        options = options,
        optionLabel = { it.label },
        label = "Brand",
        modifier = modifier.testTag("brandFilterField"),
    )
}

/** Web CatalogFilters supplier dropdown: all suppliers, null = All Suppliers. */
internal data class SupplierOption(
    val supplier: SupplierLookupEntry?,
    val labelOverride: String? = null,
) {
    val label: String get() = labelOverride ?: supplier?.name ?: "All Suppliers"
}

@Composable
internal fun SupplierDropdown(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = remember(state.suppliers) {
        listOf(SupplierOption(null)) + state.suppliers.map { SupplierOption(it) }
    }
    val selectedId = state.filters.supplierId
    val selected = if (selectedId == null) {
        SupplierOption(null)
    } else {
        state.suppliers.firstOrNull { it.id == selectedId }
            ?.let { SupplierOption(it) }
            // An active filter whose supplier is no longer in the list
            // must not masquerade as "All Suppliers".
            ?: SupplierOption(null, "Selected supplier unavailable")
    }
    ShoppiDropdownField(
        value = selected,
        onSelect = { option -> onEvent(CatalogEvent.SupplierSelected(option.supplier?.id)) },
        options = options,
        optionLabel = { it.label },
        label = "Supplier",
        modifier = modifier.testTag("supplierFilterField"),
    )
}

@Composable
internal fun StatusDropdown(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiDropdownField(
        value = state.filters.stockStatus,
        onSelect = { status -> onEvent(CatalogEvent.StockStatusSelected(status)) },
        options = StockStatusFilter.entries,
        optionLabel = { stockStatusLabel(it) },
        label = "Status",
        modifier = modifier.testTag("statusFilterField"),
    )
}

/** Web "Clear Filters" ghost button, shown only with active filters. */
@Composable
internal fun CatalogClearFiltersButton(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.activeFilterCount > 0) {
        ShoppiTextButton(
            text = "Clear Filters",
            onClick = { onEvent(CatalogEvent.ClearAll) },
            modifier = modifier.testTag("clearFiltersButton"),
        )
    }
}

/**
 * Phone filter sheet (web mobile bottom sheet, CatalogFilters.tsx);
 * the DS adaptive sheet renders a bottom sheet below 600dp and a
 * side panel at tablet widths. Controls apply immediately, like web.
 */
@Composable
fun CatalogFiltersSheet(
    state: CatalogUiState,
    onEvent: (CatalogEvent) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ShoppiAdaptiveSheet(onDismiss = onDismiss, modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Filters",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            ShoppiIconButton(
                icon = ShoppiIcons.Close,
                contentDescription = "Close filters",
                onClick = onDismiss,
                modifier = Modifier.testTag("closeFiltersButton"),
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = ShoppiSpacing.medium),
        ) {
            CategoryDropdown(state = state, onEvent = onEvent)
            BrandDropdown(state = state, onEvent = onEvent)
            SupplierDropdown(state = state, onEvent = onEvent)
            StatusDropdown(state = state, onEvent = onEvent)
            CatalogClearFiltersButton(state = state, onEvent = onEvent)
        }
    }
}
