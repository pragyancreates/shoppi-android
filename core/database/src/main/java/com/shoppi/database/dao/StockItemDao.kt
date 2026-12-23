package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.StockItemEntity
import kotlinx.coroutines.flow.Flow

/**
 * Stock item reads exclude tombstones (deleted_at IS NULL), following
 * the existing convention. The catalog list additionally excludes
 * archived rows; single-row lookups keep archived rows resolvable so
 * SKU/barcode uniqueness pre-checks see them (the unique indexes are
 * the backstop, the repository maps violations to friendly errors).
 *
 * There is deliberately no delete: archive is a status update, and
 * category reassignment loads rows via [getLiveByCategory] and updates
 * each inside the caller's transaction (per-row rowVersion + outbox),
 * never a bulk SQL rewrite.
 */
@Dao
interface StockItemDao {

    @Update
    suspend fun updateAll(rows: List<StockItemEntity>)

    @Query("SELECT * FROM stock_items WHERE company_id = :companyId AND id IN (:ids) AND deleted_at IS NULL")
    suspend fun getByIds(companyId: String, ids: List<String>): List<StockItemEntity>
    @Query("""
        SELECT id, name, sku, status, category_id AS categoryId, supplier_id AS supplierId,
               current_stock_milli AS currentStockMilli, reorder_point_milli AS reorderPointMilli,
               cost_price_paise AS costPricePaise
        FROM stock_items WHERE company_id = :companyId AND deleted_at IS NULL
        ORDER BY name COLLATE NOCASE ASC
    """)
    fun analyticsItems(companyId: String): Flow<List<com.shoppi.model.analytics.AnalyticsItemLite>>


    @Query(
        """
        SELECT * FROM stock_items
        WHERE company_id = :companyId AND deleted_at IS NULL AND status <> 'archived'
        ORDER BY name COLLATE NOCASE ASC
        """,
    )
    fun observeLiveByCompany(companyId: String): Flow<List<StockItemEntity>>

    @Query("""SELECT * FROM stock_items WHERE company_id = :companyId AND id = :itemId
        AND deleted_at IS NULL AND status <> 'archived'""")
    fun observeLiveItem(companyId: String, itemId: String): Flow<StockItemEntity?>

    // Room emits on every referenced table invalidation, even when the scalar
    // stays unchanged (e.g. a sync update to stock or a renamed brand).
    @Query("""SELECT EXISTS(SELECT 1 FROM stock_items WHERE company_id = :companyId)
        + EXISTS(SELECT 1 FROM categories WHERE company_id = :companyId)
        + EXISTS(SELECT 1 FROM company_custom_presets WHERE company_id = :companyId)
        + EXISTS(SELECT 1 FROM local_users WHERE company_id = :companyId)""")
    fun observeCatalogChanges(companyId: String): Flow<Int>

    /**
     * Analytics read (M19 spec 5.7/Dv6): every non-tombstoned item
     * of the company including archived, in name order — web
     * useItems parity (company scope only, no status filter).
     */
    @Query(
        """
        SELECT * FROM stock_items
        WHERE company_id = :companyId AND deleted_at IS NULL
        ORDER BY name COLLATE NOCASE ASC
        """,
    )
    fun observeAllByCompany(companyId: String): Flow<List<StockItemEntity>>

    @Query("SELECT * FROM stock_items WHERE id = :id AND deleted_at IS NULL")
    suspend fun getById(id: String): StockItemEntity?

    @Query("SELECT * FROM stock_items WHERE company_id = :companyId AND sku = :sku AND deleted_at IS NULL")
    suspend fun getBySku(companyId: String, sku: String): StockItemEntity?

    @Query(
        """
        SELECT * FROM stock_items
        WHERE company_id = :companyId AND barcode_key = :barcodeKey AND deleted_at IS NULL
        """,
    )
    suspend fun getByBarcodeKey(companyId: String, barcodeKey: String): StockItemEntity?

    /**
     * All non-tombstoned items in a category, any status (archived
     * included): the category-delete reassignment decides the
     * archived scope itself when pinning the web behaviour.
     */
    @Query(
        """
        SELECT * FROM stock_items
        WHERE company_id = :companyId AND category_id = :categoryId AND deleted_at IS NULL
        ORDER BY name COLLATE NOCASE ASC
        """,
    )
    suspend fun getLiveByCategory(companyId: String, categoryId: String): List<StockItemEntity>

    /**
     * Catalog candidate set (Task 6): every live, non-archived item of
     * the company (discontinued included, tombstones excluded), in
     * deterministic name order. Search scoring, status/needs filters
     * and relevance ordering happen in :core:data over this set (the
     * web likewise loads all items and scores in memory), so paging
     * slices the fully computed list per page.
     */
    @Query(
        """
        SELECT * FROM stock_items
        WHERE company_id = :companyId AND deleted_at IS NULL AND status <> 'archived'
        ORDER BY name COLLATE NOCASE ASC, id ASC
        """,
    )
    suspend fun getCatalogCandidates(companyId: String): List<StockItemEntity>

    /**
     * Distinct non-blank brands of live, non-archived items, sorted
     * case-insensitively (Task 6 brand dropdown).
     */
    @Query(
        """
        SELECT DISTINCT brand FROM stock_items
        WHERE company_id = :companyId AND deleted_at IS NULL AND status <> 'archived'
        AND brand IS NOT NULL AND TRIM(brand) <> ''
        ORDER BY brand COLLATE NOCASE ASC
        """,
    )
    fun observeCatalogBrands(companyId: String): Flow<List<String>>

    /**
     * Parse-only brand universe (Task 6 fix round 1): distinct
     * non-blank brands over ALL non-tombstoned items, archived
     * included. Web search parsing always sees the full item list
     * (inventory-selectors.ts:26-54; app.catalog.tsx:261-264 labels
     * from unfilteredItems), so a brand that exists only on archived
     * items still extracts as a brand facet (label + brandMatches
     * gate). The dropdown list above stays live-only.
     */
    @Query(
        """
        SELECT DISTINCT brand FROM stock_items
        WHERE company_id = :companyId AND deleted_at IS NULL
        AND brand IS NOT NULL AND TRIM(brand) <> ''
        ORDER BY brand COLLATE NOCASE ASC
        """,
    )
    suspend fun getCatalogBrandsIncludingArchived(companyId: String): List<String>

    /**
     * All non-tombstoned items linked to a supplier, any status
     * (archived included): the web linked-items universe
     * (useCompanyItems, no status filter; spec section 3 deciding
     * ruling B3). Directory linked-item counts use the same universe
     * via [countLiveBySupplier].
     */
    @Query(
        """
        SELECT * FROM stock_items
        WHERE company_id = :companyId AND supplier_id = :supplierId AND deleted_at IS NULL
        ORDER BY name COLLATE NOCASE ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun getLiveBySupplier(companyId: String, supplierId: String, limit: Int = -1): List<StockItemEntity>

    /**
     * Count of [getLiveBySupplier]'s universe for directory rows:
     * same company/supplier scope, tombstones excluded, any status.
     */
    @Query(
        """
        SELECT COUNT(*) FROM stock_items
        WHERE company_id = :companyId AND supplier_id = :supplierId AND deleted_at IS NULL
        """,
    )
    suspend fun countLiveBySupplier(companyId: String, supplierId: String): Int

    /**
     * Reactive per-supplier linked-item counts for directory rows:
     * same live any-status universe as [getLiveBySupplier], grouped
     * by supplier_id (null links excluded). Room re-emits this flow
     * on every stock_items change, so PartyRepository can combine
     * it with the party list (CategoryDao counts precedent).
     */
    @Query(
        """
        SELECT supplier_id AS supplier_id, COUNT(*) AS item_count
        FROM stock_items
        WHERE company_id = :companyId AND supplier_id IS NOT NULL AND deleted_at IS NULL
        GROUP BY supplier_id
        """,
    )
    fun observeItemCountsBySupplier(companyId: String): Flow<List<SupplierItemCount>>

    /**
     * Reactive per-preset item counts for dashboard quick-add
     * ordering (M18 spec 5.2, web countPresetItems parity): archived
     * items excluded so they cannot inflate chip order, tombstones
     * excluded, preset-less items excluded. Room re-emits on every
     * stock_items change (SupplierItemCount precedent).
     */
    @Query(
        """
        SELECT preset_key AS preset_key, COUNT(*) AS item_count
        FROM stock_items
        WHERE company_id = :companyId AND preset_key IS NOT NULL
          AND deleted_at IS NULL AND status <> 'archived'
        GROUP BY preset_key
        """,
    )
    fun observePresetCountsByCompany(companyId: String): Flow<List<PresetKeyCount>>

    /**
     * Global-search item read (M18 spec 5.9, Dv6): name / sku /
     * barcode / model substring over live, non-archived items
     * (barcode+model deliberately included here, unlike the
     * catalog list haystack). [pattern] is the caller-escaped
     * lowercased %term% (likeContainsPattern precedent), matched
     * under ESCAPE '\' against lowercased columns; name order,
     * capped at [limit].
     */
    @Query(
        """
        SELECT * FROM stock_items
        WHERE company_id = :companyId AND deleted_at IS NULL AND status <> 'archived'
          AND (lower(name) LIKE :pattern ESCAPE '\'
            OR lower(sku) LIKE :pattern ESCAPE '\'
            OR lower(COALESCE(barcode, '')) LIKE :pattern ESCAPE '\'
            OR lower(COALESCE(model_no, '')) LIKE :pattern ESCAPE '\')
        ORDER BY name COLLATE NOCASE ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun searchForGlobalSearch(
        companyId: String,
        pattern: String,
        limit: Int,
    ): List<StockItemEntity>

    @Insert
    suspend fun insert(item: StockItemEntity)

    @Update
    suspend fun update(item: StockItemEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(item: StockItemEntity)

    /** M22 import guard/reconciliation: live item rows of one company. */
    @Query("SELECT COUNT(*) FROM stock_items WHERE company_id = :companyId AND deleted_at IS NULL")
    suspend fun countLiveByCompany(companyId: String): Int

    /** M22 reconciliation: cutover stock snapshot sum (milli), tombstones excluded. */
    @Query(
        "SELECT COALESCE(SUM(current_stock_milli), 0) FROM stock_items " +
            "WHERE company_id = :companyId AND deleted_at IS NULL",
    )
    suspend fun sumCurrentStockMilli(companyId: String): Long
}

/** One [StockItemDao.observePresetCountsByCompany] projection row. */
data class PresetKeyCount(
    @ColumnInfo(name = "preset_key") val presetKey: String,
    @ColumnInfo(name = "item_count") val itemCount: Int,
)

/** One [StockItemDao.observeItemCountsBySupplier] projection row. */
data class SupplierItemCount(
    @ColumnInfo(name = "supplier_id") val supplierId: String,
    @ColumnInfo(name = "item_count") val itemCount: Int,
)

