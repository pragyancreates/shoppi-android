package com.shoppi.data.cloud.sync

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.cloud.payloadString
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.database.entity.StockMovementEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Test

/** Wave #5 Important: MergeMappings drift fixes pinned as pure JVM tests. */
class MergeMappingsWave5Test {

    private val now = 1_800_000_000_000L
    private val link = "c1"

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    private fun company() = CompanyEntity(
        id = link, name = "Test Co", gstin = "GSTIN-1", phone = "999", email = "co@example.com",
        addressLine1 = "Addr 1", addressLine2 = "Addr 2", city = "City", state = "Assam",
        stateCode = "18", pincode = "781001", invoicePrefix = "INV", bankName = "Bank",
        bankAccountHolder = "Holder", bankAccountNumber = "1234", bankBranch = null,
        bankIfsc = "IFSC1", shopType = null, onboardingCompletedAt = null, cloudCompanyId = link,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun invoiceRow() = obj(
        """{"id":"inv1","company_id":"$link","invoice_no":"INV/1","invoice_date":"2026-01-01","buyer_name":"Alice","payment_terms":"Cash / UPI","taxable_subtotal":"100.00","cgst_total":"0.00","sgst_total":"0.00","igst_total":"0.00","round_off":"0.00","grand_total":"100.00","amount_paid":"0.00","source":"app"}""",
    )

    @Test
    fun `newly pulled invoice fills seller snapshot from company while existing keeps local snapshot`() {
        val fresh = MergeMappings.map(
            "invoices", invoiceRow(), link, null, now, company = company(),
        ) as InvoiceEntity
        assertThat(fresh.sellerName).isEqualTo("Test Co")
        assertThat(fresh.sellerGstin).isEqualTo("GSTIN-1")
        assertThat(fresh.sellerAddressLine1).isEqualTo("Addr 1")
        assertThat(fresh.sellerCity).isEqualTo("City")
        assertThat(fresh.sellerState).isEqualTo("Assam")
        assertThat(fresh.sellerPincode).isEqualTo("781001")
        assertThat(fresh.sellerPhone).isEqualTo("999")
        assertThat(fresh.sellerEmail).isEqualTo("co@example.com")
        assertThat(fresh.sellerBankName).isEqualTo("Bank")
        assertThat(fresh.sellerBankIfsc).isEqualTo("IFSC1")

        val existing = fresh.copy(sellerName = "Local Seller", sellerGstin = "LOCAL-GST")
        val updated = MergeMappings.map(
            "invoices", invoiceRow(), link, existing, now, company = company(),
        ) as InvoiceEntity
        assertThat(updated.sellerName).isEqualTo("Local Seller")
        assertThat(updated.sellerGstin).isEqualTo("LOCAL-GST")
    }

    @Test
    fun `custom preset null or dangling category is skipped never thrown`() {
        val nullCategory = obj("""{"id":"cp1","company_id":"$link","key":"k","label":"L","category_id":null}""")
        assertThat(MergeMappings.map("company_custom_presets", nullCategory, link, null, now)).isNull()

        val dangling = obj("""{"id":"cp2","company_id":"$link","key":"k","label":"L","category_id":"missing"}""")
        assertThat(
            MergeMappings.map("company_custom_presets", dangling, link, null, now) { false },
        ).isNull()

        val valid = obj("""{"id":"cp3","company_id":"$link","key":"k","label":"L","category_id":"cat1"}""")
        val mapped = MergeMappings.map("company_custom_presets", valid, link, null, now) { true }
        assertThat(mapped).isNotNull()
    }

    @Test
    fun `new cloud user mirrors importer placeholder email and generated unusable hash uniquely`() {
        val aliceRow = obj("""{"id":"cu1","company_id":"$link","username":"alice","role":"inventor"}""")
        val bobRow = obj("""{"id":"cu2","company_id":"$link","username":"bob","role":"inventor"}""")
        val alice = MergeMappings.map("user_profiles", aliceRow, link, null, now) as LocalUserEntity
        val bob = MergeMappings.map("user_profiles", bobRow, link, null, now) as LocalUserEntity
        assertThat(alice.email).isEqualTo("alice@imported.local")
        assertThat(bob.email).isEqualTo("bob@imported.local")
        assertThat(alice.email).isNotEqualTo(bob.email)
        assertThat(alice.passwordHash).isNotEmpty()
        assertThat(alice.passwordHash).isNotEqualTo(bob.passwordHash)
        assertThat(alice.passwordHash.startsWith("\$argon2")).isFalse()
    }

    @Test
    fun `voucher payment mode is recovered only for app receipt vouchers`() {
        val appReceipt = obj(
            """{"id":"v1","company_id":"$link","voucher_number":"RCPT/1","voucher_type":"Receipt","voucher_date":"2026-01-01","party_name":"Alice","total_amount":"50.00","source":"app","raw_payload":{"source":"app","payment_mode":"UPI"}}""",
        )
        val webReceipt = obj(
            """{"id":"v2","company_id":"$link","voucher_number":"RCPT/2","voucher_type":"Receipt","voucher_date":"2026-01-01","party_name":"Alice","total_amount":"50.00","source":"web","raw_payload":{"source":"web","payment_mode":"UPI"}}""",
        )
        val sales = obj(
            """{"id":"v3","company_id":"$link","voucher_number":"INV/1","voucher_type":"Sales","voucher_date":"2026-01-01","party_name":"Alice","total_amount":"50.00","source":"app","raw_payload":{"payment_mode":"UPI"}}""",
        )
        assertThat((MergeMappings.map("vouchers", appReceipt, link, null, now) as VoucherEntity).paymentMode)
            .isEqualTo("UPI")
        assertThat((MergeMappings.map("vouchers", webReceipt, link, null, now) as VoucherEntity).paymentMode)
            .isNull()
        assertThat((MergeMappings.map("vouchers", sales, link, null, now) as VoucherEntity).paymentMode)
            .isNull()
    }

    @Test
    fun `movement maps rpc movements to deterministic client_ref id and keeps standalone server id`() {
        val sale = obj(
            """{"id":"srv-m1","company_id":"$link","item_id":"i1","movement_type":"sale","quantity_delta":"-1.000","reference_type":"invoice","reference_id":"inv-1","client_ref":"bdcfd9c5-89fa-023e-10ff-4da917ebb195"}""",
        )
        val receive = obj(
            """{"id":"srv-m2","company_id":"$link","item_id":"i1","movement_type":"purchase","quantity_delta":"2.000","reference_type":"purchase_order","reference_id":"po1","client_ref":"4d71fdd0-67db-9157-d9d8-b55c52cc16db"}""",
        )
        val standalone = obj(
            """{"id":"local-m3","company_id":"$link","item_id":"i1","movement_type":"adjustment","quantity_delta":"1.000","reference_type":"manual","client_ref":"op-id-not-a-uuid-movement"}""",
        )
        val legacy = obj(
            """{"id":"srv-m4","company_id":"$link","item_id":"i1","movement_type":"sale","quantity_delta":"-1.000","reference_type":"invoice","reference_id":"inv-2"}""",
        )
        assertThat((MergeMappings.map("stock_movements", sale, link, null, now) as StockMovementEntity).id)
            .isEqualTo("bdcfd9c5-89fa-023e-10ff-4da917ebb195")
        assertThat((MergeMappings.map("stock_movements", receive, link, null, now) as StockMovementEntity).id)
            .isEqualTo("4d71fdd0-67db-9157-d9d8-b55c52cc16db")
        assertThat((MergeMappings.map("stock_movements", standalone, link, null, now) as StockMovementEntity).id)
            .isEqualTo("local-m3")
        assertThat((MergeMappings.map("stock_movements", legacy, link, null, now) as StockMovementEntity).id)
            .isEqualTo("srv-m4")
    }

    @Test
    fun `receiptForVoucher mirrors mapper synthesis for app receipts and rejects non-app or missing party`() {
        val voucher = obj(
            """{"id":"v1","company_id":"$link","voucher_number":"RCPT/1","voucher_type":"Receipt","voucher_date":"2026-01-02","party_id":"p1","party_name":"Alice","total_amount":"50.00","raw_payload":{"source":"app","payment_mode":"Cash","note":"thanks"},"idempotency_key":"idem-1"}""",
        )
        val party = obj("""{"id":"p1","company_id":"$link","name":"Alice","party_type":"customer","phone":"9999"}""")
        val receipt = MergeMappings.receiptForVoucher(voucher, link, party, null, now)!!
        assertThat(receipt.id).isEqualTo("v1")
        assertThat(receipt.receiptNo).isEqualTo("RCPT/1")
        assertThat(receipt.receiptDate).isEqualTo("2026-01-02")
        assertThat(receipt.amountPaise).isEqualTo(5_000L)
        assertThat(receipt.partyId).isEqualTo("p1")
        assertThat(receipt.partyName).isEqualTo("Alice")
        assertThat(receipt.partyPhone).isEqualTo("9999")
        assertThat(receipt.paymentMode).isEqualTo("Cash")
        assertThat(receipt.note).isEqualTo("thanks")
        assertThat(receipt.idempotencyKey).isEqualTo("idem-1")
        assertThat(receipt.voucherId).isEqualTo("v1")

        val webVoucher = obj(
            """{"id":"v2","company_id":"$link","voucher_number":"RCPT/2","voucher_type":"Receipt","voucher_date":"2026-01-02","party_id":"p1","party_name":"Alice","total_amount":"50.00","raw_payload":{"source":"web"}}""",
        )
        assertThat(MergeMappings.receiptForVoucher(webVoucher, link, party, null, now)).isNull()

        val thrown = runCatching {
            MergeMappings.receiptForVoucher(voucher, link, null, null, now)
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(MergeMappingException::class.java)
    }
}
