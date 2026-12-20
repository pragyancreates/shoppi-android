package com.shoppi.model.stock

/**
 * Movement type label, hoisted from feature:catalog MovementTimeline.kt:44-48
 * (web MovementTimeline.tsx LABEL_MAP: Received / Shipped / Adjusted):
 * sale -> Shipped; purchase, return, invoice_reversal -> Received;
 * else Adjusted.
 */
fun movementTypeLabel(wireType: String): String = when (wireType) {
    "sale" -> "Shipped"
    "purchase", "return", "invoice_reversal" -> "Received"
    else -> "Adjusted"
}
