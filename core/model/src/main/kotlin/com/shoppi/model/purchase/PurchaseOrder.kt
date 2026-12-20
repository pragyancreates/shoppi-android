package com.shoppi.model.purchase

import com.shoppi.model.Money
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Purchase order lifecycle. Port of web `purchase-order-status.ts` + `types/purchase-orders.ts`. */
enum class PurchaseOrderStatus(val wireValue: String) {
    SUBMITTED("submitted"),
    RECEIVED("received"),
    CANCELLED("cancelled");

    companion object {
        /** Unknown/null falls back to submitted (web mapper cast, `purchase-order-mappers.ts:137`). */
        fun fromWire(value: String?): PurchaseOrderStatus =
            entries.firstOrNull { it.wireValue == value } ?: SUBMITTED
    }
}

val PurchaseOrderStatus.label: String
    get() = when (this) {
        PurchaseOrderStatus.SUBMITTED -> "Submitted"
        PurchaseOrderStatus.RECEIVED -> "Received"
        PurchaseOrderStatus.CANCELLED -> "Cancelled"
    }

data class PurchaseOrderLine(
    val id: String,
    val purchaseOrderId: String,
    val itemId: String?,
    val itemName: String,
    val sku: String?,
    val modelNo: String?,
    val quantityOrderedMilli: Long,
    val quantityReceivedMilli: Long,
    val unitCostPaise: Long,
    val lineTotalPaise: Long,
) {
    val remainingMilli: Long
        get() = maxOf(0L, quantityOrderedMilli - quantityReceivedMilli)
}

data class PurchaseOrderReceiptLine(
    val id: String,
    val purchaseOrderItemId: String,
    val quantityMilli: Long,
    val unitCostPaise: Long,
    val lineTotalPaise: Long,
)

data class PurchaseOrderReceipt(
    val id: String,
    val receiptNumber: Int,
    val voucherId: String?,
    val voucherNo: String?,
    val totalAmountPaise: Long,
    val notes: String?,
    val createdAtMillis: Long,
    val lines: List<PurchaseOrderReceiptLine>,
)

data class PurchaseOrder(
    val id: String,
    val poNumber: String,
    val supplierId: String,
    val supplierName: String,
    val status: PurchaseOrderStatus,
    val expectedDeliveryDateIso: String?,
    val notes: String?,
    val totalCostPaise: Long,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val receivedAtMillis: Long?,
    val cancelledAtMillis: Long?,
    val items: List<PurchaseOrderLine>,
    val receipts: List<PurchaseOrderReceipt>,
)

data class PurchaseOrderLineQuantities(
    val quantityOrderedMilli: Long,
    val quantityReceivedMilli: Long,
)

/** Web `PurchaseOrderDetailSections.tsx:37-40`: capped at 100, `.5` rounds up. */
fun lineReceivedPercent(line: PurchaseOrderLine): Int {
    val ordered = line.quantityOrderedMilli
    if (ordered <= 0) return 0
    val percent = BigDecimal.valueOf(line.quantityReceivedMilli)
        .multiply(BigDecimal.valueOf(100L))
        .divide(BigDecimal.valueOf(ordered), 0, RoundingMode.HALF_UP)
    return if (percent > BigDecimal.valueOf(100L)) 100 else percent.toInt()
}

/** Web `purchase-order-status.ts:22-29`. */
fun derivePurchaseOrderStatus(lines: List<PurchaseOrderLineQuantities>): PurchaseOrderStatus {
    if (lines.isEmpty()) return PurchaseOrderStatus.SUBMITTED
    return if (lines.all { it.quantityReceivedMilli >= it.quantityOrderedMilli }) {
        PurchaseOrderStatus.RECEIVED
    } else {
        PurchaseOrderStatus.SUBMITTED
    }
}

fun canEditPurchaseOrder(status: PurchaseOrderStatus, hasReceipts: Boolean): Boolean =
    status == PurchaseOrderStatus.SUBMITTED && !hasReceipts

fun canReceivePurchaseOrder(status: PurchaseOrderStatus): Boolean =
    status == PurchaseOrderStatus.SUBMITTED

fun canCancelPurchaseOrder(status: PurchaseOrderStatus): Boolean =
    status == PurchaseOrderStatus.SUBMITTED

/** Web `purchase-order-display.ts:16-19`, via house Indian-grouped INR formatting. */
fun formatPurchaseOrderAmount(paise: Long): String = Money(paise).formatInr()

private val purchaseOrderDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)

/**
 * Web `purchase-order-display.ts:21-25` parity: `MMM d, yyyy`, or `—` when
 * missing/unparseable. A leading `yyyy-MM-dd` prefix is parsed as a calendar
 * date, so ISO timestamps display their date portion.
 */
fun formatPurchaseOrderDate(isoDate: String?): String {
    if (isoDate.isNullOrBlank()) return "—"
    val date = try {
        LocalDate.parse(isoDate.trim().take(10))
    } catch (e: DateTimeException) {
        return "—"
    }
    return date.format(purchaseOrderDateFormatter)
}

fun formatPurchaseOrderDateMillis(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(purchaseOrderDateFormatter)
