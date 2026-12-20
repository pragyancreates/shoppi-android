package com.shoppi.data.cloud

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.cloud.FinancialFixtures.COMPANY_ID
import com.shoppi.data.cloud.FinancialFixtures.NOW
import com.shoppi.data.cloud.FinancialFixtures.TS
import com.shoppi.data.cloud.FinancialFixtures.download
import com.shoppi.data.cloud.FinancialFixtures.mapMasterAndFinancial
import com.shoppi.data.cloud.FinancialFixtures.payload
import com.shoppi.model.numbering.formatInvoiceNumber
import com.shoppi.model.party.partyNameKey
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** M22 Task 4: pure financial mapping goldens (spec §6.6, C4/C6, Dv7). Synthetic data only. */
class CloudImportMapperFinancialTest {

    private fun invoice(
        id: String = "inv-1",
        no: String = "INV/20261216/007",
        date: String = "2026-12-16",
        partyId: String? = "cust-1",
        source: String = "tally",
        amountPaid: String = "100.00",
        grand: String = "980.00",
        idempotencyKey: String? = "idem-inv-1",
        fingerprint: String? = "fp-1",
        tallyGuid: String? = "tally-inv-1",
        importBatchId: String? = "batch-1",
    ) = CloudInvoiceDto(
        id = id,
        companyId = COMPANY_ID,
        invoiceNo = no,
        invoiceDate = date,
        buyerName = "Synthetic Buyer",
        buyerContact = "9876543210",
        buyerAddress = "2 Synthetic Rd",
        buyerState = "Assam",
        buyerStateCode = "18",
        placeOfSupply = "Assam",
        paymentTerms = "Cash / UPI",
        taxableSubtotal = "900.00",
        cgstTotal = "40.00",
        sgstTotal = "40.00",
        igstTotal = "0",
        roundOff = "0.00",
        grandTotal = grand,
        status = "Partial",
        balanceDue = "880.00",
        paymentStatus = "Partial",
        lineItems = payload(),
        voucherId = "vouch-sales-1",
        idempotencyKey = idempotencyKey,
        partyId = partyId,
        amountPaid = amountPaid,
        payloadFingerprint = fingerprint,
        source = source,
        tallyGuid = tallyGuid,
        importBatchId = importBatchId,
        createdAt = TS,
        updatedAt = TS,
    )

    private fun line(
        id: String = "line-1",
        invoiceId: String = "inv-1",
        itemId: String? = "item-1",
        qty: String = "12.500",
        discount: String = "5.00",
    ) = CloudInvoiceItemDto(
        id = id,
        companyId = COMPANY_ID,
        invoiceId = invoiceId,
        itemId = itemId,
        description = "Synthetic Item",
        modelNo = "M1",
        hsnSac = "1234",
        quantity = qty,
        unit = "Nos",
        rateInclusive = "100.50",
        gstRate = "18.00",
        discountPercent = discount,
        taxableAmount = "1143.00",
        cgstAmount = "102.87",
        sgstAmount = "102.87",
        igstAmount = "0",
        lineTotal = "1348.74",
        serialNo = "legacy-joined-text",
        isStockTracked = true,
        serviceNote = null,
        createdAt = TS,
        updatedAt = TS,
    )

    private fun receiptVoucher(
        id: String = "v-rec-1",
        no: String = "RCPT/20261216/001",
        partyId: String? = "cust-1",
        amount: String = "200.00",
        note: String = "synthetic note",
        mode: String = "UPI",
        payloadSource: String? = "app",
        idempotencyKey: String? = "idem-rec-1",
    ) = CloudVoucherDto(
        id = id,
        companyId = COMPANY_ID,
        voucherNumber = no,
        voucherType = "Receipt",
        voucherDate = "2026-12-16",
        partyId = partyId,
        partyName = "Synthetic Customer",
        totalAmount = amount,
        narration = note,
        stateName = "Assam",
        rawPayload = payload(source = payloadSource, paymentMode = mode, note = note),
        source = "app",
        idempotencyKey = idempotencyKey,
        createdAt = TS,
        updatedAt = TS,
    )

    private fun allocation(
        id: String,
        voucherId: String = "v-rec-1",
        type: String = "opening",
        invoiceId: String? = null,
        amount: String = "200.00",
    ) = CloudReceiptAllocationDto(
        id = id,
        companyId = COMPANY_ID,
        receiptVoucherId = voucherId,
        invoiceId = invoiceId,
        allocationType = type,
        amount = amount,
        createdAt = TS,
    )

    @Test fun `invoice header preserves source fingerprint and idempotency and converts money`() {
        val (_, out) = mapMasterAndFinancial(download(invoices = listOf(invoice())))

        val inv = out.invoices.single()
        assertThat(inv.id).isEqualTo("inv-1")
        assertThat(inv.companyId).isEqualTo(COMPANY_ID)
        assertThat(inv.source).isEqualTo("tally")
        assertThat(inv.payloadFingerprint).isEqualTo("fp-1")
        assertThat(inv.idempotencyKey).isEqualTo("idem-inv-1")
        assertThat(inv.grandTotalPaise).isEqualTo(98_000L)
        assertThat(inv.amountPaidPaise).isEqualTo(10_000L)
        assertThat(inv.taxableSubtotalPaise).isEqualTo(90_000L)
        assertThat(inv.cgstTotalPaise).isEqualTo(4_000L)
        assertThat(inv.roundOffPaise).isEqualTo(0L)
        assertThat(inv.partyId).isEqualTo("cust-1")
        assertThat(inv.voucherId).isEqualTo("vouch-sales-1")
        assertThat(inv.buyerNameKey).isEqualTo(partyNameKey("Synthetic Buyer"))
        assertThat(inv.buyerStateCode).isEqualTo("18")
        assertThat(inv.placeOfSupplyCode).isEqualTo("18")
        // Seller snapshot has no cloud invoice source: taken from the imported company.
        assertThat(inv.sellerName).isEqualTo("Synthetic Store")
        assertThat(inv.sellerGstin).isEqualTo("SYNGST1")
        assertThat(inv.rowVersion).isEqualTo(1L)
        assertThat(inv.deletedAt).isNull()
        assertThat(inv.createdAt).isEqualTo(Instant.parse(TS).toEpochMilli())
    }

    @Test fun `invoice with null party keeps null and unparseable fingerprint falls back safely`() {
        val (_, out) = mapMasterAndFinancial(
            download(invoices = listOf(invoice(partyId = null, fingerprint = null, idempotencyKey = null)))
        )
        val inv = out.invoices.single()
        assertThat(inv.partyId).isNull()
        assertThat(inv.payloadFingerprint).isEmpty()
        assertThat(inv.idempotencyKey).isEqualTo("inv-1")
    }

    @Test fun `invoice lines convert quantity discount and rebuild serial text from registry`() {
        val serials = listOf(
            CloudInvoiceSerialDto(id = "ser-1", companyId = COMPANY_ID, invoiceId = "inv-1", invoiceItemId = "line-1", serialNumber = " sn-a "),
            CloudInvoiceSerialDto(id = "ser-2", companyId = COMPANY_ID, invoiceId = "inv-1", invoiceItemId = "line-1", serialNumber = "sn-b"),
        )
        val (_, out) = mapMasterAndFinancial(
            download(invoices = listOf(invoice()), invoiceItems = listOf(line(), line(id = "line-2", itemId = "missing-item")), serials = serials)
        )

        val ln = out.invoiceItems.first { it.id == "line-1" }
        assertThat(ln.quantityMilli).isEqualTo(12_500L)
        assertThat(ln.discountBps).isEqualTo(500)
        assertThat(ln.gstRatePercent).isEqualTo(18)
        assertThat(ln.rateInclusivePaise).isEqualTo(10_050L)
        assertThat(ln.lineTotalPaise).isEqualTo(134_874L)
        assertThat(ln.itemId).isEqualTo("item-1")
        assertThat(ln.serialNo).isEqualTo("sn-a, sn-b")
        assertThat(out.invoiceItems.first { it.id == "line-2" }.itemId).isNull()

        assertThat(out.serials).hasSize(2)
        assertThat(out.serials.map { it.serialNumber }).containsExactly("sn-a", "sn-b").inOrder()
        assertThat(out.serials.map { it.serialNormalized }).containsExactly("SN-A", "SN-B").inOrder()
        assertThat(out.serials.all { it.rowVersion == 1L && it.deletedAt == null }).isTrue()
    }

    // Gate fix guard: only stock snapshots become signed; web invoice RPCs
    // CHECK quantity > 0, so a negative line quantity must still abort.
    @Test fun `negative invoice line quantity still aborts`() {
        val bad = line(id = "line-negative", qty = "-1.000")
        try {
            mapMasterAndFinancial(download(invoices = listOf(invoice()), invoiceItems = listOf(bad)))
            error("expected ImportMappingException")
        } catch (e: ImportMappingException) {
            assertThat(e.entityKind).isEqualTo("invoice_items")
            assertThat(e.cloudId).isEqualTo("line-negative")
            assertThat(e.message).doesNotContain("-1.000")
        }
    }

    @Test fun `vouchers map verbatim with party backlink and null for skipped party`() {
        val sales = CloudVoucherDto(
            id = "vouch-sales-1", companyId = COMPANY_ID, voucherNumber = "INV/20261216/007",
            voucherType = "Sales", voucherDate = "2026-12-16", partyId = "cust-1",
            partyName = "Synthetic Customer", totalAmount = "980.00", narration = "Tax Invoice",
            stateName = "Assam", source = "app", createdAt = TS,
        )
        val bank = sales.copy(id = "vouch-bank", partyId = "bank-1", voucherType = "Payment", voucherNumber = "PAY/1")
        val (_, out) = mapMasterAndFinancial(
            download(parties = listOf(FinancialFixtures.party(), FinancialFixtures.party("bank-1", "bank")),
                invoices = listOf(invoice()), vouchers = listOf(sales, bank))
        )

        // Two-way Sales voucher ↔ invoice linkage is preserved verbatim (spec rule 5).
        assertThat(out.invoices.single().voucherId).isEqualTo("vouch-sales-1")
        val mappedSales = out.vouchers.first { it.id == "vouch-sales-1" }
        assertThat(mappedSales.partyId).isEqualTo("cust-1")
        assertThat(mappedSales.totalAmountPaise).isEqualTo(98_000L)
        assertThat(mappedSales.voucherNumber).isEqualTo("INV/20261216/007")
        assertThat(mappedSales.source).isEqualTo("app")
        assertThat(mappedSales.partyName).isEqualTo("Synthetic Customer")
        assertThat(out.vouchers.first { it.id == "vouch-bank" }.partyId).isNull()
        assertThat(out.vouchers.all { it.rowVersion == 1L && it.deletedAt == null }).isTrue()
    }

    @Test fun `voucher tallyGuid is retained and only actually dropped provenance is counted`() {
        val voucher = CloudVoucherDto(
            id = "vouch-tally", companyId = COMPANY_ID, voucherNumber = "SALES/1",
            voucherType = "Sales", voucherDate = "2026-12-16", partyId = "cust-1",
            partyName = "Synthetic Customer", totalAmount = "980.00", narration = "synthetic",
            source = "tally", tallyGuid = "v-tally-guid", createdAt = TS,
        )
        // Local VoucherEntity has tally_guid (VoucherEntity.kt:80-81) but no
        // import_batch_id — the voucher's tally GUID must be retained, not counted.
        val onlyVoucher = mapMasterAndFinancial(download(vouchers = listOf(voucher))).second
        assertThat(onlyVoucher.vouchers.single().tallyGuid).isEqualTo("v-tally-guid")
        assertThat(onlyVoucher.report.droppedTallyProvenanceRows).isEqualTo(0)

        val withInvoice = mapMasterAndFinancial(
            download(invoices = listOf(invoice(id = "inv-tally", tallyGuid = "i-tally-guid")),
                vouchers = listOf(voucher))
        ).second
        // One invoice row has dropped provenance (both columns absent locally);
        // the voucher's retained tally_guid must not be counted.
        assertThat(withInvoice.vouchers.single().tallyGuid).isEqualTo("v-tally-guid")
        assertThat(withInvoice.report.droppedTallyProvenanceRows).isEqualTo(1)

        val voucherBatchOnly = mapMasterAndFinancial(
            download(vouchers = listOf(voucher.copy(importBatchId = "v-batch-1")))
        ).second
        // Voucher import_batch_id has no local column → counted; tally_guid still retained.
        assertThat(voucherBatchOnly.vouchers.single().tallyGuid).isEqualTo("v-tally-guid")
        assertThat(voucherBatchOnly.report.droppedTallyProvenanceRows).isEqualTo(1)
    }

    @Test fun `C4 app receipt is synthesized with raw payload mode note and verbatim allocations`() {
        val voucher = receiptVoucher()
        val (_, out) = mapMasterAndFinancial(
            download(invoices = listOf(invoice()), vouchers = listOf(voucher),
                allocations = listOf(allocation("a-1"), allocation("a-2", type = "invoice", invoiceId = "inv-1", amount = "50.00")))
        )

        val receipt = out.receipts.single()
        assertThat(receipt.id).isEqualTo("v-rec-1")
        assertThat(receipt.receiptNo).isEqualTo("RCPT/20261216/001")
        assertThat(receipt.receiptDate).isEqualTo("2026-12-16")
        assertThat(receipt.amountPaise).isEqualTo(20_000L)
        assertThat(receipt.paymentMode).isEqualTo("UPI")
        assertThat(receipt.note).isEqualTo("synthetic note")
        assertThat(receipt.partyId).isEqualTo("cust-1")
        assertThat(receipt.partyName).isEqualTo("Synthetic Customer")
        assertThat(receipt.idempotencyKey).isEqualTo("idem-rec-1")
        assertThat(receipt.voucherId).isEqualTo("v-rec-1")
        assertThat(receipt.rowVersion).isEqualTo(1L)
        assertThat(out.vouchers.single().paymentMode).isEqualTo("UPI")

        assertThat(out.allocations).hasSize(2)
        val opening = out.allocations.first { it.id == "a-1" }
        assertThat(opening.allocationType).isEqualTo("opening")
        assertThat(opening.invoiceId).isNull()
        assertThat(opening.amountPaise).isEqualTo(20_000L)
        assertThat(opening.receiptId).isEqualTo("v-rec-1")
        val linked = out.allocations.first { it.id == "a-2" }
        assertThat(linked.invoiceId).isEqualTo("inv-1")
        assertThat(linked.invoiceNo).isEqualTo("INV/20261216/007")
        assertThat(linked.amountPaise).isEqualTo(5_000L)
        assertThat(linked.rowVersion).isEqualTo(1L)
    }

    @Test fun `C4 payload source mismatch and missing payload synthesize no receipt`() {
        val mismatch = receiptVoucher(id = "v-mismatch", payloadSource = "tally")
        val noPayload = receiptVoucher(id = "v-no-payload").copy(rawPayload = null)
        val (_, out) = mapMasterAndFinancial(
            download(vouchers = listOf(mismatch, noPayload),
                allocations = listOf(allocation("a-x", voucherId = "v-mismatch"), allocation("a-y", voucherId = "v-no-payload")))
        )

        assertThat(out.receipts).isEmpty()
        assertThat(out.allocations).isEmpty()
        assertThat(out.report.nonAppReceiptVouchers).isEqualTo(2)
        assertThat(out.report.skippedNonAppAllocations).isEqualTo(2)
    }

    @Test fun `C6 orphan party app receipt aborts with entity kind and cloud id only`() {
        val orphan = receiptVoucher(id = "v-orphan", partyId = "missing-party")
        try {
            mapMasterAndFinancial(download(vouchers = listOf(orphan)))
            error("expected ImportMappingException")
        } catch (e: ImportMappingException) {
            assertThat(e.entityKind).isEqualTo("receipts")
            assertThat(e.cloudId).isEqualTo("v-orphan")
            assertThat(e.message).doesNotContain("Synthetic Customer")
        }
    }

    @Test fun `C6 missing voucher idempotency falls back to the voucher id`() {
        val voucher = receiptVoucher(id = "v-no-idem", idempotencyKey = null)
        val (_, out) = mapMasterAndFinancial(download(vouchers = listOf(voucher)))
        assertThat(out.receipts.single().idempotencyKey).isEqualTo("v-no-idem")
    }

    @Test fun `purchase orders map lifecycle fields removed at received quantities and receipt vouchers`() {
        val po = CloudPurchaseOrderDto(
            id = "po-1", companyId = COMPANY_ID, poNumber = "PO/7", idempotencyKey = "idem-po-1",
            supplierId = "sup-1", supplierName = "Synthetic Supplier", status = "received",
            expectedDeliveryDate = "2026-12-20", notes = "synthetic po", totalCost = "500.00",
            receivedAt = TS, createdAt = TS, updatedAt = TS,
        )
        val poi = CloudPurchaseOrderItemDto(
            id = "poi-1", companyId = COMPANY_ID, purchaseOrderId = "po-1", itemId = "item-1",
            itemName = "Synthetic Item", sku = "SKU-item-1", quantityOrdered = "10.000",
            quantityReceived = "4.500", unitCost = "50.00", lineTotal = "500.00", createdAt = TS,
        )
        val removedLine = poi.copy(id = "poi-2", removedAt = TS, quantityReceived = "0")
        val por = CloudPurchaseOrderReceiptDto(
            id = "por-1", companyId = COMPANY_ID, purchaseOrderId = "po-1", receiptNumber = 1,
            voucherId = "v-purchase-1", idempotencyKey = "idem-por-1", totalAmount = "225.00",
            notes = "synthetic receipt", createdAt = TS,
        )
        val pori = CloudPurchaseOrderReceiptItemDto(
            id = "pori-1", companyId = COMPANY_ID, receiptId = "por-1", purchaseOrderItemId = "poi-1",
            quantity = "4.500", unitCost = "50.00", lineTotal = "225.00", createdAt = TS,
        )
        val (_, out) = mapMasterAndFinancial(
            download(parties = listOf(FinancialFixtures.party("sup-1", "supplier", "Synthetic Supplier")),
                purchaseOrders = listOf(po), purchaseOrderItems = listOf(poi, removedLine),
                purchaseOrderReceipts = listOf(por), purchaseOrderReceiptItems = listOf(pori))
        )

        val mappedPo = out.purchaseOrders.single()
        assertThat(mappedPo.poNumber).isEqualTo("PO/7")
        assertThat(mappedPo.status).isEqualTo("received")
        assertThat(mappedPo.totalCostPaise).isEqualTo(50_000L)
        assertThat(mappedPo.receivedAt).isEqualTo(Instant.parse(TS).toEpochMilli())
        assertThat(mappedPo.idempotencyKey).isEqualTo("idem-po-1")
        val lines = out.purchaseOrderItems
        assertThat(lines.first { it.id == "poi-1" }.quantityReceivedMilli).isEqualTo(4_500L)
        assertThat(lines.first { it.id == "poi-2" }.removedAt).isEqualTo(Instant.parse(TS).toEpochMilli())
        val receipt = out.purchaseOrderReceipts.single()
        assertThat(receipt.receiptNumber).isEqualTo(1)
        assertThat(receipt.voucherId).isEqualTo("v-purchase-1")
        assertThat(out.purchaseOrderReceiptItems.single().quantityMilli).isEqualTo(4_500L)
    }

    @Test fun `movements preserve signed quantity and drop performed by with null item fk`() {
        val sale = CloudStockMovementDto(
            id = "mov-1", companyId = COMPANY_ID, itemId = "item-1", movementType = "sale",
            quantityDelta = "-3.500", referenceType = "invoice", referenceId = "inv-1",
            referenceNo = "INV/20261216/007", notes = "synthetic sale", performedBy = "user-x", createdAt = TS,
        )
        val orphan = sale.copy(id = "mov-2", itemId = "missing-item", quantityDelta = "2.000", movementType = "purchase")
        val (_, out) = mapMasterAndFinancial(download(movements = listOf(sale, orphan)))

        val mapped = out.movements.first { it.id == "mov-1" }
        assertThat(mapped.quantityDeltaMilli).isEqualTo(-3_500L)
        assertThat(mapped.movementType).isEqualTo("sale")
        assertThat(mapped.referenceId).isEqualTo("inv-1")
        assertThat(mapped.performedBy).isNull()
        assertThat(mapped.itemId).isEqualTo("item-1")
        assertThat(out.movements.first { it.id == "mov-2" }.itemId).isNull()
        assertThat(out.movements.all { it.rowVersion == 1L && it.deletedAt == null }).isTrue()
    }

    @Test fun `sequence seeds use company prefix and date maxima and ignore manual and PO numbers`() {
        val date = LocalDate.of(2026, 12, 16)
        val invoices = listOf(
            invoice(id = "i1", no = "INV/20261216/007"),
            invoice(id = "i2", no = "INV/20261216/009"),
            invoice(id = "i3", no = "MEA/20261216/1234"),
            invoice(id = "i4", no = "INV-2026-002"),
            invoice(id = "i5", no = "INV/20261217/003", date = "2026-12-17"),
        )
        val vouchers = listOf(
            receiptVoucher(id = "r1", no = "RCPT/20261216/042"),
            receiptVoucher(id = "r2", no = "RCPT/20261216/050"),
            receiptVoucher(id = "r3", no = "RCPT/20261216/999", payloadSource = "tally"),
        )
        val pos = listOf(CloudPurchaseOrderDto(id = "po-a", companyId = COMPANY_ID, poNumber = "PO/12", supplierId = "cust-1", supplierName = "s", status = "submitted", totalCost = "0", createdAt = TS))
        val (_, out) = mapMasterAndFinancial(
            download(invoices = invoices, vouchers = vouchers, purchaseOrders = pos)
        )

        val invoiceSeeds = out.sequences.filter { it.prefix == "INV" }
        assertThat(invoiceSeeds).hasSize(2)
        assertThat(invoiceSeeds.first { it.dateYyyymmdd == "20261216" }.lastSequence).isEqualTo(9)
        assertThat(invoiceSeeds.first { it.dateYyyymmdd == "20261217" }.lastSequence).isEqualTo(3)
        assertThat(out.sequences.filter { it.prefix == "RCPT" }.single().lastSequence).isEqualTo(50)
        assertThat(out.sequences.any { it.prefix == "PO" }).isFalse()
        // Next local save increments the seeded max; no collision with imported 007/009.
        assertThat(formatInvoiceNumber("INV", date, 10)).isEqualTo("INV/20261216/010")
    }
}
