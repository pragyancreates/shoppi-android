package com.shoppi.data.cloud.sync

import com.google.common.truth.Truth.assertThat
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * M23 Task 4: pure push-payload builder tests (red-first).
 *
 * Key sets are golden pins from Task 1's authoritative v1-body key tables
 * (00043/00046/00047/00050/00054) plus the master-table column allow-lists
 * in CloudDtos. Every builder emits server column keys with money/quantity
 * as decimal STRINGS (no Double, no row_version/updated_at).
 */
class PushPayloadsTest {

    private fun value(obj: JsonObject, key: String): String =
        (obj[key] as JsonPrimitive).content

    private fun keys(element: JsonElement): Set<String> = when (element) {
        is JsonObject -> element.keys + element.values.flatMap(::keys).toSet()
        is JsonArray -> element.flatMap(::keys).toSet()
        else -> emptySet()
    }

    private fun assertNoServerManagedKeys(payload: JsonElement) {
        assertThat(keys(payload)).doesNotContain("row_version")
        assertThat(keys(payload)).doesNotContain("updated_at")
        assertThat(keys(payload)).doesNotContain("created_at")
        assertThat(keys(payload)).doesNotContain("deleted_at")
    }

    @Test
    fun `company payload is settings columns only`() {
        val payload = PushPayloads.companyPayload(company())

        assertThat(payload.keys).containsExactly(
            "id", "name", "gstin", "state", "state_code", "address", "address_line2", "city",
            "pincode", "phone", "email", "bank_name", "bank_account_holder", "bank_account_number",
            "bank_branch_ifsc", "invoice_prefix", "shop_type", "onboarding_completed_at",
        )
        assertThat(value(payload, "name")).isEqualTo("Synthetic Store")
        assertNoServerManagedKeys(payload)
    }

    @Test
    fun `category payload omits server managed columns`() {
        val payload = PushPayloads.categoryPayload(category())

        assertThat(payload.keys).containsExactly("id", "company_id", "name", "slug")
        assertNoServerManagedKeys(payload)
    }

    @Test
    fun `party payload excludes opening debt fields`() {
        val payload = PushPayloads.partyPayload(party())

        assertThat(payload.keys).containsExactly(
            "id", "company_id", "name", "parent_group", "party_type", "balance_type", "phone",
            "email", "address", "city", "state", "state_code", "gstin", "contact_person",
            "notes", "lead_time_days", "payment_terms", "min_order_qty", "is_active", "tally_guid",
        )
        assertThat(keys(payload)).doesNotContain("opening_balance")
        assertThat(keys(payload)).doesNotContain("opening_balance_date")
        assertThat(keys(payload)).doesNotContain("opening_balance_note")
        assertThat(value(payload, "min_order_qty")).isEqualTo("2.500")
        assertNoServerManagedKeys(payload)
    }

    @Test
    fun `stock item payload uses signed decimal strings for stock and reorder point`() {
        val item = item().copy(
            currentStockMilli = -2_500L,
            reorderPointMilli = 1_500L,
            costPricePaise = 12_345L,
            sellingPricePaise = 0L,
        )

        val payload = PushPayloads.stockItemPayload(item)

        assertThat(value(payload, "current_stock")).isEqualTo("-2.500")
        assertThat(value(payload, "reorder_point")).isEqualTo("1.500")
        assertThat(value(payload, "cost_price")).isEqualTo("123.45")
        assertThat(value(payload, "selling_price")).isEqualTo("0.00")
        assertThat(value(payload, "gst_rate")).isEqualTo("18.00")
        assertThat(payload.keys).containsExactly(
            "id", "company_id", "sku", "barcode", "name", "brand", "model_no", "category_id",
            "source_name", "hsn_sac", "gst_rate", "unit", "current_stock", "reorder_point",
            "cost_price", "selling_price", "supplier_id", "status", "is_stock_tracked",
            "attributes", "preset_key", "model_no_not_applicable", "needs_review", "tally_guid",
        )
        assertNoServerManagedKeys(payload)
    }

    @Test
    fun `preset builders emit composite key and custom preset columns`() {
        val preset = PushPayloads.companyPresetPayload(
            CompanyPresetEntity("company-1", "billing", "system", 1_700_000_000_000L),
        )
        assertThat(preset.keys).containsExactly("company_id", "preset_key", "source", "enabled_at")

        val custom = PushPayloads.customPresetPayload(customPreset())
        assertThat(custom.keys).containsExactly(
            "id", "company_id", "key", "label", "base_preset_key", "fields", "default_hsn",
            "default_gst", "default_unit", "default_is_stock_tracked", "has_model_no",
            "category_id", "is_active",
        )
        assertNoServerManagedKeys(custom)
    }

    @Test
    fun `user payload refuses local only users and never carries auth fields`() {
        assertThat(PushPayloads.userProfilePayload(user().copy(cloudUserId = null))).isNull()

        val payload = PushPayloads.userProfilePayload(user().copy(cloudUserId = "cloud-user-1"))!!
        assertThat(payload.keys).containsExactly(
            "id", "company_id", "username", "email", "full_name", "role",
        )
        assertThat(value(payload, "id")).isEqualTo("cloud-user-1")
        val allKeys = keys(payload)
        // I2: user_profiles has no verified is_active column; local flag stays local-only.
        assertThat(allKeys).doesNotContain("is_active")
        assertThat(allKeys).doesNotContain("password_hash")
        assertThat(allKeys).doesNotContain("password_salt")
        assertThat(allKeys).doesNotContain("password_params")
        assertThat(allKeys).doesNotContain("failed_attempts")
        assertThat(allKeys).doesNotContain("locked_until")
        assertNoServerManagedKeys(payload)
    }

    @Test
    fun `invoice payload carries client ids nested serials and server shaped money`() {
        val lines = listOf(line())
        val serials = mapOf(
            "line-1" to listOf(
                InvoiceSerialEntity(
                    "ser-1", "company-1", "inv-1", "line-1", "SN-001", "SN-001",
                    1L, 1L, 1L, null,
                ),
                InvoiceSerialEntity(
                    "ser-2", "company-1", "inv-1", "line-1", "SN-002", "SN-002",
                    1L, 1L, 1L, null,
                ),
            ),
        )

        val payload = PushPayloads.invoicePayload(invoice(), lines, serials)

        assertThat(payload.invoice.keys).containsExactly(
            "id", "invoice_no", "invoice_date", "buyer_name", "buyer_contact", "buyer_address",
            "buyer_gstin", "buyer_state", "buyer_state_code", "place_of_supply", "payment_terms",
            "taxable_subtotal", "cgst_total", "sgst_total", "igst_total", "round_off",
            "grand_total", "party_id", "amount_paid",
        )
        assertThat(value(payload.invoice, "grand_total")).isEqualTo("1060.00")
        assertThat(value(payload.invoice, "round_off")).isEqualTo("0.00")
        assertThat(value(payload.invoice, "invoice_date")).isEqualTo("2026-12-17")
        assertThat(keys(payload.invoice)).doesNotContain("p_idempotency_key")

        assertThat(payload.items).hasSize(1)
        val item = payload.items[0] as JsonObject
        assertThat(item.keys).containsExactly(
            "id", "item_id", "description", "model_no", "hsn_sac", "quantity", "unit",
            "rate_inclusive", "gst_rate", "discount_percent", "taxable_amount", "cgst_amount",
            "sgst_amount", "igst_amount", "line_total", "serial_no", "serial_numbers",
            "is_stock_tracked", "service_note",
        )
        assertThat(value(item, "id")).isEqualTo("line-1")
        assertThat(value(item, "quantity")).isEqualTo("2.000")
        assertThat(value(item, "rate_inclusive")).isEqualTo("500.00")
        val serialsJson = item["serial_numbers"] as JsonArray
        assertThat(serialsJson.map { (it as JsonPrimitive).content }).containsExactly("SN-001", "SN-002").inOrder()
        assertNoServerManagedKeys(payload.invoice)
        assertNoServerManagedKeys(item)
    }

    @Test
    fun `receipt payload has exactly the five pinned keys`() {
        val payload = PushPayloads.receiptPayload(receipt())

        assertThat(payload.keys).containsExactly(
            "party_id", "receipt_date", "amount", "payment_mode", "note",
        )
        assertThat(value(payload, "amount")).isEqualTo("250.00")
        assertThat(value(payload, "receipt_date")).isEqualTo("2026-12-17")
    }

    @Test
    fun `purchase order header items and receive lines match 00046 and 00047 pins`() {
        val header = PushPayloads.purchaseOrderPayload(po())
        assertThat(header.keys).containsExactly("supplier_id", "expected_delivery_date", "notes")
        assertThat(value(header, "supplier_id")).isEqualTo("party-1")

        val items = PushPayloads.purchaseOrderItemsPayload(listOf(poItem()))
        assertThat(items).hasSize(1)
        val line = items[0] as JsonObject
        assertThat(line.keys).containsExactly("id", "item_id", "quantity_ordered", "unit_cost")
        assertThat(value(line, "id")).isEqualTo("poi-1")

        val receive = PushPayloads.receiveItemsPayload(listOf(receiveItem()))
        val receiveLine = receive[0] as JsonObject
        assertThat(receiveLine.keys).containsExactly("purchase_order_item_id", "quantity", "id")
        assertThat(value(receiveLine, "purchase_order_item_id")).isEqualTo("poi-1")
        assertThat(value(receiveLine, "quantity")).isEqualTo("1.500")
    }

    @Test
    fun `movement call maps local types to v2 types and keeps client ids`() {
        val call = PushPayloads.movementCall(
            movement().copy(movementType = "sale", quantityDeltaMilli = -1_500L),
            clientRef = "op-1",
            clientMovementId = "mov-1",
        )
        assertThat(call.itemId).isEqualTo("item-1")
        assertThat(call.movementType).isEqualTo("shipped")
        assertThat(call.quantity).isEqualTo("-1.500")
        assertThat(call.clientRef).isEqualTo("op-1")
        assertThat(call.clientMovementId).isEqualTo("mov-1")

        assertThat(PushPayloads.movementCall(movement().copy(movementType = "purchase"), "op-2").movementType)
            .isEqualTo("received")
        assertThat(PushPayloads.movementCall(movement().copy(movementType = "adjustment"), "op-3").movementType)
            .isEqualTo("adjusted")
        // I1: invoice_reversal restocks; canonical MovementTypeLabel/AnalyticsMovementKind
        // both group it as Received, and v2 'shipped' would drain stock instead.
        assertThat(PushPayloads.movementCall(movement().copy(movementType = "invoice_reversal"), "op-4").movementType)
            .isEqualTo("received")
    }

    @Test
    fun `master id column switches company presets to preset key`() {
        // I4: conditional upsert must key company_presets the same way delete does.
        assertThat(PushPayloads.masterIdColumn("company_presets")).isEqualTo("preset_key")
        assertThat(PushPayloads.masterIdColumn("parties")).isEqualTo("id")
        assertThat(PushPayloads.masterIdColumn("stock_items")).isEqualTo("id")
    }

    @Test
    fun `money and quantity conversions cover zero negative and large values`() {
        val item = item().copy(
            currentStockMilli = -12_345_678L,
            reorderPointMilli = 0L,
            costPricePaise = 123_456_789L,
        )
        val payload = PushPayloads.stockItemPayload(item)
        assertThat(value(payload, "current_stock")).isEqualTo("-12345.678")
        assertThat(value(payload, "reorder_point")).isEqualTo("0.000")
        assertThat(value(payload, "cost_price")).isEqualTo("1234567.89")
    }

    // ---------- synthetic fixtures ----------

    private fun company() = CompanyEntity(
        id = "company-1", name = "Synthetic Store", gstin = "GSTIN1", phone = "9876543210",
        email = "store@example.invalid", addressLine1 = "1 Main St", addressLine2 = null,
        city = "Test City", state = "Test State", stateCode = "TS", pincode = "500001",
        invoicePrefix = "INV", bankName = null, bankAccountHolder = null, bankAccountNumber = null,
        bankBranch = null, bankIfsc = null, shopType = "grocery",
        onboardingCompletedAt = 1_700_000_000_000L, cloudCompanyId = "company-1",
        createdAt = 1L, updatedAt = 2L, rowVersion = 1L, deletedAt = null,
    )

    private fun category() = CategoryEntity(
        id = "cat-1", companyId = "company-1", name = "General", slug = "general",
        createdAt = 1L, updatedAt = 2L, rowVersion = 1L, deletedAt = null,
    )

    private fun party() = PartyEntity(
        id = "party-1", companyId = "company-1", name = "Synthetic Customer", nameKey = "synthetic customer",
        partyType = "customer", parentGroup = "regular", balanceType = "receivable",
        phone = "9876543210", phoneNormalized = "9876543210", email = "buyer@example.invalid",
        address = "2 Main St", city = "Test City", state = "Test State", stateCode = "TS",
        gstin = null, openingBalancePaise = 50_000L, openingBalanceDate = "2026-01-01",
        openingBalanceNote = "opening", currentBalancePaise = 0L, contactPerson = "Buyer",
        notes = null, leadTimeDays = 2, paymentTerms = "Cash / UPI", minOrderQtyMilli = 2_500L,
        isActive = true, tallyGuid = null, createdAt = 1L, updatedAt = 2L, rowVersion = 1L,
        deletedAt = null,
    )

    private fun item() = StockItemEntity(
        id = "item-1", companyId = "company-1", sku = "SKU-1", barcode = "BAR-1",
        barcodeKey = "bar-1", name = "Synthetic Item", brand = null, modelNo = null,
        categoryId = "cat-1", sourceName = "local", hsnSac = "1234", gstRateBp = 1_800L,
        unit = "Nos", currentStockMilli = 1_000L, reorderPointMilli = 500L,
        costPricePaise = 10_000L, sellingPricePaise = 15_000L, supplierId = null,
        status = "active", isStockTracked = true, attributesJson = "[]", presetKey = null,
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 2L, rowVersion = 1L, deletedAt = null,
    )

    private fun customPreset() = CompanyCustomPresetEntity(
        id = "cp-1", companyId = "company-1", key = "custom_service", label = "Service",
        basePresetKey = null, fieldsJson = """[{"key":"name","type":"text"}]""", defaultHsn = "9999",
        defaultGstPercent = 18, defaultUnit = "Nos", defaultIsStockTracked = false,
        hasModelNo = false, categoryId = "cat-1", isActive = true,
        createdAt = 1L, updatedAt = 2L, rowVersion = 1L, deletedAt = null,
    )

    private fun user() = LocalUserEntity(
        id = "local-user-1", companyId = "company-1", username = "alice",
        email = "alice@example.invalid", displayName = "Alice", role = "admin",
        passwordHash = "secret-hash", passwordSalt = "secret-salt", passwordParams = "argon2",
        isActive = true, failedAttempts = 0, lockedUntil = null, lastLoginAt = null,
        createdAt = 1L, updatedAt = 2L, rowVersion = 1L, deletedAt = null,
    )

    private fun invoice() = InvoiceEntity(
        id = "inv-1", companyId = "company-1", invoiceNo = "INV-1", invoiceDate = "2026-12-17",
        buyerName = "Synthetic Customer", buyerNameKey = "synthetic customer", buyerContact = null,
        buyerAddress = null, buyerGstin = null, buyerState = "Test State", buyerStateCode = "TS",
        placeOfSupply = "Test State", placeOfSupplyCode = "TS", paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100_000L, cgstTotalPaise = 3_000L, sgstTotalPaise = 3_000L,
        igstTotalPaise = 0L, grandTotalPaise = 106_000L, roundOffPaise = 0L,
        amountPaidPaise = 106_000L, partyId = "party-1", sellerName = "Synthetic Store",
        sellerGstin = null, sellerAddressLine1 = null, sellerAddressLine2 = null,
        sellerCity = null, sellerState = null, sellerStateCode = null, sellerPincode = null,
        sellerPhone = null, sellerEmail = null, sellerBankName = null,
        sellerBankAccountHolder = null, sellerBankAccountNumber = null, sellerBankBranch = null,
        sellerBankIfsc = null, voucherId = null, idempotencyKey = "idem-inv-1",
        payloadFingerprint = "fingerprint", source = "app", createdAt = 1L, updatedAt = 2L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun line() = InvoiceLineEntity(
        id = "line-1", companyId = "company-1", invoiceId = "inv-1", itemId = "item-1",
        position = 1, description = "Synthetic Item", modelNo = null, hsnSac = "1234",
        quantityMilli = 2_000L, unit = "Nos", rateInclusivePaise = 50_000L,
        gstRatePercent = 18, discountBps = 0, taxableAmountPaise = 100_000L,
        cgstAmountPaise = 3_000L, sgstAmountPaise = 3_000L, igstAmountPaise = 0L,
        lineTotalPaise = 106_000L, serialNo = "", isStockTracked = true,
        serviceNote = null, createdAt = 1L, updatedAt = 2L, rowVersion = 1L, deletedAt = null,
    )

    private fun receipt() = ReceiptEntity(
        id = "receipt-1", companyId = "company-1", receiptNo = "RCPT-1", receiptDate = "2026-12-17",
        partyId = "party-1", partyName = "Synthetic Customer", partyPhone = null,
        amountPaise = 25_000L, paymentMode = "Cash", note = "synthetic note",
        idempotencyKey = "idem-receipt-1", createdAt = 1L, updatedAt = 2L, rowVersion = 1L,
        deletedAt = null,
    )

    private fun po() = PurchaseOrderEntity(
        id = "po-1", companyId = "company-1", poNumber = "PO/1", idempotencyKey = "idem-po-1",
        supplierId = "party-1", supplierName = "Synthetic Supplier", status = "submitted",
        expectedDeliveryDate = "2026-12-24", notes = "synthetic notes", totalCostPaise = 50_000L,
        receivedAt = null, cancelledAt = null, createdAt = 1L, updatedAt = 2L, rowVersion = 1L,
        deletedAt = null,
    )

    private fun poItem() = PurchaseOrderItemEntity(
        id = "poi-1", companyId = "company-1", purchaseOrderId = "po-1", itemId = "item-1",
        itemName = "Synthetic Item", sku = "SKU-1", modelNo = null, quantityOrderedMilli = 2_000L,
        quantityReceivedMilli = 0L, unitCostPaise = 25_000L, lineTotalPaise = 50_000L,
        removedAt = null, createdAt = 1L, updatedAt = 2L, rowVersion = 1L, deletedAt = null,
    )

    private fun receiveItem() = PurchaseOrderReceiptItemEntity(
        id = "pori-1", companyId = "company-1", receiptId = "pr-1",
        purchaseOrderItemId = "poi-1", quantityMilli = 1_500L, unitCostPaise = 25_000L,
        lineTotalPaise = 37_500L, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun movement() = StockMovementEntity(
        id = "mov-1", companyId = "company-1", itemId = "item-1", movementType = "adjustment",
        quantityDeltaMilli = 500L, referenceType = "manual", referenceId = null,
        referenceNo = "Quick Entry", notes = null, performedBy = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
}