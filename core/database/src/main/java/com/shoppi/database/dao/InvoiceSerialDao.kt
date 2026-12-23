package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.InvoiceSerialEntity

/**
 * Serial rows are the source of truth for captured serials (spec
 * Dv9); the joined serial_no string on the line is a compatibility
 * copy. Rows come back ordered by line position then capture order
 * (insertion rowid), so grouped serials read in editor order.
 * Company-wide duplicate detection is warning-only (web
 * parity): [existsNormalizedInCompany] reports a normalized match
 * on any other line in the company, optionally excluding lines
 * already written by the current save.
 */
@Dao
interface InvoiceSerialDao {

    @Query("SELECT * FROM invoice_serials WHERE company_id = :companyId AND invoice_id IN (:ids) AND deleted_at IS NULL ORDER BY rowid")
    suspend fun listForInvoices(companyId: String, ids: List<String>): List<InvoiceSerialEntity>

    @Query("""
        SELECT DISTINCT serial_normalized FROM invoice_serials
        WHERE company_id = :companyId AND serial_normalized IN (:valuesToCheck) AND deleted_at IS NULL
    """)
    suspend fun existingSerials(companyId: String, valuesToCheck: List<String>): List<String>

    @Insert
    suspend fun insertAll(serials: List<InvoiceSerialEntity>)

    @Query(
        """
        SELECT s.* FROM invoice_serials s
        JOIN invoice_lines il ON il.id = s.invoice_line_id
        WHERE s.company_id = :companyId AND s.invoice_id = :invoiceId AND s.deleted_at IS NULL
        ORDER BY il.position ASC, s.rowid ASC
        """,
    )
    suspend fun listForInvoice(companyId: String, invoiceId: String): List<InvoiceSerialEntity>

    @Query(
        """
        SELECT * FROM invoice_serials
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): InvoiceSerialEntity?

    @Query(
        """
        SELECT EXISTS(
          SELECT 1 FROM invoice_serials
          WHERE company_id = :companyId AND serial_normalized = :normalized
            AND deleted_at IS NULL
        )
        """,
    )
    suspend fun existsNormalizedInCompany(companyId: String, normalized: String): Boolean

    @Query(
        """
        SELECT invoice_line_id FROM invoice_serials
        WHERE company_id = :companyId AND serial_normalized = :normalized
          AND deleted_at IS NULL
        """,
    )
    suspend fun lineIdsWithNormalized(companyId: String, normalized: String): List<String>

    /** M23 T8: production merge uses real upsert for pulled serials. */
    @Upsert
    suspend fun upsertAll(serials: List<InvoiceSerialEntity>)

    suspend fun existsNormalizedInCompany(
        companyId: String,
        normalized: String,
        excludeLineIds: List<String>,
    ): Boolean =
        lineIdsWithNormalized(companyId, normalized).any { it !in excludeLineIds }
}
