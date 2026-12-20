package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity

/**
 * Purchase-order receipt-line persistence (spec Dv1, schema v8).
 * Lines are immutable and never deleted in practice (`deleted_at`
 * stays null), but reads filter `deleted_at IS NULL` per house
 * convention. Lines carry no position column (web parity), so list
 * reads pin `ORDER BY rowid ASC` (insertion order), as in
 * PurchaseOrderItemDao.
 */
@Dao
interface PurchaseOrderReceiptItemDao {

    @Insert
    suspend fun insertAll(lines: List<PurchaseOrderReceiptItemEntity>)

    @Query(
        """
        SELECT * FROM purchase_order_receipt_items
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): PurchaseOrderReceiptItemEntity?

    @Query(
        """
        SELECT * FROM purchase_order_receipt_items
        WHERE company_id = :companyId AND receipt_id = :receiptId AND deleted_at IS NULL
        ORDER BY rowid ASC
        """,
    )
    suspend fun listByReceipt(
        companyId: String,
        receiptId: String,
    ): List<PurchaseOrderReceiptItemEntity>

    /**
     * Receipt lines for a set of receipts (detail assembly), in
     * global insertion order; callers group by `receiptId`.
     */
    @Query(
        """
        SELECT * FROM purchase_order_receipt_items
        WHERE company_id = :companyId AND receipt_id IN (:receiptIds) AND deleted_at IS NULL
        ORDER BY rowid ASC
        """,
    )
    suspend fun listByReceiptIds(
        companyId: String,
        receiptIds: List<String>,
    ): List<PurchaseOrderReceiptItemEntity>

    /** M23 T8: production merge uses real upsert for pulled receipt items. */
    @Upsert
    suspend fun upsertAll(lines: List<PurchaseOrderReceiptItemEntity>)
}
