package com.shoppi.feature.catalog.csv

import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.catalog.CsvEngine
import java.math.BigDecimal

/**
 * Catalog CSV export (Plan 07 Task 10).
 *
 * Columns mirror web app.catalog.tsx csvColumns exactly:
 * Name, SKU, Model, Brand, Category (name), Supplier (name),
 * Quantity (= currentStock), Reorder Point, Unit Cost, Price,
 * Status (lifecycle) - visible/filtered rows only, snapshot owned
 * by the caller (CatalogRepository.visibleItems, T6). No HSN/GST/
 * Barcode/Unit/Preset columns: export-then-import round-trip is
 * lossy in web too (audit 04 section 8.2); no columns are added.
 *
 * Supplier cells resolve through the caller-provided
 * supplierNameById map (web app.catalog.tsx csvColumns accessor:
 * suppliers.find(s => s.id === i.supplierId)?.name ?? ""); a null
 * or unknown supplierId exports blank, never a fabricated name.
 * Money cells are plain rupee decimals (web prints the raw
 * rupee number); paise convert via movePointLeft(2) trimmed.
 */
internal val CATALOG_CSV_EXPORT_HEADERS: List<String> = listOf(
    "Name", "SKU", "Model", "Brand", "Category", "Supplier",
    "Quantity", "Reorder Point", "Unit Cost", "Price", "Status",
)

/** Web export filename prefix (app.catalog.tsx filename="shoppi-items"). */
internal const val CATALOG_CSV_EXPORT_PREFIX = "shoppi-items"

/** UTF-8 BOM prepended at write time (CSVExportButton.tsx). */
internal const val CATALOG_CSV_BOM = "\uFEFF"

/**
 * Build export rows (header first) for [items]. Category names come
 * from [categoryNameById] and supplier names from [supplierNameById]
 * (web resolves both via find, blank when unresolved).
 */
fun catalogExportRows(
    items: List<StockItemEntity>,
    categoryNameById: Map<String, String>,
    supplierNameById: Map<String, String>,
): List<List<String>> = catalogExportRowsSequence(items, categoryNameById, supplierNameById).toList()

fun catalogExportRowsSequence(
    items: List<StockItemEntity>,
    categoryNameById: Map<String, String>,
    supplierNameById: Map<String, String>,
): Sequence<List<String>> = sequence {
    yield(CATALOG_CSV_EXPORT_HEADERS)
    for (item in items) {
        yield(listOf(
            item.name,
            item.sku,
            item.modelNo ?: "",
            item.brand ?: "",
            categoryNameById[item.categoryId] ?: "",
            item.supplierId?.let { supplierNameById[it] } ?: "",
            formatCsvQuantity(item.currentStockMilli),
            formatCsvQuantity(item.reorderPointMilli),
            formatCsvMoney(item.costPricePaise),
            formatCsvMoney(item.sellingPricePaise),
            item.status,
        ))
    }
}

/** Full CSV text for [items] (CsvEngine.format; BOM added by writer). */
fun buildCatalogCsvText(
    items: List<StockItemEntity>,
    categoryNameById: Map<String, String>,
    supplierNameById: Map<String, String>,
): String = CsvEngine.format(catalogExportRows(items, categoryNameById, supplierNameById))

/** Milli-quantity as trimmed decimal (web prints the raw number). */
internal fun formatCsvQuantity(milli: Long): String =
    BigDecimal.valueOf(milli).movePointLeft(3).stripTrailingZeros().toPlainString()

/** Paise as trimmed rupee decimal (web prints the raw rupee number). */
internal fun formatCsvMoney(paise: Long): String =
    BigDecimal.valueOf(paise).movePointLeft(2).stripTrailingZeros().toPlainString()