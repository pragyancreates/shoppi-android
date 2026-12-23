package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.PurchaseOrderEntity

data class ReceivedOrderSummary(
    val id: String,
    val created: Long,
    val received: Long,
    val expected: String?,
    val lines: Int,
    val fulfilled: Int,
)

/**
 * Purchase-order header persistence (spec Dv1, schema v8). Rows are
 * never deleted in practice (`deleted_at` stays null), but reads
 * filter `deleted_at IS NULL` per house convention.
 *
 * Task 5 read side (spec Dv9): [listPage]/[stats] share one filter
 * shape — status set, supplier equality, and created millis bounds
 * `[createdFromMillis, createdToExclusiveMillis)` (the repository
 * converts inclusive local days to that half-open range; see
 * PurchaseOrderRepository). The repository normalizes an empty
 * status filter to all three wire values, so [statuses] is never
 * bound empty here (Room expands list params; an empty IN list is
 * not portable). Stats cover the FILTERED set (web
 * `POSummaryStats` sits below the same filters), matching the pure
 * model mirror `purchaseOrderMatchesFilters` in `:core:model`.
 */
@Dao
interface PurchaseOrderDao {

    // Same grammar as parsePurchaseOrderSequence: PO/digits with optional /Rdigits.
    @Query("""
        WITH numbers AS (
            SELECT substr(po_number, 4) AS suffix FROM purchase_orders
            WHERE company_id = :companyId AND deleted_at IS NULL AND po_number GLOB 'PO/*'
        ), parts AS (
            SELECT CASE WHEN instr(suffix, '/R') = 0 THEN suffix
                        ELSE substr(suffix, 1, instr(suffix, '/R') - 1) END AS digits
            FROM numbers WHERE instr(suffix, '/R') = 0 OR (
                length(suffix) > instr(suffix, '/R') + 1 AND
                substr(suffix, instr(suffix, '/R') + 2) NOT GLOB '*[^0-9]*'
            )
        )
        SELECT COALESCE(MAX(CAST(digits AS INTEGER)), 0) FROM parts
        WHERE digits <> '' AND digits NOT GLOB '*[^0-9]*' AND CAST(digits AS INTEGER) <= 2147483647
    """)
    suspend fun maxPoSequence(companyId: String): Int

    @Insert
    suspend fun insert(po: PurchaseOrderEntity)

    @Update
    suspend fun update(po: PurchaseOrderEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(po: PurchaseOrderEntity)

    /** M22 import guard/reconciliation: live purchase-order rows of one company. */
    @Query("UPDATE purchase_orders SET po_number = :number WHERE company_id = :companyId AND id = :id")
    suspend fun updatePoNumber(companyId: String, id: String, number: String)

    @Query("""
        SELECT * FROM purchase_orders
        WHERE company_id = :companyId AND deleted_at IS NULL AND status IN (:statuses)
        ORDER BY created_at DESC, id DESC
    """)
    suspend fun liveHeaders(companyId: String, statuses: List<String>): List<PurchaseOrderEntity>

    @Query("SELECT COUNT(*) FROM purchase_orders WHERE company_id = :companyId AND deleted_at IS NULL")
    suspend fun countLiveByCompany(companyId: String): Int

    @Query(
        """
        SELECT * FROM purchase_orders
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): PurchaseOrderEntity?

    @Query(
        """
        SELECT * FROM purchase_orders
        WHERE company_id = :companyId AND idempotency_key = :key AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun getByIdempotencyKey(companyId: String, key: String): PurchaseOrderEntity?

    /** Numbering source for PO/n max-parse allocation (spec Dv2), live rows only. */
    @Query(
        """
        SELECT po_number FROM purchase_orders
        WHERE company_id = :companyId AND deleted_at IS NULL
        """,
    )
    suspend fun listPoNumbers(companyId: String): List<String>

    @Query(
        """
        SELECT EXISTS(
          SELECT 1 FROM purchase_orders
          WHERE company_id = :companyId AND po_number = :poNumber AND deleted_at IS NULL
        )
        """,
    )
    suspend fun existsByPoNumber(companyId: String, poNumber: String): Boolean

    /**
     * One page of live headers, newest first (`created_at DESC,
     * id DESC` — web `usePurchaseOrders` orders by created_at desc;
     * the id tie-break makes same-instant rows deterministic).
     * [itemCount] counts active lines only (soft-removed and
     * tombstoned lines excluded, same-company guard included).
     */
    @Query(
        """
        SELECT p.id AS id, p.po_number AS poNumber, p.supplier_id AS supplierId,
               p.supplier_name AS supplierName, p.status AS status,
               p.expected_delivery_date AS expectedDeliveryDate,
               p.total_cost_paise AS totalCostPaise,
               (SELECT COUNT(*) FROM purchase_order_items i
                WHERE i.purchase_order_id = p.id AND i.company_id = p.company_id
                  AND i.removed_at IS NULL AND i.deleted_at IS NULL) AS itemCount,
               p.created_at AS createdAt
        FROM purchase_orders p
        WHERE p.company_id = :companyId AND p.deleted_at IS NULL
          AND p.status IN (:statuses)
          AND (:supplierId IS NULL OR p.supplier_id = :supplierId)
          AND (:createdFromMillis IS NULL OR p.created_at >= :createdFromMillis)
          AND (:createdToExclusiveMillis IS NULL OR p.created_at < :createdToExclusiveMillis)
        ORDER BY p.created_at DESC, p.id DESC
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun listPage(
        companyId: String,
        statuses: List<String>,
        supplierId: String?,
        createdFromMillis: Long?,
        createdToExclusiveMillis: Long?,
        limit: Int,
        offset: Int,
    ): List<PurchaseOrderListRow>

    /**
     * Aggregate counts/sums over the same filtered set as [listPage]
     * (web `POSummaryStats` over the filtered list). `COALESCE`
     * zeroes the sums on an empty set (SUM over no rows is NULL).
     */
    @Query(
        """
        SELECT COUNT(*) AS totalCount,
               COALESCE(SUM(CASE WHEN status = 'submitted' THEN 1 ELSE 0 END), 0) AS submittedCount,
               COALESCE(SUM(CASE WHEN status = 'submitted' THEN total_cost_paise ELSE 0 END), 0) AS submittedTotalPaise,
               COALESCE(SUM(CASE WHEN status = 'received' THEN 1 ELSE 0 END), 0) AS receivedCount,
               COALESCE(SUM(CASE WHEN status = 'received' THEN total_cost_paise ELSE 0 END), 0) AS receivedTotalPaise,
               COALESCE(SUM(CASE WHEN status = 'cancelled' THEN 1 ELSE 0 END), 0) AS cancelledCount
        FROM purchase_orders
        WHERE company_id = :companyId AND deleted_at IS NULL
          AND status IN (:statuses)
          AND (:supplierId IS NULL OR supplier_id = :supplierId)
          AND (:createdFromMillis IS NULL OR created_at >= :createdFromMillis)
          AND (:createdToExclusiveMillis IS NULL OR created_at < :createdToExclusiveMillis)
        """,
    )
    suspend fun stats(
        companyId: String,
        statuses: List<String>,
        supplierId: String?,
        createdFromMillis: Long?,
        createdToExclusiveMillis: Long?,
    ): PurchaseOrderAgg

    /** Live headers of one supplier, newest first, capped at [limit]. */
    @Query(
        """
        SELECT p.id AS id, p.po_number AS poNumber, p.supplier_id AS supplierId,
               p.supplier_name AS supplierName, p.status AS status,
               p.expected_delivery_date AS expectedDeliveryDate,
               p.total_cost_paise AS totalCostPaise,
               (SELECT COUNT(*) FROM purchase_order_items i
                WHERE i.purchase_order_id = p.id AND i.company_id = p.company_id
                  AND i.removed_at IS NULL AND i.deleted_at IS NULL) AS itemCount,
               p.created_at AS createdAt
        FROM purchase_orders p
        WHERE p.company_id = :companyId AND p.supplier_id = :supplierId AND p.deleted_at IS NULL
        ORDER BY p.created_at DESC, p.id DESC
        LIMIT :limit
        """,
    )
    suspend fun listBySupplier(
        companyId: String,
        supplierId: String,
        limit: Int,
    ): List<PurchaseOrderListRow>

    /** Keyset pages keep performance independent of the ten displayed headers. */
    @Query("""
        SELECT p.id, p.created_at AS created, COALESCE(p.received_at, p.updated_at) AS received,
               p.expected_delivery_date AS expected, COUNT(i.id) AS lines,
               SUM(CASE WHEN i.quantity_received_milli >= i.quantity_ordered_milli THEN 1 ELSE 0 END) AS fulfilled
        FROM purchase_orders p LEFT JOIN purchase_order_items i
          ON i.purchase_order_id = p.id AND i.company_id = p.company_id
          AND i.removed_at IS NULL AND i.deleted_at IS NULL
        WHERE p.company_id = :companyId AND p.supplier_id = :supplierId AND p.deleted_at IS NULL
          AND p.status = 'received' AND p.id > :afterId
        GROUP BY p.id ORDER BY p.id LIMIT :limit
    """)
    suspend fun receivedSummaries(
        companyId: String, supplierId: String, afterId: String, limit: Int,
    ): List<ReceivedOrderSummary>

    /** Every live PO id of one supplier, newest first (rider full-set input). */
    @Query(
        """
        SELECT id FROM purchase_orders
        WHERE company_id = :companyId AND supplier_id = :supplierId AND deleted_at IS NULL
        ORDER BY created_at DESC, id DESC
        """,
    )
    suspend fun listIdsBySupplier(companyId: String, supplierId: String): List<String>

    /**
     * Submitted live headers for notification generation (M18): the
     * submitted-PO alert input, mapped to PoAlertItem by the
     * repository. Status/date filtering beyond submitted happens in
     * the pure generator.
     */
    @Query(
        """
        SELECT id AS id, po_number AS poNumber, status AS status,
               expected_delivery_date AS expectedDeliveryIso
        FROM purchase_orders
        WHERE company_id = :companyId AND status = 'submitted' AND deleted_at IS NULL
        """,
    )
    suspend fun listSubmittedForAlerts(companyId: String): List<SubmittedPoForAlert>

    /**
     * Receipts of one PO newest first (`receipt_number DESC`, as in
     * PurchaseOrderReceiptDao) with the voucher number LEFT JOINed
     * from live vouchers of the same company: a missing, hard-deleted
     * (FK SET NULL already nulls `voucher_id`), or tombstoned voucher
     * reads `voucherNo = null` (web DETAIL_SELECT parity).
     */
    @Query(
        """
        SELECT r.purchase_order_id AS orderId, r.id AS id, r.receipt_number AS receiptNumber, r.voucher_id AS voucherId,
               v.voucher_number AS voucherNo, r.total_amount_paise AS totalAmountPaise,
               r.notes AS notes, r.created_at AS createdAt
        FROM purchase_order_receipts r
        LEFT JOIN vouchers v ON v.id = r.voucher_id AND v.company_id = r.company_id
          AND v.deleted_at IS NULL
        WHERE r.company_id = :companyId AND r.purchase_order_id IN (:poIds) AND r.deleted_at IS NULL
        ORDER BY r.receipt_number DESC
        """,
    )
    suspend fun listReceiptsWithVoucherNo(
        companyId: String,
        poIds: List<String>,
    ): List<PurchaseOrderReceiptRow>

    /**
     * Global-search PO read (M18 spec 5.9): PO number OR supplier
     * name substring. supplier_id is plain TEXT with no FK (spec
     * Dv1), so the supplier name comes from a LEFT JOIN on the
     * live same-company party row, falling back to the
     * supplier_name snapshot - which is also the display value.
     * [pattern] is the caller-escaped lowercased %term% under
     * ESCAPE '\'. Newest first, capped at [limit].
     */
    @Query(
        """
        SELECT po.id AS id, po.po_number AS poNumber,
               COALESCE(p.name, po.supplier_name) AS supplierName
        FROM purchase_orders po
        LEFT JOIN parties p ON p.id = po.supplier_id AND p.company_id = po.company_id
          AND p.deleted_at IS NULL
        WHERE po.company_id = :companyId AND po.deleted_at IS NULL
          AND (lower(po.po_number) LIKE :pattern ESCAPE '\'
            OR lower(COALESCE(p.name, po.supplier_name)) LIKE :pattern ESCAPE '\')
        ORDER BY po.created_at DESC, po.id DESC
        LIMIT :limit
        """,
    )
    suspend fun searchForGlobalSearch(
        companyId: String,
        pattern: String,
        limit: Int,
    ): List<PurchaseOrderSearchRow>
}

/** One [PurchaseOrderDao.searchForGlobalSearch] projection row. */
data class PurchaseOrderSearchRow(
    val id: String,
    val poNumber: String,
    val supplierName: String,
)

/** One purchase-order list row (web list card fields + active item count). */
data class PurchaseOrderListRow(
    val id: String,
    val poNumber: String,
    val supplierId: String,
    val supplierName: String,
    val status: String,
    val expectedDeliveryDate: String?,
    val totalCostPaise: Long,
    val itemCount: Int,
    val createdAt: Long,
)

/** Filtered-set aggregates behind the summary pills (spec Dv9). */
data class PurchaseOrderAgg(
    val totalCount: Int,
    val submittedCount: Int,
    val submittedTotalPaise: Long,
    val receivedCount: Int,
    val receivedTotalPaise: Long,
    val cancelledCount: Int,
)

/** One submitted PO projected for notification alerts (M18). */
data class SubmittedPoForAlert(
    val id: String,
    val poNumber: String,
    val status: String,
    val expectedDeliveryIso: String?,
)

/** One receipt row with its joined live voucher number (null when gone). */
data class PurchaseOrderReceiptRow(
    val orderId: String,
    val id: String,
    val receiptNumber: Int,
    val voucherId: String?,
    val voucherNo: String?,
    val totalAmountPaise: Long,
    val notes: String?,
    val createdAt: Long,
)
