package com.shoppi.data.voucher

import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.invoice.ENTITY_TYPE_INVOICE
import com.shoppi.data.invoice.InvoicePayloads
import com.shoppi.data.receipt.ENTITY_TYPE_RECEIPT
import com.shoppi.data.receipt.ReceiptPayloads
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.database.entity.VoucherEntity

/**
 * One-time startup voucher backfill (M15 spec Dv2, owner-picked over an
 * SQL-migration backfill): pre-M15 app invoices and receipts carry null
 * voucher backlinks, so on each launch this fills them — and only once,
 * because a committed run leaves both missing-voucher queries empty.
 *
 * Everything runs in a single transaction: deterministic-id Sale/Receipt
 * vouchers (the same ids the create paths use, so the two paths can never
 * double-create), the invoice/receipt backlink bumps, and per source row
 * exactly one voucher UPSERT plus one refreshed source UPSERT carrying the
 * new `voucher_id` for M23 sync. A voucher already present by deterministic
 * id or by `(company, type, number)` is adopted unchanged — the backlink
 * points at that row and its snapshot is re-emitted. Any failure rolls the
 * whole transaction back; nothing is silently half-backfilled.
 */
class VoucherBackfillRepository(
    private val transactionRunner: TransactionRunner,
    private val outboxWriter: OutboxWriter,
    private val clock: Clock,
) {

    suspend fun ensureBackfilled() {
        transactionRunner.inTransaction { db ->
            val now = clock.nowMillis()
            val voucherDaoTx = db.voucherDao()
            val invoiceDaoTx = db.invoiceDao()
            val invoiceLineDaoTx = db.invoiceLineDao()
            val invoiceSerialDaoTx = db.invoiceSerialDao()

            for (invoice in invoiceDaoTx.listMissingVoucher()) {
                val deterministicId = VoucherIds.voucherIdForSales(invoice.id)
                val existing = voucherDaoTx.getById(invoice.companyId, deterministicId)
                    ?: voucherDaoTx.findByNumberAndType(
                        invoice.companyId, VOUCHER_TYPE_SALES, invoice.invoiceNo,
                    )
                val voucher: VoucherEntity
                val voucherBaseRowVersion: Long?
                if (existing != null) {
                    voucher = existing
                    voucherBaseRowVersion = existing.rowVersion
                } else {
                    voucher = VoucherEntity(
                        id = deterministicId,
                        companyId = invoice.companyId,
                        voucherNumber = invoice.invoiceNo,
                        voucherType = VOUCHER_TYPE_SALES,
                        voucherDate = invoice.invoiceDate,
                        partyId = invoice.partyId,
                        partyName = invoice.buyerName,
                        totalAmountPaise = invoice.grandTotalPaise,
                        narration = "Tax Invoice ${invoice.invoiceNo} to ${invoice.buyerName}",
                        stateName = null,
                        paymentMode = null,
                        source = SOURCE_APP,
                        tallyGuid = null,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                        deletedAt = null,
                    )
                    voucherDaoTx.insert(voucher)
                    voucherBaseRowVersion = null
                }
                val updated = invoice.copy(
                    voucherId = voucher.id,
                    updatedAt = now,
                    rowVersion = invoice.rowVersion + 1,
                )
                invoiceDaoTx.update(updated)
                val lines = invoiceLineDaoTx.listForInvoice(invoice.companyId, invoice.id)
                val serialsByLineId = invoiceSerialDaoTx
                    .listForInvoice(invoice.companyId, invoice.id)
                    .groupBy { it.invoiceLineId }
                outboxWriter.record(
                    entityType = ENTITY_TYPE_VOUCHER,
                    entityId = voucher.id,
                    opType = OP_UPSERT,
                    payloadJson = VoucherPayloads.voucherPayload(voucher),
                    baseRowVersion = voucherBaseRowVersion,
                )
                outboxWriter.record(
                    entityType = ENTITY_TYPE_INVOICE,
                    entityId = updated.id,
                    opType = OP_UPSERT,
                    payloadJson = InvoicePayloads.invoicePayload(updated, lines, serialsByLineId),
                    baseRowVersion = invoice.rowVersion,
                )
            }

            val receiptDaoTx = db.receiptDao()
            val receiptAllocationDaoTx = db.receiptAllocationDao()
            val partyDaoTx = db.partyDao()

            for (receipt in receiptDaoTx.listMissingVoucher()) {
                val deterministicId = VoucherIds.voucherIdForReceipt(receipt.id)
                val existing = voucherDaoTx.getById(receipt.companyId, deterministicId)
                    ?: voucherDaoTx.findByNumberAndType(
                        receipt.companyId, VOUCHER_TYPE_RECEIPT, receipt.receiptNo,
                    )
                val voucher: VoucherEntity
                val voucherBaseRowVersion: Long?
                if (existing != null) {
                    voucher = existing
                    voucherBaseRowVersion = existing.rowVersion
                } else {
                    val party = partyDaoTx.getById(receipt.partyId)
                        ?.takeIf { it.companyId == receipt.companyId }
                    voucher = VoucherEntity(
                        id = deterministicId,
                        companyId = receipt.companyId,
                        voucherNumber = receipt.receiptNo,
                        voucherType = VOUCHER_TYPE_RECEIPT,
                        voucherDate = receipt.receiptDate,
                        partyId = receipt.partyId,
                        partyName = receipt.partyName,
                        totalAmountPaise = receipt.amountPaise,
                        narration = receipt.note?.trim()?.ifEmpty { null }
                            ?: DEFAULT_RECEIPT_NARRATION,
                        // Party's trimmed state or NULL — never web's
                        // hardcoded 'Assam' fallback (M13 Dv10).
                        stateName = party?.state?.trim()?.ifEmpty { null },
                        paymentMode = receipt.paymentMode,
                        source = SOURCE_APP,
                        tallyGuid = null,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                        deletedAt = null,
                    )
                    voucherDaoTx.insert(voucher)
                    voucherBaseRowVersion = null
                }
                val updated = receipt.copy(
                    voucherId = voucher.id,
                    updatedAt = now,
                    rowVersion = receipt.rowVersion + 1,
                )
                receiptDaoTx.update(updated)
                val allocations = receiptAllocationDaoTx.listForReceipt(
                    receipt.companyId, receipt.id,
                )
                outboxWriter.record(
                    entityType = ENTITY_TYPE_VOUCHER,
                    entityId = voucher.id,
                    opType = OP_UPSERT,
                    payloadJson = VoucherPayloads.voucherPayload(voucher),
                    baseRowVersion = voucherBaseRowVersion,
                )
                outboxWriter.record(
                    entityType = ENTITY_TYPE_RECEIPT,
                    entityId = updated.id,
                    opType = OP_UPSERT,
                    payloadJson = ReceiptPayloads.receiptPayload(updated, allocations),
                    baseRowVersion = receipt.rowVersion,
                )
            }
        }
    }

    private companion object {
        const val OP_UPSERT = "UPSERT"
        const val VOUCHER_TYPE_SALES = "Sales"
        const val VOUCHER_TYPE_RECEIPT = "Receipt"
        const val SOURCE_APP = "app"
        const val DEFAULT_RECEIPT_NARRATION = "Receipt against outstanding dues"
    }
}
