package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.InvoiceLineEntity

/**
 * Invoice lines are written by the save transaction in position
 * order and removed by FK cascade when their invoice hard-deletes;
 * [deleteForInvoice] is kept as an explicit safety net. Spend and
 * debt aggregates live on InvoiceDao over invoices.grand_total
 * (spec section 11), so no per-party line sums are needed here.
 */
@Dao
interface InvoiceLineDao {

    @Query("SELECT * FROM invoice_lines WHERE company_id = :companyId AND invoice_id IN (:ids) AND deleted_at IS NULL ORDER BY position")
    suspend fun listForInvoices(companyId: String, ids: List<String>): List<InvoiceLineEntity>

    @Insert
    suspend fun insertAll(lines: List<InvoiceLineEntity>)

    @Query(
        """
        SELECT * FROM invoice_lines
        WHERE company_id = :companyId AND invoice_id = :invoiceId AND deleted_at IS NULL
        ORDER BY position ASC
        """,
    )
    suspend fun listForInvoice(companyId: String, invoiceId: String): List<InvoiceLineEntity>

    @Query(
        """
        SELECT * FROM invoice_lines
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): InvoiceLineEntity?

    @Query("SELECT * FROM invoice_lines WHERE company_id = :companyId AND id IN (:ids) AND deleted_at IS NULL")
    suspend fun getByIds(companyId: String, ids: List<String>): List<InvoiceLineEntity>

    @Query(
        """
        DELETE FROM invoice_lines
        WHERE company_id = :companyId AND invoice_id = :invoiceId
        """,
    )
    suspend fun deleteForInvoice(companyId: String, invoiceId: String)

    /** M23 T8: production merge uses real upsert for pulled lines (not insert-only). */
    @Upsert
    suspend fun upsertAll(lines: List<InvoiceLineEntity>)
}
