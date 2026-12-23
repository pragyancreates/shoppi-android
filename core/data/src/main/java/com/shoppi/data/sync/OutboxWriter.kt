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
        batch().apply { record(entityType, entityId, opType, payloadJson, baseRowVersion) }.flush()
    }

    /** Owned by a single transaction; flush before returning success. */
    suspend fun batch() = Batch(companyIdProvider?.invoke())

    inner class Batch internal constructor(private val companyId: String?) {
        private val rows = mutableListOf<SyncOutboxEntity>()

        fun record(
            entityType: String,
            entityId: String,
            opType: String,
            payloadJson: String,
            baseRowVersion: Long? = null,
        ) {
            rows += SyncOutboxEntity(
                opId = UUID.randomUUID().toString(),
                entityType = entityType,
                entityId = entityId,
                opType = opType,
                payloadJson = payloadJson,
                baseRowVersion = baseRowVersion,
                createdAt = clock.nowMillis(),
                status = STATUS_PENDING,
                error = null,
                companyId = companyId,
            )
        }

        suspend fun flush() {
            if (rows.isEmpty()) return
            syncOutboxDao().insertAll(rows)
            rows.clear()
        }
    }

    private companion object {
        const val STATUS_PENDING = "PENDING"
    }
}
