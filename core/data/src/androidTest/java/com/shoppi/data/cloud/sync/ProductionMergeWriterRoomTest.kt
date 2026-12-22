package com.shoppi.data.cloud.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.cloud.CloudDownloader
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.VoucherEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M23 T8 wiring pin: the PRODUCTION Room merge writer updates an existing
 * child/financial row in place (real @Upsert, not the insert-only androidTest
 * writer) and scopes [MergeWriter.localRows] to the linked company.
 */
@RunWith(AndroidJUnit4::class)
class ProductionMergeWriterRoomTest {
    private lateinit var db: ShoppiDatabase
    private val link = "cloud-company-1"
    private val now = 1_800_000_000_000L

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, ShoppiDatabase::class.java).allowMainThreadQueries().build()
        runBlocking {
            db.companyDao().insert(company(link))
            db.companyDao().insert(company("other-company"))
            db.partyDao().insert(party("p1", link))
            db.partyDao().insert(party("p-other", "other-company"))
            db.invoiceDao().insert(invoice("inv1", link))
            db.invoiceLineDao().insertAll(listOf(line("line1", link)))
            db.invoiceSerialDao().insertAll(listOf(serial("ser1", link)))
            db.voucherDao().insert(voucher("v1", link))
            db.receiptDao().insert(receipt("r1", link))
            db.receiptAllocationDao().insertAll(listOf(allocation("alloc1", link)))
        }
    }

    @After fun tearDown() { db.close() }

    private fun writer() = ProductionRoomMergeWriter(db) { link }

    @Test fun upsertUpdatesChildrenAndFinancialsInPlaceNotDuplicates() = runBlocking {
        val w = writer()
        w.inTransaction {
            w.upsert("invoice_items", line("line1", link).copy(description = "UPDATED line"))
            w.upsert("invoice_item_serial_numbers", serial("ser1", link).copy(serialNumber = "SER-2"))
            w.upsert("vouchers", voucher("v1", link).copy(totalAmountPaise = 999L))
            w.upsert("receipts", receipt("r1", link).copy(amountPaise = 777L))
            w.upsert("receipt_allocations", allocation("alloc1", link).copy(amountPaise = 555L))
        }

        assertThat(db.invoiceLineDao().listForInvoice(link, "inv1")).hasSize(1)
        assertThat(db.invoiceLineDao().listForInvoice(link, "inv1").first().description).isEqualTo("UPDATED line")
        assertThat(db.invoiceSerialDao().listForInvoice(link, "inv1")).hasSize(1)
        assertThat(db.invoiceSerialDao().listForInvoice(link, "inv1").first().serialNumber).isEqualTo("SER-2")
        assertThat(db.voucherDao().countLiveByCompany(link)).isEqualTo(1)
        assertThat(db.voucherDao().getById(link, "v1")!!.totalAmountPaise).isEqualTo(999L)
        assertThat(db.receiptDao().getById(link, "r1")!!.amountPaise).isEqualTo(777L)
        assertThat(db.receiptAllocationDao().listForReceipt(link, "r1")).hasSize(1)
        assertThat(db.receiptAllocationDao().listForReceipt(link, "r1").first().amountPaise).isEqualTo(555L)
        // Other company's rows are untouched.
        assertThat(db.partyDao().getById("p-other")).isNotNull()
    }

    @Test fun localRowsIsCompanyScoped(): Unit = runBlocking {
        val rows = writer().localRows("parties")
        assertThat(rows.keys).containsExactly("p1")
        assertThat(rows.keys).doesNotContain("p-other")
        assertThat(writer().localRows("companies").keys).containsExactly(link)
    }

    @Test
    fun repairOfExistingInvoicePreservesLinePositionSerialNoAndCreatedAt() = runBlocking {
        // Existing local line has non-default metadata (position 2, serial snapshot
        // text, older createdAt). ProductionWriter.current must resolve the child
        // BY LINE ID so MergeMappings keeps these values on repair update.
        val localLine = line("line1", link).copy(
            position = 2, serialNo = "S-1", createdAt = 123L,
        )
        db.invoiceLineDao().upsertAll(listOf(localLine))
        val gw = FakeSyncGateway()
        gw.companyRow = json("""{"id":"$link","name":"Test Co","invoice_prefix":"INV"}""")
        val pages = mapOf(
            "parties" to listOf(json(
                """{"id":"p1","company_id":"$link","name":"Acme","party_type":"customer","row_version":1}""",
            )),
            "invoices" to listOf(json(
                """{"id":"inv1","company_id":"$link","invoice_no":"INV/inv1","invoice_date":"2026-01-01","buyer_name":"Acme","payment_terms":"Cash / UPI","taxable_subtotal":"1.00","cgst_total":"0.00","sgst_total":"0.00","igst_total":"0.00","round_off":"0.00","grand_total":"1.00","amount_paid":"0.00","source":"app"}""",
            )),
            "invoice_items" to listOf(json(
                """{"id":"line1","company_id":"$link","invoice_id":"inv1","description":"UPDATED x","quantity":"1.000","unit":"Nos","rate_inclusive":"1.00","gst_rate":"18","discount_percent":"0","taxable_amount":"1.00","cgst_amount":"0.00","sgst_amount":"0.00","igst_amount":"0.00","line_total":"1.00"}""",
            )),
        )
        gw.pageFor = { table, from -> if (from == 0) pages[table].orEmpty() else emptyList() }
        gw.countFor = { table -> when (table) {
            "parties" -> 1; "invoices" -> 1; else -> 0
        } }
        gw.maxSeq = 50L
        val revisions = com.shoppi.data.invoiceCheck(db, link)
        val result = SnapshotMerge(
            CloudDownloader(gw), gw, writer(), db.syncOutboxDao(), db.syncStateDao(), link, now,
        ).repair()

        org.junit.Assert.assertFalse(result.incomplete)
        revisions(true)
        val repaired = db.invoiceLineDao().getById(link, "line1")!!
        org.junit.Assert.assertEquals(2, repaired.position)
        org.junit.Assert.assertEquals("S-1", repaired.serialNo)
        org.junit.Assert.assertEquals(123L, repaired.createdAt)
        org.junit.Assert.assertEquals("UPDATED x", repaired.description)
    }

    // ---------- fixtures ----------

    private fun company(id: String) = CompanyEntity(
        id = id, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = id, createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun party(id: String, companyId: String) = PartyEntity(
        id = id, companyId = companyId, name = "Acme", nameKey = "acme", partyType = "customer",
        parentGroup = "", balanceType = "Dr", phone = null, phoneNormalized = null, email = null,
        address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun invoice(id: String, companyId: String) = InvoiceEntity(
        id = id, companyId = companyId, invoiceNo = "INV/$id", invoiceDate = "2026-01-01",
        buyerName = "Acme", buyerNameKey = "acme", buyerContact = null, buyerAddress = null,
        buyerGstin = null, buyerState = null, buyerStateCode = null, placeOfSupply = null,
        placeOfSupplyCode = null, paymentTerms = "Cash", taxableSubtotalPaise = 0L,
        cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L, grandTotalPaise = 100L,
        roundOffPaise = 0L, amountPaidPaise = 0L, partyId = "p1", sellerName = "S",
        sellerGstin = null, sellerAddressLine1 = null, sellerAddressLine2 = null, sellerCity = null,
        sellerState = null, sellerStateCode = null, sellerPincode = null, sellerPhone = null,
        sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
        sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
        voucherId = null, idempotencyKey = id, payloadFingerprint = "", source = "app",
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun line(id: String, companyId: String) = InvoiceLineEntity(
        id = id, companyId = companyId, invoiceId = "inv1", itemId = null, position = 1,
        description = "x", modelNo = null, hsnSac = null, quantityMilli = 1L, unit = "Nos",
        rateInclusivePaise = 100L, gstRatePercent = 0, discountBps = 0,
        taxableAmountPaise = 100L, cgstAmountPaise = 0L, sgstAmountPaise = 0L,
        igstAmountPaise = 0L, lineTotalPaise = 100L, serialNo = "", isStockTracked = false,
        serviceNote = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun serial(id: String, companyId: String) = InvoiceSerialEntity(
        id = id, companyId = companyId, invoiceId = "inv1", invoiceLineId = "line1",
        serialNumber = "S1", serialNormalized = "S1", createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )

    private fun voucher(id: String, companyId: String) = VoucherEntity(
        id = id, companyId = companyId, voucherNumber = "INV/1", voucherType = "Sales",
        voucherDate = "2026-01-01", partyId = null, partyName = "Acme", totalAmountPaise = 100L,
        narration = "", stateName = null, paymentMode = null, source = "app", tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun receipt(id: String, companyId: String) = ReceiptEntity(
        id = id, companyId = companyId, receiptNo = "RCPT/$id", receiptDate = "2026-01-16",
        partyId = "p1", partyName = "Acme", partyPhone = null, amountPaise = 5_000L,
        paymentMode = "Cash", note = null, idempotencyKey = "idem-$id", createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null, voucherId = null,
    )

    private fun allocation(id: String, companyId: String) = ReceiptAllocationEntity(
        id = id, companyId = companyId, receiptId = "r1", invoiceId = "inv1",
        allocationType = "invoice", invoiceNo = "INV/inv1", amountPaise = 100L,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
}
