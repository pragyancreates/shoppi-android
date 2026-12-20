package com.shoppi.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.shoppi.database.entity.InvoiceDraftEntity
import kotlinx.coroutines.flow.Flow

/**
 * Single local editor draft per company (spec section 7.4).
 * [upsert] replaces on the company_id unique index (AppSettingDao
 * put precedent); the repository preserves the existing draft id
 * and idempotency key across upserts. No outbox: local-only state.
 */
@Dao
interface InvoiceDraftDao {

    @Query("SELECT * FROM invoice_drafts WHERE company_id = :companyId LIMIT 1")
    fun observeForCompany(companyId: String): Flow<InvoiceDraftEntity?>

    @Query("SELECT * FROM invoice_drafts WHERE company_id = :companyId LIMIT 1")
    suspend fun getForCompany(companyId: String): InvoiceDraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: InvoiceDraftEntity)

    @Query("DELETE FROM invoice_drafts WHERE company_id = :companyId")
    suspend fun deleteForCompany(companyId: String)
}
