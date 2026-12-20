package com.shoppi.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.shoppi.database.entity.CompanyPresetEntity
import kotlinx.coroutines.flow.Flow

/**
 * Enabled-preset rows only (web company_presets, mig 00038): enabling
 * inserts, disabling deletes the row. [insertIgnore] mirrors the web
 * upsert-ignore-duplicates enable path; [upsert] replaces the row.
 */
@Dao
interface CompanyPresetDao {

    @Query(
        """
        SELECT preset_key FROM company_presets
        WHERE company_id = :companyId
        ORDER BY preset_key ASC
        """,
    )
    fun observeKeysByCompany(companyId: String): Flow<List<String>>

    @Query(
        """
        SELECT preset_key FROM company_presets
        WHERE company_id = :companyId
        ORDER BY preset_key ASC
        """,
    )
    suspend fun getKeysByCompany(companyId: String): List<String>

    @Query("SELECT * FROM company_presets WHERE company_id = :companyId AND preset_key = :presetKey")
    suspend fun getByKey(companyId: String, presetKey: String): CompanyPresetEntity?

    @Query("SELECT COUNT(*) FROM company_presets WHERE company_id = :companyId")
    suspend fun countByCompany(companyId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(preset: CompanyPresetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(preset: CompanyPresetEntity)

    @Query("DELETE FROM company_presets WHERE company_id = :companyId AND preset_key = :presetKey")
    suspend fun delete(companyId: String, presetKey: String): Int
}
