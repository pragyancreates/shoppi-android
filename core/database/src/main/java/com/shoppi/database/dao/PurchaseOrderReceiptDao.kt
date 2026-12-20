package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.PurchaseOrderReceiptEntity

/**
 * Purchase-order receipt persistence (spec Dv1, schema v8). Receipts
 * are immutable and never deleted in practice (`deleted_at` stays
 * null), but reads filter `deleted_at IS NULL` per house convention.
 */
@Dao
interface PurchaseOrderReceiptDao {

    @Insert
    suspend fun insert(receipt: PurchaseOrderReceiptEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(receipt: PurchaseOrderReceiptEntity)

    @Query("UPDATE purchase_order_receipts SET receipt_number = :number WHERE company_id = :companyId AND id = :id")
    suspend fun updateReceiptNumber(companyId: String, id: String, number: Int)

    /** Wave #5 voucher adoption: repoint the backlink to the adopted server Purchase voucher id. */
    @Query("UPDATE purchase_order_receipts SET voucher_id = :voucherId WHERE company_id = :companyId AND id = :id")
    suspend fun updateVoucherId(companyId: String, id: String, voucherId: String)

    @Query(
        """
        SELECT * FROM purchase_order_receipts
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): PurchaseOrderReceiptEntity?

    @Query(
        """
        SELECT * FROM purchase_order_receipts
        WHERE company_id = :companyId AND idempotency_key = :key AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun getByIdempotencyKey(companyId: String, key: String): PurchaseOrderReceiptEntity?

    /** Next receipt number source (spec Dv2): 0 when the PO has no receipts yet. */
    @Query(
        """
        SELECT COALESCE(MAX(receipt_number), 0) FROM purchase_order_receipts
        WHERE company_id = :companyId AND purchase_order_id = :poId AND deleted_at IS NULL
        """,
    )
    suspend fun maxReceiptNumber(companyId: String, poId: String): Int

    @Query(
        """
        SELECT EXISTS(
          SELECT 1 FROM purchase_order_receipts
          WHERE company_id = :companyId AND purchase_order_id = :poId AND deleted_at IS NULL
        )
        """,
    )
    suspend fun hasAnyForPo(companyId: String, poId: String): Boolean

    /**
     * Receipts of one PO newest first. `receipt_number DESC` is
     * deterministic and equivalent to web's createdAt-desc detail
     * order (numbers are monotonic per PO, spec Dv2).
     */
    @Query(
        """
        SELECT * FROM purchase_order_receipts
        WHERE company_id = :companyId AND purchase_order_id = :poId AND deleted_at IS NULL
        ORDER BY receipt_number DESC
        """,
    )
    suspend fun listByPo(companyId: String, poId: String): List<PurchaseOrderReceiptEntity>
}
