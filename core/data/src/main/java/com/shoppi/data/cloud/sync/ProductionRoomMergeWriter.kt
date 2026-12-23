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
 * M23 T8 production Room [MergeWriter]. Unlike the androidTest writer (which
 * was insert-only for children), every mapped table uses Room @Upsert so a
 * repeated delta/snapshot row updates in place instead of duplicating or
 * failing on PK conflict. Local rows are company-scoped with the same
 * semantics as the test writer; the link company is read per call so relink
 * cannot leave a stale scope. All writes are wrapped by [inTransaction] (the
 * caller batches per entity / whole snapshot inside it).
 */
class ProductionRoomMergeWriter(
    private val db: ShoppiDatabase,
    private val linkCompanyId: suspend () -> String?,
) : MergeWriter {

    override suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    override suspend fun dirtyKeys(): Set<Pair<String, String>> = buildSet {
        // Match pendingForEntity + hasConflict(company = null), without loading payloads.
        db.openHelper.readableDatabase.query(
            "SELECT entity_type, entity_id FROM sync_outbox WHERE status IN ('PENDING','FAILED','CONFLICT')",
        ).use { cursor ->
            while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
        }
    }

    override suspend fun currentBatch(table: String, ids: List<String>): Map<String, Any?> {
        val c = linkCompanyId() ?: return emptyMap()
        return when (table) {
            "invoices" -> db.invoiceDao().getByIds(c, ids).associateBy { it.id }
            "invoice_items" -> db.invoiceLineDao().getByIds(c, ids).associateBy { it.id }
            else -> super.currentBatch(table, ids)
        }
    }

    private suspend fun company(): String =
        linkCompanyId()?.takeIf { it.isNotBlank() } ?: error("MergeWriter requires a linked company")

    override suspend fun current(table: String, entityId: String): Any? {
        val c = linkCompanyId() ?: return null
        return when (table) {
            "companies" -> db.companyDao().getById(entityId)
            "user_profiles" -> db.localUserDao().getById(entityId)
            "categories" -> db.categoryDao().getById(entityId)
            "company_presets" -> db.companyPresetDao().getByKey(c, entityId)
            "company_custom_presets" -> db.companyCustomPresetDao().getById(entityId)
            "parties" -> db.partyDao().getByIdIncludingTombstoned(entityId)
            "stock_items" -> db.stockItemDao().getById(entityId)
            "invoices" -> db.invoiceDao().getById(c, entityId)
            // Wave #5: child lookups use the child's own row id (never a
            // parent-list firstOrNull), so MergeMappings preserves position /
            // serialNo / createdAt on repair updates.
            "invoice_items" -> db.invoiceLineDao().getById(c, entityId)
            "invoice_item_serial_numbers" -> db.invoiceSerialDao().getById(c, entityId)
            "vouchers" -> db.voucherDao().getById(c, entityId)
            "receipts" -> db.receiptDao().getById(c, entityId)
            "receipt_allocations" -> db.receiptAllocationDao().getById(c, entityId)
            "purchase_orders" -> db.purchaseOrderDao().getById(c, entityId)
            "purchase_order_items" -> db.purchaseOrderItemDao().getById(c, entityId)
            "purchase_order_receipts" -> db.purchaseOrderReceiptDao().getById(c, entityId)
            "purchase_order_receipt_items" -> db.purchaseOrderReceiptItemDao().getById(c, entityId)
            "stock_movements" -> db.stockMovementDao().getById(entityId)
            else -> null
        }
    }

    private fun localTable(table: String): String = when (table) {
        "user_profiles" -> "local_users"
        "invoice_items" -> "invoice_lines"
        "invoice_item_serial_numbers" -> "invoice_serials"
        else -> table
    }

    /** Company-scoped live-row snapshot (id -> createdAt) for absence-deletes. */
    override suspend fun localRows(table: String): Map<String, Long> {
        val c = linkCompanyId() ?: return emptyMap()
        val local = localTable(table)
        val column = if (table == "company_presets") "preset_key" else "id"
        val condition = when (table) {
            "companies" -> "id = '$c'"
            "company_presets" -> "company_id = '$c'"
            else -> "company_id = '$c' AND deleted_at IS NULL"
        }
        val cursor = db.openHelper.readableDatabase.query(
            "SELECT $column, created_at FROM $local WHERE $condition", arrayOf(),
        )
        return cursor.use { cur ->
            val idx = cur.getColumnIndexOrThrow(column)
            val createdIdx = cur.getColumnIndexOrThrow("created_at")
            buildMap { while (cur.moveToNext()) put(cur.getString(idx), cur.getLong(createdIdx)) }
        }
    }

    override suspend fun upsert(table: String, entity: Any) {
        when (entity) {
            is CompanyEntity -> db.companyDao().upsert(entity)
            is LocalUserEntity -> db.localUserDao().upsert(entity)
            is CategoryEntity -> db.categoryDao().upsert(entity)
            is CompanyPresetEntity -> db.companyPresetDao().upsert(entity)
            is CompanyCustomPresetEntity -> db.companyCustomPresetDao().upsert(entity)
            is PartyEntity -> db.partyDao().upsert(entity)
            is StockItemEntity -> db.stockItemDao().upsert(entity)
            is InvoiceEntity -> db.invoiceDao().upsert(entity)
            is InvoiceLineEntity -> db.invoiceLineDao().upsertAll(listOf(entity))
            is InvoiceSerialEntity -> db.invoiceSerialDao().upsertAll(listOf(entity))
            is VoucherEntity -> db.voucherDao().upsert(entity)
            is ReceiptEntity -> db.receiptDao().upsert(entity)
            is ReceiptAllocationEntity -> db.receiptAllocationDao().upsertAll(listOf(entity))
            is PurchaseOrderEntity -> db.purchaseOrderDao().upsert(entity)
            is PurchaseOrderItemEntity -> db.purchaseOrderItemDao().upsertAll(listOf(entity))
            is PurchaseOrderReceiptEntity -> db.purchaseOrderReceiptDao().upsert(entity)
            is PurchaseOrderReceiptItemEntity -> db.purchaseOrderReceiptItemDao().upsertAll(listOf(entity))
            is StockMovementEntity -> db.stockMovementDao().upsert(entity)
        }
    }

    override suspend fun allocatedReceipts(invoiceId: String): List<String> =
        db.receiptAllocationDao().listForInvoice(company(), invoiceId).map { it.receiptId }.distinct()

    override suspend fun delete(table: String, entityId: String) {
        val w = db.openHelper.writableDatabase
        if (table == "invoices") {
            // Children first (RESTRICT on allocations.invoice_id), then header.
            w.execSQL("DELETE FROM receipt_allocations WHERE invoice_id = ?", arrayOf(entityId))
            w.execSQL("DELETE FROM invoice_serials WHERE invoice_id = ?", arrayOf(entityId))
            w.execSQL("DELETE FROM invoice_lines WHERE invoice_id = ?", arrayOf(entityId))
        }
        if (table == "company_presets") {
            w.execSQL(
                "DELETE FROM company_presets WHERE company_id = ? AND preset_key = ?",
                arrayOf(company(), entityId),
            )
            return
        }
        w.execSQL("DELETE FROM " + localTable(table) + " WHERE id = ?", arrayOf(entityId))
    }

    override suspend fun localUserIdForCloud(cloudUserId: String): String? =
        db.localUserDao().findByCloudUserIdIncludingTombstoned(cloudUserId)?.id

    override suspend fun parentIdOf(table: String, entityId: String): String? {
        val column = SyncEntityMapping.keyForTable(table)?.localParentColumn ?: return null
        val c = linkCompanyId() ?: return null
        val local = localTable(table)
        val cursor = db.openHelper.readableDatabase.query(
            "SELECT $column FROM $local WHERE id = ? AND company_id = ?",
            arrayOf(entityId, c),
        )
        return cursor.use { if (it.moveToFirst()) it.getString(0) else null }
    }
}
