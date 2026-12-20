package com.shoppi.feature.purchaseorders

/**
 * One-shot shell-to-purchase-orders open request (M16 Task 6,
 * spec sections 5/7): the shape of the
 * `shoppi://purchase-orders?po=<id>` detail deep link.
 * [nonce] makes repeated identical requests distinguishable so
 * the nav host consumes each exactly once (ledgers precedent).
 */
data class PurchaseOrdersOpenRequest(
    val poId: String,
    val nonce: Long = 0L,
)

/**
 * One-shot dashboard-restock create prefill (M18 Task 5, spec
 * 5.4): the snapshot taken at the dashboard Create PO tap
 * (supplier + item ids and the suggested quantity in milli).
 * [nonce] makes repeated identical requests distinguishable so
 * the nav host seeds the create form exactly once per request,
 * mirroring the detail [PurchaseOrdersOpenRequest] discipline.
 */
data class PurchaseOrderCreateRequest(
    val supplierId: String,
    val itemId: String,
    val quantityMilli: Long,
    val nonce: Long = 0L,
)
