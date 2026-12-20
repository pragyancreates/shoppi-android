package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.VoucherEntity
import kotlinx.coroutines.flow.Flow

/**
 * Daybook voucher persistence (spec Dv1/Dv3, schema v7). Writes are
 * transaction-bound to the invoice/receipt flows; reads serve the
 * Daybook register (web `src/hooks/queries/useDaybook.ts`): date-bounded,
 * type-filtered, search-filtered, newest first (`voucher_date DESC,
 * id DESC`). Vouchers hard-delete with their creators, so reads still
 * filter `deleted_at IS NULL` per the sync-column convention even
 * though rows are always written live.
 *
 * Search semantics mirror `InvoiceDao.listForListQuery`: [pattern] is
 * the caller-escaped lowercased `%term%` (or null for no filter) and
 * LIKE treats `%`/`_` literally under `ESCAPE '\'`. The type filter is
 * case-insensitive because web tabs match case-insensitively
 * (`app.daybook.tsx`).
 *
 * The supplier-guard queries reproduce web
 * `src/lib/supplier-references.ts:74-85`: purchase-side types only,
 * party-id count first (an id match is authoritative), name scan with
 * **no party_id predicate** as the imported-row fallback (Dv4).
 */
@Dao
interface VoucherDao {

    @Insert
    suspend fun insert(voucher: VoucherEntity)

    /** M22 import guard/reconciliation: live voucher rows of one company. */
    @Query("SELECT COUNT(*) FROM vouchers WHERE company_id = :companyId AND deleted_at IS NULL")
    suspend fun countLiveByCompany(companyId: String): Int

    @Query(
        """
        SELECT * FROM vouchers
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): VoucherEntity?

    @Query(
        """
        SELECT * FROM vouchers
        WHERE company_id = :companyId AND voucher_type = :type AND voucher_number = :number
          AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun findByNumberAndType(companyId: String, type: String, number: String): VoucherEntity?

    @Query("DELETE FROM vouchers WHERE company_id = :companyId AND id = :id")
    suspend fun deleteById(companyId: String, id: String)

    /** M23 T8: production merge uses real upsert for pulled vouchers. */
    @Upsert
    suspend fun upsert(voucher: VoucherEntity)

    /**
     * Purchase-side reference count for the supplier-delete guard (Dv4):
     * types Purchase/Payment/Debit Note, live rows, party-linked only.
     */
    @Query(
        """
        SELECT COUNT(*) FROM vouchers
        WHERE company_id = :companyId AND party_id = :partyId AND deleted_at IS NULL
          AND voucher_type IN ('Purchase', 'Payment', 'Debit Note')
        """,
    )
    suspend fun countSupplierPurchaseByPartyId(companyId: String, partyId: String): Int

    /**
     * Names of every purchase-side voucher of the company, linked or
     * not (no party_id predicate). The repository normalizes and
     * compares these against the supplier name, mirroring web
     * `countVouchersByPartyName` (ordered by unique id for stable
     * iteration, as web pages by id).
     */
    @Query(
        """
        SELECT party_name FROM vouchers
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND voucher_type IN ('Purchase', 'Payment', 'Debit Note')
        ORDER BY id ASC
        """,
    )
    suspend fun listSupplierPurchasePartyNames(companyId: String): List<String?>

    /**
     * Paged Daybook read: same predicates as [listAllFiltered], newest
     * first, SQL `LIMIT/OFFSET` paging (web range paging order). The
     * invoice/receipt backlinks are live and company-matched for
     * row-tap navigation; unlinked/imported rows carry nulls.
     */
    @Query(
        """
        SELECT v.id AS id, v.company_id AS company_id,
               v.voucher_number AS voucher_number, v.voucher_type AS voucher_type,
               v.voucher_date AS voucher_date, v.party_id AS party_id,
               v.party_name AS party_name, v.total_amount_paise AS total_amount_paise,
               v.narration AS narration, v.state_name AS state_name,
               v.payment_mode AS payment_mode, v.source AS source,
               v.tally_guid AS tally_guid,
               i.id AS invoice_id, r.id AS receipt_id
        FROM vouchers v
        LEFT JOIN invoices i
          ON i.voucher_id = v.id AND i.company_id = v.company_id AND i.deleted_at IS NULL
        LEFT JOIN receipts r
          ON r.voucher_id = v.id AND r.company_id = v.company_id AND r.deleted_at IS NULL
        WHERE v.company_id = :companyId AND v.deleted_at IS NULL
          AND (:fromDate IS NULL OR v.voucher_date >= :fromDate)
          AND (:toDate IS NULL OR v.voucher_date <= :toDate)
          AND (:voucherType IS NULL OR lower(v.voucher_type) = lower(:voucherType))
          AND (:pattern IS NULL
                OR lower(v.party_name) LIKE :pattern ESCAPE '\'
                OR lower(v.voucher_number) LIKE :pattern ESCAPE '\'
                OR lower(v.narration) LIKE :pattern ESCAPE '\')
        ORDER BY v.voucher_date DESC, v.id DESC
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun listPage(
        companyId: String,
        fromDate: String?,
        toDate: String?,
        voucherType: String?,
        pattern: String?,
        limit: Int,
        offset: Int,
    ): List<VoucherListRow>

    /** Every filtered Daybook row (CSV/PDF export), same order, unpaged. */
    @Query(
        """
        SELECT v.id AS id, v.company_id AS company_id,
               v.voucher_number AS voucher_number, v.voucher_type AS voucher_type,
               v.voucher_date AS voucher_date, v.party_id AS party_id,
               v.party_name AS party_name, v.total_amount_paise AS total_amount_paise,
               v.narration AS narration, v.state_name AS state_name,
               v.payment_mode AS payment_mode, v.source AS source,
               v.tally_guid AS tally_guid,
               i.id AS invoice_id, r.id AS receipt_id
        FROM vouchers v
        LEFT JOIN invoices i
          ON i.voucher_id = v.id AND i.company_id = v.company_id AND i.deleted_at IS NULL
        LEFT JOIN receipts r
          ON r.voucher_id = v.id AND r.company_id = v.company_id AND r.deleted_at IS NULL
        WHERE v.company_id = :companyId AND v.deleted_at IS NULL
          AND (:fromDate IS NULL OR v.voucher_date >= :fromDate)
          AND (:toDate IS NULL OR v.voucher_date <= :toDate)
          AND (:voucherType IS NULL OR lower(v.voucher_type) = lower(:voucherType))
          AND (:pattern IS NULL
                OR lower(v.party_name) LIKE :pattern ESCAPE '\'
                OR lower(v.voucher_number) LIKE :pattern ESCAPE '\'
                OR lower(v.narration) LIKE :pattern ESCAPE '\')
        ORDER BY v.voucher_date DESC, v.id DESC
        """,
    )
    suspend fun listAllFiltered(
        companyId: String,
        fromDate: String?,
        toDate: String?,
        voucherType: String?,
        pattern: String?,
    ): List<VoucherListRow>

    /**
     * Records-in-range header count: date bounds only. Type chips and
     * search are deliberately ignored so the header stays pre-filter
     * (web summary count).
     */
    @Query(
        """
        SELECT COUNT(*) FROM vouchers
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (:fromDate IS NULL OR voucher_date >= :fromDate)
          AND (:toDate IS NULL OR voucher_date <= :toDate)
        """,
    )
    suspend fun countInRange(companyId: String, fromDate: String?, toDate: String?): Int

    /**
     * Filtered Dr/Cr totals: Dr is Sales/Payment, Cr is everything else
     * (`app.daybook.tsx:96-116` via `daybookTotals`). Non-positive
     * amounts contribute 0 to both sides but still count.
     */
    @Query(
        """
        SELECT
          COALESCE(SUM(CASE WHEN total_amount_paise > 0
                             AND lower(voucher_type) IN ('sales', 'payment')
                            THEN total_amount_paise ELSE 0 END), 0) AS debit_paise,
          COALESCE(SUM(CASE WHEN total_amount_paise > 0
                             AND lower(voucher_type) NOT IN ('sales', 'payment')
                            THEN total_amount_paise ELSE 0 END), 0) AS credit_paise,
          COUNT(*) AS voucher_count
        FROM vouchers
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (:fromDate IS NULL OR voucher_date >= :fromDate)
          AND (:toDate IS NULL OR voucher_date <= :toDate)
          AND (:voucherType IS NULL OR lower(voucher_type) = lower(:voucherType))
          AND (:pattern IS NULL
                OR lower(party_name) LIKE :pattern ESCAPE '\'
                OR lower(voucher_number) LIKE :pattern ESCAPE '\'
                OR lower(narration) LIKE :pattern ESCAPE '\')
        """,
    )
    suspend fun totals(
        companyId: String,
        fromDate: String?,
        toDate: String?,
        voucherType: String?,
        pattern: String?,
    ): VoucherAgg

    /** Reactive form of [totals] (same predicate). */
    @Query(
        """
        SELECT
          COALESCE(SUM(CASE WHEN total_amount_paise > 0
                             AND lower(voucher_type) IN ('sales', 'payment')
                            THEN total_amount_paise ELSE 0 END), 0) AS debit_paise,
          COALESCE(SUM(CASE WHEN total_amount_paise > 0
                             AND lower(voucher_type) NOT IN ('sales', 'payment')
                            THEN total_amount_paise ELSE 0 END), 0) AS credit_paise,
          COUNT(*) AS voucher_count
        FROM vouchers
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (:fromDate IS NULL OR voucher_date >= :fromDate)
          AND (:toDate IS NULL OR voucher_date <= :toDate)
          AND (:voucherType IS NULL OR lower(voucher_type) = lower(:voucherType))
          AND (:pattern IS NULL
                OR lower(party_name) LIKE :pattern ESCAPE '\'
                OR lower(voucher_number) LIKE :pattern ESCAPE '\'
                OR lower(narration) LIKE :pattern ESCAPE '\')
        """,
    )
    fun observeTotals(
        companyId: String,
        fromDate: String?,
        toDate: String?,
        voucherType: String?,
        pattern: String?,
    ): Flow<VoucherAgg>

    /** Reactive form of [countInRange] (range-only, pre-filter). */
    @Query(
        """
        SELECT COUNT(*) FROM vouchers
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (:fromDate IS NULL OR voucher_date >= :fromDate)
          AND (:toDate IS NULL OR voucher_date <= :toDate)
        """,
    )
    fun observeCountInRange(companyId: String, fromDate: String?, toDate: String?): Flow<Int>
}

/** One Daybook list/export projection row, with its live backlinks. */
data class VoucherListRow(
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "company_id") val companyId: String,
    @ColumnInfo(name = "voucher_number") val voucherNumber: String,
    @ColumnInfo(name = "voucher_type") val voucherType: String,
    @ColumnInfo(name = "voucher_date") val voucherDate: String,
    @ColumnInfo(name = "party_id") val partyId: String?,
    @ColumnInfo(name = "party_name") val partyName: String,
    @ColumnInfo(name = "total_amount_paise") val totalAmountPaise: Long,
    @ColumnInfo(name = "narration") val narration: String,
    @ColumnInfo(name = "state_name") val stateName: String?,
    @ColumnInfo(name = "payment_mode") val paymentMode: String?,
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "tally_guid") val tallyGuid: String?,
    @ColumnInfo(name = "invoice_id") val invoiceId: String?,
    @ColumnInfo(name = "receipt_id") val receiptId: String?,
)

/** One [VoucherDao.totals] projection row. */
data class VoucherAgg(
    @ColumnInfo(name = "debit_paise") val debitPaise: Long,
    @ColumnInfo(name = "credit_paise") val creditPaise: Long,
    @ColumnInfo(name = "voucher_count") val voucherCount: Int,
)
