package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.ReceiptAllocationEntity
import kotlinx.coroutines.flow.Flow

// Keep the stored allocation snapshot. A pull may omit its label entirely;
// only the linked invoice can supply the current number.
private const val DISPLAY_ALLOCATIONS = """
    SELECT ra.id, ra.company_id, ra.receipt_id, ra.invoice_id, ra.allocation_type,
           COALESCE(i.invoice_no, ra.invoice_no) AS invoice_no, ra.amount_paise,
           ra.created_at, ra.updated_at, ra.row_version, ra.deleted_at
    FROM receipt_allocations ra
    LEFT JOIN invoices i ON i.id = ra.invoice_id AND i.company_id = ra.company_id
        AND i.deleted_at IS NULL
"""

/**
 * Receipt allocation persistence (spec section 6.1). Rows are
 * written and hard-deleted with their receipt inside the create /
 * reverse transactions (spec Dv2); reads still filter
 * deleted_at IS NULL per the sync-column convention.
 */
@Dao
interface ReceiptAllocationDao {

    @Insert
    suspend fun insertAll(allocations: List<ReceiptAllocationEntity>)

    /**
     * Allocations of one receipt in insertion order (rowid):
     * callers display them as stored.
     */
    @Query(
        """
        SELECT * FROM receipt_allocations
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): ReceiptAllocationEntity?

    @Query(
        DISPLAY_ALLOCATIONS + """
        WHERE ra.company_id = :companyId AND ra.receipt_id = :receiptId AND ra.deleted_at IS NULL
        ORDER BY ra.rowid
        """,
    )
    suspend fun listForReceipt(companyId: String, receiptId: String): List<ReceiptAllocationEntity>

    @Query(
        """
        SELECT * FROM receipt_allocations
        WHERE company_id = :companyId AND invoice_id = :invoiceId AND deleted_at IS NULL
        ORDER BY rowid
        """,
    )
    suspend fun listForInvoice(companyId: String, invoiceId: String): List<ReceiptAllocationEntity>

    /**
     * Opening debt already paid for a party (spec section 6.5):
     * opening allocations join through their receipt, whose
     * party_id keys the sum; live rows only, both sides.
     */
    @Query(
        """
        SELECT COALESCE(SUM(ra.amount_paise), 0)
        FROM receipt_allocations ra
        JOIN receipts r ON r.id = ra.receipt_id
        WHERE ra.company_id = :companyId AND ra.allocation_type = 'opening'
          AND r.company_id = :companyId AND r.party_id = :partyId
          AND r.deleted_at IS NULL AND ra.deleted_at IS NULL
        """,
    )
    suspend fun openingPaidPaise(companyId: String, partyId: String): Long

    /**
     * Ledger reads for one party (M14 spec Dv6): allocations joined
     * through their receipts by party (live rows on both sides,
     * company-scoped on both sides), in storage insertion order
     * (rowid) so per-receipt groups preserve allocation order.
     * Entities carry receiptId, so callers group by it directly.
     */
    @Query(
        DISPLAY_ALLOCATIONS + """
        JOIN receipts r ON r.id = ra.receipt_id
        WHERE ra.company_id = :companyId AND r.company_id = :companyId
          AND r.party_id = :partyId
          AND r.deleted_at IS NULL AND ra.deleted_at IS NULL
        ORDER BY ra.rowid ASC
        """,
    )
    suspend fun listForParty(companyId: String, partyId: String): List<ReceiptAllocationEntity>

    /**
     * Reactive form of [openingPaidPaise] for
     * ReceiptRepository.observeOutstandingForParty: Room re-emits
     * on every receipts/receipt_allocations change, so a receipt
     * create or reverse refreshes the form without any party-row
     * write.
     */
    @Query(
        """
        SELECT COALESCE(SUM(ra.amount_paise), 0)
        FROM receipt_allocations ra
        JOIN receipts r ON r.id = ra.receipt_id
        WHERE ra.company_id = :companyId AND ra.allocation_type = 'opening'
          AND r.company_id = :companyId AND r.party_id = :partyId
          AND r.deleted_at IS NULL AND ra.deleted_at IS NULL
        """,
    )
    fun observeOpeningPaidPaise(companyId: String, partyId: String): Flow<Long>

    @Query(
        """
        SELECT COUNT(*)
        FROM receipt_allocations
        WHERE company_id = :companyId AND invoice_id = :invoiceId AND deleted_at IS NULL
        """,
    )
    suspend fun countForInvoice(companyId: String, invoiceId: String): Int

    @Query("DELETE FROM receipt_allocations WHERE company_id = :companyId AND receipt_id = :receiptId")
    suspend fun deleteForReceipt(companyId: String, receiptId: String)

    /** M23 T8: production merge uses real upsert for pulled allocations. */
    @Upsert
    suspend fun upsertAll(allocations: List<ReceiptAllocationEntity>)

    /**
     * Grouped form of [openingPaidPaise] (M14 spec Dv2): opening
     * allocations summed per receipt party, join through receipts,
     * live rows only on both sides, company-scoped.
     */
    @Query(
        """
        SELECT r.party_id AS party_id, COALESCE(SUM(ra.amount_paise), 0) AS opening_paid_paise
        FROM receipt_allocations ra
        JOIN receipts r ON r.id = ra.receipt_id
        WHERE ra.company_id = :companyId AND ra.allocation_type = 'opening'
          AND r.company_id = :companyId
          AND r.deleted_at IS NULL AND ra.deleted_at IS NULL
        GROUP BY r.party_id
        """,
    )
    suspend fun openingPaidByParty(companyId: String): List<PartyAmount>

    /** Reactive form of [openingPaidByParty] (same predicate). */
    @Query(
        """
        SELECT r.party_id AS party_id, COALESCE(SUM(ra.amount_paise), 0) AS opening_paid_paise
        FROM receipt_allocations ra
        JOIN receipts r ON r.id = ra.receipt_id
        WHERE ra.company_id = :companyId AND ra.allocation_type = 'opening'
          AND r.company_id = :companyId
          AND r.deleted_at IS NULL AND ra.deleted_at IS NULL
        GROUP BY r.party_id
        """,
    )
    fun observeOpeningPaidByParty(companyId: String): Flow<List<PartyAmount>>

    /**
     * Customer-directory grouped form of [openingPaidPaise]
     * (Step 10 v2): the same opening-allocation predicate, but
     * scoped to live [partyType] parties of this company BEFORE
     * the SUM - the parties join admits only rows whose receipt
     * party is a live party of the requested type in this
     * company, so supplier, tombstoned, other-company and
     * dangling receipt parties produce no group and an unrelated
     * group's SUM cannot overflow the customer read. The ledger
     * readers above ([openingPaidByParty] and its reactive form)
     * are deliberately untouched.
     */
    @Query(
        """
        SELECT p.id AS party_id, COALESCE(SUM(ra.amount_paise), 0) AS opening_paid_paise
        FROM receipt_allocations ra
        JOIN receipts r ON r.id = ra.receipt_id
        JOIN parties p ON p.id = r.party_id
          AND p.company_id = :companyId AND p.party_type = :partyType
          AND p.deleted_at IS NULL
        WHERE ra.company_id = :companyId AND ra.allocation_type = 'opening'
          AND r.company_id = :companyId AND r.party_id IS NOT NULL
          AND r.deleted_at IS NULL AND ra.deleted_at IS NULL
        GROUP BY p.id
        """,
    )
    suspend fun customerOpeningPaidByParty(companyId: String, partyType: String): List<PartyAmount>
}

/** One [ReceiptAllocationDao.openingPaidByParty] projection row. */
data class PartyAmount(
    @ColumnInfo(name = "party_id") val partyId: String,
    @ColumnInfo(name = "opening_paid_paise") val openingPaidPaise: Long,
)
