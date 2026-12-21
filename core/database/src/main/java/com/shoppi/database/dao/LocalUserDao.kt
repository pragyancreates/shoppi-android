package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.LocalUserEntity
import kotlinx.coroutines.flow.Flow

/**
 * Local-user reads exclude tombstones: every query below filters
 * `deleted_at IS NULL`, so a soft-deleted user is absent from
 * `getById`, `findByIdentifier`, [observeUsers], and [countActiveAdmins] while
 * its row remains in the database as a sync tombstone.
 *
 * Soft-delete and restore are the write paths for removal/reinstatement:
 * build the copy with the data layer's soft-delete helper and persist
 * it via [update]. Tombstoning rewrites `username`/`email` with a
 * `~deleted~<id>` suffix so the non-partial unique indexes free the
 * original identifiers; restoring strips that suffix, and is rejected
 * by the unique indexes if the original identifier was reused.
 * Deactivation (`isActive = false`) is separate and keeps identifiers.
 * There is no hard-delete query here.
 */
@Dao
interface LocalUserDao {

    @Insert
    suspend fun insert(user: LocalUserEntity)

    /**
     * Finds a live (non-tombstoned) user by id, or null if absent or
     * soft-deleted. Repository mutations use this to read the actor and
     * the target by id and to treat tombstoned users as not found.
     */
    @Query(
        """
        SELECT * FROM local_users
        WHERE id = :id AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun getById(id: String): LocalUserEntity?

    @Query("SELECT role FROM local_users WHERE id = :id AND deleted_at IS NULL AND is_active = 1")
    fun observeActiveRole(id: String): Flow<String?>

    /**
     * Finds a user by username or email, case-insensitively.
     *
     * v1 is one company per device, so this intentionally does not take a
     * companyId. Callers (Task 10 login) must still reject inactive users;
     * this query only excludes tombstoned rows.
     */
    @Query(
        """
        SELECT * FROM local_users
        WHERE (username = :identifier COLLATE NOCASE OR email = :identifier COLLATE NOCASE)
          AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun findByIdentifier(identifier: String): LocalUserEntity?

    /**
     * M23 Task 7 delta pull: resolve a cloud user id to its local row. Local-only
     * users have a null cloud_user_id and are never matched or touched by pull.
     */
    @Query(
        """
        SELECT * FROM local_users
        WHERE cloud_user_id = :cloudUserId AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun findByCloudUserId(cloudUserId: String): LocalUserEntity?
    /** Fix round: include soft-deleted rows so a delta update can resurrect an imported user. */
    @Query(
        """
        SELECT * FROM local_users
        WHERE cloud_user_id = :cloudUserId
        LIMIT 1
        """,
    )
    suspend fun findByCloudUserIdIncludingTombstoned(cloudUserId: String): LocalUserEntity?


    @Query(
        """
        SELECT * FROM local_users
        WHERE company_id = :companyId AND deleted_at IS NULL
        ORDER BY display_name COLLATE NOCASE ASC
        """,
    )
    fun observeUsers(companyId: String): Flow<List<LocalUserEntity>>

    /**
     * Id of the earliest-created live admin of [companyId], or null
     * when the company has no live admin. Used by the idempotent
     * onboarding-finish retry to report the original admin.
     */
    @Query(
        """
        SELECT id FROM local_users
        WHERE company_id = :companyId
          AND role = 'admin' COLLATE NOCASE
          AND deleted_at IS NULL
        ORDER BY created_at ASC
        LIMIT 1
        """,
    )
    suspend fun getFirstAdminUserIdForCompany(companyId: String): String?

    @Query(
        """
        SELECT COUNT(*) FROM local_users
        WHERE company_id = :companyId
          AND role = 'admin' COLLATE NOCASE
          AND is_active = 1
          AND deleted_at IS NULL
        """,
    )
    suspend fun countActiveAdmins(companyId: String): Int

    @Update
    suspend fun update(user: LocalUserEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(user: LocalUserEntity)
}
