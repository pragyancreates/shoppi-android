package com.shoppi.model.purchase

/** Port of web `src/lib/purchase-order-filters.ts` predicates. */

data class PurchaseOrderFilters(
    val statuses: Set<PurchaseOrderStatus> = emptySet(),
    val supplierId: String? = null,
    val dateFromIso: String? = null,
    val dateToIso: String? = null,
)

/**
 * Pure mirror of the list filtering: status set (empty = all), supplier
 * equality, and inclusive created-day bounds (local day of
 * [createdAtMillis], string-compared against the bounds).
 */
fun purchaseOrderMatchesFilters(
    createdAtMillis: Long,
    status: PurchaseOrderStatus,
    supplierId: String,
    filters: PurchaseOrderFilters,
): Boolean {
    if (filters.statuses.isNotEmpty() && status !in filters.statuses) return false
    val supplierFilter = filters.supplierId
    if (!supplierFilter.isNullOrEmpty() && supplierFilter != supplierId) return false
    val day = localDateKey(createdAtMillis)
    val dateFrom = filters.dateFromIso
    if (!dateFrom.isNullOrEmpty() && day < dateFrom) return false
    val dateTo = filters.dateToIso
    if (!dateTo.isNullOrEmpty() && day > dateTo) return false
    return true
}

fun activePurchaseOrderFilterCount(filters: PurchaseOrderFilters): Int {
    var count = 0
    if (filters.statuses.isNotEmpty()) count++
    if (!filters.supplierId.isNullOrEmpty()) count++
    if (!filters.dateFromIso.isNullOrEmpty()) count++
    if (!filters.dateToIso.isNullOrEmpty()) count++
    return count
}
