package com.shoppi.model.dashboard

import com.shoppi.model.purchase.calendarDaysBetween
import com.shoppi.model.purchase.expectedDaysUntil
import com.shoppi.model.purchase.isExpectedOverdue
import com.shoppi.model.purchase.localDateKeyOfIso
import com.shoppi.model.stock.formatQuantityMilli
import java.time.DateTimeException

/** Notification types; wire values are the web strings (src/types/inventory.ts). */
enum class NotificationType(val wireValue: String) {
    LOW_STOCK("low_stock"),
    ZERO_STOCK("zero_stock"),
    PO_REMINDER("po_reminder"),
    PO_OVERDUE("po_overdue"),
    SYSTEM("system");

    companion object {
        fun fromWire(value: String?): NotificationType? =
            entries.firstOrNull { it.wireValue == value }
    }
}

enum class NotificationReferenceType(val wireValue: String) {
    ITEM("item"),
    PURCHASE_ORDER("purchase_order"),
    NONE("none"),
}

/** Per-type generation toggles. [FACTORY] is all-on (Dv11). */
data class NotificationPrefs(
    val lowStock: Boolean = true,
    val zeroStock: Boolean = true,
    val poReminder: Boolean = true,
    val poOverdue: Boolean = true,
) {
    companion object {
        val FACTORY = NotificationPrefs()
    }
}

data class StockAlertItem(
    val id: String,
    val name: String,
    val sku: String,
    val stockMilli: Long,
    val reorderMilli: Long,
    val isStockTracked: Boolean,
    val status: String,
)

data class PoAlertItem(
    val id: String,
    val poNumber: String,
    val statusWire: String,
    val expectedDeliveryIso: String?,
)

/** Pure generator output; the data layer assigns id/createdAt on insert. */
data class GeneratedNotification(
    val type: NotificationType,
    val title: String,
    val message: String,
    val referenceType: NotificationReferenceType,
    val referenceId: String?,
)

/** Domain row for later tasks (persisted notification). */
data class Notification(
    val id: String,
    val type: NotificationType,
    val title: String,
    val message: String,
    val isRead: Boolean,
    val referenceType: NotificationReferenceType,
    val referenceId: String?,
    val createdAtMillis: Long,
)

/**
 * Port of web `generateStockAlerts` (src/lib/notification-generators.ts):
 * skips non-active (status != "active", incl. archived/discontinued) and
 * untracked items (Dv3); zero_stock when stock <= 0
 * (including negative, unlike the summarizeStock buckets); low_stock when
 * 0 < stock <= reorder. Prefs gate per type; dedupes against unread
 * (type, referenceId) keys plus keys generated earlier in this run.
 * Input order preserved.
 */
fun generateStockAlerts(
    items: List<StockAlertItem>,
    prefs: NotificationPrefs,
    existingUnread: Set<Pair<NotificationType, String>>,
): List<GeneratedNotification> {
    val seen = existingUnread.toMutableSet()
    val out = mutableListOf<GeneratedNotification>()
    for (item in items) {
        if (item.status != "active" || !item.isStockTracked) continue
        val isOut = item.stockMilli <= 0
        val isLow = item.stockMilli > 0 && item.stockMilli <= item.reorderMilli
        if (!isLow && !isOut) continue
        val type = if (isOut) NotificationType.ZERO_STOCK else NotificationType.LOW_STOCK
        val enabled = if (isOut) prefs.zeroStock else prefs.lowStock
        if (!enabled) continue
        if (!seen.add(type to item.id)) continue
        out += GeneratedNotification(
            type = type,
            title = if (isOut) "Out of Stock: ${item.name}" else "Low Stock: ${item.name}",
            message = if (isOut) {
                "${item.name} (${item.sku}) has reached zero stock. Reorder immediately."
            } else {
                "${item.name} (${item.sku}) stock is at ${formatQuantityMilli(item.stockMilli)} " +
                    "units, below reorder point of ${formatQuantityMilli(item.reorderMilli)}."
            },
            referenceType = NotificationReferenceType.ITEM,
            referenceId = item.id,
        )
    }
    return out
}

/**
 * Port of web `generatePOAlerts` (src/lib/notification-generators.ts):
 * submitted POs with a valid expected date only; overdue branch first
 * (expected local date-key before today), reminder when expectedDaysUntil
 * is in 0..3 against [todayKey]. Prefs gate per type; dedupes against
 * unread (type, referenceId) keys plus keys generated earlier in this run.
 * Input order preserved.
 */
fun generatePoAlerts(
    pos: List<PoAlertItem>,
    prefs: NotificationPrefs,
    existingUnread: Set<Pair<NotificationType, String>>,
    todayKey: String,
): List<GeneratedNotification> {
    val seen = existingUnread.toMutableSet()
    val out = mutableListOf<GeneratedNotification>()
    for (po in pos) {
        if (po.statusWire != "submitted") continue
        val expectedKey = localDateKeyOfIso(po.expectedDeliveryIso) ?: continue
        // Skip unparseable calendar keys (e.g. date-only shape, invalid month/day).
        try {
            calendarDaysBetween(expectedKey, todayKey)
        } catch (e: DateTimeException) {
            continue
        }
        if (isExpectedOverdue(po.expectedDeliveryIso, todayKey)) {
            if (prefs.poOverdue && seen.add(NotificationType.PO_OVERDUE to po.id)) {
                val days = maxOf(1, calendarDaysBetween(expectedKey, todayKey))
                out += GeneratedNotification(
                    type = NotificationType.PO_OVERDUE,
                    title = "PO Overdue: ${po.poNumber}",
                    message = "Purchase order ${po.poNumber} was expected $days day" +
                        "${if (days != 1) "s" else ""} ago and has not been received yet.",
                    referenceType = NotificationReferenceType.PURCHASE_ORDER,
                    referenceId = po.id,
                )
            }
            continue
        }
        val daysUntil = expectedDaysUntil(po.expectedDeliveryIso, todayKey) ?: continue
        if (daysUntil in 0..3 && prefs.poReminder) {
            if (seen.add(NotificationType.PO_REMINDER to po.id)) {
                out += GeneratedNotification(
                    type = NotificationType.PO_REMINDER,
                    title = "PO Arriving Soon: ${po.poNumber}",
                    message = if (daysUntil == 0) {
                        "Purchase order ${po.poNumber} is expected to arrive today."
                    } else {
                        "Purchase order ${po.poNumber} is expected to arrive in $daysUntil day" +
                            "${if (daysUntil != 1) "s" else ""}."
                    },
                    referenceType = NotificationReferenceType.PURCHASE_ORDER,
                    referenceId = po.id,
                )
            }
        }
    }
    return out
}
