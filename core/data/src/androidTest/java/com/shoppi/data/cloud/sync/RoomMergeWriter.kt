package com.shoppi.data.cloud.sync

import androidx.room.withTransaction
import com.shoppi.database.ShoppiDatabase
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
import com.shoppi.database.entity.VoucherEntity

/**
 * Room [MergeWriter] for Task 7 instrumented tests. Mirrors the T6
 * FinancialEntityWriter.inTransaction pattern; production wiring is T8.
 */
class RoomMergeWriter(
    private val db: ShoppiDatabase,
    private val companyId: String,
) : MergeWriter {

    override suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    override suspend fun current(table: String, entityId: String): Any? = when (table) {
        "companies" -> db.companyDao().getById(entityId)
        "user_profiles" -> db.localUserDao().getById(entityId)
        "categories" -> db.categoryDao().getById(entityId)
        "company_presets" -> db.companyPresetDao().getByKey(companyId, entityId)
        "company_custom_presets" -> db.companyCustomPresetDao().getById(entityId)
        "parties" -> db.partyDao().getByIdIncludingTombstoned(entityId)
        "stock_items" -> db.stockItemDao().getById(entityId)
        "invoices" -> db.invoiceDao().getById(companyId, entityId)
        "invoice_items" -> db.invoiceLineDao().getById(companyId, entityId)
        "invoice_item_serial_numbers" -> db.invoiceSerialDao().getById(companyId, entityId)
        "vouchers" -> db.voucherDao().getById(companyId, entityId)
        "receipts" -> db.receiptDao().getById(companyId, entityId)
        "receipt_allocations" -> db.receiptAllocationDao().getById(companyId, entityId)
        "purchase_orders" -> db.purchaseOrderDao().getById(companyId, entityId)
        "purchase_order_items" -> db.purchaseOrderItemDao().getById(companyId, entityId)
        "purchase_order_receipts" -> db.purchaseOrderReceiptDao().getById(companyId, entityId)
        "purchase_order_receipt_items" -> db.purchaseOrderReceiptItemDao().getById(companyId, entityId)
        "stock_movements" -> db.stockMovementDao().getById(entityId)
        else -> null
    }

    private fun localTable(table: String): String = when (table) {
        "user_profiles" -> "local_users"
        "invoice_items" -> "invoice_lines"
        "invoice_item_serial_numbers" -> "invoice_serials"
        else -> table
    }

    override suspend fun localRows(table: String): Map<String, Long> {
        val local = localTable(table)
        val column = if (table == "company_presets") "preset_key" else "id"
        val condition = when (table) {
            "companies" -> "id = '$companyId'"
            "company_presets" -> "company_id = '$companyId'"
            else -> "company_id = '$companyId' AND deleted_at IS NULL"
        }
        val cursor = db.openHelper.readableDatabase.query(
            "SELECT $column, created_at FROM $local WHERE $condition", arrayOf(),
        )
        return cursor.use { c ->
            val idx = c.getColumnIndexOrThrow(column)
            val createdIdx = c.getColumnIndexOrThrow("created_at")
            buildMap { while (c.moveToNext()) put(c.getString(idx), c.getLong(createdIdx)) }
        }
    }
    override suspend fun upsert(table: String, entity: Any) {
        when (entity) {
            is CompanyEntity -> if (db.companyDao().getById(entity.id) == null) db.companyDao().insert(entity) else db.companyDao().update(entity)
            is LocalUserEntity -> if (db.localUserDao().getById(entity.id) == null) db.localUserDao().insert(entity) else db.localUserDao().update(entity)
            is CategoryEntity -> if (db.categoryDao().getById(entity.id) == null) db.categoryDao().insert(entity) else db.categoryDao().update(entity)
            is CompanyPresetEntity -> db.companyPresetDao().upsert(entity)
            is CompanyCustomPresetEntity -> if (db.companyCustomPresetDao().getById(entity.id) == null) db.companyCustomPresetDao().insert(entity) else db.companyCustomPresetDao().update(entity)
            is PartyEntity -> if (db.partyDao().getByIdIncludingTombstoned(entity.id) == null) db.partyDao().insert(entity) else db.partyDao().update(entity)
            is StockItemEntity -> if (db.stockItemDao().getById(entity.id) == null) db.stockItemDao().insert(entity) else db.stockItemDao().update(entity)
            is InvoiceEntity -> if (db.invoiceDao().getById(companyId, entity.id) == null) db.invoiceDao().insert(entity) else db.invoiceDao().update(entity)
            is InvoiceLineEntity -> insertOnce("invoice_lines", entity.id) { db.invoiceLineDao().insertAll(listOf(entity)) }
            is InvoiceSerialEntity -> insertOnce("invoice_item_serial_numbers", entity.id) { db.invoiceSerialDao().insertAll(listOf(entity)) }
            is VoucherEntity -> if (db.voucherDao().getById(companyId, entity.id) == null) db.voucherDao().insert(entity)
            is ReceiptEntity -> if (db.receiptDao().getById(companyId, entity.id) == null) db.receiptDao().insert(entity)
            is ReceiptAllocationEntity -> insertOnce("receipt_allocations", entity.id) { db.receiptAllocationDao().insertAll(listOf(entity)) }
            is PurchaseOrderEntity -> if (db.purchaseOrderDao().getById(companyId, entity.id) == null) db.purchaseOrderDao().insert(entity) else db.purchaseOrderDao().update(entity)
            is PurchaseOrderItemEntity -> if (db.purchaseOrderItemDao().getById(companyId, entity.id) == null) db.purchaseOrderItemDao().insertAll(listOf(entity)) else db.purchaseOrderItemDao().update(entity)
            is PurchaseOrderReceiptEntity -> if (db.purchaseOrderReceiptDao().getById(companyId, entity.id) == null) db.purchaseOrderReceiptDao().insert(entity)
            is PurchaseOrderReceiptItemEntity -> insertOnce("purchase_order_receipt_items", entity.id) { db.purchaseOrderReceiptItemDao().insertAll(listOf(entity)) }
            is StockMovementEntity -> if (db.stockMovementDao().getById(entity.id) == null) db.stockMovementDao().insert(entity)
        }
    }

    private suspend fun insertOnce(table: String, id: String, insert: suspend () -> Unit) {
        if (id !in localRows(table)) insert()
    }

    override suspend fun delete(table: String, entityId: String) {
        val w = db.openHelper.writableDatabase
        if (table == "invoices") {
            // Children first (RESTRICT on allocations.invoice_id), then header.
            w.execSQL("DELETE FROM receipt_allocations WHERE invoice_id = ?", arrayOf(entityId))
            w.execSQL("DELETE FROM invoice_serials WHERE invoice_id = ?", arrayOf(entityId))
            w.execSQL("DELETE FROM invoice_lines WHERE invoice_id = ?", arrayOf(entityId))
        }
        if (table == "company_presets") {
            w.execSQL("DELETE FROM company_presets WHERE company_id = ? AND preset_key = ?", arrayOf(companyId, entityId))
            return
        }
        w.execSQL("DELETE FROM " + localTable(table) + " WHERE id = ?", arrayOf(entityId))
    }

    override suspend fun localUserIdForCloud(cloudUserId: String): String? =
        db.localUserDao().findByCloudUserIdIncludingTombstoned(cloudUserId)?.id

    override suspend fun parentIdOf(table: String, entityId: String): String? {
        val column = SyncEntityMapping.keyForTable(table)?.localParentColumn ?: return null
        val local = localTable(table)
        val cursor = db.openHelper.readableDatabase.query(
            "SELECT $column FROM $local WHERE id = ? AND company_id = ?",
            arrayOf(entityId, companyId),
        )
        return cursor.use { if (it.moveToFirst()) it.getString(0) else null }
    }
}