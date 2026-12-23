package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.StockMovementEntity
import kotlinx.coroutines.flow.Flow

// The ledger stays append-only. Resolve only live invoice sales for display,
// retaining arbitrary notes and the original reference after invoice deletion.
private const val HISTORY_COLUMNS = """
    m.id, m.company_id, m.item_id, m.movement_type, m.quantity_delta_milli,
    m.reference_type, m.reference_id, COALESCE(i.invoice_no, m.reference_no) AS reference_no,
    CASE WHEN i.id IS NOT NULL AND m.notes = 'Sold on invoice ' || m.reference_no
         THEN 'Sold on invoice ' || i.invoice_no ELSE m.notes END AS notes,
    m.performed_by, m.created_at, m.updated_at, m.row_version, m.deleted_at
"""
private const val HISTORY_FROM = """
    FROM stock_movements m
    LEFT JOIN invoices i ON m.reference_type = 'invoice' AND m.movement_type = 'sale'
        AND i.id = m.reference_id AND i.company_id = m.company_id AND i.deleted_at IS NULL
"""

data class MovementPreviewRow(
    @androidx.room.Embedded val movement: StockMovementEntity,
    val closingMilli: Long,
    val totalCount: Int,
)

data class MovementWindowRow(
    val id: String?,
    val itemId: String?,
    val movementType: String?,
    val quantity: Long?,
    val referenceNo: String?,
    val createdAt: Long,
    val ordinal: Long,
)

/**
 * Append-only ledger access: insert and reads only, no update/delete
 * (web mig 00016 grants SELECT+INSERT with no update/delete policies).
 * The (company_id, item_id, created_at) index is ASC because Room's
 * @Index cannot express DESC; ORDER BY created_at DESC still walks it
 * backwards. rowid breaks same-millisecond ties in insertion order.
 */
@Dao
interface StockMovementDao {

    @Insert
    suspend fun insertAll(rows: List<StockMovementEntity>)
    // A null id marks a confidence aggregate. Keep it in the same snapshot as
    // the live window; ordinary Analytics charts need only the first arm.
    @Query("""
        SELECT id, item_id AS itemId, movement_type AS movementType,
               quantity_delta_milli AS quantity, reference_no AS referenceNo,
               created_at AS createdAt, rowid AS ordinal
        FROM stock_movements
        WHERE company_id = :companyId AND deleted_at IS NULL AND created_at >= :since
        UNION ALL
        SELECT NULL, item_id, NULL, NULL, NULL, MIN(created_at), 0
        FROM stock_movements
        WHERE :confidence AND company_id = :companyId AND deleted_at IS NULL
          AND item_id IS NOT NULL AND created_at < :since
        GROUP BY item_id
        ORDER BY createdAt, ordinal
    """)
    fun analyticsWindow(companyId: String, since: Long, confidence: Boolean): Flow<List<MovementWindowRow>>


    @Query(
        "SELECT " + HISTORY_COLUMNS + HISTORY_FROM + """
        WHERE m.company_id = :companyId AND m.item_id = :itemId AND m.deleted_at IS NULL
        ORDER BY m.created_at DESC, m.rowid DESC
        """,
    )
    fun observeByItem(companyId: String, itemId: String): Flow<List<StockMovementEntity>>

    // One SQLite snapshot keeps the closing balance consistent with the newest delta.
    @Query("SELECT " + HISTORY_COLUMNS + ", totals.closingMilli, totals.totalCount " + HISTORY_FROM + """
        CROSS JOIN (
            SELECT COALESCE(SUM(quantity_delta_milli), 0) AS closingMilli, COUNT(*) AS totalCount
            FROM stock_movements
            WHERE company_id = :companyId AND item_id = :itemId AND deleted_at IS NULL
        ) totals
        WHERE m.company_id = :companyId AND m.item_id = :itemId AND m.deleted_at IS NULL
        ORDER BY m.created_at DESC, m.rowid DESC LIMIT 25
    """)
    fun observePreview(companyId: String, itemId: String): Flow<List<MovementPreviewRow>>

    /**
     * Company movements at or after [sinceMillis], oldest first
     * (created_at ASC, rowid ASC tie-break in insertion order):
     * the analytics windowed read (M19). The bound is inclusive,
     * matching web createdAt >= cutoff filtering.
     */
    @Query(
        """
        SELECT * FROM stock_movements
        WHERE company_id = :companyId AND deleted_at IS NULL AND created_at >= :sinceMillis
        ORDER BY created_at ASC, rowid ASC
        """,
    )
    fun observeSinceByCompany(
        companyId: String,
        sinceMillis: Long,
    ): Flow<List<StockMovementEntity>>

    /**
     * Full company movement history, oldest first (created_at ASC,
     * rowid ASC): the reorder-engine supply read (M19), which
     * windows the history internally.
     */
    @Query(
        """
        SELECT * FROM stock_movements
        WHERE company_id = :companyId AND deleted_at IS NULL
        ORDER BY created_at ASC, rowid ASC
        """,
    )
    suspend fun listByCompany(companyId: String): List<StockMovementEntity>

    /**
     * Newest company movements for the dashboard recent-activity
     * window (M18 spec 5.5, web useMovements(20) parity): created_at
     * DESC with rowid DESC breaking same-millisecond ties in
     * insertion order, capped at [limit]. Items are LEFT JOINed
     * (same company, non-tombstoned) for name/unit so movements
     * whose item is gone keep their ledger row with null name/unit
     * (web ActivityItem falls back to the item id).
     */
    @Query(
        """
        SELECT m.item_id AS item_id, i.name AS item_name, i.unit AS item_unit,
               m.movement_type AS type_wire, m.quantity_delta_milli AS quantity_milli,
               m.performed_by AS performed_by, m.created_at AS created_at_millis
        FROM stock_movements m
        LEFT JOIN stock_items i
          ON i.id = m.item_id AND i.company_id = m.company_id AND i.deleted_at IS NULL
        WHERE m.company_id = :companyId AND m.deleted_at IS NULL
        ORDER BY m.created_at DESC, m.rowid DESC
        LIMIT :limit
        """,
    )
    fun observeRecentWithItem(companyId: String, limit: Int): Flow<List<RecentMovementRow>>

    @Query("SELECT * FROM stock_movements WHERE id = :id AND deleted_at IS NULL")
    suspend fun getById(id: String): StockMovementEntity?

    @Insert
    suspend fun insert(movement: StockMovementEntity)

    /** M22 import guard/reconciliation: live movement rows of one company. */
    @Query("SELECT COUNT(*) FROM stock_movements WHERE company_id = :companyId AND deleted_at IS NULL")
    suspend fun countLiveByCompany(companyId: String): Int

    /**
     * M22 stock drift warning count (spec §6.6 rule 3): items whose imported
     * `current_stock` snapshot differs from the signed movement sum. Warning
     * only — the snapshot is the cutover truth and is never recomputed.
     */
    @Query(
        """
        SELECT COUNT(*) FROM stock_items i
        WHERE i.company_id = :companyId AND i.deleted_at IS NULL
          AND i.current_stock_milli <> COALESCE((
            SELECT SUM(m.quantity_delta_milli) FROM stock_movements m
            WHERE m.company_id = :companyId AND m.item_id = i.id AND m.deleted_at IS NULL
          ), 0)
        """,
    )
    suspend fun countStockDriftByCompany(companyId: String): Int

    /** M23 T8: production merge uses real upsert for pulled movements. */
    @Upsert
    suspend fun upsert(movement: StockMovementEntity)
}

/** One [StockMovementDao.observeRecentWithItem] projection row. */
data class RecentMovementRow(
    @ColumnInfo(name = "item_id") val itemId: String?,
    @ColumnInfo(name = "item_name") val itemName: String?,
    @ColumnInfo(name = "item_unit") val itemUnit: String?,
    @ColumnInfo(name = "type_wire") val typeWire: String,
    @ColumnInfo(name = "quantity_milli") val quantityMilli: Long,
    @ColumnInfo(name = "performed_by") val performedBy: String?,
    @ColumnInfo(name = "created_at_millis") val createdAtMillis: Long,
)
