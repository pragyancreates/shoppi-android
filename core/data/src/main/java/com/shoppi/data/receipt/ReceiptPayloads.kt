package com.shoppi.data.receipt

import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import org.json.JSONArray
import org.json.JSONObject

/** Receipt outbox entity type (spec section 10). */
internal const val ENTITY_TYPE_RECEIPT = "receipt"

/**
 * Pure outbox payload builder for receipts (spec section 10):
 * a function of the stored entities only, mirroring
 * InvoicePayloads discipline. Receipt columns use the snake_case
 * web column names (money in paise, the Android column names)
 * with allocations nested oldest-first; the same builder shapes
 * the create UPSERT and the reverse DELETE snapshot (Task 4).
 */
object ReceiptPayloads {

    fun receiptPayload(
        receipt: ReceiptEntity,
        allocations: List<ReceiptAllocationEntity>,
    ): String = JSONObject().apply {
        put("id", receipt.id)
        put("company_id", receipt.companyId)
        put("receipt_no", receipt.receiptNo)
        put("receipt_date", receipt.receiptDate)
        put("party_id", receipt.partyId)
        put("party_name", receipt.partyName)
        put("party_phone", receipt.partyPhone ?: JSONObject.NULL)
        put("amount_paise", receipt.amountPaise)
        put("payment_mode", receipt.paymentMode)
        put("note", receipt.note ?: JSONObject.NULL)
        put("idempotency_key", receipt.idempotencyKey)
        put("created_at", receipt.createdAt)
        put("updated_at", receipt.updatedAt)
        put("row_version", receipt.rowVersion)
        put("deleted_at", receipt.deletedAt ?: JSONObject.NULL)
        // Schema-v7 Daybook backlink (M15 Dv3): part of the row snapshot so
        // sync/backfill snapshots carry it.
        put("voucher_id", receipt.voucherId ?: JSONObject.NULL)
        put("allocations", JSONArray().apply {
            for (allocation in allocations) {
                put(JSONObject().apply {
                    put("allocation_type", allocation.allocationType)
                    put("invoice_id", allocation.invoiceId ?: JSONObject.NULL)
                    put("invoice_no", allocation.invoiceNo ?: JSONObject.NULL)
                    put("amount_paise", allocation.amountPaise)
                })
            }
        })
    }.toString()
}
