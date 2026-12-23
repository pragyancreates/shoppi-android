package com.shoppi.data.invoice

import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import org.json.JSONArray
import org.json.JSONObject

/** Invoice outbox entity type (web-shaped snake_case payload; spec section 9 step 9). */
internal const val ENTITY_TYPE_INVOICE = "invoice"

/**
 * Pure outbox payload builders for invoices (spec section 9 step
 * 9): functions of the stored entities only, so the save UPSERT
 * and the Task 4 DELETE snapshot share one shape. Header fields
 * use the web snake_case column names (money in paise, the Android
 * column names), lines nest with their serial rows, and the seller
 * snapshot (spec Dv1, Android-only) rides under a `seller` object
 * for the M23 sync mapping to decide. Lines/serials get no
 * individual outbox rows (M23 tripwire). Stock rows keep the
 * existing camelCase builders in the catalog package.
 */
object InvoicePayloads {

    fun invoicePayload(
        invoice: InvoiceEntity,
        lines: List<InvoiceLineEntity>,
        serialsByLineId: Map<String, List<InvoiceSerialEntity>>,
        receiptSource: String? = null,
    ): String = JSONObject().apply {
        if (receiptSource != null) put("receiptSource", receiptSource)
        put("id", invoice.id)
        put("company_id", invoice.companyId)
        put("invoice_no", invoice.invoiceNo)
        put("invoice_date", invoice.invoiceDate)
        put("buyer_name", invoice.buyerName)
        put("buyer_name_key", invoice.buyerNameKey)
        put("buyer_contact", invoice.buyerContact ?: JSONObject.NULL)
        put("buyer_address", invoice.buyerAddress ?: JSONObject.NULL)
        put("buyer_gstin", invoice.buyerGstin ?: JSONObject.NULL)
        put("buyer_state", invoice.buyerState ?: JSONObject.NULL)
        put("buyer_state_code", invoice.buyerStateCode ?: JSONObject.NULL)
        put("place_of_supply", invoice.placeOfSupply ?: JSONObject.NULL)
        put("place_of_supply_code", invoice.placeOfSupplyCode ?: JSONObject.NULL)
        put("payment_terms", invoice.paymentTerms)
        put("taxable_subtotal_paise", invoice.taxableSubtotalPaise)
        put("cgst_total_paise", invoice.cgstTotalPaise)
        put("sgst_total_paise", invoice.sgstTotalPaise)
        put("igst_total_paise", invoice.igstTotalPaise)
        put("grand_total_paise", invoice.grandTotalPaise)
        put("round_off_paise", invoice.roundOffPaise)
        put("amount_paid_paise", invoice.amountPaidPaise)
        put("party_id", invoice.partyId ?: JSONObject.NULL)
        put("voucher_id", invoice.voucherId ?: JSONObject.NULL)
        put("idempotency_key", invoice.idempotencyKey)
        put("payload_fingerprint", invoice.payloadFingerprint)
        put("source", invoice.source)
        put("created_at", invoice.createdAt)
        put("updated_at", invoice.updatedAt)
        put("row_version", invoice.rowVersion)
        put("deleted_at", invoice.deletedAt ?: JSONObject.NULL)
        put("seller", sellerObject(invoice))
        put("lines", linesArray(lines, serialsByLineId))
    }.toString()

    /**
     * Full-snapshot DELETE payload (existing DELETE convention:
     * the payload is the row as it was). Identical shape to the
     * UPSERT so sync can apply or drop the invoice from the same
     * builder (spec section 10).
     */
    fun invoiceDeletePayload(
        invoice: InvoiceEntity,
        lines: List<InvoiceLineEntity>,
        serialsByLineId: Map<String, List<InvoiceSerialEntity>>,
    ): String = invoicePayload(invoice, lines, serialsByLineId)

    private fun sellerObject(invoice: InvoiceEntity): JSONObject = JSONObject().apply {
        put("name", invoice.sellerName)
        put("gstin", invoice.sellerGstin ?: JSONObject.NULL)
        put("address_line1", invoice.sellerAddressLine1 ?: JSONObject.NULL)
        put("address_line2", invoice.sellerAddressLine2 ?: JSONObject.NULL)
        put("city", invoice.sellerCity ?: JSONObject.NULL)
        put("state", invoice.sellerState ?: JSONObject.NULL)
        put("state_code", invoice.sellerStateCode ?: JSONObject.NULL)
        put("pincode", invoice.sellerPincode ?: JSONObject.NULL)
        put("phone", invoice.sellerPhone ?: JSONObject.NULL)
        put("email", invoice.sellerEmail ?: JSONObject.NULL)
        put("bank_name", invoice.sellerBankName ?: JSONObject.NULL)
        put("bank_account_holder", invoice.sellerBankAccountHolder ?: JSONObject.NULL)
        put("bank_account_number", invoice.sellerBankAccountNumber ?: JSONObject.NULL)
        put("bank_branch", invoice.sellerBankBranch ?: JSONObject.NULL)
        put("bank_ifsc", invoice.sellerBankIfsc ?: JSONObject.NULL)
    }

    private fun linesArray(
        lines: List<InvoiceLineEntity>,
        serialsByLineId: Map<String, List<InvoiceSerialEntity>>,
    ): JSONArray = JSONArray().apply {
        for (line in lines) {
            put(JSONObject().apply {
                put("id", line.id)
                put("company_id", line.companyId)
                put("invoice_id", line.invoiceId)
                put("item_id", line.itemId ?: JSONObject.NULL)
                put("position", line.position)
                put("description", line.description)
                put("model_no", line.modelNo ?: JSONObject.NULL)
                put("hsn_sac", line.hsnSac ?: JSONObject.NULL)
                put("quantity_milli", line.quantityMilli)
                put("unit", line.unit)
                put("rate_inclusive_paise", line.rateInclusivePaise)
                put("gst_rate_percent", line.gstRatePercent)
                put("discount_bps", line.discountBps)
                put("taxable_amount_paise", line.taxableAmountPaise)
                put("cgst_amount_paise", line.cgstAmountPaise)
                put("sgst_amount_paise", line.sgstAmountPaise)
                put("igst_amount_paise", line.igstAmountPaise)
                put("line_total_paise", line.lineTotalPaise)
                put("serial_no", line.serialNo)
                put("is_stock_tracked", line.isStockTracked)
                put("service_note", line.serviceNote ?: JSONObject.NULL)
                put("serials", serialsArray(serialsByLineId[line.id].orEmpty()))
            })
        }
    }

    private fun serialsArray(serials: List<InvoiceSerialEntity>): JSONArray = JSONArray().apply {
        for (serial in serials) {
            put(JSONObject().apply {
                put("id", serial.id)
                put("serial_number", serial.serialNumber)
                put("serial_normalized", serial.serialNormalized)
            })
        }
    }
}
