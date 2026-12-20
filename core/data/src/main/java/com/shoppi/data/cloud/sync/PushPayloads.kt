package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.cloudJson
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.math.BigDecimal
import java.time.Instant

/**
 * Pure local-entity -> server-payload builders (M23 Task 4).
 *
 * Web parity: every key is the snake_case column/JSONB key read by the v1 RPC
 * bodies pinned in Task 1 (00043/00046/00047/00050/00054); money is sent as
 * rupees decimal strings and quantities as milli-decimal strings because the
 * SQL bodies cast text -> numeric. No Double anywhere, and no server-maintained
 * row_version/updated_at/created_at/deleted_at keys are emitted.
 */
object PushPayloads {

    /** create_sales_invoice_v2 payload: header object + p_items array. */
    data class InvoicePushPayload(val invoice: JsonObject, val items: JsonArray)

    /**
     * Typed stand-in for record_stock_movement_v2's scalar params (there is no
     * JSONB body). Field names mirror applied 00058's p_client_ref /
     * p_client_movement_id additions; clientRef is the idempotency carrier.
     */
    data class MovementCall(
        val itemId: String,
        val movementType: String,
        val quantity: String,
        val notes: String?,
        val clientRef: String,
        val clientMovementId: String?,
    )

    fun companyPayload(company: CompanyEntity): JsonObject = buildJsonObject {
        put("id", company.cloudCompanyId ?: company.id)
        put("name", company.name)
        putNullable("gstin", company.gstin)
        put("state", company.state)
        put("state_code", company.stateCode)
        put("address", company.addressLine1)
        put("address_line2", company.addressLine2)
        put("city", company.city)
        put("pincode", company.pincode)
        put("phone", company.phone)
        put("email", company.email)
        put("bank_name", company.bankName)
        put("bank_account_holder", company.bankAccountHolder)
        put("bank_account_number", company.bankAccountNumber)
        put("bank_branch_ifsc", company.bankIfsc)
        put("invoice_prefix", company.invoicePrefix)
        put("shop_type", company.shopType)
        putNullable("onboarding_completed_at", company.onboardingCompletedAt?.let(::iso))
    }

    fun categoryPayload(category: CategoryEntity): JsonObject = buildJsonObject {
        put("id", category.id)
        put("company_id", category.companyId)
        put("name", category.name)
        putNullable("slug", category.slug)
    }

    /**
     * C5: opening-debt columns are deliberately excluded — they only move via
     * set_customer_opening_debt, so an upsert can never overwrite server debt.
     */
    fun partyPayload(party: PartyEntity): JsonObject = buildJsonObject {
        put("id", party.id)
        put("company_id", party.companyId)
        put("name", party.name)
        put("parent_group", party.parentGroup)
        put("party_type", party.partyType)
        put("balance_type", party.balanceType)
        putNullable("phone", party.phone)
        putNullable("email", party.email)
        putNullable("address", party.address)
        putNullable("city", party.city)
        putNullable("state", party.state)
        putNullable("state_code", party.stateCode)
        putNullable("gstin", party.gstin)
        putNullable("contact_person", party.contactPerson)
        putNullable("notes", party.notes)
        putNullable("lead_time_days", party.leadTimeDays)
        putNullable("payment_terms", party.paymentTerms)
        putNullable("min_order_qty", party.minOrderQtyMilli?.let(::quantity))
        put("is_active", party.isActive)
        putNullable("tally_guid", party.tallyGuid)
    }

    /**
     * M22 gate lesson: current_stock/reorder_point are signed snapshots. Format
     * the milli value verbatim (including a leading '-'); Quantity.parse is
     * unsigned and must not be used for these two columns.
     */
    fun stockItemPayload(item: StockItemEntity): JsonObject = buildJsonObject {
        put("id", item.id)
        put("company_id", item.companyId)
        put("sku", item.sku)
        putNullable("barcode", item.barcode)
        put("name", item.name)
        putNullable("brand", item.brand)
        putNullable("model_no", item.modelNo)
        put("category_id", item.categoryId)
        put("source_name", item.sourceName)
        putNullable("hsn_sac", item.hsnSac)
        put("gst_rate", percent(item.gstRateBp))
        put("unit", item.unit)
        put("current_stock", quantity(item.currentStockMilli))
        put("reorder_point", quantity(item.reorderPointMilli))
        put("cost_price", rupees(item.costPricePaise))
        put("selling_price", rupees(item.sellingPricePaise))
        putNullable("supplier_id", item.supplierId)
        put("status", item.status)
        put("is_stock_tracked", item.isStockTracked)
        put("attributes", cloudJson.parseToJsonElement(item.attributesJson))
        putNullable("preset_key", item.presetKey)
        put("model_no_not_applicable", item.modelNoNotApplicable)
        put("needs_review", item.needsReview)
        putNullable("tally_guid", item.tallyGuid)
    }

    /** company_presets has composite key (company_id, preset_key) and no id. */
    fun companyPresetPayload(preset: CompanyPresetEntity): JsonObject = buildJsonObject {
        put("company_id", preset.companyId)
        put("preset_key", preset.presetKey)
        put("source", preset.source)
        put("enabled_at", iso(preset.createdAt))
    }

    fun customPresetPayload(preset: CompanyCustomPresetEntity): JsonObject = buildJsonObject {
        put("id", preset.id)
        put("company_id", preset.companyId)
        put("key", preset.key)
        put("label", preset.label)
        putNullable("base_preset_key", preset.basePresetKey)
        put("fields", cloudJson.parseToJsonElement(preset.fieldsJson))
        putNullable("default_hsn", preset.defaultHsn)
        put("default_gst", percent(preset.defaultGstPercent.toLong() * 100L))
        put("default_unit", preset.defaultUnit)
        put("default_is_stock_tracked", preset.defaultIsStockTracked)
        put("has_model_no", preset.hasModelNo)
        put("category_id", preset.categoryId)
        put("is_active", preset.isActive)
    }

    /**
     * Dv3: local-only users never leave the device. The allow-list is exactly
     * the user_profiles columns; password/lockout/auth bookkeeping are absent.
     */
    fun userProfilePayload(user: LocalUserEntity): JsonObject? {
        val cloudId = user.cloudUserId ?: return null
        // user_profiles has no verified is_active column (web schema.sql:123-131,
        // CloudProfileDto). The local active flag stays local-only (I2).
        return buildJsonObject {
            put("id", cloudId)
            put("company_id", user.companyId)
            put("username", user.username)
            put("email", user.email)
            put("full_name", user.displayName)
            put("role", user.role)
        }
    }

    /**
     * 00043 pins: the idempotency key is an RPC param, never a payload key.
     * Client ids are carried in p_invoice.id / each p_items element's id.
     */
    fun invoicePayload(
        invoice: InvoiceEntity,
        lines: List<InvoiceLineEntity>,
        serialsByLineId: Map<String, List<InvoiceSerialEntity>>,
    ): InvoicePushPayload {
        val header = buildJsonObject {
            put("id", invoice.id)
            put("invoice_no", invoice.invoiceNo)
            put("invoice_date", invoice.invoiceDate)
            put("buyer_name", invoice.buyerName)
            putNullable("buyer_contact", invoice.buyerContact)
            putNullable("buyer_address", invoice.buyerAddress)
            putNullable("buyer_gstin", invoice.buyerGstin)
            putNullable("buyer_state", invoice.buyerState)
            putNullable("buyer_state_code", invoice.buyerStateCode)
            putNullable("place_of_supply", invoice.placeOfSupply)
            put("payment_terms", invoice.paymentTerms)
            put("taxable_subtotal", rupees(invoice.taxableSubtotalPaise))
            put("cgst_total", rupees(invoice.cgstTotalPaise))
            put("sgst_total", rupees(invoice.sgstTotalPaise))
            put("igst_total", rupees(invoice.igstTotalPaise))
            put("round_off", rupees(invoice.roundOffPaise))
            put("grand_total", rupees(invoice.grandTotalPaise))
            putNullable("party_id", invoice.partyId)
            put("amount_paid", rupees(invoice.amountPaidPaise))
        }
        val items = buildJsonArray {
            lines.forEach { line ->
                add(buildJsonObject {
                    put("id", line.id)
                    putNullable("item_id", line.itemId)
                    put("description", line.description)
                    putNullable("model_no", line.modelNo)
                    putNullable("hsn_sac", line.hsnSac)
                    put("quantity", quantity(line.quantityMilli))
                    put("unit", line.unit)
                    put("rate_inclusive", rupees(line.rateInclusivePaise))
                    put("gst_rate", percent(line.gstRatePercent.toLong() * 100L))
                    put("discount_percent", percent(line.discountBps.toLong()))
                    put("taxable_amount", rupees(line.taxableAmountPaise))
                    put("cgst_amount", rupees(line.cgstAmountPaise))
                    put("sgst_amount", rupees(line.sgstAmountPaise))
                    put("igst_amount", rupees(line.igstAmountPaise))
                    put("line_total", rupees(line.lineTotalPaise))
                    put("serial_no", line.serialNo)
                    put("serial_numbers", serials(line.serialNo, serialsByLineId[line.id]))
                    put("is_stock_tracked", line.isStockTracked)
                    putNullable("service_note", line.serviceNote)
                })
            }
        }
        return InvoicePushPayload(header, items)
    }

    /** 00050 pins: exactly five keys; the client voucher id is an RPC param. */
    fun receiptPayload(receipt: ReceiptEntity): JsonObject = buildJsonObject {
        put("party_id", receipt.partyId)
        put("receipt_date", receipt.receiptDate)
        put("amount", rupees(receipt.amountPaise))
        put("payment_mode", receipt.paymentMode)
        putNullable("note", receipt.note)
    }

    /** 00046: header keys read by create_purchase_order_v2 / update_purchase_order. */
    fun purchaseOrderPayload(po: PurchaseOrderEntity): JsonObject = buildJsonObject {
        put("supplier_id", po.supplierId)
        putNullable("expected_delivery_date", po.expectedDeliveryDate)
        putNullable("notes", po.notes)
    }

    fun purchaseOrderItemsPayload(items: List<PurchaseOrderItemEntity>): JsonArray = buildJsonArray {
        items.forEach { item ->
            add(buildJsonObject {
                put("id", item.id)
                putNullable("item_id", item.itemId)
                put("quantity_ordered", quantity(item.quantityOrderedMilli))
                put("unit_cost", rupees(item.unitCostPaise))
            })
        }
    }

    /** I4: company_presets is keyed by (company_id, preset_key), not id. */
    fun masterIdColumn(table: String): String = if (table == "company_presets") "preset_key" else "id"

    /** 00047: purchase_order_item_id + quantity, with the client receipt line id. */
    fun receiveItemsPayload(lines: List<PurchaseOrderReceiptItemEntity>): JsonArray = buildJsonArray {
        lines.forEach { line ->
            add(buildJsonObject {
                put("purchase_order_item_id", line.purchaseOrderItemId)
                put("quantity", quantity(line.quantityMilli))
                put("id", line.id)
            })
        }
    }

    /** Local ledger types -> the three movement types the v2 function accepts. */
    fun movementCall(
        movement: StockMovementEntity,
        clientRef: String,
        clientMovementId: String? = null,
    ): MovementCall {
        val type = when (movement.movementType.lowercase()) {
            // I1: canonical MovementTypeLabel/AnalyticsMovementKind group
            // invoice_reversal with received (restock); v2 shipped is -abs(qty).
            "purchase", "received", "return", "opening", "invoice_reversal" -> "received"
            "sale", "shipped" -> "shipped"
            "adjustment", "adjusted" -> "adjusted"
            else -> "adjusted"
        }
        return MovementCall(
            itemId = movement.itemId.orEmpty(),
            movementType = type,
            quantity = quantity(movement.quantityDeltaMilli),
            notes = movement.notes,
            clientRef = clientRef,
            clientMovementId = clientMovementId,
        )
    }

    // ---------- pure conversions (no Double) ----------

    private fun rupees(paise: Long): String =
        BigDecimal.valueOf(paise).movePointLeft(2).toPlainString()

    /** Signed milli -> decimal string; preserves '-' for stock snapshots. */
    private fun quantity(milli: Long): String =
        BigDecimal.valueOf(milli).movePointLeft(3).toPlainString()

    /** Basis points / percent -> decimal string. */
    private fun percent(bps: Long): String =
        BigDecimal.valueOf(bps).movePointLeft(2).toPlainString()

    private fun iso(epochMs: Long): String = Instant.ofEpochMilli(epochMs).toString()

    private fun serials(fallback: String, rows: List<InvoiceSerialEntity>?): JsonArray = buildJsonArray {
        val values = rows.orEmpty().map { it.serialNumber }.ifEmpty { listOf(fallback).filter { it.isNotBlank() } }
        values.forEach { add(JsonPrimitive(it)) }
    }

    private fun JsonObjectBuilder.putNullable(key: String, value: String?) {
        put(key, value?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun JsonObjectBuilder.putNullable(key: String, value: Int?) {
        put(key, value?.let { JsonPrimitive(it) } ?: JsonNull)
    }

    private fun JsonObjectBuilder.putNullable(key: String, value: JsonElement?) {
        put(key, value ?: JsonNull)
    }

    // This serialization version exposes only put(String, JsonElement); these
    // overloads keep every builder readable without scattering JsonPrimitive(...).
    private fun JsonObjectBuilder.put(key: String, value: String?) {
        put(key, value?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun JsonObjectBuilder.put(key: String, value: Boolean) {
        put(key, JsonPrimitive(value))
    }

    private fun JsonObjectBuilder.put(key: String, value: Int) {
        put(key, JsonPrimitive(value))
    }
}