package com.shoppi.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.shoppi.database.entity.NumberSequenceEntity

/**
 * In-transaction auto-number allocation reads and writes the
 * (company_id, prefix, date_yyyymmdd) counter (spec section 8).
 * [upsert] replaces on the composite PK (AppSettingDao precedent).
 */
@Dao
interface NumberSequenceDao {

    @Query(
        """
        SELECT * FROM number_sequences
        WHERE company_id = :companyId AND prefix = :prefix
          AND date_yyyymmdd = :dateYyyymmdd
        LIMIT 1
        """,
    )
    suspend fun get(companyId: String, prefix: String, dateYyyymmdd: String): NumberSequenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(sequence: NumberSequenceEntity)
}
