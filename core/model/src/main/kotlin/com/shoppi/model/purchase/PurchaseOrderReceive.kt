package com.shoppi.model.purchase

/** Port of web `src/lib/purchase-order-receive-request.ts` (with the Dv7 total deviation). */

data class ReceiveDraftLine(
    val purchaseOrderItemId: String,
    val remainingMilli: Long,
    val unitCostPaise: Long,
    val quantityMilli: Long,
)

data class ReceiveLineRequest(
    val purchaseOrderItemId: String,
    val quantityMilli: Long,
)

sealed interface ReceiveRequest {
    data class Ok(
        val items: List<ReceiveLineRequest>,
        val totalPaise: Long,
        val notes: String?,
    ) : ReceiveRequest

    data class Error(
        val message: String,
    ) : ReceiveRequest
}

/**
 * Lines are checked in order: negative quantities are rejected, zero
 * quantities are skipped, quantities above the remaining amount are
 * rejected, and at least one positive quantity is required. The total is
 * the sum of per-line rounded totals (Dv7). Notes are trimmed to null
 * when blank.
 */
fun buildReceiveRequest(
    lines: List<ReceiveDraftLine>,
    notes: String? = null,
): ReceiveRequest {
    val items = mutableListOf<ReceiveLineRequest>()
    var totalPaise = 0L

    for (line in lines) {
        if (line.quantityMilli < 0) {
            return ReceiveRequest.Error("Quantities must be positive numbers.")
        }
        if (line.quantityMilli == 0L) {
            continue
        }
        if (line.quantityMilli > line.remainingMilli) {
            return ReceiveRequest.Error("Quantity cannot exceed the remaining amount.")
        }
        items += ReceiveLineRequest(
            purchaseOrderItemId = line.purchaseOrderItemId,
            quantityMilli = line.quantityMilli,
        )
        totalPaise += checkedPurchaseLine(line.quantityMilli, line.unitCostPaise, totalPaise)
            ?: return ReceiveRequest.Error(PO_LIMIT_ERROR)
    }

    if (items.isEmpty()) {
        return ReceiveRequest.Error("Enter a quantity to receive.")
    }

    return ReceiveRequest.Ok(
        items = items,
        totalPaise = totalPaise,
        notes = notes?.trim()?.takeIf { it.isNotEmpty() },
    )
}
