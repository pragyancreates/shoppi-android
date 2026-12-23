package com.shoppi.data.purchase

import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import org.json.JSONObject

/** Purchase-order outbox entity types (web-shaped snake_case payloads). */
internal const val ENTITY_TYPE_PURCHASE_ORDER = "purchase_order"
internal const val ENTITY_TYPE_PURCHASE_ORDER_ITEM = "purchase_order_item"
internal const val ENTITY_TYPE_PURCHASE_ORDER_RECEIPT = "purchase_order_receipt"
internal const val ENTITY_TYPE_PURCHASE_ORDER_RECEIPT_ITEM = "purchase_order_receipt_item"

/**
 * Pure outbox payload builders for purchase orders (house
 * full-snapshot convention, `VoucherPayloads` precedent): functions
 * of the stored entities only. Columns use the web snake_case
 * names with Android units (`*_paise` money, `*_milli`
 * quantities); timestamps are epoch-millis Longs; nulls ride as
 * `JSONObject.NULL`. The same builder shapes create/edit/cancel
 * UPSERTs and (Task 4) receive UPSERTs.
 */
object PurchaseOrderPayloads {

    fun purchaseOrderPayload(po: PurchaseOrderEntity, deliverySource: String? = null): String = JSONObject().apply {
        if (deliverySource != null) put("deliverySource", deliverySource)
        put("id", po.id)
        put("company_id", po.companyId)
        put("po_number", po.poNumber)
        put("idempotency_key", po.idempotencyKey ?: JSONObject.NULL)
        put("supplier_id", po.supplierId)
        put("supplier_name", po.supplierName)
        put("status", po.status)
        put("expected_delivery_date", po.expectedDeliveryDate ?: JSONObject.NULL)
        put("notes", po.notes ?: JSONObject.NULL)
        put("total_cost_paise", po.totalCostPaise)
        put("received_at", po.receivedAt ?: JSONObject.NULL)
        put("cancelled_at", po.cancelledAt ?: JSONObject.NULL)
        put("created_at", po.createdAt)
        put("updated_at", po.updatedAt)
        put("row_version", po.rowVersion)
        put("deleted_at", po.deletedAt ?: JSONObject.NULL)
    }.toString()

    fun purchaseOrderItemPayload(line: PurchaseOrderItemEntity, deliverySource: String? = null): String = JSONObject().apply {
        if (deliverySource != null) put("deliverySource", deliverySource)
        put("id", line.id)
        put("company_id", line.companyId)
        put("purchase_order_id", line.purchaseOrderId)
        put("item_id", line.itemId ?: JSONObject.NULL)
        put("item_name", line.itemName)
        put("sku", line.sku ?: JSONObject.NULL)
        put("model_no", line.modelNo ?: JSONObject.NULL)
        put("quantity_ordered_milli", line.quantityOrderedMilli)
        put("quantity_received_milli", line.quantityReceivedMilli)
        put("unit_cost_paise", line.unitCostPaise)
        put("line_total_paise", line.lineTotalPaise)
        put("removed_at", line.removedAt ?: JSONObject.NULL)
        put("created_at", line.createdAt)
        put("updated_at", line.updatedAt)
        put("row_version", line.rowVersion)
        put("deleted_at", line.deletedAt ?: JSONObject.NULL)
    }.toString()

    fun purchaseOrderReceiptPayload(receipt: PurchaseOrderReceiptEntity): String = JSONObject().apply {
        put("id", receipt.id)
        put("company_id", receipt.companyId)
        put("purchase_order_id", receipt.purchaseOrderId)
        put("receipt_number", receipt.receiptNumber)
        put("voucher_id", receipt.voucherId ?: JSONObject.NULL)
        put("idempotency_key", receipt.idempotencyKey ?: JSONObject.NULL)
        put("total_amount_paise", receipt.totalAmountPaise)
        put("notes", receipt.notes ?: JSONObject.NULL)
        put("created_at", receipt.createdAt)
        put("updated_at", receipt.updatedAt)
        put("row_version", receipt.rowVersion)
        put("deleted_at", receipt.deletedAt ?: JSONObject.NULL)
    }.toString()

    fun purchaseOrderReceiptItemPayload(line: PurchaseOrderReceiptItemEntity): String = JSONObject().apply {
        put("id", line.id)
        put("company_id", line.companyId)
        put("receipt_id", line.receiptId)
        put("purchase_order_item_id", line.purchaseOrderItemId)
        put("quantity_milli", line.quantityMilli)
        put("unit_cost_paise", line.unitCostPaise)
        put("line_total_paise", line.lineTotalPaise)
        put("created_at", line.createdAt)
        put("updated_at", line.updatedAt)
        put("row_version", line.rowVersion)
        put("deleted_at", line.deletedAt ?: JSONObject.NULL)
    }.toString()
}
