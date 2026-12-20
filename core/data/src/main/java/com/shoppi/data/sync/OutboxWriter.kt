package com.shoppi.data.sync

import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.SyncOutboxEntity
import java.util.UUID

class OutboxWriter(
    private val syncOutboxDao: suspend () -> SyncOutboxDao,
    private val clock: Clock,
    /**
     * Resolves the imported cloud company id at record time (M23 C1).
     * Null/absent = local or pre-link mode: the op is stamped NULL and stays
     * inert for cross-company replay. A provider (rather than a fixed value)
     * is used so the read happens on the same Room transaction thread.
     */
    private val companyIdProvider: (suspend () -> String?)? = null,
) {

    suspend fun record(
        entityType: String,
        entityId: String,
        opType: String,
        payloadJson: String,
        baseRowVersion: Long? = null,
    ) {
        syncOutboxDao().insert(
            SyncOutboxEntity(
                opId = UUID.randomUUID().toString(),
                entityType = entityType,
                entityId = entityId,
                opType = opType,
                payloadJson = payloadJson,
                baseRowVersion = baseRowVersion,
                createdAt = clock.nowMillis(),
                status = STATUS_PENDING,
                error = null,
                companyId = companyIdProvider?.invoke(),
            ),
        )
    }

    private companion object {
        const val STATUS_PENDING = "PENDING"
    }
}
