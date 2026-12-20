package com.shoppi.data.daybook

/**
 * Daybook header totals (web summary strip): [debitPaise]/[creditPaise]
 * and [filteredCount] reflect the active type/search filters, while
 * [rangeCount] is the pre-filter records-in-range count (date bounds
 * only, spec Dv6/Review Focus #3).
 */
data class DaybookHeader(
    val debitPaise: Long,
    val creditPaise: Long,
    val filteredCount: Int,
    val rangeCount: Int,
)
