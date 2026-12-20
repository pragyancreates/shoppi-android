package com.shoppi.database.dao

import androidx.room.Dao
import androidx.room.Query

/**
 * M22 Task 5 fix round 1 — physical cleanup of a company being replaced (or of
 * a tombstoned company left from a past life) before its `companies` row is
 * deleted. These DELETEs ignore `deleted_at`, so tombstoned rows are removed too.
 *
 * Call order is load-bearing: children before parents. It makes deletion
 * deterministic even where cross-FKs are `NO_ACTION` (`stock_items.category_id`,
 * `company_custom_presets.category_id`) or `RESTRICT` (`invoices.party_id`,
 * `receipts.party_id`, `receipt_allocations.invoice_id`) — relying on company
 * CASCADE alone is trigger-order-dependent once tombstoned rows exist.
 */
@Dao
interface ImportPurgeDao {

    @Query("DELETE FROM receipt_allocations WHERE company_id = :companyId")
    suspend fun deleteAllocations(companyId: String)

    @Query("DELETE FROM receipts WHERE company_id = :companyId")
    suspend fun deleteReceipts(companyId: String)

    @Query("DELETE FROM invoice_serials WHERE company_id = :companyId")
    suspend fun deleteInvoiceSerials(companyId: String)

    @Query("DELETE FROM invoice_lines WHERE company_id = :companyId")
    suspend fun deleteInvoiceLines(companyId: String)

    @Query("DELETE FROM invoices WHERE company_id = :companyId")
    suspend fun deleteInvoices(companyId: String)

    @Query("DELETE FROM stock_movements WHERE company_id = :companyId")
    suspend fun deleteMovements(companyId: String)

    @Query("DELETE FROM stock_items WHERE company_id = :companyId")
    suspend fun deleteItems(companyId: String)

    @Query("DELETE FROM company_custom_presets WHERE company_id = :companyId")
    suspend fun deleteCustomPresets(companyId: String)

    @Query("DELETE FROM purchase_order_receipt_items WHERE company_id = :companyId")
    suspend fun deletePoReceiptItems(companyId: String)

    @Query("DELETE FROM purchase_order_receipts WHERE company_id = :companyId")
    suspend fun deletePoReceipts(companyId: String)

    @Query("DELETE FROM purchase_order_items WHERE company_id = :companyId")
    suspend fun deletePoItems(companyId: String)

    @Query("DELETE FROM purchase_orders WHERE company_id = :companyId")
    suspend fun deletePos(companyId: String)

    @Query("DELETE FROM vouchers WHERE company_id = :companyId")
    suspend fun deleteVouchers(companyId: String)

    @Query("DELETE FROM invoice_drafts WHERE company_id = :companyId")
    suspend fun deleteInvoiceDrafts(companyId: String)

    @Query("DELETE FROM number_sequences WHERE company_id = :companyId")
    suspend fun deleteSequences(companyId: String)

    @Query("DELETE FROM notifications WHERE company_id = :companyId")
    suspend fun deleteNotifications(companyId: String)

    @Query("DELETE FROM categories WHERE company_id = :companyId")
    suspend fun deleteCategories(companyId: String)

    @Query("DELETE FROM parties WHERE company_id = :companyId")
    suspend fun deleteParties(companyId: String)

    @Query("DELETE FROM local_users WHERE company_id = :companyId")
    suspend fun deleteUsers(companyId: String)

    /**
     * Imported state is server-true at cutover (Dv8); the outbox must start
     * empty. `sync_outbox` has no company_id, so CASCADE cannot clear prior-life
     * rows — the single-company device store clears all of them in-tx.
     */
    @Query("DELETE FROM sync_outbox")
    suspend fun deleteAllOutbox()
}
