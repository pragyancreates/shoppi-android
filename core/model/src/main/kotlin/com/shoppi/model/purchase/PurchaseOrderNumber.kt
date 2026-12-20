package com.shoppi.model.purchase

/** Port of web `src/lib/purchase-order-number.ts`. */

private val purchaseOrderPattern = Regex("""^PO/(\d+)(?:/R\d+)?$""")

fun formatPurchaseOrderNumber(sequence: Int): String = "PO/$sequence"

fun parsePurchaseOrderSequence(poNumber: String): Int? =
    purchaseOrderPattern.matchEntire(poNumber)?.groupValues?.get(1)?.toIntOrNull()

fun nextPurchaseOrderNumber(existing: Collection<String>): String {
    var max = 0
    for (poNumber in existing) {
        val sequence = parsePurchaseOrderSequence(poNumber)
        if (sequence != null && sequence > max) max = sequence
    }
    return formatPurchaseOrderNumber(max + 1)
}

fun formatReceiptVoucherNumber(poNumber: String, receiptNumber: Int): String =
    if (receiptNumber == 1) poNumber else "$poNumber/R$receiptNumber"
