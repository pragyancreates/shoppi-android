package com.shoppi.model.party

import java.util.Locale

data class SupplierLookupEntry(
    val id: String,
    val name: String,
    val isActive: Boolean,
)

data class SupplierResolution(
    val id: String?,
    val warning: String?,
)

private fun normalize(value: String): String = value.trim().lowercase(Locale.ROOT)

/**
 * Resolve a supplier name (from CSV import) to a supplier id.
 *
 * Matching is trim/case-insensitive against active suppliers only. An empty
 * value means "no supplier" and is never a warning. An unknown name or an
 * inactive-only match resolves to null with a warning, so "no supplier" is
 * always an explicit outcome rather than a silent guess.
 *
 * Ported from web `src/lib/item-supplier.ts` (`resolveSupplierId`).
 */
fun resolveSupplierId(suppliers: List<SupplierLookupEntry>, value: String): SupplierResolution {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return SupplierResolution(id = null, warning = null)

    val needle = normalize(trimmed)
    val matches = suppliers.filter { normalize(it.name) == needle }
    val active = matches.filter { it.isActive }
    // Distinct active suppliers sharing this name are ambiguous: never guess.
    if (active.map { it.id }.toSet().size > 1) {
        return SupplierResolution(
            id = null,
            warning = "Supplier \"$trimmed\" is ambiguous (multiple active suppliers share this name). Saving without a supplier.",
        )
    }
    active.firstOrNull()?.let { return SupplierResolution(id = it.id, warning = null) }
    if (matches.isNotEmpty()) {
        return SupplierResolution(
            id = null,
            warning = "Supplier \"$trimmed\" is inactive. Saving without a supplier.",
        )
    }
    return SupplierResolution(
        id = null,
        warning = "Supplier \"$trimmed\" was not found. Saving without a supplier.",
    )
}