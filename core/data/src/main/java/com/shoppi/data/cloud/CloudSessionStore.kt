package com.shoppi.data.cloud

import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.SyncStateEntity

/**
 * Encrypted-at-rest persistence for SDK session material (M22, spec §6.1).
 *
 * Stores the SDK session JSON (and, with [KEY_PKCE_VERIFIER], the PKCE code
 * verifier) as a `sync_state` row inside the existing SQLCipher database. No
 * plaintext DataStore/SharedPreferences backend is used, and no token value is
 * ever logged. The two-argument constructor is the production/session shape;
 * the optional [key] exists so the same encrypted backing store can hold the
 * PKCE verifier under a separate key.
 */
class CloudSessionStore(
    private val syncStateDao: SyncStateDao,
    private val clock: Clock,
    private val key: String = KEY_CLOUD_SESSION,
) {

    suspend fun save(sessionJson: String) {
        syncStateDao.put(
            SyncStateEntity(
                key = key,
                value = sessionJson,
                updatedAt = clock.nowMillis(),
            ),
        )
    }

    suspend fun load(): String? = syncStateDao.getByKey(key)?.value

    suspend fun clear() {
        syncStateDao.deleteByKey(key)
    }

    /** Same encrypted backing store, different `sync_state` key. */
    internal fun forKey(otherKey: String): CloudSessionStore =
        CloudSessionStore(syncStateDao, clock, otherKey)

    companion object {
        const val KEY_CLOUD_SESSION = "cloud_session"
        const val KEY_PKCE_VERIFIER = "cloud_pkce_verifier"
        /** Cloud link status mirror written by the import repository (spec §6.8). */
        const val KEY_CLOUD_COMPANY_STATUS = "cloud_company_status"
        /** Import-written cloud company id: distinguishes imported from merely authenticated. */
        const val KEY_CLOUD_COMPANY_ID = "cloud_company_id"
        /**
         * M23 Wave #4 (spec §6.1): the last company this tablet linked/imported.
         * Stamped by CloudImportRepository at link time and refreshed on relink;
         * deliberately NOT cleared by sign-out so a same-company sign-in on the
         * existing local store can restore the link without an import/replace.
         */
        const val KEY_CLOUD_LAST_COMPANY_ID = "cloud_last_company_id"
    }
}
