package com.shoppi.data.notification

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room.withTransaction
import com.shoppi.data.clock.Clock
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.dao.NotificationDao
import com.shoppi.database.dao.PurchaseOrderDao
import com.shoppi.database.dao.StockItemDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.NotificationEntity
import com.shoppi.model.dashboard.GeneratedNotification
import com.shoppi.model.dashboard.Notification
import com.shoppi.model.dashboard.NotificationPrefs
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.model.dashboard.NotificationType
import com.shoppi.model.dashboard.PoAlertItem
import com.shoppi.model.dashboard.StockAlertItem
import com.shoppi.model.dashboard.generatePoAlerts
import com.shoppi.model.dashboard.generateStockAlerts
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

enum class NotificationTab(val label: String, internal val filter: String) {
    ALL("All", "ALL"), UNREAD("Unread", "UNREAD"), STOCK("Stock", "STOCK"), PO("PO", "PO"),
}

/**
 * Local notification store (M18): persisted alerts, per-company
 * unread counts, and generation from stock/PO state via the pure
 * :core:model generators (web notification-generators.ts parity).
 * Read/dismiss state is company-scoped (spec Dv2); dismiss is a hard
 * delete (web demo-store parity). Preferences are the four shipped
 * web toggles, stored globally as one JSON payload (spec section 5.7).
 */
interface NotificationRepository {

    fun pages(companyId: String, tab: NotificationTab): Flow<PagingData<Notification>>

    fun observeUnreadCount(companyId: String): Flow<Int>

    suspend fun markRead(id: String)

    suspend fun markAllRead(companyId: String)

    /** Hard delete (dismiss). */
    suspend fun dismiss(id: String)

    suspend fun loadPrefs(): NotificationPrefs

    suspend fun savePrefs(prefs: NotificationPrefs)

    /**
     * Runs the stock/PO generators for [companyId] and inserts new
     * alerts with [userId] provenance and [nowMillis] created stamps;
     * [todayKey] is the local calendar date key (yyyy-MM-dd) for the
     * PO reminder/overdue branches. Returns the inserted row count.
     * Idempotent: unread (type, referenceId) pairs are deduped against
     * keys re-read inside the insert transaction.
     */
    suspend fun generateAlerts(
        companyId: String,
        userId: String,
        todayKey: String,
        nowMillis: Long,
    ): Int
}

class DefaultNotificationRepository private constructor(
    private val database: ShoppiDatabase?,
    private val clock: Clock,
    private val appSettingDao: AppSettingDao,
    private val notificationDao: NotificationDao?,
    private val stockItemDao: StockItemDao?,
    private val purchaseOrderDao: PurchaseOrderDao?,
) : NotificationRepository {

    constructor(database: ShoppiDatabase, clock: Clock) : this(
        database = database,
        clock = clock,
        appSettingDao = database.appSettingDao(),
        notificationDao = database.notificationDao(),
        stockItemDao = database.stockItemDao(),
        purchaseOrderDao = database.purchaseOrderDao(),
    )

    /**
     * Prefs-only wiring for the JVM prefs test (fake AppSettingDao,
     * mirroring ReorderDefaultsRepository's DAO injection). The other
     * operations require the database-backed constructor above.
     */
    internal constructor(appSettingDao: AppSettingDao, clock: Clock) : this(
        database = null,
        clock = clock,
        appSettingDao = appSettingDao,
        notificationDao = null,
        stockItemDao = null,
        purchaseOrderDao = null,
    )

    override fun pages(companyId: String, tab: NotificationTab): Flow<PagingData<Notification>> =
        Pager(PagingConfig(pageSize = 40, maxSize = 200, enablePlaceholders = false)) {
            requireNotificationDao().pages(companyId, tab.filter)
        }.flow.map { page -> page.map { it.toDomain() } }

    override fun observeUnreadCount(companyId: String): Flow<Int> =
        requireNotificationDao().observeUnreadCount(companyId)

    override suspend fun markRead(id: String) {
        requireNotificationDao().markRead(id)
    }

    override suspend fun markAllRead(companyId: String) {
        requireNotificationDao().markAllRead(companyId)
    }

    override suspend fun dismiss(id: String) {
        requireNotificationDao().deleteById(id)
    }

    override suspend fun loadPrefs(): NotificationPrefs {
        val raw = appSettingDao.getByKey(KEY)?.value ?: return NotificationPrefs.FACTORY
        return try {
            parsePrefs(raw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NotificationPrefs.FACTORY
        }
    }

    override suspend fun savePrefs(prefs: NotificationPrefs) {
        appSettingDao.put(
            AppSettingEntity(
                key = KEY,
                value = prefsPayload(prefs),
                updatedAt = clock.nowMillis(),
            ),
        )
    }

    override suspend fun generateAlerts(
        companyId: String,
        userId: String,
        todayKey: String,
        nowMillis: Long,
    ): Int = GENERATE_LOCK.withLock {
        val prefs = loadPrefs()
        val items = requireStockItemDao().getCatalogCandidates(companyId).map { item ->
            StockAlertItem(
                id = item.id,
                name = item.name,
                sku = item.sku,
                stockMilli = item.currentStockMilli,
                reorderMilli = item.reorderPointMilli,
                isStockTracked = item.isStockTracked,
                status = item.status,
            )
        }
        val pos = requirePurchaseOrderDao().listSubmittedForAlerts(companyId).map { po ->
            PoAlertItem(
                id = po.id,
                poNumber = po.poNumber,
                statusWire = po.status,
                expectedDeliveryIso = po.expectedDeliveryIso,
            )
        }
        val dao = requireNotificationDao()
        val generateAndInsert: suspend () -> Int = {
            // Dedupe keys are (re-)read here, inside the transaction,
            // so rows committed by a concurrent run are seen.
            val unreadKeys = dao.unreadKeys(companyId).map { row ->
                (NotificationType.fromWire(row.type) ?: NotificationType.SYSTEM) to row.referenceId
            }.toSet()
            val generated = generateStockAlerts(items, prefs, unreadKeys) +
                generatePoAlerts(pos, prefs, unreadKeys, todayKey)
            if (generated.isNotEmpty()) {
                dao.insertAll(
                    generated.map { alert ->
                        alert.toEntity(
                            companyId = companyId,
                            userId = userId,
                            createdAt = nowMillis,
                        )
                    },
                )
            }
            generated.size
        }
        val db = database
        if (db != null) {
            db.withTransaction { generateAndInsert() }
        } else {
            generateAndInsert()
        }
    }

    // Prefs JSON uses kotlinx-serialization (same payload keys) rather
    // than org.json so the JVM prefs test can exercise it: org.json in
    // the android.jar stub throws in local unit tests (PresetLibrary
    // precedent in this module). Parse pattern mirrors
    // ReorderDefaultsRepository: per-field FACTORY fallback.
    private fun parsePrefs(raw: String): NotificationPrefs {
        val json = Json.parseToJsonElement(raw).jsonObject
        val factory = NotificationPrefs.FACTORY
        fun boolField(name: String, fallback: Boolean): Boolean =
            (json[name] as? JsonPrimitive)?.booleanOrNull ?: fallback
        return NotificationPrefs(
            lowStock = boolField("lowStock", factory.lowStock),
            zeroStock = boolField("zeroStock", factory.zeroStock),
            poReminder = boolField("poReminder", factory.poReminder),
            poOverdue = boolField("poOverdue", factory.poOverdue),
        )
    }

    private fun prefsPayload(prefs: NotificationPrefs): String = buildJsonObject {
        put("lowStock", JsonPrimitive(prefs.lowStock))
        put("zeroStock", JsonPrimitive(prefs.zeroStock))
        put("poReminder", JsonPrimitive(prefs.poReminder))
        put("poOverdue", JsonPrimitive(prefs.poOverdue))
    }.toString()

    private fun requireNotificationDao(): NotificationDao =
        checkNotNull(notificationDao) { "NotificationDao requires the database-backed constructor." }

    private fun requireStockItemDao(): StockItemDao =
        checkNotNull(stockItemDao) { "StockItemDao requires the database-backed constructor." }

    private fun requirePurchaseOrderDao(): PurchaseOrderDao =
        checkNotNull(purchaseOrderDao) { "PurchaseOrderDao requires the database-backed constructor." }

    private fun NotificationEntity.toDomain(): Notification = Notification(
        id = id,
        type = NotificationType.fromWire(type) ?: NotificationType.SYSTEM,
        title = title,
        message = message,
        isRead = isRead,
        referenceType = NotificationReferenceType.entries.firstOrNull { it.wireValue == referenceType }
            ?: NotificationReferenceType.NONE,
        referenceId = referenceId,
        createdAtMillis = createdAt,
    )

    private fun GeneratedNotification.toEntity(
        companyId: String,
        userId: String,
        createdAt: Long,
    ): NotificationEntity = NotificationEntity(
        id = UUID.randomUUID().toString(),
        companyId = companyId,
        userId = userId,
        type = type.wireValue,
        title = title,
        message = message,
        isRead = false,
        referenceType = referenceType.wireValue,
        referenceId = referenceId,
        createdAt = createdAt,
    )

    private companion object {
        const val KEY = "notification_prefs"

        // Process-wide generation lock: serializes generateAlerts
        // across ALL instances over the same database (dashboard VM
        // and notification-center VM can hold different instances),
        // so a concurrent run cannot pass the dedupe check before
        // the first run commits. The in-transaction unread-key
        // re-read in generateAlerts remains as defense in depth.
        private val GENERATE_LOCK = Mutex()
    }
}
