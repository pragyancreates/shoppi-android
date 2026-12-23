package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.CompanyCustomPresetEntity
import kotlinx.coroutines.flow.Flow

/**
 * Custom preset reads exclude tombstones. The active list additionally
 * filters is_active; [getByKey]/[getById] do not, so archived customs
 * still resolve for items already using them (web presetFor includes
 * archived rows). Archive/restore are update calls flipping isActive.
 */
@Dao
interface CompanyCustomPresetDao {

    @Update
    suspend fun updateAll(rows: List<CompanyCustomPresetEntity>)

    @Query(
        """
        SELECT * FROM company_custom_presets
        WHERE company_id = :companyId AND deleted_at IS NULL
        ORDER BY label COLLATE NOCASE ASC
        """,
    )
    fun observeLiveByCompany(companyId: String): Flow<List<CompanyCustomPresetEntity>>

    @Query(
        """
        SELECT * FROM company_custom_presets
        WHERE company_id = :companyId AND deleted_at IS NULL AND is_active = 1
        ORDER BY label COLLATE NOCASE ASC
        """,
    )
    fun observeActiveByCompany(companyId: String): Flow<List<CompanyCustomPresetEntity>>

    @Query(
        """
        SELECT * FROM company_custom_presets
        WHERE company_id = :companyId AND key = :key AND deleted_at IS NULL
        """,
    )
    suspend fun getByKey(companyId: String, key: String): CompanyCustomPresetEntity?

    @Query("SELECT * FROM company_custom_presets WHERE id = :id AND deleted_at IS NULL")
    suspend fun getById(id: String): CompanyCustomPresetEntity?

    /**
     * Live (non-tombstoned) customs pointing at a category, archived ones
     * included: web clears category_id on every row via `on delete set null`
     * (mig 00038), so category deletion must reassign all of them. Used by
     * CategoryRepository.deleteCategory inside its transaction (C11).
     */
    @Query(
        """
        SELECT * FROM company_custom_presets
        WHERE company_id = :companyId AND category_id = :categoryId AND deleted_at IS NULL
        """,
    )
    suspend fun getLiveByCategory(companyId: String, categoryId: String): List<CompanyCustomPresetEntity>

    @Insert
    suspend fun insert(preset: CompanyCustomPresetEntity)

    @Update
    suspend fun update(preset: CompanyCustomPresetEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(preset: CompanyCustomPresetEntity)
}
