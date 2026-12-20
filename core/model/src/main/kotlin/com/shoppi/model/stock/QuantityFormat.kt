package com.shoppi.model.stock

import com.shoppi.model.Quantity

/**
 * Decimal render of a milli quantity with trailing zeros trimmed
 * (1_500 -> "1.5", 2_000 -> "2", 0 -> "0", negatives keep "-").
 * Delegates to the shipped [Quantity.formatTrimmed] so web raw-number
 * semantics stay in one place.
 */
fun formatQuantityMilli(milli: Long): String = Quantity(milli).formatTrimmed()
