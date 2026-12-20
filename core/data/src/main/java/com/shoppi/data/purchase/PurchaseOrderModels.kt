package com.shoppi.data.purchase

import com.shoppi.model.purchase.PurchaseOrderReceiptLine
import com.shoppi.model.purchase.PurchaseOrderStatus

/**
 * Purchase-order write inputs and results (M16 spec Dv3-Dv6):
 * the repository layer mirrors web mig 00046/00047 RPC strings and
 * rules. Quantities are milli-Long, money is paise-Long.
 */
data class PurchaseOrderLineInput(
    val id: String?,
    val itemId: String,
    val quantityOrderedMilli: Long,
    val unitCostPaise: Long,
)

data class PurchaseOrderHeaderInput(
    val supplierId: String,
    val expectedDeliveryDateIso: String?,
    val notes: String?,
)

data class PurchaseOrderCreateInput(
    val order: PurchaseOrderHeaderInput,
    val lines: List<PurchaseOrderLineInput>,
    val idempotencyKey: String?,
)

data class PurchaseOrderUpdateInput(
    val poId: String,
    val order: PurchaseOrderHeaderInput,
    val lines: List<PurchaseOrderLineInput>,
)

data class PurchaseOrderReceiveLineInput(
    val purchaseOrderItemId: String,
    val quantityMilli: Long,
)

data class PurchaseOrderReceiveInput(
    val poId: String,
    val lines: List<PurchaseOrderReceiveLineInput>,
    val idempotencyKey: String,
    val notes: String?,
)

/** Purchase-order write failure kinds, mirroring InvoiceErrorCode shape. */
enum class PurchaseFailure {
    PERMISSION_DENIED,
    NOT_FOUND,
    SUPPLIER_NOT_FOUND,
    ITEM_NOT_FOUND,
    LINE_NOT_FOUND,
    VALIDATION,
    INVALID_STATE,
    HAS_RECEIPTS,
    OVER_RECEIVE,
    IDEMPOTENCY_CONFLICT,
}

/**
 * Result of a purchase-order write. There is deliberately no
 * storage kind: storage exceptions propagate after the
 * transaction rolls back (InvoiceRepository precedent).
 * `Received` (Task 4) mirrors the mig 00047 return shape:
 * `voucherNo` is null only on replay when the voucher row is
 * gone, and `lines` carries the receipt lines (aggregated order
 * on a fresh receive; sorted by `purchase_order_item_id` on
 * replay, RPC parity) — defaulted so the seven pinned fields
 * keep their shape.
 */
sealed interface PurchaseOrderResult {
    data class Created(
        val poId: String,
        val poNumber: String,
        val totalCostPaise: Long,
        val duplicate: Boolean,
    ) : PurchaseOrderResult

    data class Updated(
        val poId: String,
        val poNumber: String,
        val totalCostPaise: Long,
    ) : PurchaseOrderResult

    data class Cancelled(
        val poId: String,
        val poNumber: String,
    ) : PurchaseOrderResult

    data class Received(
        val receiptId: String,
        val receiptNumber: Int,
        val voucherId: String,
        val voucherNo: String?,
        val totalAmountPaise: Long,
        val status: PurchaseOrderStatus,
        val duplicate: Boolean,
        val lines: List<PurchaseOrderReceiptLine> = emptyList(),
    ) : PurchaseOrderResult

    data class Failure(
        val kind: PurchaseFailure,
        val message: String,
    ) : PurchaseOrderResult
}

const val PURCHASE_ORDER_PERMISSION_MESSAGE = "Your role cannot manage purchase orders."

/**
 * One purchase-order list row for the paged list UI (Task 5):
 * mirrors the DAO list row with the status decoded to the model
 * enum and the expected-date/created fields under model names.
 */
data class PurchaseOrderListItem(
    val id: String,
    val poNumber: String,
    val supplierId: String,
    val supplierName: String,
    val status: PurchaseOrderStatus,
    val expectedDeliveryDateIso: String?,
    val totalCostPaise: Long,
    val itemCount: Int,
    val createdAtMillis: Long,
)

/**
 * Filtered-set summary counts/sums behind the list stats pills
 * (spec Dv9; web `POSummaryStats` over the filtered list).
 */
data class PurchaseOrderStats(
    val totalCount: Int,
    val submittedCount: Int,
    val submittedTotalPaise: Long,
    val receivedCount: Int,
    val receivedTotalPaise: Long,
    val cancelledCount: Int,
)
