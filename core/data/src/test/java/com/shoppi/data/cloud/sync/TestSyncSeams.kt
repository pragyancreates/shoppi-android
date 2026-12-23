package com.shoppi.data.cloud.sync

import com.shoppi.database.dao.OutboxRow
import com.shoppi.database.dao.SyncOutboxDao

import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity

/** Explicit no-op seams for JVM tests that do not exercise pull/financials. */
internal object NoopFinancialReader : FinancialEntityReader {
    override suspend fun invoice(id: String): InvoiceEntity? = null
    override suspend fun invoiceLines(invoiceId: String): List<InvoiceLineEntity> = emptyList()
    override suspend fun invoiceSerials(invoiceId: String): List<InvoiceSerialEntity> = emptyList()
    override suspend fun receipt(id: String): ReceiptEntity? = null
    override suspend fun allocationsForReceipt(receiptId: String): List<ReceiptAllocationEntity> = emptyList()
    override suspend fun purchaseOrder(id: String): PurchaseOrderEntity? = null
    override suspend fun poItems(poId: String): List<PurchaseOrderItemEntity> = emptyList()
    override suspend fun poReceipt(receiptId: String): PurchaseOrderReceiptEntity? = null
    override suspend fun poReceiptItems(receiptId: String): List<PurchaseOrderReceiptItemEntity> = emptyList()
    override suspend fun stockMovement(id: String): StockMovementEntity? = null
}

internal object NoopFinancialWriter : FinancialEntityWriter {
    override suspend fun restampReceiptNumber(companyId: String, receiptId: String, number: String) = Unit
    override suspend fun restampPoNumber(companyId: String, poId: String, number: String) = Unit
    override suspend fun restampPoReceiptNumber(companyId: String, receiptId: String, number: Int) = Unit
    override suspend fun replaceAllocations(companyId: String, receiptId: String, rows: List<ReceiptAllocationEntity>) = Unit
    override suspend fun upsertVoucher(voucher: com.shoppi.database.entity.VoucherEntity) = Unit
    override suspend fun deleteVoucher(companyId: String, voucherId: String) = Unit
    override suspend fun repointInvoiceVoucher(companyId: String, invoiceId: String, voucherId: String) = Unit
    override suspend fun repointReceiptVoucher(companyId: String, receiptId: String, voucherId: String) = Unit
    override suspend fun repointPurchaseOrderReceiptVoucher(companyId: String, receiptId: String, voucherId: String) = Unit
    override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
}

internal suspend fun SyncOutboxDao.fakePage(
    after: Long, through: Long, now: Long, limit: Int, type: String?, company: String?,
): List<OutboxRow> {
    val entries = if (type == null) due(now, Int.MAX_VALUE)
        else allNonTerminalForType(type, Int.MAX_VALUE).filter { it.companyId == company }
    return entries.drop(after.toInt()).take(limit).mapIndexed { index, entry ->
        OutboxRow(after + index + 1, minOf(through, entries.size.toLong()), entry)
    }
}

internal object NoopMergeWriter : MergeWriter {
    override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
    override suspend fun current(table: String, entityId: String): Any? = null
    override suspend fun localRows(table: String): Map<String, Long> = emptyMap()
    override suspend fun upsert(table: String, entity: Any) = Unit
    override suspend fun delete(table: String, entityId: String) = Unit
    override suspend fun localUserIdForCloud(cloudUserId: String): String? = null
}
