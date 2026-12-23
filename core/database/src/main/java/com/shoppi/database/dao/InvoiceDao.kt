package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.InvoiceEntity
import kotlinx.coroutines.flow.Flow

/**
 * Invoice persistence for the atomic save/delete transactions
 * (spec sections 9-11). Invoices hard-delete (spec Dv2), so reads
 * still filter deleted_at IS NULL per the sync-column convention
 * but rows are always written live. Balance and payment status are
 * derived in SQL from amount_paid_paise vs grand_total_paise, never
 * stored (spec Dv10).
 *
 * Aggregates landed here (Task 2 decision, so Task 5 does not
 * redefine them): [invoiceDebtPaise] is party-linked only, the
 * spec section 11 customer_ledger_summary predicate;
 * [spendPaise], [orderCount] and [listForCustomer] share the
 * spend/history predicate — party-linked invoices plus unlinked
 * invoices whose buyer_name_key matches the customer name_key
 * (buyer_name_key is writer-computed, ruling R2). Web spend
 * (mig 00056 customer_invoice_stats) groups purely by
 * lower(btrim(buyer_name)) regardless of party_id; the
 * predicate here is the deliberate spec section 11 form
 * (see PartyRepository / PartyInvoiceDebtTest).
 * [invoiceDebtPaise] additionally filters source = 'app'
 * (M13 deviation Dv14: tally dues are never receipt debt).
 */
@Dao
interface InvoiceDao {

    @Update
    suspend fun updateAll(rows: List<InvoiceEntity>)

    @Query("SELECT * FROM invoices WHERE company_id = :companyId AND id IN (:ids) AND deleted_at IS NULL")
    suspend fun getByIds(companyId: String, ids: List<String>): List<InvoiceEntity>

    // Walk only the occupied run, including across 999 -> 1000, in one statement.
    @Query("""
        WITH RECURSIVE candidates(n) AS (
            SELECT :first
            UNION ALL
            SELECT n + 1 FROM candidates WHERE EXISTS (
                SELECT 1 FROM invoices WHERE company_id = :companyId AND deleted_at IS NULL
                AND invoice_no = :stem || printf('%03d', n)
            )
        )
        SELECT MAX(n) FROM candidates
    """)
    suspend fun firstFreeSequence(companyId: String, stem: String, first: Int): Int

    @Insert
    suspend fun insert(invoice: InvoiceEntity)

    @Update
    suspend fun update(invoice: InvoiceEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(invoice: InvoiceEntity)

    /** M22 import guard/reconciliation: live invoice rows of one company. */
    @Query("SELECT COUNT(*) FROM invoices WHERE company_id = :companyId AND deleted_at IS NULL")
    suspend fun countLiveByCompany(companyId: String): Int

    /** M22 reconciliation: grand-total sum over ALL live invoices (app + tally). */
    @Query(
        "SELECT COALESCE(SUM(grand_total_paise), 0) FROM invoices " +
            "WHERE company_id = :companyId AND deleted_at IS NULL",
    )
    suspend fun grandTotalSumPaise(companyId: String): Long

    @Query(
        """
        SELECT * FROM invoices
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): InvoiceEntity?

    @Query(
        """
        SELECT * FROM invoices
        WHERE company_id = :companyId AND idempotency_key = :key AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun getByIdempotencyKey(companyId: String, key: String): InvoiceEntity?

    @Query(
        """
        SELECT EXISTS(
          SELECT 1 FROM invoices
          WHERE company_id = :companyId AND invoice_no = :no AND deleted_at IS NULL
        )
        """,
    )
    suspend fun existsByInvoiceNo(companyId: String, no: String): Boolean

    @Query("DELETE FROM invoices WHERE company_id = :companyId AND id = :id")
    suspend fun deleteById(companyId: String, id: String)

    /** Wave #5 voucher adoption: repoint the Daybook backlink to the adopted server voucher id. */
    @Query("UPDATE invoices SET voucher_id = :voucherId WHERE company_id = :companyId AND id = :id")
    suspend fun updateVoucherId(companyId: String, id: String, voucherId: String)

    /**
     * M15 Dv2 backfill source: live app invoices without a voucher
     * backlink, oldest first by (invoice_date, id). Imported tally rows
     * are excluded (`source = 'app'`, M13 Dv14) because Tally vouchers
     * arrive with the M26 import, not the local backfill.
     */
    @Query(
        """
        SELECT * FROM invoices
        WHERE voucher_id IS NULL AND source = 'app' AND deleted_at IS NULL
        ORDER BY invoice_date ASC, id ASC
        """,
    )
    suspend fun listMissingVoucher(): List<InvoiceEntity>

    @Query(
        """
        SELECT * FROM invoices
        WHERE company_id = :companyId AND deleted_at IS NULL
        ORDER BY invoice_date DESC, id DESC
        """,
    )
    suspend fun listForCompany(companyId: String): List<InvoiceEntity>

    /**
     * Shared spend/history predicate (party-linked OR unlinked
     * name-key match), newest invoice first. Backs Task 4
     * customerInvoices and the Task 5 spend/orders aggregates.
     */
    @Query(
        """
        SELECT * FROM invoices
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (party_id = :partyId OR (party_id IS NULL AND buyer_name_key = :nameKey))
        ORDER BY invoice_date DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun listForCustomer(
        companyId: String,
        partyId: String,
        nameKey: String,
        limit: Int = -1,
    ): List<InvoiceEntity>

    @Query(
        """
        SELECT COALESCE(SUM(grand_total_paise - amount_paid_paise), 0)
        FROM invoices
        WHERE company_id = :companyId AND party_id = :partyId AND source = 'app'
          AND grand_total_paise > amount_paid_paise AND deleted_at IS NULL
        """,
    )
    suspend fun invoiceDebtPaise(companyId: String, partyId: String): Long

    /**
     * Live app-source dues for one party in receipt allocation
     * order (spec sections 6.3 step 5 / Dv14): party-linked,
     * not deleted, grand total above amount paid, oldest first
     * by invoice_date, invoice_no, id. Tally invoices are
     * excluded: imported invoices are never receipt debt.
     */
    @Query(
        """
        SELECT * FROM invoices
        WHERE company_id = :companyId AND party_id = :partyId
          AND source = 'app' AND deleted_at IS NULL
          AND grand_total_paise > amount_paid_paise
        ORDER BY invoice_date ASC, invoice_no ASC, id ASC
        """,
    )
    suspend fun listDueForParty(companyId: String, partyId: String): List<InvoiceEntity>

    /**
     * Ledger history read (M14 spec Dv6/Dv7): party-linked live
     * invoices of ALL sources (imported tally rows are reference
     * display in history; counts/debt/statement stay source='app'
     * at the repository layer). Party-linked only — never the
     * buyer-name-key spend predicate — company-scoped, oldest
     * first by (invoice_date, invoice_no, id).
     */
    @Query(
        """
        SELECT * FROM invoices
        WHERE company_id = :companyId AND party_id = :partyId
          AND deleted_at IS NULL
        ORDER BY invoice_date ASC, invoice_no ASC, id ASC
        """,
    )
    suspend fun listForPartyHistory(companyId: String, partyId: String): List<InvoiceEntity>

    /**
     * Reactive form of [listDueForParty] (same predicate and
     * order) for ReceiptRepository.observeOutstandingForParty:
     * Room re-emits on every invoices change, so amount_paid
     * bumps from receipt create/reverse refresh live readers.
     */
    @Query(
        """
        SELECT * FROM invoices
        WHERE company_id = :companyId AND party_id = :partyId
          AND source = 'app' AND deleted_at IS NULL
          AND grand_total_paise > amount_paid_paise
        ORDER BY invoice_date ASC, invoice_no ASC, id ASC
        """,
    )
    fun observeDueForParty(companyId: String, partyId: String): Flow<List<InvoiceEntity>>

    @Query(
        """
        SELECT COALESCE(SUM(grand_total_paise), 0)
        FROM invoices
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (party_id = :partyId OR (party_id IS NULL AND buyer_name_key = :nameKey))
        """,
    )
    suspend fun spendPaise(companyId: String, partyId: String, nameKey: String): Long

    @Query(
        """
        SELECT COUNT(*)
        FROM invoices
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (party_id = :partyId OR (party_id IS NULL AND buyer_name_key = :nameKey))
        """,
    )
    suspend fun orderCount(companyId: String, partyId: String, nameKey: String): Int

    /**
     * List read (Task 4): company-scoped, invoice_date DESC /
     * id DESC (web useInvoices order), derived-status filter and
     * web search_text semantics (mig 00055: invoice_no,
     * buyer_name, buyer_contact, invoice_date, plus line
     * description/model_no/serial_no) as case-insensitive LIKE
     * ([pattern] is the caller-escaped %term% or null for no
     * filter; [status] is PAID/PARTIAL/UNPAID or null). Status is
     * derived in SQL from amount_paid vs grand total (Dv10).
     */
    @Query(LIST_SQL)
    suspend fun listForListQuery(
        companyId: String,
        pattern: String?,
        status: String?,
    ): List<InvoiceEntity>

    @Query("SELECT COUNT(*) " + LIST_FROM)
    suspend fun countForListQuery(companyId: String, pattern: String?, status: String?): Int

    @Query(LIST_SQL + " LIMIT :limit OFFSET :offset")
    suspend fun pageForListQuery(
        companyId: String, pattern: String?, status: String?, limit: Int, offset: Int,
    ): List<InvoiceEntity>

    companion object {
        const val LIST_FROM = """
        FROM invoices
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND (:status IS NULL OR :status = CASE
                WHEN amount_paid_paise >= grand_total_paise THEN 'PAID'
                WHEN amount_paid_paise > 0 THEN 'PARTIAL'
                ELSE 'UNPAID' END)
          AND (:pattern IS NULL
                OR lower(invoice_no) LIKE :pattern ESCAPE '\'
                OR lower(buyer_name) LIKE :pattern ESCAPE '\'
                OR lower(COALESCE(buyer_contact, '')) LIKE :pattern ESCAPE '\'
                OR lower(invoice_date) LIKE :pattern ESCAPE '\'
                OR EXISTS (
                  SELECT 1 FROM invoice_lines il
                  WHERE il.invoice_id = invoices.id
                    AND il.company_id = :companyId
                    AND il.deleted_at IS NULL
                    AND (lower(il.description) LIKE :pattern ESCAPE '\'
                         OR lower(COALESCE(il.model_no, '')) LIKE :pattern ESCAPE '\'
                         OR lower(il.serial_no) LIKE :pattern ESCAPE '\')))
        """
        const val LIST_SQL = "SELECT * " + LIST_FROM + " ORDER BY invoice_date DESC, id DESC"
    }

    /**
     * Global-search invoice read (M18 spec 5.9): invoice number OR
     * party name substring. The party name is the CURRENT party
     * row name via LEFT JOIN on party_id (same-company, live only),
     * falling back to the buyer_name snapshot for unlinked or
     * tombstoned-party invoices; the fallback is also what the
     * row displays. [pattern] is the caller-escaped lowercased
     * %term% under ESCAPE '\'. Newest invoice first, capped.
     */
    @Query(
        """
        SELECT i.id AS id, i.invoice_no AS invoiceNo,
               COALESCE(p.name, i.buyer_name) AS partyName
        FROM invoices i
        LEFT JOIN parties p ON p.id = i.party_id AND p.company_id = i.company_id
          AND p.deleted_at IS NULL
        WHERE i.company_id = :companyId AND i.deleted_at IS NULL
          AND (lower(i.invoice_no) LIKE :pattern ESCAPE '\'
            OR lower(COALESCE(p.name, i.buyer_name)) LIKE :pattern ESCAPE '\')
        ORDER BY i.invoice_date DESC, i.id DESC
        LIMIT :limit
        """,
    )
    suspend fun searchForGlobalSearch(
        companyId: String,
        pattern: String,
        limit: Int,
    ): List<InvoiceSearchRow>

    /**
     * Per-party ledger aggregates (M14 spec Dv3): party-linked live
     * app-source invoices grouped by party_id. salesCount and
     * salesTotalPaise share the source='app' restriction;
     * invoiceDebtPaise applies the [invoiceDebtPaise] predicate per
     * row (grand above paid) inside the sum. Unlinked invoices
     * (party_id IS NULL) are excluded by identity.
     */
    @Query(
        """
        SELECT party_id AS party_id, COUNT(*) AS sales_count,
          COALESCE(SUM(grand_total_paise), 0) AS sales_total_paise,
          COALESCE(SUM(CASE WHEN grand_total_paise > amount_paid_paise
                            THEN grand_total_paise - amount_paid_paise ELSE 0 END), 0) AS invoice_debt_paise
        FROM invoices
        WHERE company_id = :companyId AND party_id IS NOT NULL AND source = 'app'
          AND deleted_at IS NULL
        GROUP BY party_id
        """,
    )
    suspend fun ledgerAggByParty(companyId: String): List<LedgerInvoiceAgg>

    /** Reactive form of [ledgerAggByParty] (same predicate). */
    @Query(
        """
        SELECT party_id AS party_id, COUNT(*) AS sales_count,
          COALESCE(SUM(grand_total_paise), 0) AS sales_total_paise,
          COALESCE(SUM(CASE WHEN grand_total_paise > amount_paid_paise
                            THEN grand_total_paise - amount_paid_paise ELSE 0 END), 0) AS invoice_debt_paise
        FROM invoices
        WHERE company_id = :companyId AND party_id IS NOT NULL AND source = 'app'
          AND deleted_at IS NULL
        GROUP BY party_id
        """,
    )
    fun observeLedgerAggByParty(companyId: String): Flow<List<LedgerInvoiceAgg>>

    /**
     * Grouped form of [invoiceDebtPaise] for the customer directory
     * (Step 10): the SAME app-only due predicate per party (linked,
     * live, source = 'app', grand above paid). Focused rows only -
     * unlike [ledgerAggByParty] no all-invoices sales total is
     * summed, so a party whose fully-paid sales would overflow a
     * grand-total SUM cannot break the debt read. The join scopes
     * groups to live [partyType] parties of this company, so
     * supplier, tombstoned, other-company and dangling party ids
     * produce no group (the per-party oracle never computes them
     * for a customer list, and an unrelated group's SUM must not
     * overflow it either). Read-only: no token bump (mutators only).
     */
    @Query(
        """
        SELECT i.party_id AS party_id,
          COALESCE(SUM(i.grand_total_paise - i.amount_paid_paise), 0) AS invoice_debt_paise
        FROM invoices i
        JOIN parties p ON p.id = i.party_id
          AND p.company_id = :companyId AND p.party_type = :partyType
          AND p.deleted_at IS NULL
        WHERE i.company_id = :companyId AND i.party_id IS NOT NULL AND i.source = 'app'
          AND i.grand_total_paise > i.amount_paid_paise AND i.deleted_at IS NULL
        GROUP BY i.party_id
        """,
    )
    suspend fun invoiceDebtByParty(companyId: String, partyType: String): List<PartyInvoiceDebt>

    /**
     * Grouped form of [spendPaise] + [orderCount] for the customer
     * directory (Step 10): ONE statement grouped by party id over
     * a UNION ALL of the two oracle branches, so linked and
     * unlinked amounts are summed by SQLite per party - never by
     * adding two partial Kotlin Long sums, which would wrap
     * silently where the per-party SQLite SUM throws on overflow.
     * - Linked branch: party_id IS NOT NULL, joined to the live
     *   [partyType] party of this company (supplier / tombstoned /
     *   other-company / dangling links produce no group).
     * - Unlinked branch ONLY (party_id IS NULL): joined to live
     *   [partyType] parties of this company by the stored
     *   buyer_name_key = name_key equality (NULL keys never match;
     *   a name-key reused after tombstoning attaches to the new
     *   live holder, while invoices linked to the deleted id stay
     *   excluded because their party_id is not null).
     * All sources count (tally included); both sides are
     * company-scoped and live-only, exactly as the per-party
     * predicates. order_count is a per-party invoice count
     * (1 per invoice row, summed by the outer GROUP BY).
     * Read-only: no token bump (mutators only).
     */
    @Query(
        """
        SELECT party_id AS party_id,
          COALESCE(SUM(spend_paise), 0) AS spend_paise,
          COALESCE(SUM(order_count), 0) AS order_count
        FROM (
          SELECT i.party_id AS party_id, i.grand_total_paise AS spend_paise, 1 AS order_count
          FROM invoices i
          JOIN parties p ON p.id = i.party_id
            AND p.company_id = :companyId AND p.party_type = :partyType
            AND p.deleted_at IS NULL
          WHERE i.company_id = :companyId AND i.party_id IS NOT NULL
            AND i.deleted_at IS NULL
          UNION ALL
          SELECT p.id AS party_id, i.grand_total_paise AS spend_paise, 1 AS order_count
          FROM invoices i
          JOIN parties p ON p.company_id = i.company_id
            AND p.company_id = :companyId AND p.party_type = :partyType
            AND p.deleted_at IS NULL AND i.buyer_name_key = p.name_key
          WHERE i.company_id = :companyId AND i.party_id IS NULL
            AND i.deleted_at IS NULL
        )
        GROUP BY party_id
        """,
    )
    suspend fun customerSpendByParty(companyId: String, partyType: String): List<PartySpendAgg>
}

/** One [InvoiceDao.searchForGlobalSearch] projection row. */
data class InvoiceSearchRow(
    val id: String,
    val invoiceNo: String,
    val partyName: String,
)

/** One [InvoiceDao.ledgerAggByParty] projection row. */
data class LedgerInvoiceAgg(
    @ColumnInfo(name = "party_id") val partyId: String,
    @ColumnInfo(name = "sales_count") val salesCount: Long,
    @ColumnInfo(name = "sales_total_paise") val salesTotalPaise: Long,
    @ColumnInfo(name = "invoice_debt_paise") val invoiceDebtPaise: Long,
)

/** One [InvoiceDao.invoiceDebtByParty] projection row (party_id is never null: the query filters it). */
data class PartyInvoiceDebt(
    @ColumnInfo(name = "party_id") val partyId: String,
    @ColumnInfo(name = "invoice_debt_paise") val invoiceDebtPaise: Long,
)

/** One [InvoiceDao.customerSpendByParty] projection row. */
data class PartySpendAgg(
    @ColumnInfo(name = "party_id") val partyId: String,
    @ColumnInfo(name = "spend_paise") val spendPaise: Long,
    @ColumnInfo(name = "order_count") val orderCount: Long,
)
