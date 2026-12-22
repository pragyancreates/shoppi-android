package com.shoppi.database.dao

import androidx.paging.PagingSource
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.shoppi.database.entity.NotificationEntity
import kotlinx.coroutines.flow.Flow

/**
 * Notification persistence (schema v9). Reads are company-scoped and
 * newest first (created_at DESC, rowid DESC so same-instant inserts
 * keep insertion order). [unreadKeys] is the generator dedupe input:
 * unread (type, reference_id) pairs only, so read or dismissed
 * alerts may regenerate on a later run (web parity).
 */
@Dao
interface NotificationDao {

    @Query(
        """
        SELECT * FROM notifications
        WHERE company_id = :companyId AND (
            :tab = 'ALL' OR (:tab = 'UNREAD' AND is_read = 0)
            OR (:tab = 'STOCK' AND type IN ('low_stock', 'zero_stock'))
            OR (:tab = 'PO' AND type IN ('po_reminder', 'po_overdue'))
        )
        ORDER BY created_at DESC, rowid DESC
        """,
    )
    fun pages(companyId: String, tab: String): PagingSource<Int, NotificationEntity>

    @Query(
        """
        SELECT COUNT(*) FROM notifications
        WHERE company_id = :companyId AND is_read = 0
        """,
    )
    fun observeUnreadCount(companyId: String): Flow<Int>

    @Query(
        """
        SELECT type AS type, reference_id AS reference_id FROM notifications
        WHERE company_id = :companyId AND is_read = 0 AND reference_id IS NOT NULL
        """,
    )
    suspend fun unreadKeys(companyId: String): List<NotificationKeyRow>

    @Insert
    suspend fun insertAll(rows: List<NotificationEntity>)

    @Query("UPDATE notifications SET is_read = 1 WHERE id = :id")
    suspend fun markRead(id: String)

    @Query(
        """
        UPDATE notifications SET is_read = 1
        WHERE company_id = :companyId AND is_read = 0
        """,
    )
    suspend fun markAllRead(companyId: String)

    @Query("DELETE FROM notifications WHERE id = :id")
    suspend fun deleteById(id: String)
}

/** One [NotificationDao.unreadKeys] projection row. */
data class NotificationKeyRow(
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "reference_id") val referenceId: String,
)
