package com.shoppi.data.voucher

import com.shoppi.database.entity.VoucherEntity
import org.json.JSONObject

/** Voucher outbox entity type (web-shaped snake_case payload; spec Dv3). */
internal const val ENTITY_TYPE_VOUCHER = "voucher"

/**
 * Pure outbox payload builder for vouchers (M15 spec Dv1/Dv3): a
 * function of the stored entity only, mirroring
 * `InvoicePayloads`/`ReceiptPayloads` discipline. Columns use the
 * web `vouchers` snake_case names; money stays Long paise (the
 * Android column names). The same builder shapes the create UPSERT
 * and the delete/reverse DELETE snapshot (full-snapshot house
 * convention).
 */
object VoucherPayloads {

    fun voucherPayload(voucher: VoucherEntity): String = JSONObject().apply {
        put("id", voucher.id)
        put("company_id", voucher.companyId)
        put("voucher_number", voucher.voucherNumber)
        put("voucher_type", voucher.voucherType)
        put("voucher_date", voucher.voucherDate)
        put("party_id", voucher.partyId ?: JSONObject.NULL)
        put("party_name", voucher.partyName)
        put("total_amount_paise", voucher.totalAmountPaise)
        put("narration", voucher.narration)
        put("state_name", voucher.stateName ?: JSONObject.NULL)
        put("payment_mode", voucher.paymentMode ?: JSONObject.NULL)
        put("source", voucher.source)
        put("tally_guid", voucher.tallyGuid ?: JSONObject.NULL)
        put("created_at", voucher.createdAt)
        put("updated_at", voucher.updatedAt)
        put("row_version", voucher.rowVersion)
        put("deleted_at", voucher.deletedAt ?: JSONObject.NULL)
    }.toString()

    /**
     * Full-snapshot DELETE payload (existing DELETE convention:
     * the payload is the row as it was), identical shape to the
     * UPSERT so sync can apply or drop the voucher from the same
     * builder.
     */
    fun voucherDeletePayload(voucher: VoucherEntity): String = voucherPayload(voucher)
}
