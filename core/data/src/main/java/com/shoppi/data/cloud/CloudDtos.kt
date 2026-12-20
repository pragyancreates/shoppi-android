package com.shoppi.data.cloud

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

/**
 * Download DTOs for the M22 master-data tables (spec §6.6).
 *
 * Cloud column names are verified against the web repo (read-only):
 * - `companies`: `supabase/schema.sql:10-25` (baseline `address`, combined
 *   `bank_branch_ifsc`) + `00039_company_profile_onboarding.sql:18-23`
 *   (`address_line2`, `city`, `pincode`, `shop_type`, `onboarding_completed_at`)
 *   + `00013` (`status`) + `00030` (`invoice_prefix`); audit 01 §1.1.
 * - `user_profiles`: `supabase/schema.sql:123-131` + live `email` (audit 01 §1.2,
 *   T1 probe); audit 01 §1.2.
 * - `categories`: `docs/migrations/00015_catalog_taxonomy.sql:8-20`; audit 01 §1.4.
 * - `company_presets` / `company_custom_presets`: `docs/migrations/00038_preset_catalog.sql:56-103`;
 *   audit 01 §1.12. `company_presets` has composite PK `(company_id, preset_key)` —
 *   **no `id` column** (T1 incident 3), so paging/counts select `*` and order by
 *   `preset_key`.
 * - `parties`: `supabase/schema.sql:28-46` + `00030` (opening date/note) +
 *   `00041_supplier_persistence.sql:6-12` (supplier columns); audit 01 §1.3.
 * - `stock_items`: `supabase/schema.sql:52-70` + `00015:84-96`, `00019` (`status`),
 *   `00038:26-29` (preset flags), `00041:21-28` (`supplier_id`), `00044` (`barcode`);
 *   audit 01 §1.5.
 *
 * PostgREST returns `numeric` columns as JSON strings (audit 01 §Conventions /
 * `src/lib/customer-ledger.ts:17-20`) so every money/quantity/rate field stays
 * a `String` here and is converted with `Money.fromRupees` / `Quantity.parse`
 * in the mapper. `jsonb` columns (`attributes`, preset `fields`) stay
 * `JsonElement` and are stored verbatim as text. `ignoreUnknownKeys` tolerates
 * live-only columns not present in the tracked migrations.
 */
internal val cloudJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/** One append-only 00058 change-log row consumed by the delta pull (M23 Task 4). */
data class SyncChange(
    val seq: Long,
    val table: String,
    val entityId: String,
    val op: String,
)

/** Null-safe `timestamptz` ISO → epoch millis; fallback for non-null local columns. */
internal fun isoToEpochMillis(value: String?): Long? = value?.let {
    try {
        Instant.parse(it).toEpochMilliseconds()
    } catch (_: Exception) {
        null
    }
}

@Serializable
data class CloudCompanyDto(
    val id: String = "",
    val name: String = "",
    val gstin: String? = null,
    val state: String? = null,
    @SerialName("state_code") val stateCode: String? = null,
    /** Web baseline `address` is the local first address line (mig 00039 note). */
    val address: String? = null,
    @SerialName("address_line2") val addressLine2: String? = null,
    val city: String? = null,
    val pincode: String? = null,
    val phone: String? = null,
    val email: String? = null,
    @SerialName("bank_name") val bankName: String? = null,
    @SerialName("bank_account_holder") val bankAccountHolder: String? = null,
    @SerialName("bank_account_number") val bankAccountNumber: String? = null,
    /** Web single "Branch & IFSC" field; Android preserves it verbatim in `bankIfsc`. */
    @SerialName("bank_branch_ifsc") val bankBranchIfsc: String? = null,
    @SerialName("invoice_prefix") val invoicePrefix: String? = null,
    @SerialName("shop_type") val shopType: String? = null,
    /** No local column (Dv6): read for detection/summary, never stored by the mapper. */
    val status: String? = null,
    @SerialName("onboarding_completed_at") val onboardingCompletedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    /** M23 00058 optimistic-version column; import keeps its 1L baseline. */
    @SerialName("row_version") val rowVersion: Long? = null,
)

@Serializable
data class CloudProfileDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("row_version") val rowVersion: Long? = null,
    val username: String? = null,
    /** Live-only column (T1); C5 placeholder covers null. */
    val email: String? = null,
    @SerialName("full_name") val fullName: String? = null,
    val role: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudCategoryDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("row_version") val rowVersion: Long? = null,
    val name: String = "",
    val slug: String? = null,
    /** Dropped-and-counted (C3) — no local column. */
    @SerialName("parent_id") val parentId: String? = null,
    val aliases: List<String>? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
    @SerialName("is_active") val isActive: Boolean? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudCompanyPresetDto(
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("preset_key") val presetKey: String = "",
    @SerialName("row_version") val rowVersion: Long? = null,
    val source: String? = null,
    /** `enabled_at` is the local `created_at` (enable timestamp). */
    @SerialName("enabled_at") val enabledAt: String? = null,
)

@Serializable
data class CloudCustomPresetDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("row_version") val rowVersion: Long? = null,
    val key: String = "",
    val label: String = "",
    @SerialName("base_preset_key") val basePresetKey: String? = null,
    /** jsonb array → stored verbatim as `fields_json`. */
    val fields: JsonElement? = null,
    @SerialName("default_hsn") val defaultHsn: String? = null,
    @SerialName("default_gst") val defaultGst: String? = null,
    @SerialName("default_unit") val defaultUnit: String? = null,
    @SerialName("default_is_stock_tracked") val defaultIsStockTracked: Boolean? = null,
    @SerialName("has_model_no") val hasModelNo: Boolean? = null,
    @SerialName("category_id") val categoryId: String? = null,
    @SerialName("is_active") val isActive: Boolean? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudPartyDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("row_version") val rowVersion: Long? = null,
    val name: String = "",
    @SerialName("parent_group") val parentGroup: String? = null,
    @SerialName("party_type") val partyType: String? = null,
    val gstin: String? = null,
    val state: String? = null,
    @SerialName("state_code") val stateCode: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val address: String? = null,
    val city: String? = null,
    /** numeric(15,2) rupees → paise. */
    @SerialName("opening_balance") val openingBalance: String? = null,
    @SerialName("opening_balance_date") val openingBalanceDate: String? = null,
    @SerialName("opening_balance_note") val openingBalanceNote: String? = null,
    @SerialName("balance_type") val balanceType: String? = null,
    @SerialName("contact_person") val contactPerson: String? = null,
    val notes: String? = null,
    @SerialName("lead_time_days") val leadTimeDays: Int? = null,
    @SerialName("payment_terms") val paymentTerms: String? = null,
    /** numeric(15,3) → milli. */
    @SerialName("min_order_qty") val minOrderQty: String? = null,
    @SerialName("is_active") val isActive: Boolean? = null,
    @SerialName("tally_guid") val tallyGuid: String? = null,
    /** Generated on the web — recomputed locally; wire values ignored. */
    @SerialName("name_key") val nameKey: String? = null,
    @SerialName("phone_normalized") val phoneNormalized: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudItemDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("row_version") val rowVersion: Long? = null,
    val sku: String = "",
    val barcode: String? = null,
    val name: String = "",
    val brand: String? = null,
    @SerialName("model_no") val modelNo: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    @SerialName("source_name") val sourceName: String? = null,
    @SerialName("hsn_sac") val hsnSac: String? = null,
    /** numeric(5,2) percent → basis points (×100). */
    @SerialName("gst_rate") val gstRate: String? = null,
    val unit: String? = null,
    /** numeric(12,2) → milli; imported verbatim as the cutover stock snapshot. */
    @SerialName("current_stock") val currentStock: String? = null,
    @SerialName("reorder_point") val reorderPoint: String? = null,
    @SerialName("cost_price") val costPrice: String? = null,
    @SerialName("selling_price") val sellingPrice: String? = null,
    /** Kept only when the supplier party was imported, else null (FK safety). */
    @SerialName("supplier_id") val supplierId: String? = null,
    val status: String? = null,
    @SerialName("is_stock_tracked") val isStockTracked: Boolean? = null,
    /** jsonb → stored verbatim as `attributes_json`. */
    val attributes: JsonElement? = null,
    @SerialName("preset_key") val presetKey: String? = null,
    @SerialName("model_no_not_applicable") val modelNoNotApplicable: Boolean? = null,
    @SerialName("needs_review") val needsReview: Boolean? = null,
    @SerialName("tally_guid") val tallyGuid: String? = null,
    /** Generated; not imported (local FTS rebuilds it). */
    @SerialName("search_text") val searchText: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** Read a non-blank string key from a jsonb payload (e.g. voucher `raw_payload`). */
internal fun payloadString(value: JsonElement?, key: String): String? {
    val obj = value as? JsonObject ?: return null
    val primitive = obj[key] as? JsonPrimitive ?: return null
    return primitive.content.takeIf { it.isNotBlank() }
}

/**
 * Financial DTOs (M22 Task 4). Column verification (all read-only web truth):
 * - `invoices`: audit 01 §1.6 + `supabase/schema.sql:97-120` (baseline) +
 *   migrations 00017 (`voucher_id`, `idempotency_key`), 00025 (composite unique),
 *   00030 (`party_id`, `amount_paid`, generated `balance_due`/`payment_status`),
 *   00042/00043 (`payload_fingerprint`), 00048 (`source`, `tally_guid`, `import_batch_id`).
 * - `invoice_items`: audit 01 §1.7 + mig 00016/00027/00035/00052 (`serial_no` is the
 *   legacy joined text; `invoice_item_serial_numbers` is the normalized registry).
 * - `invoice_item_serial_numbers`: audit 01 §1.13 (`serial_normalized` generated).
 * - `vouchers`: audit 01 §1.9 (baseline + 00030/00048); `raw_payload` jsonb holds
 *   the receipt provenance written by mig 00050 (`source`, `payment_mode`, `note`,
 *   `allocations`).
 * - `receipt_allocations`: audit 01 §1.10 + mig 00030 (`receipt_voucher_id`,
 *   `allocation_type` invoice|opening, `amount`).
 * - POs: audit 01 §1.11 + mig 00045 (four tables).
 * - `stock_movements`: audit 01 §1.8 + mig 00016/00021 (`item_id` nullable,
 *   signed `quantity_delta`).
 * All numerics stay `String` until converted by `:core:model`; timestamps are ISO.
 */

@Serializable
data class CloudInvoiceDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("invoice_no") val invoiceNo: String = "",
    @SerialName("invoice_date") val invoiceDate: String = "",
    @SerialName("buyer_name") val buyerName: String = "",
    @SerialName("buyer_contact") val buyerContact: String? = null,
    @SerialName("buyer_address") val buyerAddress: String? = null,
    @SerialName("buyer_gstin") val buyerGstin: String? = null,
    @SerialName("buyer_state") val buyerState: String? = null,
    @SerialName("buyer_state_code") val buyerStateCode: String? = null,
    @SerialName("place_of_supply") val placeOfSupply: String? = null,
    @SerialName("payment_terms") val paymentTerms: String? = null,
    @SerialName("taxable_subtotal") val taxableSubtotal: String? = null,
    @SerialName("cgst_total") val cgstTotal: String? = null,
    @SerialName("sgst_total") val sgstTotal: String? = null,
    @SerialName("igst_total") val igstTotal: String? = null,
    @SerialName("round_off") val roundOff: String? = null,
    @SerialName("grand_total") val grandTotal: String? = null,
    /** Cloud generated compatibility columns: decoded, never stored locally (Dv10). */
    val status: String? = null,
    @SerialName("balance_due") val balanceDue: String? = null,
    @SerialName("payment_status") val paymentStatus: String? = null,
    /** Client JSONB snapshot: dropped (normalized lines are the local truth). */
    @SerialName("line_items") val lineItems: JsonElement? = null,
    @SerialName("voucher_id") val voucherId: String? = null,
    @SerialName("idempotency_key") val idempotencyKey: String? = null,
    @SerialName("party_id") val partyId: String? = null,
    @SerialName("amount_paid") val amountPaid: String? = null,
    @SerialName("payload_fingerprint") val payloadFingerprint: String? = null,
    val source: String? = null,
    @SerialName("tally_guid") val tallyGuid: String? = null,
    @SerialName("import_batch_id") val importBatchId: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudInvoiceItemDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("invoice_id") val invoiceId: String = "",
    @SerialName("item_id") val itemId: String? = null,
    val description: String = "",
    @SerialName("model_no") val modelNo: String? = null,
    @SerialName("hsn_sac") val hsnSac: String? = null,
    val quantity: String? = null,
    val unit: String? = null,
    @SerialName("rate_inclusive") val rateInclusive: String? = null,
    @SerialName("gst_rate") val gstRate: String? = null,
    @SerialName("discount_percent") val discountPercent: String? = null,
    @SerialName("taxable_amount") val taxableAmount: String? = null,
    @SerialName("cgst_amount") val cgstAmount: String? = null,
    @SerialName("sgst_amount") val sgstAmount: String? = null,
    @SerialName("igst_amount") val igstAmount: String? = null,
    @SerialName("line_total") val lineTotal: String? = null,
    /** Legacy joined text — dropped; local serial text is rebuilt from the registry. */
    @SerialName("serial_no") val serialNo: String? = null,
    @SerialName("is_stock_tracked") val isStockTracked: Boolean? = null,
    @SerialName("service_note") val serviceNote: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudInvoiceSerialDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("invoice_id") val invoiceId: String = "",
    @SerialName("invoice_item_id") val invoiceItemId: String = "",
    /** Wire value decoded then normalized locally (generated `serial_normalized` recomputed). */
    @SerialName("serial_number") val serialNumber: String = "",
    @SerialName("serial_normalized") val serialNormalized: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudVoucherDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("voucher_number") val voucherNumber: String = "",
    @SerialName("voucher_type") val voucherType: String = "",
    @SerialName("voucher_date") val voucherDate: String = "",
    @SerialName("party_id") val partyId: String? = null,
    @SerialName("party_name") val partyName: String = "",
    @SerialName("total_amount") val totalAmount: String? = null,
    val narration: String? = null,
    @SerialName("state_name") val stateName: String? = null,
    /** jsonb provenance; not stored as a column — recovered per-table (C4). */
    @SerialName("raw_payload") val rawPayload: JsonElement? = null,
    val source: String? = null,
    @SerialName("tally_guid") val tallyGuid: String? = null,
    @SerialName("import_batch_id") val importBatchId: String? = null,
    @SerialName("idempotency_key") val idempotencyKey: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudReceiptAllocationDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    /** Web column name; local `receipt_allocations.receipt_id` is the synthesized voucher id. */
    @SerialName("receipt_voucher_id") val receiptVoucherId: String = "",
    @SerialName("invoice_id") val invoiceId: String? = null,
    @SerialName("allocation_type") val allocationType: String = "",
    val amount: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class CloudPurchaseOrderDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("po_number") val poNumber: String = "",
    @SerialName("idempotency_key") val idempotencyKey: String? = null,
    @SerialName("supplier_id") val supplierId: String = "",
    @SerialName("supplier_name") val supplierName: String = "",
    val status: String = "submitted",
    @SerialName("expected_delivery_date") val expectedDeliveryDate: String? = null,
    val notes: String? = null,
    @SerialName("total_cost") val totalCost: String? = null,
    @SerialName("received_at") val receivedAt: String? = null,
    @SerialName("cancelled_at") val cancelledAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudPurchaseOrderItemDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("purchase_order_id") val purchaseOrderId: String = "",
    @SerialName("item_id") val itemId: String? = null,
    @SerialName("item_name") val itemName: String = "",
    val sku: String? = null,
    @SerialName("model_no") val modelNo: String? = null,
    @SerialName("quantity_ordered") val quantityOrdered: String? = null,
    @SerialName("quantity_received") val quantityReceived: String? = null,
    @SerialName("unit_cost") val unitCost: String? = null,
    @SerialName("line_total") val lineTotal: String? = null,
    @SerialName("removed_at") val removedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class CloudPurchaseOrderReceiptDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("purchase_order_id") val purchaseOrderId: String = "",
    @SerialName("receipt_number") val receiptNumber: Int = 1,
    @SerialName("voucher_id") val voucherId: String? = null,
    @SerialName("idempotency_key") val idempotencyKey: String? = null,
    @SerialName("total_amount") val totalAmount: String? = null,
    val notes: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class CloudPurchaseOrderReceiptItemDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("receipt_id") val receiptId: String = "",
    @SerialName("purchase_order_item_id") val purchaseOrderItemId: String = "",
    val quantity: String? = null,
    @SerialName("unit_cost") val unitCost: String? = null,
    @SerialName("line_total") val lineTotal: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class CloudStockMovementDto(
    val id: String = "",
    @SerialName("company_id") val companyId: String? = null,
    @SerialName("item_id") val itemId: String? = null,
    @SerialName("movement_type") val movementType: String = "",
    /** Signed decimal string; `Quantity.parse` rejects negatives, so the mapper uses a signed parser. */
    @SerialName("quantity_delta") val quantityDelta: String? = null,
    @SerialName("reference_type") val referenceType: String? = null,
    @SerialName("reference_id") val referenceId: String? = null,
    @SerialName("reference_no") val referenceNo: String? = null,
    val notes: String? = null,
    @SerialName("performed_by") val performedBy: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)
