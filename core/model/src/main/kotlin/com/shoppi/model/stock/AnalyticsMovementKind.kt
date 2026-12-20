package com.shoppi.model.stock

/**
 * Analytics movement kind (M19): the web `MovementType` enum collapsed to the
 * classes the analytics engines distinguish. Quantities stay signed-as-stored
 * on the movement row; only the wire type is translated here.
 */
enum class AnalyticsMovementKind { RECEIVED, SHIPPED, ADJUSTED }

/**
 * Wire-type -> [AnalyticsMovementKind], mirroring the shipped
 * [movementTypeLabel] grouping (web MovementTimeline LABEL_MAP):
 * sale -> SHIPPED; purchase, return, invoice_reversal -> RECEIVED;
 * opening, adjustment and any unrecognized wire -> ADJUSTED (web default:
 * movementTypeMap fallback to MovementType.Adjusted).
 */
fun analyticsKindOfWire(wire: String): AnalyticsMovementKind = when (wire) {
    "sale" -> AnalyticsMovementKind.SHIPPED
    "purchase", "return", "invoice_reversal" -> AnalyticsMovementKind.RECEIVED
    else -> AnalyticsMovementKind.ADJUSTED
}
