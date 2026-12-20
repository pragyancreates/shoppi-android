package com.shoppi.data.cloud

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.cloud.FinancialFixtures.COMPANY_ID
import com.shoppi.data.cloud.FinancialFixtures.TS
import com.shoppi.data.cloud.FinancialFixtures.download
import com.shoppi.data.cloud.FinancialFixtures.payload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test

/**
 * M22 Task 4: reconciliation derivations over DTOs must equal the local reads
 * (InvoiceDao.invoiceDebtPaise / ledgerAggByParty + ReceiptAllocationDao
 * .openingPaidByParty + PartyEntity.totalDebtPaise, LedgerRepository doc).
 * Synthetic data only.
 */
class CloudReconciliationTest {

    private fun invoice(
        id: String,
        partyId: String?,
        source: String = "app",
        grand: String,
        paid: String,
    ) = CloudInvoiceDto(
        id = id, companyId = COMPANY_ID, invoiceNo = "INV-$id", invoiceDate = "2026-12-16",
        buyerName = "Synthetic Buyer", grandTotal = grand, amountPaid = paid,
        source = source, partyId = partyId, idempotencyKey = id,
        payloadFingerprint = "fp-$id", createdAt = TS,
    )

    private fun receiptVoucher(
        id: String,
        partyId: String?,
        payloadSource: String? = "app",
    ) = CloudVoucherDto(
        id = id, companyId = COMPANY_ID, voucherNumber = "RCPT/20261216/001",
        voucherType = "Receipt", voucherDate = "2026-12-16", partyId = partyId,
        partyName = "Synthetic Customer", totalAmount = "200.00", narration = "synthetic",
        rawPayload = payload(source = payloadSource, paymentMode = "Cash"), source = "app", createdAt = TS,
    )

    private fun allocation(id: String, voucherId: String, amount: String) = CloudReceiptAllocationDto(
        id = id, companyId = COMPANY_ID, receiptVoucherId = voucherId,
        allocationType = "opening", amount = amount, createdAt = TS,
    )

    @Test fun `mixed fixture agrees with local debt stock and grand total rules`() {
        val bundle = download(
            parties = listOf(
                FinancialFixtures.party("cust-1", openingBalance = "500.00"),
                FinancialFixtures.party("cust-2", name = "Second Customer", openingBalance = "100.00"),
                FinancialFixtures.party("bank-1", "bank"),
            ),
            items = listOf(FinancialFixtures.item("item-1", "12.500"), FinancialFixtures.item("item-2", "3.250")),
            invoices = listOf(
                invoice("inv-1", "cust-1", "app", "1000.00", "400.00"), // due 60000
                invoice("inv-2", "cust-1", "app", "200.00", "200.00"),  // due 0
                invoice("inv-3", "cust-1", "tally", "5000.00", "5000.00"), // excluded (tally)
                invoice("inv-4", null, "app", "300.00", "0"),           // unlinked → excluded
                invoice("inv-5", "cust-2", "app", "50.00", "0"),        // due 5000
            ),
            vouchers = listOf(
                receiptVoucher("r-app", "cust-1"),                       // app → opening paid counts
                receiptVoucher("r-tally", "cust-1", payloadSource = "tally"), // non-app → excluded
            ),
            allocations = listOf(
                allocation("a-app", "r-app", "200.00"),                  // 20000 opening paid cust-1
                allocation("a-tally", "r-tally", "300.00"),              // must be ignored
            ),
        )

        val d = CloudReconciliation.deriveFromDownload(bundle)

        assertThat(d.invoiceCount).isEqualTo(5)
        assertThat(d.invoiceGrandTotalPaise).isEqualTo(655_000L)
        assertThat(d.stockSumMilli).isEqualTo(15_750L)
        // cust-1: max(50000-20000,0) + 60000 = 90000; cust-2: max(10000-0,0) + 5000 = 15000.
        assertThat(d.derivedDebtPaise).isEqualTo(105_000L)
    }

    // Gate fix: derivation must use the same signed scale rule as the mapper
    // so a store with oversold items agrees pre-commit instead of aborting.
    @Test fun `negative current stock computes a signed sum matching the mapper`() {
        val bundle = download(
            items = listOf(
                FinancialFixtures.item("item-pos", "12.500"),
                FinancialFixtures.item("item-neg", "-2.500"),
                FinancialFixtures.item("item-neg-half", "-0.250"),
            ),
        )

        val d = CloudReconciliation.deriveFromDownload(bundle)
        val mapped = FinancialFixtures.mapMasterAndFinancial(bundle).first

        assertThat(d.stockSumMilli).isEqualTo(9_750L)
        assertThat(d.stockSumMilli).isEqualTo(mapped.items.sumOf { it.currentStockMilli })
    }

    @Test fun `empty store derives zero totals`() {
        val d = CloudReconciliation.deriveFromDownload(download(parties = emptyList(), items = emptyList()))
        assertThat(d.invoiceCount).isEqualTo(0)
        assertThat(d.invoiceGrandTotalPaise).isEqualTo(0L)
        assertThat(d.stockSumMilli).isEqualTo(0L)
        assertThat(d.derivedDebtPaise).isEqualTo(0L)
    }

    @Test fun `unparseable money throws with entity kind and cloud id only`() {
        val bundle = download(invoices = listOf(invoice("bad-invoice", "cust-1", "app", "not-money", "0")))
        try {
            CloudReconciliation.deriveFromDownload(bundle)
            error("expected ImportMappingException")
        } catch (e: ImportMappingException) {
            assertThat(e.entityKind).isEqualTo("invoices")
            assertThat(e.cloudId).isEqualTo("bad-invoice")
            assertThat(e.message).doesNotContain("not-money")
        }
    }

    @Test fun `unparseable stock quantity throws with entity kind and cloud id only`() {
        val bundle = download(items = listOf(FinancialFixtures.item("bad-item", "12.1234")))
        try {
            CloudReconciliation.deriveFromDownload(bundle)
            error("expected ImportMappingException")
        } catch (e: ImportMappingException) {
            assertThat(e.entityKind).isEqualTo("stock_items")
            assertThat(e.cloudId).isEqualTo("bad-item")
        }
    }

    @Test fun `DTO decoding tolerates unknown columns and odd numeric scales`() {
        val json = buildJsonObject {
            put("id", JsonPrimitive("inv-odd"))
            put("company_id", JsonPrimitive(COMPANY_ID))
            put("invoice_no", JsonPrimitive("INV/20261216/099"))
            put("invoice_date", JsonPrimitive("2026-12-16"))
            put("buyer_name", JsonPrimitive("Synthetic Buyer"))
            put("grand_total", JsonPrimitive("12.345"))
            put("amount_paid", JsonPrimitive("0.001"))
            put("source", JsonPrimitive("app"))
            put("live_only_column", JsonPrimitive("tolerated"))
            put("created_at", JsonPrimitive(TS))
        }
        val dto: CloudInvoiceDto = cloudJson.decodeFromJsonElement(CloudInvoiceDto.serializer(), json)
        // HALF_UP to paise (web numeric(15,2) storage rounds before PostgREST returns it).
        assertThat(CloudReconciliation.moneyPaise(dto.grandTotal!!, "invoices", dto.id)).isEqualTo(1_235L)
        assertThat(CloudReconciliation.moneyPaise(dto.amountPaid!!, "invoices", dto.id)).isEqualTo(0L)
    }

    @Test fun `raw payload source is read independently of the voucher source column`() {
        val voucher = CloudVoucherDto(
            id = "v", companyId = COMPANY_ID, voucherNumber = "RCPT/1", voucherType = "Receipt",
            voucherDate = "2026-12-16", partyId = "cust-1", partyName = "n", totalAmount = "1",
            source = "app", rawPayload = buildJsonObject { put("source", JsonPrimitive("tally")) },
        )
        assertThat(CloudReconciliation.isAppReceipt(voucher)).isFalse()
        val json: JsonObject = buildJsonObject { put("source", JsonPrimitive("app")) }
        assertThat(CloudReconciliation.rawPayloadSource(json)).isEqualTo("app")
    }
}
