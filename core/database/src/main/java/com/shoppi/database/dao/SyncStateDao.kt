package com.shoppi.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.shoppi.database.entity.SyncStateEntity

@Dao
interface SyncStateDao {

    @Query("SELECT * FROM sync_state WHERE key = :key")
    suspend fun getByKey(key: String): SyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(state: SyncStateEntity)

    /** M22: removes a key entirely (cloud session clear / PKCE verifier clear). */
    @Query("DELETE FROM sync_state WHERE key = :key")
    suspend fun deleteByKey(key: String)
}
