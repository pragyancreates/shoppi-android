package com.shoppi.feature.invoices.editor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Autosave payload for the single company draft (spec Dv12):
 * durable editor fields only — header, buyer (+ selection),
 * lines, payment and the per-session idempotency key. Transient
 * state (suggestions, ambiguity picker, outcome, totals, live
 * field errors) is recomputed on restore and never serialized.
 * Built with the kotlinx JSON builders (pure JVM, so the VM unit
 * tests exercise the real codec without Android stubs).
 *
 * Malformed or foreign-version payloads deserialize to null and
 * the editor starts fresh rather than failing.
 */
object InvoiceDraftSerializer {

    private const val VERSION = 1

    fun serialize(state: InvoiceEditorUiState): String = buildJsonObject {
        put("version", VERSION)
        put("idempotencyKey", state.idempotencyKey)
        state.draftId?.let { put("draftId", it) }
        put("invoiceNoText", state.invoiceNoText)
        put("invoiceDateText", state.invoiceDateText)
        put("paymentTerms", state.paymentTerms)
        put("buyerName", state.buyerName)
        state.selectedPartyId?.let { put("selectedPartyId", it) }
        state.selectedCustomerName?.let { put("selectedCustomerName", it) }
        put("buyerPhone", state.buyerPhone)
        put("buyerAddress", state.buyerAddress)
        put("buyerGstin", state.buyerGstin)
        put("buyerStateName", state.buyerStateName)
        put("buyerStateCode", state.buyerStateCode)
        put("placeOfSupplyName", state.placeOfSupplyName)
        put("placeOfSupplyCode", state.placeOfSupplyCode)
        put("placeOfSupplyTouched", state.placeOfSupplyTouched)
        put("payLater", state.payLater)
        put("amountPaidNowText", state.amountPaidNowText)
        put("lines", buildJsonArray {
            state.lines.forEach { line ->
                add(buildJsonObject {
                    put("key", line.key)
                    line.itemId?.let { put("itemId", it) }
                    put("description", line.description)
                    put("modelNo", line.modelNo)
                    put("hsnSac", line.hsnSac)
                    put("quantityText", line.quantityText)
                    put("unit", line.unit)
                    put("rateText", line.rateText)
                    put("gstRatePercent", line.gstRatePercent)
                    put("discountPercentText", line.discountPercentText)
                    put("serials", buildJsonArray { line.serials.forEach { add(it) } })
                    put("isStockTracked", line.isStockTracked)
                    put("isService", line.isService)
                    put("serviceNote", line.serviceNote)
                })
            }
        })
    }.toString()

    fun deserialize(payloadJson: String): InvoiceEditorUiState? = try {
        val root = Json.parseToJsonElement(payloadJson).jsonObject
        if (root["version"]?.jsonPrimitive?.intOrNull != VERSION) {
            null
        } else {
            val key = root.str("idempotencyKey")
            if (key.isNullOrBlank()) {
                null
            } else {
                val lines = root["lines"]?.jsonArray?.mapNotNull { el ->
                    val o = el.jsonObject
                    val lineKey = o.str("key")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    InvoiceDraftLine(
                        key = lineKey,
                        itemId = o.str("itemId"),
                        description = o.str("description").orEmpty(),
                        modelNo = o.str("modelNo").orEmpty(),
                        hsnSac = o.str("hsnSac").orEmpty(),
                        quantityText = o.str("quantityText") ?: "1",
                        unit = o.str("unit") ?: "Nos",
                        rateText = o.str("rateText").orEmpty(),
                        gstRatePercent = o["gstRatePercent"]?.jsonPrimitive?.intOrNull ?: 18,
                        discountPercentText = o.str("discountPercentText").orEmpty(),
                        serials = o["serials"]?.jsonArray?.mapNotNull {
                            it.jsonPrimitive.contentOrNull
                        }.orEmpty(),
                        isStockTracked = o["isStockTracked"]?.jsonPrimitive?.booleanOrNull ?: false,
                        isService = o["isService"]?.jsonPrimitive?.booleanOrNull ?: false,
                        serviceNote = o.str("serviceNote").orEmpty(),
                    )
                }.orEmpty()
                InvoiceEditorUiState(
                    invoiceNoText = root.str("invoiceNoText").orEmpty(),
                    invoiceDateText = root.str("invoiceDateText").orEmpty(),
                    paymentTerms = root.str("paymentTerms") ?: DEFAULT_INVOICE_PAYMENT_TERMS,
                    buyerName = root.str("buyerName").orEmpty(),
                    selectedPartyId = root.str("selectedPartyId"),
                    selectedCustomerName = root.str("selectedCustomerName"),
                    buyerPhone = root.str("buyerPhone").orEmpty(),
                    buyerAddress = root.str("buyerAddress").orEmpty(),
                    buyerGstin = root.str("buyerGstin").orEmpty(),
                    buyerStateName = root.str("buyerStateName").orEmpty(),
                    buyerStateCode = root.str("buyerStateCode").orEmpty(),
                    placeOfSupplyName = root.str("placeOfSupplyName").orEmpty(),
                    placeOfSupplyCode = root.str("placeOfSupplyCode").orEmpty(),
                    placeOfSupplyTouched =
                        root["placeOfSupplyTouched"]?.jsonPrimitive?.booleanOrNull ?: false,
                    lines = lines.ifEmpty { listOf(InvoiceDraftLine.blank("line-1")) },
                    payLater = root["payLater"]?.jsonPrimitive?.booleanOrNull ?: false,
                    amountPaidNowText = root.str("amountPaidNowText").orEmpty(),
                    idempotencyKey = key,
                    draftId = root.str("draftId"),
                )
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun kotlinx.serialization.json.JsonObject.str(name: String): String? =
        this[name]?.jsonPrimitive?.contentOrNull
}
