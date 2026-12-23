package com.shoppi.data.sync

import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.SyncStateEntity

/**
 * M23 sync-state keys (spec §6.2 / C11). They live with the repository that
 * reads and writes the shared sync_state KV table; existing link keys
 * (cloud_session, cloud_company_id, cloud_company_status) stay defined in
 * CloudSessionStore.Companion and are deliberately not duplicated here.
 */
object SyncStateKeys {
    const val SYNC_CURSOR_SEQ = "sync_cursor_seq"
    const val SYNC_APPLIED_SEQS = "sync_applied_seqs"
    const val SYNC_LAST_PULL_AT = "sync_last_pull_at"
    const val SYNC_LAST_PUSH_AT = "sync_last_push_at"
    const val SYNC_LAST_ATTEMPT = "sync_last_attempt"
    const val SYNC_LAST_SUCCESS = "sync_last_success"
    const val SYNC_LAST_RESULT = "sync_last_result"
    const val SYNC_LAST_ERROR = "sync_last_error"
    const val SYNC_SNAPSHOT_VERIFIED_AT = "sync_snapshot_verified_at"
    /** Task 7: verified snapshot counts ("items:parties:invoices:vouchers:po:movements"). */
    const val SYNC_LAST_SNAPSHOT_COUNTS = "sync_last_snapshot_counts"
    /** T8: foreground-trigger throttle stamp (epoch millis). */
    const val SYNC_LAST_FOREGROUND_AT = "sync_last_foreground_at"
    /**
     * Wave #5: explicit bootstrapped marker ("1") stamped by bootstrap/import.
     * The legacy pre-M23 guard fires only when this marker is absent AND local
     * business rows exist — including the legitimate cursor==0 empty-log case
     * (never mistaken for a legacy unimported store).
     */
    const val SYNC_BOOTSTRAPPED = "sync_bootstrapped"
}

class SyncStateRepository(
    private val dao: SyncStateDao,
    private val clock: Clock,
) {

    suspend fun get(key: String): String? = dao.getByKey(key)?.value

    suspend fun put(key: String, value: String) {
        dao.put(
            SyncStateEntity(
                key = key,
                value = value,
                updatedAt = clock.nowMillis(),
            ),
        )
    }
}
