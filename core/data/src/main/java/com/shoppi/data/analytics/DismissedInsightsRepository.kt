package com.shoppi.data.analytics

import com.shoppi.data.clock.Clock
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.model.analytics.InsightDismissKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonArray

/**
 * Dismissed insight keys per user/company/kind (M19 spec 5.7/Dv2):
 * reorder keys are {itemId}:{suggestedPointMilli}:{suggestedQtyMilli}
 * and anomaly keys {type}-{movementId} (model-owned formats); this
 * store only persists the opaque key set.
 */
interface DismissedInsightsRepository {

    suspend fun load(
        userId: String,
        companyId: String,
        kind: InsightDismissKind,
    ): Set<String>

    /**
     * Adds [keys] to the stored set for the (user, company, kind)
     * triple (union with the currently stored set, never replaces):
     * two surfaces dismissing concurrently must not lose each
     * other's keys (M19 final-review fix 1).
     */
    suspend fun save(
        userId: String,
        companyId: String,
        kind: InsightDismissKind,
        keys: Set<String>,
    )
}

/**
 * app_settings-backed dismissal store (M19 spec Dv2): one JSON
 * string array per triple under
 * insight_dismissed:{userId}:{companyId}:{kind.wire}, kotlinx-
 * serialization payload (NotificationRepository prefs precedent --
 * org.json stays out of JVM-tested code paths). Missing or corrupt
 * payloads read as empty and never crash; non-string array
 * elements are skipped. [save] unions [keys] into the stored set
 * (under a mutex, so concurrent writers cannot lose keys) and
 * stamps updatedAt from the clock.
 */
class DefaultDismissedInsightsRepository private constructor(
    @Suppress("unused") private val database: ShoppiDatabase?,
    private val appSettingDao: AppSettingDao,
    private val clock: Clock,
) : DismissedInsightsRepository {

    private val saveMutex = Mutex()

    constructor(database: ShoppiDatabase, clock: Clock) : this(
        database = database,
        appSettingDao = database.appSettingDao(),
        clock = clock,
    )

    /**
     * DAO-only wiring for the JVM store test (fake AppSettingDao,
     * NotificationRepository prefs-test precedent).
     */
    internal constructor(appSettingDao: AppSettingDao, clock: Clock) : this(
        database = null,
        appSettingDao = appSettingDao,
        clock = clock,
    )

    override suspend fun load(
        userId: String,
        companyId: String,
        kind: InsightDismissKind,
    ): Set<String> {
        val raw = appSettingDao.getByKey(key(userId, companyId, kind))?.value
            ?: return emptySet()
        return try {
            Json.parseToJsonElement(raw).jsonArray
                .mapNotNull { element ->
                    (element as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.content
                }
                .toSet()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptySet()
        }
    }

    override suspend fun save(
        userId: String,
        companyId: String,
        kind: InsightDismissKind,
        keys: Set<String>,
    ) {
        // Additive union under a mutex: Dashboard and Insights VMs
        // each cache their own set and save whole snapshots, so a
        // replace here would permanently lose the other surface's
        // keys (M19 final-review finding 1). Reading inside the
        // lock makes the read-modify-write atomic vs other saves
        // on this store instance.
        saveMutex.withLock {
            val merged = load(userId, companyId, kind) + keys
            appSettingDao.put(
                AppSettingEntity(
                    key = key(userId, companyId, kind),
                    value = buildJsonArray {
                        merged.forEach { add(JsonPrimitive(it)) }
                    }.toString(),
                    updatedAt = clock.nowMillis(),
                ),
            )
        }
    }

    private fun key(userId: String, companyId: String, kind: InsightDismissKind): String =
        KEY_PREFIX + ":" + userId + ":" + companyId + ":" + kind.wire

    private companion object {
        const val KEY_PREFIX = "insight_dismissed"
    }
}
