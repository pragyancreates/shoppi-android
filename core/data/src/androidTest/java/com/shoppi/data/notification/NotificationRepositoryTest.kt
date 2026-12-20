package com.shoppi.data.notification

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.NotificationEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.dashboard.NotificationPrefs
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.model.dashboard.NotificationType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * M18 Task 2: NotificationRepository generator application over a real
 * encrypted DB (harness mirrors ReorderDefaultsRepositoryTest /
 * PurchaseOrderReadTest). Seeded fixture: one low tracked item, one zero
 * tracked item, one zero untracked item, one zero archived item, one zero
 * discontinued item, and submitted POs due yesterday / in 2 days / in 9 days against
 * TODAY_KEY, so a first generation inserts exactly 4 alerts.
 */
@RunWith(AndroidJUnit4::class)
class NotificationRepositoryTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_notif_repo_test_" + suffix + ".preferences_pb")
        databaseName = "shoppi_notif_repo_test_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        db = runBlocking { dbProvider.database() }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        try {
            runBlocking { keyManager.clearForTests() }
        } catch (_: Exception) {
        }
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) {
            dataStoreFile.delete()
        }
    }

    @Test
    fun generateAlertsInsertsExactlyFourAndSecondRunInsertsZero(): Unit = runBlocking {
        seedFixture()
        val repo = repository()

        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(4)

        val rows = repo.observeNotifications(SEED_ID).first()
        assertThat(rows).hasSize(4)
        assertThat(rows.map { it.type }.toSet()).containsExactly(
            NotificationType.LOW_STOCK,
            NotificationType.ZERO_STOCK,
            NotificationType.PO_OVERDUE,
            NotificationType.PO_REMINDER,
        )
        assertThat(rows.map { it.referenceId }.toSet()).containsExactly(
            "item-low", "item-zero", "po-overdue", "po-reminder",
        )
        assertThat(rows.all { !it.isRead && it.createdAtMillis == NOW }).isTrue()
        assertThat(repo.observeUnreadCount(SEED_ID).first()).isEqualTo(4)

        val entities = db.notificationDao().observeByCompany(SEED_ID).first()
        assertThat(entities.all { it.companyId == SEED_ID && it.userId == USER_ID }).isTrue()

        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(0)
        assertThat(repo.observeNotifications(SEED_ID).first()).hasSize(4)
    }

    @Test
    fun discontinuedZeroStockItemGeneratesNoAlerts(): Unit = runBlocking {
        seedFixture()
        val repo = repository()
        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(4)
        assertThat(repo.observeNotifications(SEED_ID).first().map { it.referenceId })
            .doesNotContain("item-discontinued-zero")
    }

    @Test
    fun markReadLowAlertAllowsOnlyLowRegeneration(): Unit = runBlocking {
        seedFixture()
        val repo = repository()
        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(4)

        val low = repo.observeNotifications(SEED_ID).first()
            .single { it.type == NotificationType.LOW_STOCK }
        repo.markRead(low.id)
        assertThat(repo.observeUnreadCount(SEED_ID).first()).isEqualTo(3)

        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(1)

        val rows = repo.observeNotifications(SEED_ID).first()
        assertThat(rows).hasSize(5)
        val lowRows = rows.filter { it.type == NotificationType.LOW_STOCK }
        assertThat(lowRows).hasSize(2)
        assertThat(lowRows.count { it.isRead }).isEqualTo(1)
        assertThat(repo.observeUnreadCount(SEED_ID).first()).isEqualTo(4)
    }

    @Test
    fun zeroStockPrefOffSuppressesZeroRegeneration(): Unit = runBlocking {
        seedFixture()
        val repo = repository()
        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(4)

        val zero = repo.observeNotifications(SEED_ID).first()
            .single { it.type == NotificationType.ZERO_STOCK }
        repo.markRead(zero.id)
        repo.savePrefs(NotificationPrefs.FACTORY.copy(zeroStock = false))

        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(0)
        assertThat(
            repo.observeNotifications(SEED_ID).first()
                .count { it.type == NotificationType.ZERO_STOCK },
        ).isEqualTo(1)

        repo.savePrefs(NotificationPrefs.FACTORY)
        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(1)
        assertThat(
            repo.observeNotifications(SEED_ID).first()
                .count { it.type == NotificationType.ZERO_STOCK },
        ).isEqualTo(2)
    }

    @Test
    fun concurrentDoubleGenerateYieldsOneRowPerAlert(): Unit = runBlocking {
        seedFixture()
        val repo = repository()

        val inserted = coroutineScope {
            val first = async(Dispatchers.IO) {
                repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)
            }
            val second = async(Dispatchers.IO) {
                repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)
            }
            first.await() + second.await()
        }

        assertThat(inserted).isEqualTo(4)
        val rows = db.notificationDao().observeByCompany(SEED_ID).first()
        assertThat(rows).hasSize(4)
        assertThat(rows.map { it.type to it.referenceId }.distinct()).hasSize(4)
    }

    @Test
    fun concurrentGenerateAcrossTwoInstancesYieldsOneRowPerAlert(): Unit = runBlocking {
        seedFixture()
        // Two repository instances over the same database (dashboard VM
        // vs notification-center VM): a per-instance lock cannot dedupe
        // across instances, only the process-wide lock can.
        val firstRepo = repository()
        val secondRepo = repository()

        val inserted = coroutineScope {
            listOf(
                async(Dispatchers.IO) {
                    firstRepo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)
                },
                async(Dispatchers.IO) {
                    secondRepo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)
                },
            ).awaitAll().sum()
        }

        assertThat(inserted).isEqualTo(4)
        val rows = db.notificationDao().observeByCompany(SEED_ID).first()
        assertThat(rows).hasSize(4)
        assertThat(rows.map { it.type to it.referenceId }.distinct()).hasSize(4)
    }

    @Test
    fun markAllReadClearsUnreadAndDismissHardDeletes(): Unit = runBlocking {
        seedFixture()
        val repo = repository()
        assertThat(repo.generateAlerts(SEED_ID, USER_ID, TODAY_KEY, NOW)).isEqualTo(4)

        repo.markAllRead(SEED_ID)
        assertThat(repo.observeUnreadCount(SEED_ID).first()).isEqualTo(0)
        assertThat(repo.observeNotifications(SEED_ID).first()).hasSize(4)

        val victim = repo.observeNotifications(SEED_ID).first().first()
        repo.dismiss(victim.id)
        val remaining = repo.observeNotifications(SEED_ID).first()
        assertThat(remaining).hasSize(3)
        assertThat(remaining.map { it.id }).doesNotContain(victim.id)
    }

    @Test
    fun unknownStoredTypeAndReferenceMapToSystemAndNone(): Unit = runBlocking {
        seedFixture()
        db.notificationDao().insertAll(
            listOf(
                NotificationEntity(
                    id = "notif-bogus",
                    companyId = SEED_ID,
                    userId = USER_ID,
                    type = "bogus_type",
                    title = "Legacy",
                    message = "Legacy row",
                    isRead = false,
                    referenceType = "bogus_ref",
                    referenceId = "whatever",
                    createdAt = NOW,
                ),
            ),
        )
        val row = repository().observeNotifications(SEED_ID).first().single { it.id == "notif-bogus" }
        assertThat(row.type).isEqualTo(NotificationType.SYSTEM)
        assertThat(row.referenceType).isEqualTo(NotificationReferenceType.NONE)
    }

    private fun repository(): DefaultNotificationRepository = DefaultNotificationRepository(
        database = db,
        clock = clock,
    )

    private suspend fun seedFixture() {
        db.companyDao().insert(company(id = SEED_ID))
        db.categoryDao().insert(category())
        db.stockItemDao().insert(
            stockItem(id = "item-low", sku = "SKU-LOW", name = "Low Widget", stockMilli = 5_000L),
        )
        db.stockItemDao().insert(
            stockItem(id = "item-zero", sku = "SKU-ZERO", name = "Zero Widget", stockMilli = 0L),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-untracked-zero", sku = "SKU-UNTRACKED", name = "Service Widget",
                stockMilli = 0L, tracked = false,
            ),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-archived-zero", sku = "SKU-ARCHIVED", name = "Archived Widget",
                stockMilli = 0L, status = "archived",
            ),
        )
        db.stockItemDao().insert(
            stockItem(
                id = "item-discontinued-zero", sku = "SKU-DISCONTINUED", name = "Discontinued Widget",
                stockMilli = 0L, status = "discontinued",
            ),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(id = "po-overdue", poNumber = "PO/1", expectedDeliveryDate = "2026-12-14"),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(id = "po-reminder", poNumber = "PO/2", expectedDeliveryDate = "2026-12-17"),
        )
        db.purchaseOrderDao().insert(
            purchaseOrder(id = "po-far", poNumber = "PO/3", expectedDeliveryDate = "2026-12-24"),
        )
    }

    private fun company(id: String): CompanyEntity = CompanyEntity(
        id = id,
        name = "Acme Traders",
        gstin = null,
        phone = null,
        email = null,
        addressLine1 = null,
        addressLine2 = null,
        city = null,
        state = null,
        stateCode = null,
        pincode = null,
        invoicePrefix = "A/",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = "electronics",
        onboardingCompletedAt = null,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun category(): CategoryEntity = CategoryEntity(
        id = "cat-1",
        companyId = SEED_ID,
        name = "Widgets",
        slug = "widgets",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun stockItem(
        id: String,
        sku: String,
        name: String,
        stockMilli: Long,
        reorderMilli: Long = 10_000L,
        tracked: Boolean = true,
        status: String = "active",
    ): StockItemEntity = StockItemEntity(
        id = id,
        companyId = SEED_ID,
        sku = sku,
        barcode = null,
        barcodeKey = null,
        name = name,
        brand = null,
        modelNo = null,
        categoryId = "cat-1",
        sourceName = name,
        hsnSac = null,
        gstRateBp = 1800L,
        unit = "Nos",
        currentStockMilli = stockMilli,
        reorderPointMilli = reorderMilli,
        costPricePaise = 100L,
        sellingPricePaise = 200L,
        supplierId = null,
        status = status,
        isStockTracked = tracked,
        attributesJson = "{}",
        presetKey = null,
        modelNoNotApplicable = false,
        needsReview = false,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun purchaseOrder(
        id: String,
        poNumber: String,
        expectedDeliveryDate: String?,
    ): PurchaseOrderEntity = PurchaseOrderEntity(
        id = id,
        companyId = SEED_ID,
        poNumber = poNumber,
        idempotencyKey = null,
        supplierId = "supplier-1",
        supplierName = "Acme Supplies",
        status = "submitted",
        expectedDeliveryDate = expectedDeliveryDate,
        notes = null,
        totalCostPaise = 1_000L,
        receivedAt = null,
        cancelledAt = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SEED_ID = "seed-company"
        const val USER_ID = "user-1"
        const val TODAY_KEY = "2026-12-15"
    }
}
