package com.shoppi.data.cloud.sync

import androidx.room.withTransaction
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.VoucherEntity

/**
 * M23 T8 production [FinancialEntityWriter] over the real DAOs. Number
 * restamps and the S7 allocation replace share a real Room transaction, so a
 * failed replace can never leave a restamped number with stale allocations.
 */
class ProductionFinancialEntityWriter(
    private val db: ShoppiDatabase,
    private val linkCompanyId: suspend () -> String?,
) : FinancialEntityWriter {
    override suspend fun restampReceiptNumber(companyId: String, receiptId: String, number: String) {
        db.receiptDao().updateReceiptNumber(companyId, receiptId, number)
    }
    override suspend fun restampPoNumber(companyId: String, poId: String, number: String) {
        db.purchaseOrderDao().updatePoNumber(companyId, poId, number)
    }
    override suspend fun restampPoReceiptNumber(companyId: String, receiptId: String, number: Int) {
        db.purchaseOrderReceiptDao().updateReceiptNumber(companyId, receiptId, number)
    }
    override suspend fun replaceAllocations(
        companyId: String,
        receiptId: String,
        rows: List<ReceiptAllocationEntity>,
    ) {
        db.receiptAllocationDao().deleteForReceipt(companyId, receiptId)
        if (rows.isNotEmpty()) db.receiptAllocationDao().upsertAll(rows)
    }
    override suspend fun upsertVoucher(voucher: VoucherEntity) {
        db.voucherDao().upsert(voucher)
    }
    override suspend fun deleteVoucher(companyId: String, voucherId: String) {
        db.voucherDao().deleteById(companyId, voucherId)
    }
    override suspend fun repointInvoiceVoucher(companyId: String, invoiceId: String, voucherId: String) {
        db.invoiceDao().updateVoucherId(companyId, invoiceId, voucherId)
    }
    override suspend fun repointReceiptVoucher(companyId: String, receiptId: String, voucherId: String) {
        db.receiptDao().updateVoucherId(companyId, receiptId, voucherId)
    }
    override suspend fun repointPurchaseOrderReceiptVoucher(companyId: String, receiptId: String, voucherId: String) {
        db.purchaseOrderReceiptDao().updateVoucherId(companyId, receiptId, voucherId)
    }
    override suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction { block() }
}
