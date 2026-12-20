package com.shoppi.data.purchase

import com.shoppi.data.voucher.VoucherPayloads
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.VoucherEntity
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/**
 * Purchase-voucher outbox payload (M16 spec Dv6 step 4, web mig
 * 00047 voucher insert): the house `VoucherPayloads` full snapshot
 * plus the web `raw_payload` object the RPC writes into
 * `vouchers.raw_payload` — `{source: "purchase_order",
 * purchase_order_id, purchase_order_number, receipt_id,
 * receipt_number, lines: [{purchase_order_item_id, quantity,
 * unit_cost, line_total}]}`. Unlike the web row the payload
 * carries NO `idempotency_key` anywhere (builder-check B1): the
 * receipt row's `(company_id, idempotency_key)` unique is the
 * dedupe record locally.
 *
 * Numbers inside `raw_payload` follow the web shape: quantity is
 * the unit quantity as a JSON number (milli -> units) and
 * unit_cost/line_total are RUPEE numbers (paise -> rupees),
 * both via BigDecimal double conversion pinned by
 * PurchaseOrderReceiveTest goldens (2500 milli -> 2.5,
 * 2000 milli -> 2.0, 1001 paise -> 10.01).
 */
object PurchaseVoucherPayloads {

    fun purchaseVoucherPayload(
        voucher: VoucherEntity,
        purchaseOrderId: String,
        purchaseOrderNumber: String,
        receiptId: String,
        receiptNumber: Int,
        lines: List<PurchaseOrderReceiptItemEntity>,
    ): String {
        val payload = JSONObject(VoucherPayloads.voucherPayload(voucher))
        val rawLines = JSONArray()
        for (line in lines) {
            rawLines.put(
                JSONObject().apply {
                    put("purchase_order_item_id", line.purchaseOrderItemId)
                    put("quantity", milliToUnitNumber(line.quantityMilli))
                    put("unit_cost", paiseToRupeeNumber(line.unitCostPaise))
                    put("line_total", paiseToRupeeNumber(line.lineTotalPaise))
                },
            )
        }
        val rawPayload = JSONObject().apply {
            put("source", "purchase_order")
            put("purchase_order_id", purchaseOrderId)
            put("purchase_order_number", purchaseOrderNumber)
            put("receipt_id", receiptId)
            put("receipt_number", receiptNumber)
            put("lines", rawLines)
        }
        payload.put("raw_payload", rawPayload)
        return payload.toString()
    }

    private fun milliToUnitNumber(quantityMilli: Long): Double =
        BigDecimal.valueOf(quantityMilli).movePointLeft(3).stripTrailingZeros().toDouble()

    private fun paiseToRupeeNumber(paise: Long): Double =
        BigDecimal.valueOf(paise).movePointLeft(2).stripTrailingZeros().toDouble()
}
