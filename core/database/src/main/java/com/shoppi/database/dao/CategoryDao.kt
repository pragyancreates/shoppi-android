package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.CategoryEntity
import kotlinx.coroutines.flow.Flow

/**
 * Category reads exclude tombstones: every query below filters
 * `deleted_at IS NULL`, so a soft-deleted category is absent from
 * results while its row remains in the database as a sync tombstone.
 *
 * Soft-delete is the write path for removal: build the tombstone copy
 * with the data layer's soft-delete helper (which stamps
 * `deletedAt`/`updatedAt` and increments `rowVersion` on the copy)
 * and persist it via [update]. There is no hard-delete query here.
 *
 * Ordering is by name, case-insensitively: the Android categories table
 * has no sort_order column (the brief's entity is id/company/name plus
 * sync columns), so name order is the deterministic live-list order.
 * The web orders by sort_order (useCompanyReference); see the
 * CategoryRepository KDoc for the recorded deviation.
 */
@Dao
interface CategoryDao {

    @Query(
        """
        SELECT * FROM categories
        WHERE company_id = :companyId AND deleted_at IS NULL
        ORDER BY name COLLATE NOCASE ASC
        """,
    )
    fun observeLiveByCompany(companyId: String): Flow<List<CategoryEntity>>

    /**
     * The same live list as [observeLiveByCompany], one-shot. The
     * repository loads it inside a transaction to enforce the web
     * duplicate-name rule against live rows only.
     */
    @Query(
        """
        SELECT * FROM categories
        WHERE company_id = :companyId AND deleted_at IS NULL
        ORDER BY name COLLATE NOCASE ASC
        """,
    )
    suspend fun getLiveByCompany(companyId: String): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id AND deleted_at IS NULL")
    suspend fun getById(id: String): CategoryEntity?

    /**
     * First live category for a (company, slug), oldest first. Slugs are
     * deliberately not unique: punctuation-colliding names slugify alike
     * and tombstones retain slugs, so seeding adopts the first live match
     * (spec M8 slug lifecycle) instead of relying on a unique index.
     */
    @Query(
        """
        SELECT * FROM categories
        WHERE company_id = :companyId AND slug = :slug AND deleted_at IS NULL
        ORDER BY created_at ASC, id ASC
        LIMIT 1
        """,
    )
    suspend fun getLiveBySlug(companyId: String, slug: String): CategoryEntity?

    /**
     * Live item counts per category for settings. Scope pinned to web
     * CategoryManager (src/components/settings/CategoryManager.tsx:41-42)
     * over useItems()/useCompanyItems (src/hooks/queries/useCompanyItems.ts:
     * 57-66, company filter only, no status filter): every non-tombstoned
     * item counts, archived included; tombstoned rows (deleted_at) are the
     * Android-only equivalent of web hard deletes and never count.
     */
    @Query(
        """
        SELECT category_id AS category_id, COUNT(*) AS item_count
        FROM stock_items
        WHERE company_id = :companyId AND deleted_at IS NULL
        GROUP BY category_id
        """,
    )
    fun observeItemCountsByCategory(companyId: String): Flow<List<CategoryItemCount>>

    @Insert
    suspend fun insert(category: CategoryEntity)

    @Update
    suspend fun update(category: CategoryEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(category: CategoryEntity)
}


/** One [CategoryDao.observeItemCountsByCategory] projection row. */
data class CategoryItemCount(
    @ColumnInfo(name = "category_id") val categoryId: String,
    @ColumnInfo(name = "item_count") val itemCount: Int,
)
