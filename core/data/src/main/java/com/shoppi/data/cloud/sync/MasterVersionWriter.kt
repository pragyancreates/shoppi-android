package com.shoppi.data.cloud.sync

import androidx.room.withTransaction
import com.shoppi.database.ShoppiDatabase

/**
 * Gate fix (SECONDARY): narrow local row_version writes after a successful
 * master upsert, plus the transaction that pairs them with the outbox ack.
 * Only master entities that carry row_version are writable; company_presets
 * deliberately has no such column. One writer per push pass, shared by
 * MasterPush and FinancialPush (covered stock_item upserts).
 */
interface MasterVersionWriter {
    /** No-op for absent/unknown entities; never guesses a version. */
    suspend fun updateRowVersion(entityType: String, entityId: String, version: Long)
    suspend fun <T> inTransaction(block: suspend () -> T): T
}

/** Test/default seam: preserves pre-gate behaviour where no writer is wired. */
object NoOpMasterVersionWriter : MasterVersionWriter {
    override suspend fun updateRowVersion(entityType: String, entityId: String, version: Long) = Unit
    override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
}

/** Production implementation: one narrow UPDATE per whitelisted master table. */
class ProductionMasterVersionWriter(private val db: ShoppiDatabase) : MasterVersionWriter {
    override suspend fun <T> inTransaction(block: suspend () -> T): T = db.withTransaction { block() }

    override suspend fun updateRowVersion(entityType: String, entityId: String, version: Long) {
        val table = TABLE[entityType] ?: return
        db.openHelper.writableDatabase.execSQL(
            "UPDATE $table SET row_version = ? WHERE id = ?",
            arrayOf<Any>(version, entityId),
        )
    }

    companion object {
        private val TABLE = mapOf(
            "company" to "companies",
            "category" to "categories",
            "party" to "parties",
            "stock_item" to "stock_items",
            "company_custom_preset" to "company_custom_presets",
            "user" to "local_users",
        )
    }
}
