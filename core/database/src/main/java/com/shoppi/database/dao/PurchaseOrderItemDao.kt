package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.PurchaseOrderItemEntity

/**
 * Purchase-order line persistence (spec Dv1, schema v8). Lines are
 * soft-removed on edit (`removed_at` set), never deleted, so
 * [getById] returns rows in any removed state while [listByPo] can
 * restrict to active lines.
 *
 * Lines carry no position column (web parity: web returns insertion
 * order from PostgREST), so list reads pin `ORDER BY rowid ASC` —
 * Room tables here are rowid tables, and lines written inside one
 * transaction share `created_at`, making rowid the only stable
 * insertion order.
 */
@Dao
interface PurchaseOrderItemDao {

    @Update
    suspend fun updateAll(rows: List<PurchaseOrderItemEntity>)

    @Query("SELECT * FROM purchase_order_items WHERE company_id = :companyId AND id IN (:ids) AND deleted_at IS NULL")
    suspend fun getByIds(companyId: String, ids: List<String>): List<PurchaseOrderItemEntity>

    @Insert
    suspend fun insertAll(lines: List<PurchaseOrderItemEntity>)

    @Update
    suspend fun update(line: PurchaseOrderItemEntity)

    /**
     * One line by id in any removed state (`removed_at` ignored);
     * live rows only (`deleted_at IS NULL`).
     */
    @Query(
        """
        SELECT * FROM purchase_order_items
        WHERE company_id = :companyId AND id = :id AND deleted_at IS NULL
        """,
    )
    suspend fun getById(companyId: String, id: String): PurchaseOrderItemEntity?

    /**
     * Lines of one PO in insertion order (`rowid ASC`); when
     * [activeOnly] is true, soft-removed lines are excluded.
     */
    @Query(
        """
        SELECT * FROM purchase_order_items
        WHERE company_id = :companyId AND purchase_order_id = :poId AND deleted_at IS NULL
          AND (:activeOnly = 0 OR removed_at IS NULL)
        ORDER BY rowid ASC
        """,
    )
    suspend fun listByPo(
        companyId: String,
        poId: String,
        activeOnly: Boolean,
    ): List<PurchaseOrderItemEntity>

    @Query("""
        SELECT * FROM purchase_order_items
        WHERE company_id = :companyId AND purchase_order_id IN (:ids)
          AND deleted_at IS NULL AND removed_at IS NULL
        ORDER BY rowid ASC
    """)
    suspend fun activeByOrders(companyId: String, ids: List<String>): List<PurchaseOrderItemEntity>

    /** M23 T8: production merge uses real upsert for pulled PO items. */
    @Upsert
    suspend fun upsertAll(lines: List<PurchaseOrderItemEntity>)
}
