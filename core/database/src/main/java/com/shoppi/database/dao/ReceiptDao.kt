package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.ReceiptEntity
import kotlinx.coroutines.flow.Flow

/**
 * Receipt persistence for the atomic create/reverse transactions
 * (spec sections 6.3-6.4). Receipts hard-delete on reverse
 * (spec Dv2), so reads still filter deleted_at IS NULL per the
 * sync-column convention but rows are always written live.
 */
@Dao
interface ReceiptDao {

    // Walk only the occupied run, including across 999 -> 1000, in one statement.
    @Query("""
        WITH RECURSIVE candidates(n) AS (
            SELECT :first
            UNION ALL
            SELECT n + 1 FROM candidates WHERE EXISTS (
                SELECT 1 FROM receipts WHERE company_id = :companyId AND deleted_at IS NULL
                AND receipt_no = :stem || printf('%03d', n)
            )
        )
        SELECT MAX(n) FROM candidates
    """)
    suspend fun firstFreeSequence(companyId: String, stem: String, first: Int): Int

    @Insert
    suspend fun insert(receipt: ReceiptEntity)

    /**
     * Sole update path: the M15 voucher backlink write (spec Dv2/Dv3),
     * used at create time inside the save transaction and by the
     * startup backfill. Money/user-owned columns are never edited.
     */
    @Update
    suspend fun update(receipt: ReceiptEntity)

    /** M23 T8: production pull merge uses real upsert (app receipts derive from vouchers). */
    @Upsert
    suspend fun upsert(receipt: ReceiptEntity)

    /**
     * M15 Dv2 backfill source: live receipts without a voucher
     * backlink, oldest first by (receipt_date, id). Receipts carry no
     * source column (M13 spec Dv7), so every live receipt is returned.
     */
    @Query(
        """
        SELECT * FROM receipts
        WHERE voucher_id IS NULL AND deleted_at IS NULL
        ORDER BY receipt_date ASC, id ASC
        """,
    )
    suspend fun listMissingVoucher(): List<ReceiptEntity>

    @Query(
        """
        SELECT * FROM receipts
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): ReceiptEntity?

    @Query(
        """
        SELECT * FROM receipts
        WHERE company_id = :companyId AND idempotency_key = :key AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun getByIdempotencyKey(companyId: String, key: String): ReceiptEntity?

    @Query(
        """
        SELECT EXISTS(
          SELECT 1 FROM receipts
          WHERE company_id = :companyId AND receipt_no = :no AND deleted_at IS NULL
        )
        """,
    )
    suspend fun existsByReceiptNo(companyId: String, no: String): Boolean

    /**
     * Page read: receipt_date DESC / receipt_no DESC (per-date
     * sequence gives creation order within a day; id is a random
     * UUID, spec section 6.6) with web search semantics as
     * case-insensitive LIKE ([pattern] is the caller-escaped
     * %term% or null for no filter), mirroring
     * InvoiceDao.listForListQuery over the receipt_no and
     * party_name snapshot columns.
     */
    @Query(
        """
        SELECT * FROM receipts
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (:pattern IS NULL
                OR lower(receipt_no) LIKE :pattern ESCAPE '\'
                OR lower(party_name) LIKE :pattern ESCAPE '\')
        ORDER BY receipt_date DESC, receipt_no DESC
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun listForPage(
        companyId: String,
        pattern: String?,
        limit: Int,
        offset: Int,
    ): List<ReceiptEntity>

    @Query(
        """
        SELECT COUNT(*) FROM receipts
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (:pattern IS NULL
                OR lower(receipt_no) LIKE :pattern ESCAPE '\'
                OR lower(party_name) LIKE :pattern ESCAPE '\')
        """,
    )
    suspend fun countForQuery(companyId: String, pattern: String?): Int

    /**
     * Ledger reads for one party (M14 spec Dv6): live receipts of
     * the party oldest first (receipt_date ASC, id ASC) — the
     * statement source order (the builder re-sorts anyway).
     * Receipts carry no source column (spec Dv7), so every live
     * receipt is returned.
     */
    @Query(
        """
        SELECT * FROM receipts
        WHERE company_id = :companyId AND party_id = :partyId AND deleted_at IS NULL
        ORDER BY receipt_date ASC, id ASC
        """,
    )
    suspend fun listForParty(companyId: String, partyId: String): List<ReceiptEntity>

    @Query("UPDATE receipts SET receipt_no = :number WHERE company_id = :companyId AND id = :id")
    suspend fun updateReceiptNumber(companyId: String, id: String, number: String)

    /** Wave #5 voucher adoption: repoint the Daybook backlink to the adopted server voucher id. */
    @Query("UPDATE receipts SET voucher_id = :voucherId WHERE company_id = :companyId AND id = :id")
    suspend fun updateVoucherId(companyId: String, id: String, voucherId: String)

    @Query("DELETE FROM receipts WHERE company_id = :companyId AND id = :id")
    suspend fun deleteById(companyId: String, id: String)

    /**
     * Per-party ledger aggregates (M14 spec Dv3): live receipts
     * grouped by party_id. Receipts carry no source column, so
     * every live receipt counts (spec Dv7 until M26).
     */
    @Query(
        """
        SELECT party_id AS party_id, COUNT(*) AS receipt_count,
          COALESCE(SUM(amount_paise), 0) AS receipt_total_paise
        FROM receipts
        WHERE company_id = :companyId AND deleted_at IS NULL
        GROUP BY party_id
        """,
    )
    suspend fun ledgerAggByParty(companyId: String): List<LedgerReceiptAgg>

    /** Reactive form of [ledgerAggByParty] (same predicate). */
    @Query(
        """
        SELECT party_id AS party_id, COUNT(*) AS receipt_count,
          COALESCE(SUM(amount_paise), 0) AS receipt_total_paise
        FROM receipts
        WHERE company_id = :companyId AND deleted_at IS NULL
        GROUP BY party_id
        """,
    )
    fun observeLedgerAggByParty(companyId: String): Flow<List<LedgerReceiptAgg>>
}

/** One [ReceiptDao.ledgerAggByParty] projection row. */
data class LedgerReceiptAgg(
    @ColumnInfo(name = "party_id") val partyId: String,
    @ColumnInfo(name = "receipt_count") val receiptCount: Long,
    @ColumnInfo(name = "receipt_total_paise") val receiptTotalPaise: Long,
)
