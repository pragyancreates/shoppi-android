package com.shoppi.database.dao

import androidx.room.Upsert
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.shoppi.database.entity.PartyEntity
import kotlinx.coroutines.flow.Flow

/**
 * Party reads exclude tombstones: every live query filters
 * deleted_at IS NULL, so a soft-deleted party is absent while its
 * row remains as a sync tombstone. [getByIdIncludingTombstoned] is
 * the delete re-read escape hatch (scoped existence check before
 * tombstoning) and must stay out of live read paths.
 *
 * Soft-delete is the write path for removal: the repository builds
 * the tombstone copy (deletedAt stamped, nameKey rewritten to a
 * unique deleted-row key per spec B7) and persists it via [update].
 * There is no hard-delete query here.
 */
@Dao
interface PartyDao {

    @Query(
        """SELECT opening_balance_paise FROM parties
           WHERE company_id = :companyId AND id = :partyId
           AND party_type = 'customer' AND deleted_at IS NULL""",
    )
    fun observeCustomerOpening(companyId: String, partyId: String): Flow<Long?>

    @Query(
        """
        SELECT * FROM parties
        WHERE company_id = :companyId AND party_type = :partyType AND deleted_at IS NULL
        ORDER BY name COLLATE NOCASE ASC, id ASC
        """,
    )
    fun observeLiveByCompany(companyId: String, partyType: String): Flow<List<PartyEntity>>

    @Query("SELECT * FROM parties WHERE id = :id AND deleted_at IS NULL")
    suspend fun getById(id: String): PartyEntity?

    @Query("SELECT * FROM parties WHERE id = :id")
    suspend fun getByIdIncludingTombstoned(id: String): PartyEntity?

    @Query(
        """
        SELECT * FROM parties
        WHERE company_id = :companyId AND party_type = :partyType AND name_key = :nameKey
          AND deleted_at IS NULL
        LIMIT 1
        """,
    )
    suspend fun getLiveByNameKey(companyId: String, partyType: String, nameKey: String): PartyEntity?

    @Query(
        """
        SELECT * FROM parties
        WHERE company_id = :companyId AND party_type = :partyType AND deleted_at IS NULL
        ORDER BY name COLLATE NOCASE ASC, id ASC
        """,
    )
    suspend fun getLiveByCompany(companyId: String, partyType: String): List<PartyEntity>

    /**
     * Global-search party read (M18 spec 5.9): name / phone /
     * phone_normalized substring over live parties of one type.
     * The shipped directory search ranks in memory over
     * [getLiveByCompany]; global search only needs the capped
     * projection, so it reads here directly. [pattern] is the
     * caller-escaped lowercased %term% under ESCAPE '\'.
     */
    @Query(
        """
        SELECT * FROM parties
        WHERE company_id = :companyId AND party_type = :partyType AND deleted_at IS NULL
          AND (lower(name) LIKE :pattern ESCAPE '\'
            OR lower(COALESCE(phone, '')) LIKE :pattern ESCAPE '\'
            OR lower(COALESCE(phone_normalized, '')) LIKE :pattern ESCAPE '\')
        ORDER BY name COLLATE NOCASE ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun searchForGlobalSearch(
        companyId: String,
        partyType: String,
        pattern: String,
        limit: Int,
    ): List<PartyEntity>

    @Insert
    suspend fun insert(party: PartyEntity)

    @Update
    suspend fun update(party: PartyEntity)

    /** M23 T8: production pull merge uses real upsert. */
    @Upsert
    suspend fun upsert(party: PartyEntity)

    /** M22 import guard/reconciliation: live party rows of one company. */
    @Query("SELECT COUNT(*) FROM parties WHERE company_id = :companyId AND deleted_at IS NULL")
    suspend fun countLiveByCompany(companyId: String): Int

    /**
     * M22 debt re-derivation: live customer opening balances — the openingDue
     * input of `PartyEntity.totalDebtPaise` (`LedgerRepository.kt:306-309`).
     */
    @Query(
        """
        SELECT id AS party_id, opening_balance_paise AS opening_balance_paise
        FROM parties
        WHERE company_id = :companyId AND party_type = 'customer' AND deleted_at IS NULL
        """,
    )
    suspend fun customerOpeningBalances(companyId: String): List<CustomerOpeningBalance>
}

/** One [PartyDao.customerOpeningBalances] projection row (M22 reconciliation). */
data class CustomerOpeningBalance(
    @ColumnInfo(name = "party_id") val partyId: String,
    @ColumnInfo(name = "opening_balance_paise") val openingBalancePaise: Long,
)
