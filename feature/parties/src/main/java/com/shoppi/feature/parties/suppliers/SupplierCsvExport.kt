package com.shoppi.feature.parties.suppliers

import com.shoppi.data.party.SupplierListItem
import com.shoppi.model.Quantity
import com.shoppi.model.catalog.CsvEngine
import java.time.LocalDate

/**
 * Supplier CSV export (M10 Task 8, spec section 5.2 CSV + Dv4).
 *
 * Columns mirror web app.suppliers.tsx supplierCsvColumns verbatim;
 * the UTF-8 BOM and the shoppi-suppliers-{date}.csv filename mirror
 * web CSVExportButton.tsx, and cell escaping (formula guard + RFC
 * 4180 quoting, web lib/csv.ts escapeCsvCell) is reused from the
 * shared :core:model CsvEngine - never reimplemented here.
 *
 * Dv4 deliberate web quirk: export covers ALL suppliers of the
 * company, ignoring the directory search/status filter (web passes
 * data={suppliers} unfiltered to CSVExportButton). This function
 * therefore neither filters nor sorts: it preserves the caller input
 * order, and the screen passes state.allSuppliers.
 *
 * Min Order Qty: web carries numeric(15,3) as a JS number, so
 * String(number) drops trailing zeros (15.500 -> "15.5"). Android
 * stores milli; Quantity.format(3) trimmed reproduces that shape.
 */
internal val SUPPLIER_CSV_HEADERS: List<String> = listOf(
    "Name",
    "Contact Person",
    "Email",
    "Phone",
    "Address",
    "City",
    "State",
    "GSTIN",
    "Payment Terms",
    "Lead Time Days",
    "Min Order Qty",
    "Active",
    "Notes",
)

/** Web export filename prefix (app.suppliers.tsx filename="shoppi-suppliers"). */
internal const val SUPPLIER_CSV_EXPORT_PREFIX = "shoppi-suppliers"

/** UTF-8 BOM prepended at write time (CSVExportButton.tsx BOM const). */
internal const val SUPPLIER_CSV_BOM = "\uFEFF"

/**
 * Build export rows (header first) for [suppliers], in input order.
 * Stored nulls become blank cells (web accessors pass nulls through
 * escapeCsvCell, which renders them empty); lead null -> blank;
 * Active -> Yes/No (web isActive ? "Yes" : "No").
 */
fun supplierCsvRows(suppliers: List<SupplierListItem>): List<List<String>> = supplierCsvRowsSequence(suppliers).toList()

fun supplierCsvRowsSequence(suppliers: List<SupplierListItem>): Sequence<List<String>> = sequence {
    yield(SUPPLIER_CSV_HEADERS)
    for (supplier in suppliers) {
        yield(listOf(
            supplier.name,
            supplier.contactPerson ?: "",
            supplier.email ?: "",
            supplier.phone ?: "",
            supplier.address ?: "",
            supplier.city ?: "",
            supplier.state ?: "",
            supplier.gstin ?: "",
            supplier.paymentTerms ?: "",
            supplier.leadTimeDays?.toString() ?: "",
            supplier.minOrderQtyMilli?.let { formatSupplierMinOrderQty(it) } ?: "",
            if (supplier.isActive) "Yes" else "No",
            supplier.notes ?: "",
        ))
    }
}

/**
 * Full export bytes for [rows]: UTF-8 BOM + CsvEngine.format output
 * (the screen-side writer writes these bytes verbatim).
 */
fun supplierCsvBytes(rows: List<List<String>>): ByteArray =
    (SUPPLIER_CSV_BOM + CsvEngine.format(rows)).toByteArray(Charsets.UTF_8)

/** shoppi-suppliers-{yyyy-MM-dd}.csv for [date] (web filename rule). */
fun supplierCsvFileName(date: LocalDate): String =
    CsvEngine.exportFileName(SUPPLIER_CSV_EXPORT_PREFIX, date)

/**
 * Milli min-order quantity as a trimmed decimal: Quantity.format(3)
 * (numeric(15,3) scale) with trailing zeros dropped, matching the
 * web JS number rendering (15.000 -> "15", 15.500 -> "15.5").
 */
internal fun formatSupplierMinOrderQty(milli: Long): String {
    val formatted = Quantity(milli).format(3)
    return if ('.' in formatted) {
        formatted.trimEnd('0').trimEnd('.')
    } else {
        formatted
    }
}
