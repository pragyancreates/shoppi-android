package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.CompanyEntity
import kotlinx.coroutines.flow.Flow

/** Minimal live identity projection for [CompanyDao.observeShellAccount]. */
data class ShellAccount(
    val userId: String,
    val companyId: String,
    val role: String,
    val displayName: String,
)

private const val FIRST_LIVE = " FROM companies WHERE deleted_at IS NULL ORDER BY created_at ASC LIMIT 1"

/**
 * Company reads exclude tombstones: every query below filters
 * `deleted_at IS NULL`, so a soft-deleted company is absent from
 * results while its row remains in the database as a sync tombstone.
 *
 * Soft-delete is the write path for removal: build the tombstone copy
 * with the data layer's soft-delete helper (which stamps
 * `deletedAt`/`updatedAt` and increments `rowVersion` on the copy)
 * and persist it via [update]. There is no hard-delete query here.
 */
@Dao
interface CompanyDao {

    @Query("SELECT * FROM companies WHERE id = :id AND deleted_at IS NULL")
    suspend fun getById(id: String): CompanyEntity?

    /**
     * The earliest-created live company, or null when none exists.
     * v1 is one company per device; onboarding completion is read from
     * this row so a soft-deleted company never counts as completed.
     */
    @Query("SELECT *" + FIRST_LIVE)
    suspend fun getFirstLiveCompany(): CompanyEntity?

    // Follow the same single-company selection as getFirstLiveCompany.
    // A moved account must never inherit the previous company's tab state.
    @Query(
        """
        SELECT id AS userId, company_id AS companyId, role, display_name AS displayName
        FROM local_users
        WHERE id = :userId AND is_active = 1 AND deleted_at IS NULL
          AND company_id = (SELECT id""" + FIRST_LIVE + ")",
    )
    fun observeShellAccount(userId: String): Flow<ShellAccount?>

    @Query("SELECT * FROM companies WHERE id = :id AND deleted_at IS NULL")
    fun observeById(id: String): Flow<CompanyEntity?>

    @Insert
    suspend fun insert(company: CompanyEntity)

    @Update
    suspend fun update(company: CompanyEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(company: CompanyEntity)

    /**
     * M22 Settings replace-import: hard-deletes an empty company shell from
     * inside the single import transaction. Every `company_id` FK cascades
     * (see the Task 5 cascade audit), so children go with it.
     */
    @Query("DELETE FROM companies WHERE id = :id")
    suspend fun deleteById(id: String)

    /** M22 T5 fix round 1: all company ids INCLUDING tombstones, for FIRST_RUN
     * cleanup of a dead company left by a past life. */
    @Query("SELECT id FROM companies")
    suspend fun getAllCompanyIds(): List<String>
}
