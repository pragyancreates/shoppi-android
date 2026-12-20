package com.shoppi.model.dashboard

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Port of web `generateStockAlerts` / `generatePOAlerts`
 * (src/lib/notification-generators.ts), templates verbatim.
 * Spec §5.6 / §5.8: stock zero at stock <= 0 incl. negative (unlike the
 * summarizeStock buckets), archived + untracked skipped (Dv3).
 */
class NotificationGeneratorTest {

    private fun stockItem(
        id: String = "item-1",
        name: String = "Widget",
        sku: String = "SKU-1",
        stockMilli: Long = 0,
        reorderMilli: Long = 2_000,
        tracked: Boolean = true,
        status: String = "active",
    ) = StockAlertItem(
        id = id,
        name = name,
        sku = sku,
        stockMilli = stockMilli,
        reorderMilli = reorderMilli,
        isStockTracked = tracked,
        status = status,
    )

    private fun po(
        id: String = "po-1",
        poNumber: String = "PO-101",
        statusWire: String = "submitted",
        expectedDeliveryIso: String? = null,
    ) = PoAlertItem(
        id = id,
        poNumber = poNumber,
        statusWire = statusWire,
        expectedDeliveryIso = expectedDeliveryIso,
    )

    private val today = "2026-12-15"

    // ---- stock alerts ----

    @Test fun zeroStockAtZeroExactStrings() {
        val out = generateStockAlerts(listOf(stockItem(stockMilli = 0)), NotificationPrefs.FACTORY, emptySet())
        assertThat(out).hasSize(1)
        assertThat(out[0].type).isEqualTo(NotificationType.ZERO_STOCK)
        assertThat(out[0].title).isEqualTo("Out of Stock: Widget")
        assertThat(out[0].message).isEqualTo("Widget (SKU-1) has reached zero stock. Reorder immediately.")
        assertThat(out[0].referenceType).isEqualTo(NotificationReferenceType.ITEM)
        assertThat(out[0].referenceId).isEqualTo("item-1")
    }

    @Test fun zeroStockAtNegativeStock() {
        val out = generateStockAlerts(
            listOf(stockItem(stockMilli = -1_500)),
            NotificationPrefs.FACTORY,
            emptySet(),
        )
        assertThat(out).hasSize(1)
        assertThat(out[0].type).isEqualTo(NotificationType.ZERO_STOCK)
        assertThat(out[0].title).isEqualTo("Out of Stock: Widget")
        assertThat(out[0].message).isEqualTo("Widget (SKU-1) has reached zero stock. Reorder immediately.")
    }

    @Test fun lowStockAtReorderBoundaryExactStrings() {
        val out = generateStockAlerts(
            listOf(stockItem(stockMilli = 2_000, reorderMilli = 2_000)),
            NotificationPrefs.FACTORY,
            emptySet(),
        )
        assertThat(out).hasSize(1)
        assertThat(out[0].type).isEqualTo(NotificationType.LOW_STOCK)
        assertThat(out[0].title).isEqualTo("Low Stock: Widget")
        assertThat(out[0].message)
            .isEqualTo("Widget (SKU-1) stock is at 2 units, below reorder point of 2.")
        assertThat(out[0].referenceType).isEqualTo(NotificationReferenceType.ITEM)
        assertThat(out[0].referenceId).isEqualTo("item-1")
    }

    @Test fun lowStockFractionalQuantitiesTrimmed() {
        val out = generateStockAlerts(
            listOf(stockItem(stockMilli = 1_500, reorderMilli = 2_500)),
            NotificationPrefs.FACTORY,
            emptySet(),
        )
        assertThat(out).hasSize(1)
        assertThat(out[0].message)
            .isEqualTo("Widget (SKU-1) stock is at 1.5 units, below reorder point of 2.5.")
    }

    @Test fun inStockGeneratesNothing() {
        val out = generateStockAlerts(
            listOf(stockItem(stockMilli = 2_001, reorderMilli = 2_000)),
            NotificationPrefs.FACTORY,
            emptySet(),
        )
        assertThat(out).isEmpty()
    }

    @Test fun archivedAndUntrackedSkipped() {
        val archived = stockItem(id = "a", stockMilli = 0, status = "archived")
        val untracked = stockItem(id = "b", stockMilli = 0, tracked = false)
        val untrackedLow = stockItem(id = "c", stockMilli = 100, tracked = false)
        assertThat(
            generateStockAlerts(
                listOf(archived, untracked, untrackedLow),
                NotificationPrefs.FACTORY,
                emptySet(),
            ),
        ).isEmpty()
    }

    @Test fun discontinuedAndArchivedTrackedItemsEmitNoAlerts() {
        val discontinuedLow = stockItem(id = "d", status = "discontinued", stockMilli = 100)
        val discontinuedZero = stockItem(id = "dz", status = "discontinued", stockMilli = 0)
        val archivedZero = stockItem(id = "a", status = "archived", stockMilli = 0)
        val activeLow = stockItem(id = "live", status = "active", stockMilli = 100)
        val out = generateStockAlerts(
            listOf(discontinuedLow, discontinuedZero, archivedZero, activeLow),
            NotificationPrefs.FACTORY,
            emptySet(),
        )
        assertThat(out.map { it.referenceId }).containsExactly("live")
        assertThat(out.single().type).isEqualTo(NotificationType.LOW_STOCK)
    }

    @Test fun prefsOffPerTypeBlocksOnlyThatType() {
        val zero = stockItem(id = "z", stockMilli = 0)
        val low = stockItem(id = "l", stockMilli = 100)
        assertThat(
            generateStockAlerts(listOf(zero), NotificationPrefs(zeroStock = false), emptySet()),
        ).isEmpty()
        assertThat(
            generateStockAlerts(listOf(low), NotificationPrefs(lowStock = false), emptySet()),
        ).isEmpty()
        // Other type still generates when one type is off.
        assertThat(
            generateStockAlerts(listOf(zero, low), NotificationPrefs(lowStock = false), emptySet())
                .map { it.type },
        ).containsExactly(NotificationType.ZERO_STOCK)
        assertThat(
            generateStockAlerts(listOf(zero, low), NotificationPrefs(zeroStock = false), emptySet())
                .map { it.type },
        ).containsExactly(NotificationType.LOW_STOCK)
    }

    @Test fun dedupeAgainstExistingUnreadOnly() {
        val zero = stockItem(stockMilli = 0)
        // Unread key present -> no row.
        assertThat(
            generateStockAlerts(
                listOf(zero),
                NotificationPrefs.FACTORY,
                setOf(NotificationType.ZERO_STOCK to "item-1"),
            ),
        ).isEmpty()
        // Read/dismissed alerts absent from the unread set -> row regenerates.
        assertThat(
            generateStockAlerts(listOf(zero), NotificationPrefs.FACTORY, emptySet()),
        ).hasSize(1)
        // Wrong type key does not block.
        assertThat(
            generateStockAlerts(
                listOf(zero),
                NotificationPrefs.FACTORY,
                setOf(NotificationType.LOW_STOCK to "item-1"),
            ),
        ).hasSize(1)
    }

    @Test fun stockInputOrderPreserved() {
        val low = stockItem(id = "low", name = "Low", stockMilli = 100)
        val zero = stockItem(id = "zero", name = "Zero", stockMilli = 0)
        val fine = stockItem(id = "fine", name = "Fine", stockMilli = 9_000)
        val out = generateStockAlerts(
            listOf(low, fine, zero),
            NotificationPrefs.FACTORY,
            emptySet(),
        )
        assertThat(out.map { it.referenceId }).containsExactly("low", "zero").inOrder()
    }

    // ---- PO alerts ----

    @Test fun poOverdueSingularDayExactStrings() {
        val out = generatePoAlerts(
            listOf(po(expectedDeliveryIso = "2026-12-14")),
            NotificationPrefs.FACTORY,
            emptySet(),
            today,
        )
        assertThat(out).hasSize(1)
        assertThat(out[0].type).isEqualTo(NotificationType.PO_OVERDUE)
        assertThat(out[0].title).isEqualTo("PO Overdue: PO-101")
        assertThat(out[0].message)
            .isEqualTo("Purchase order PO-101 was expected 1 day ago and has not been received yet.")
        assertThat(out[0].referenceType).isEqualTo(NotificationReferenceType.PURCHASE_ORDER)
        assertThat(out[0].referenceId).isEqualTo("po-1")
    }

    @Test fun poOverduePluralDaysExactStrings() {
        val out = generatePoAlerts(
            listOf(po(expectedDeliveryIso = "2026-12-05")),
            NotificationPrefs.FACTORY,
            emptySet(),
            today,
        )
        assertThat(out).hasSize(1)
        assertThat(out[0].message)
            .isEqualTo("Purchase order PO-101 was expected 10 days ago and has not been received yet.")
    }

    @Test fun poReminderTodayExactStrings() {
        val out = generatePoAlerts(
            listOf(po(expectedDeliveryIso = "2026-12-15")),
            NotificationPrefs.FACTORY,
            emptySet(),
            today,
        )
        assertThat(out).hasSize(1)
        assertThat(out[0].type).isEqualTo(NotificationType.PO_REMINDER)
        assertThat(out[0].title).isEqualTo("PO Arriving Soon: PO-101")
        assertThat(out[0].message).isEqualTo("Purchase order PO-101 is expected to arrive today.")
        assertThat(out[0].referenceType).isEqualTo(NotificationReferenceType.PURCHASE_ORDER)
        assertThat(out[0].referenceId).isEqualTo("po-1")
    }

    @Test fun poReminderSingularAndPluralDays() {
        val oneDay = generatePoAlerts(
            listOf(po(expectedDeliveryIso = "2026-12-16")),
            NotificationPrefs.FACTORY,
            emptySet(),
            today,
        )
        assertThat(oneDay).hasSize(1)
        assertThat(oneDay[0].message)
            .isEqualTo("Purchase order PO-101 is expected to arrive in 1 day.")

        val threeDays = generatePoAlerts(
            listOf(po(expectedDeliveryIso = "2026-12-18")),
            NotificationPrefs.FACTORY,
            emptySet(),
            today,
        )
        assertThat(threeDays).hasSize(1)
        assertThat(threeDays[0].message)
            .isEqualTo("Purchase order PO-101 is expected to arrive in 3 days.")
    }

    @Test fun poReminderFourDaysOutGeneratesNothing() {
        assertThat(
            generatePoAlerts(
                listOf(po(expectedDeliveryIso = "2026-12-19")),
                NotificationPrefs.FACTORY,
                emptySet(),
                today,
            ),
        ).isEmpty()
    }

    @Test fun poSkipsNonSubmittedNullAndInvalidDates() {
        val received = po(id = "r", statusWire = "received", expectedDeliveryIso = "2026-12-14")
        val cancelled = po(id = "c", statusWire = "cancelled", expectedDeliveryIso = "2026-12-16")
        val nullDate = po(id = "n", expectedDeliveryIso = null)
        val invalid = po(id = "i", expectedDeliveryIso = "not-a-date")
        val invalidCalendar = po(id = "ic", expectedDeliveryIso = "2026-13-45")
        assertThat(
            generatePoAlerts(
                listOf(received, cancelled, nullDate, invalid, invalidCalendar),
                NotificationPrefs.FACTORY,
                emptySet(),
                today,
            ),
        ).isEmpty()
    }

    @Test fun poPrefsOffPerTypeBlocksOnlyThatType() {
        val overdue = po(id = "o", expectedDeliveryIso = "2026-12-14")
        val reminder = po(id = "r2", poNumber = "PO-102", expectedDeliveryIso = "2026-12-16")
        assertThat(
            generatePoAlerts(
                listOf(overdue),
                NotificationPrefs(poOverdue = false),
                emptySet(),
                today,
            ),
        ).isEmpty()
        assertThat(
            generatePoAlerts(
                listOf(reminder),
                NotificationPrefs(poReminder = false),
                emptySet(),
                today,
            ),
        ).isEmpty()
        assertThat(
            generatePoAlerts(
                listOf(overdue, reminder),
                NotificationPrefs(poReminder = false),
                emptySet(),
                today,
            ).map { it.type },
        ).containsExactly(NotificationType.PO_OVERDUE)
        assertThat(
            generatePoAlerts(
                listOf(overdue, reminder),
                NotificationPrefs(poOverdue = false),
                emptySet(),
                today,
            ).map { it.type },
        ).containsExactly(NotificationType.PO_REMINDER)
    }

    @Test fun poOverdueBranchTakesPriorityOverReminder() {
        // Yesterday is overdue, never a reminder, even with reminder pref on.
        val out = generatePoAlerts(
            listOf(po(expectedDeliveryIso = "2026-12-14")),
            NotificationPrefs.FACTORY,
            emptySet(),
            today,
        )
        assertThat(out.map { it.type }).containsExactly(NotificationType.PO_OVERDUE)
    }

    @Test fun poDedupeAgainstExistingUnreadOnly() {
        val overdue = po(expectedDeliveryIso = "2026-12-14")
        assertThat(
            generatePoAlerts(
                listOf(overdue),
                NotificationPrefs.FACTORY,
                setOf(NotificationType.PO_OVERDUE to "po-1"),
                today,
            ),
        ).isEmpty()
        // Read/dismissed absent from the unread set -> regenerates.
        assertThat(
            generatePoAlerts(listOf(overdue), NotificationPrefs.FACTORY, emptySet(), today),
        ).hasSize(1)
        // Wrong type key does not block.
        assertThat(
            generatePoAlerts(
                listOf(overdue),
                NotificationPrefs.FACTORY,
                setOf(NotificationType.PO_REMINDER to "po-1"),
                today,
            ),
        ).hasSize(1)
    }

    @Test fun poInputOrderPreserved() {
        val reminder = po(id = "r", poNumber = "PO-102", expectedDeliveryIso = "2026-12-16")
        val overdue = po(id = "o", poNumber = "PO-103", expectedDeliveryIso = "2026-12-10")
        val out = generatePoAlerts(
            listOf(reminder, overdue),
            NotificationPrefs.FACTORY,
            emptySet(),
            today,
        )
        assertThat(out.map { it.referenceId }).containsExactly("r", "o").inOrder()
    }

    // ---- types & prefs ----

    @Test fun notificationTypeWireValuesAndFromWire() {
        assertThat(NotificationType.LOW_STOCK.wireValue).isEqualTo("low_stock")
        assertThat(NotificationType.ZERO_STOCK.wireValue).isEqualTo("zero_stock")
        assertThat(NotificationType.PO_REMINDER.wireValue).isEqualTo("po_reminder")
        assertThat(NotificationType.PO_OVERDUE.wireValue).isEqualTo("po_overdue")
        assertThat(NotificationType.SYSTEM.wireValue).isEqualTo("system")
        assertThat(NotificationType.fromWire("low_stock")).isEqualTo(NotificationType.LOW_STOCK)
        assertThat(NotificationType.fromWire("zero_stock")).isEqualTo(NotificationType.ZERO_STOCK)
        assertThat(NotificationType.fromWire("po_reminder")).isEqualTo(NotificationType.PO_REMINDER)
        assertThat(NotificationType.fromWire("po_overdue")).isEqualTo(NotificationType.PO_OVERDUE)
        assertThat(NotificationType.fromWire("system")).isEqualTo(NotificationType.SYSTEM)
        assertThat(NotificationType.fromWire("unknown")).isNull()
        assertThat(NotificationType.fromWire(null)).isNull()
        assertThat(NotificationReferenceType.ITEM.wireValue).isEqualTo("item")
        assertThat(NotificationReferenceType.PURCHASE_ORDER.wireValue).isEqualTo("purchase_order")
        assertThat(NotificationReferenceType.NONE.wireValue).isEqualTo("none")
    }

    @Test fun factoryPrefsAllOn() {
        assertThat(NotificationPrefs.FACTORY).isEqualTo(NotificationPrefs())
        assertThat(NotificationPrefs.FACTORY.lowStock).isTrue()
        assertThat(NotificationPrefs.FACTORY.zeroStock).isTrue()
        assertThat(NotificationPrefs.FACTORY.poReminder).isTrue()
        assertThat(NotificationPrefs.FACTORY.poOverdue).isTrue()
    }
}
