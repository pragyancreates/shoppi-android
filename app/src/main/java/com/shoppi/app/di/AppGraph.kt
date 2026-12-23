package com.shoppi.app.di

import com.shoppi.app.StartupCompany
import com.shoppi.app.validateStartup

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.room.withTransaction
import com.shoppi.app.biometric.AndroidBiometricAuthenticator
import com.shoppi.data.account.AccountRepository
import com.shoppi.data.auth.Argon2PasswordHasher
import com.shoppi.data.auth.AuthRepository
import com.shoppi.data.auth.BiometricAuthenticator
import com.shoppi.data.auth.DeviceIdentity
import com.shoppi.data.auth.PasswordHasher
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.backup.BackupRepository
import com.shoppi.data.backup.DataStoreBackupNoticeStore
import com.shoppi.data.auth.SessionState
import com.shoppi.data.clock.ElapsedRealtimeClock
import com.shoppi.data.clock.WallClock
import com.shoppi.data.cloud.CloudAuthRepository
import com.shoppi.data.cloud.CloudConfig
import com.shoppi.data.cloud.CloudDownloader
import com.shoppi.data.cloud.CloudImportRepository
import com.shoppi.data.cloud.CloudSessionStore
import com.shoppi.data.cloud.SupabaseCloudGateway
import com.shoppi.data.cloud.sync.ProductionFinancialEntityReader
import com.shoppi.data.cloud.sync.ProductionFinancialEntityWriter
import com.shoppi.data.cloud.sync.ProductionMasterEntityReader
import com.shoppi.data.cloud.sync.ProductionMasterVersionWriter
import com.shoppi.data.cloud.sync.ProductionRoomMergeWriter
import com.shoppi.data.cloud.sync.ProductionSyncEntityTitleReader
import com.shoppi.data.cloud.sync.SyncStatusProvider
import com.shoppi.data.cloud.sync.SyncEngine
import com.shoppi.data.cloud.sync.SyncTrigger
import com.shoppi.data.cloud.sync.hasLocalBusinessRows
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.app.sync.SyncEngineProvider
import com.shoppi.app.sync.SyncScheduling
import com.shoppi.app.sync.SyncGraph
import com.shoppi.app.sync.SyncSchedulingDeps
import com.shoppi.feature.cloud.CredentialManagerGoogleIdTokenProvider
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.catalog.CatalogFailure
import com.shoppi.data.catalog.CatalogRepository
import com.shoppi.data.catalog.CatalogResult
import com.shoppi.data.catalog.CategorySeeder
import com.shoppi.data.catalog.CompanyPresetRepository
import com.shoppi.data.catalog.CustomPresetInput
import com.shoppi.data.catalog.CustomPresetPatch
import com.shoppi.data.catalog.CustomPresetRepository
import com.shoppi.data.catalog.CustomPresetResult
import com.shoppi.data.catalog.ItemRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.dashboard.DashboardRepository
import com.shoppi.data.analytics.AnalyticsRepository
import com.shoppi.data.analytics.DefaultAnalyticsRepository
import com.shoppi.data.analytics.DefaultDismissedInsightsRepository
import com.shoppi.data.analytics.DismissedInsightsRepository
import com.shoppi.data.dashboard.DefaultDashboardRepository
import com.shoppi.data.daybook.DaybookRepository
import com.shoppi.data.invoice.InvoiceRepository
import com.shoppi.data.ledger.LedgerRepository
import com.shoppi.data.notification.DefaultNotificationRepository
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.data.onboarding.OnboardingRepository
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.search.DefaultGlobalSearchRepository
import com.shoppi.data.search.GlobalSearchRepository
import com.shoppi.data.settings.CategoryRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.data.settings.PresetLibrary
import com.shoppi.data.settings.PresetPreferencesRepository
import com.shoppi.data.settings.PresetSpineItem
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.UserRepository
import com.shoppi.data.voucher.VoucherBackfillRepository
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.dao.CategoryDao
import com.shoppi.database.dao.CompanyCustomPresetDao
import com.shoppi.database.dao.CompanyDao
import com.shoppi.database.dao.LocalUserDao
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.SyncStateEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.app.BuildConfig
import com.shoppi.feature.analytics.AnalyticsViewModel
import com.shoppi.feature.analytics.InsightsViewModel
import com.shoppi.feature.cloud.CloudFlowDependencies
import com.shoppi.feature.catalog.CatalogViewModel
import com.shoppi.feature.catalog.form.ItemFormMode
import com.shoppi.feature.catalog.form.ItemFormViewModel
import com.shoppi.feature.parties.customers.CustomersViewModel
import com.shoppi.feature.parties.suppliers.SuppliersViewModel
import com.shoppi.feature.settings.CloudLinkSnapshot
import com.shoppi.feature.settings.SettingsTab
import com.shoppi.feature.settings.SettingsViewModel
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Where the app starts, decided purely from company onboarding
 * completion and the local session.
 *
 * Mirrors the web gate in src/lib/company-settings.ts /
 * company-details.ts (`shouldShowOnboarding`: an admin whose company
 * has no onboarding_completed_at sees onboarding) and
 * src/components/onboarding/OnboardingFlow.tsx (`alreadyOnboarded`
 * redirects away from onboarding): an incomplete company always
 * shows onboarding, a completed company shows login while locked
 * and the app once unlocked.
 */
sealed interface AppStartState {
    data object Loading : AppStartState

    /** First run: no live company, incomplete onboarding, cloud configured. */
    data object ModeChoice : AppStartState

    data object Onboarding : AppStartState

    data object Login : AppStartState

    data class Home(val userId: String) : AppStartState
}

/**
 * M22 Task 6 routing (spec §6.2). [hasLiveCompany] and [cloudConfigured] are
 * read once by the bootstrap/combine in MainActivity; this function stays
 * pure for JVM tests. Unconfigured builds never see mode choice (fail-closed),
 * and a live-but-incomplete company always goes to the existing wizard.
 * A completed company keeps the old Login/Home routing unchanged.
 */
fun appStartState(
    onboardingCompleted: Boolean,
    session: SessionState,
    hasLiveCompany: Boolean,
    cloudConfigured: Boolean,
): AppStartState = when {
    onboardingCompleted ->
        if (session is SessionState.Unlocked) AppStartState.Home(userId = session.userId)
        else AppStartState.Login
    hasLiveCompany -> AppStartState.Onboarding
    cloudConfigured -> AppStartState.ModeChoice
    else -> AppStartState.Onboarding
}

/**
 * Manual composition graph for app start.
 *
 * [init] builds the DataStore-backed key manager, the encrypted
 * database provider, and every repository/session the start flow
 * needs. All exposed properties are assigned by [init] and must not
 * be read before it completes; [init] is idempotent.
 *
 * The last signed-in user id is persisted in the `app_settings`
 * table under `last_user_id` so a later biometric unlock can
 * resolve who to unlock (Android-local persistence replacing the
 * web's Supabase session persistence).
 */
class AppGraph(
    context: Context,
    private val databaseName: String = "shoppi.db",
    private val keyStoreFileName: String = "shoppi_keys.preferences_pb",
) {

    private val appContext: Context = context.applicationContext

    lateinit var dataStore: DataStore<Preferences>
        private set

    lateinit var keyManager: DatabaseKeyManager
        private set

    lateinit var databaseProvider: AppDatabaseProvider
        private set

    lateinit var transactionRunner: TransactionRunner
        private set

    lateinit var outboxWriter: OutboxWriter
        private set

    lateinit var passwordHasher: Argon2PasswordHasher
        private set

    lateinit var companyDao: CompanyDao
        private set

    lateinit var localUserDao: LocalUserDao
        private set

    lateinit var appSettingDao: AppSettingDao
        private set

    lateinit var syncStateDao: SyncStateDao
        private set

    lateinit var syncOutboxDao: SyncOutboxDao
        private set

    lateinit var categoryDao: CategoryDao
        private set

    lateinit var softDelete: SoftDelete
        private set

    lateinit var accountRepository: AccountRepository
        private set

    lateinit var authRepository: AuthRepository
        private set

    lateinit var userRepository: UserRepository
        private set

    lateinit var onboardingRepository: OnboardingRepository
        private set

    lateinit var companySettingsRepository: CompanySettingsRepository
        private set

    lateinit var reorderDefaultsRepository: ReorderDefaultsRepository
        private set

    lateinit var categoryRepository: CategoryRepository
        private set

    lateinit var partyRepository: PartyRepository
        private set

    lateinit var invoiceRepository: InvoiceRepository
        private set

    lateinit var receiptRepository: ReceiptRepository
        private set

    lateinit var ledgerRepository: LedgerRepository
        private set

    lateinit var voucherBackfillRepository: VoucherBackfillRepository
        private set

    lateinit var daybookRepository: DaybookRepository
        private set

    lateinit var purchaseOrderRepository: PurchaseOrderRepository
        private set

    lateinit var dashboardRepository: DashboardRepository
        private set

    lateinit var notificationRepository: NotificationRepository
        private set

    lateinit var globalSearchRepository: GlobalSearchRepository
        private set

    lateinit var analyticsRepository: AnalyticsRepository
        private set

    lateinit var dismissedInsightsRepository: DismissedInsightsRepository
        private set

    lateinit var presetPreferencesRepository: PresetPreferencesRepository
        private set

    lateinit var presetResolver: PresetResolver
        private set

    lateinit var categorySeeder: CategorySeeder
        private set

    lateinit var companyPresetRepository: CompanyPresetRepository
        private set

    lateinit var itemRepository: ItemRepository
        private set

    lateinit var customPresetRepository: CustomPresetRepository
        private set

    lateinit var catalogRepository: CatalogRepository
        private set

    lateinit var customPresetDao: CompanyCustomPresetDao
        private set

    lateinit var backupRepository: BackupRepository
        private set

    lateinit var sessionManager: SessionManager
        private set

    /** Cloud seams are assigned only when the build is configured (fail-closed). */
    lateinit var cloudAuthRepository: CloudAuthRepository
        private set

    lateinit var cloudDownloader: CloudDownloader
        private set

    lateinit var cloudImportRepository: CloudImportRepository
        private set

    /** M23 T8: engine + session store are configured-build only (fail-closed). */
    lateinit var cloudSessionStore: CloudSessionStore
        private set

    lateinit var syncEngine: SyncEngine
        private set

    /**
     * M23 T9: the Settings "Edit number" action is hosted by the shell
     * (which owns navigation); MainActivity registers its callback here and
     * the real seam delegates to it. Unregistered -> safe no-op.
     */
    @Volatile
    var syncRenumberHandler: ((String) -> Unit)? = null

    private val syncStatusProvider: SyncStatusProvider by lazy {
        SyncStatusProvider(
            syncStateDao = syncStateDao,
            outboxDao = syncOutboxDao,
            titleReader = ProductionSyncEntityTitleReader({ databaseProvider.database() }) {
                syncStateDao.getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)?.value
                    ?.takeIf { it.isNotBlank() }
            },
        )
    }

    private val syncUiScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Build-time config; empty values fail closed without constructing the SDK client. */
    val cloudConfig: CloudConfig = CloudConfig(
        BuildConfig.SUPABASE_URL,
        BuildConfig.SUPABASE_ANON_KEY,
    )

    /**
     * Current live FragmentActivity for the biometric prompt.
     * MainActivity registers itself in onCreate and clears itself in
     * onDestroy (compareAndSet, so a destroyed instance cannot clear a
     * newer registration). Holds no activity between destroy and the
     * next create, so nothing leaks past the activity lifetime.
     */
    private val currentBiometricActivityRef =
        AtomicReference<FragmentActivity?>()

    /** Current live activity for tests; null when none is registered. */
    internal val currentBiometricActivity: FragmentActivity?
        get() = currentBiometricActivityRef.get()

    fun setCurrentBiometricActivity(activity: FragmentActivity) {
        currentBiometricActivityRef.set(activity)
    }

    fun clearCurrentBiometricActivity(activity: FragmentActivity) {
        currentBiometricActivityRef.compareAndSet(activity, null)
    }

    /**
     * The single biometric authenticator for the graph lifetime. It
     * resolves the current activity through the holder above on every
     * call, so the instance captured by a retained LoginViewModel never
     * goes stale across rotation/recreation.
     */
    val biometricAuthenticator: BiometricAuthenticator =
        AndroidBiometricAuthenticator { currentBiometricActivityRef.get() }

    @Volatile
    private var initialized = false

    suspend fun init(allowFirstInstall: Boolean = true): AppGraph {
        if (initialized) {
            check(databaseProvider.availableForSync())
            publishSyncProvidersIfNeeded()
            return this
        }
        start(allowFirstInstall)
        return this
    }

    private suspend fun readStartupCompany(): StartupCompany {
        val company = companyDao.getFirstLiveCompany()
        return StartupCompany(company?.onboardingCompletedAt != null, company != null)
    }

    internal suspend fun start(
        allowFirstInstall: Boolean,
        beforeRepair: suspend () -> Unit = {},
    ): StartupCompany =
        initMutex.withLock {
            if (initialized) {
                check(databaseProvider.availableForSync())
                val company = readStartupCompany()
                publishSyncProvidersIfNeeded()
                return@withLock company
            }
            val company = try {
                validateStartup(
                    build = { buildGraph(allowFirstInstall) },
                    repair = {
                        beforeRepair()
                        voucherBackfillRepository.ensureBackfilled()
                    },
                    readCompany = ::readStartupCompany,
                    publish = ::publishReadyGraph,
                )
            } catch (failure: Throwable) {
                if (::databaseProvider.isInitialized) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        runCatching { databaseProvider.closeForRestore() }
                    }
                }
                throw failure
            }
            // Scheduling may suspend. Cancellation here must never close a
            // validated store already handed to workers.
            if (cloudConfig.isConfigured) {
                try {
                    SyncScheduling.enqueuePeriodic(appContext)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Connectivity/foreground triggers can retry.
                }
            }
            company
        }

    /**
     * Wave #5: idempotently (re)publish the process-wide sync providers when
     * the graph is already initialized. Application.onCreate and the headless
     * worker's lazy path both call initializeProcessAppGraph(); a test/process
     * that cleared SyncGraph must still get the providers back.
     */
    private fun publishSyncProvidersIfNeeded() {
        if (!cloudConfig.isConfigured) return
        if (!::syncEngine.isInitialized || !::cloudSessionStore.isInitialized) return
        val currentCompanyId: suspend () -> String? = {
            syncStateDao.getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)?.value
                ?.takeIf { it.isNotBlank() }
        }
        SyncGraph.engineProvider = object : SyncEngineProvider {
            override suspend fun withEngine(block: suspend (SyncEngine) -> Unit) {
                if (initialized && cloudConfig.isConfigured) databaseProvider.withStoreAccess { block(syncEngine) }
            }
            override suspend fun current(): SyncEngine? =
                if (initialized && cloudConfig.isConfigured && databaseProvider.availableForSync()) syncEngine else null
        }
        SyncGraph.schedulingDeps = object : SyncSchedulingDeps {
            override fun isConfigured(): Boolean = cloudConfig.isConfigured
            override suspend fun isEligible(): Boolean =
                databaseProvider.withStoreAccess {
                    cloudSessionStore.load() != null && !currentCompanyId().isNullOrBlank()
                } == true
            override suspend fun lastForegroundAt(): Long? =
                databaseProvider.withStoreAccess {
                    syncStateDao.getByKey(SyncStateKeys.SYNC_LAST_FOREGROUND_AT)?.value?.toLongOrNull()
                }
            override suspend fun stampForeground(nowMillis: Long) {
                databaseProvider.withStoreAccess {
                    syncStateDao.put(
                        SyncStateEntity(SyncStateKeys.SYNC_LAST_FOREGROUND_AT, nowMillis.toString(), nowMillis),
                    )
                }
            }
        }
    }

    private suspend fun buildGraph(allowFirstInstall: Boolean) {
        val datastoreDir = File(appContext.filesDir, "datastore").apply { mkdirs() }
        val storeFile = File(datastoreDir, keyStoreFileName)
        val store = sharedDataStore(storeFile)
        dataStore = store
        keyManager = DatabaseKeyManager(store)
        databaseProvider = AppDatabaseProvider(
            appContext, keyManager, databaseName,
            requireRestartAfterInstall = true, allowFirstInstall = allowFirstInstall,
        )
        transactionRunner = TransactionRunner(databaseProvider)

        val database = databaseProvider.database()
        companyDao = database.companyDao()
        localUserDao = database.localUserDao()
        appSettingDao = database.appSettingDao()
        syncStateDao = database.syncStateDao()
        syncOutboxDao = database.syncOutboxDao()
        categoryDao = database.categoryDao()

        outboxWriter = OutboxWriter(
            { databaseProvider.database().syncOutboxDao() },
            WallClock,
            { databaseProvider.database().syncStateDao().getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)?.value },
        )
        passwordHasher = Argon2PasswordHasher()
        softDelete = SoftDelete(WallClock)
        accountRepository = AccountRepository(
            transactionRunner,
            outboxWriter,
            passwordHasher,
            WallClock,
        )
        authRepository = AuthRepository(
            transactionRunner,
            localUserDao,
            passwordHasher,
            WallClock,
        )
        userRepository = UserRepository(
            transactionRunner,
            localUserDao,
            passwordHasher,
            WallClock,
            softDelete,
            outboxWriter,
        )
        companySettingsRepository = CompanySettingsRepository(
            transactionRunner,
            companyDao,
            outboxWriter,
            WallClock,
        )
        reorderDefaultsRepository = ReorderDefaultsRepository(appSettingDao, WallClock)
        presetPreferencesRepository = PresetPreferencesRepository(appSettingDao, WallClock)
        val systemPresets = withContext(Dispatchers.IO) {
            PresetLibrary.loadDefinitions(appContext)
        }
        presetResolver = PresetResolver(systemPresets)
        customPresetDao = database.companyCustomPresetDao()
        catalogRepository = CatalogRepository(
            itemDao = database.stockItemDao(),
            categoryDao = categoryDao,
            customPresetDao = customPresetDao,
            presetResolver = presetResolver,
        )
        categorySeeder = CategorySeeder(WallClock, outboxWriter)
        companyPresetRepository = CompanyPresetRepository(
            transactionRunner = transactionRunner,
            companyPresetDao = database.companyPresetDao(),
            presetResolver = presetResolver,
            categorySeeder = categorySeeder,
            loadLegacyDisabledKeys = presetPreferencesRepository::loadDisabledKeys,
            clock = WallClock,
            outboxWriter = outboxWriter,
        )
        // C5: onboarding finish seeds Uncategorized + the selected shop
        // type's defaults once, after create commits. Constructed here
        // (after categorySeeder/companyPresetRepository) so the callback
        // shares the graph's single seeding seams; backupRepository below
        // consumes this same instance.
        onboardingRepository = OnboardingRepository(
            companyDao = companyDao,
            localUserDao = localUserDao,
            appSettingDao = appSettingDao,
            accountRepository = accountRepository,
            clock = WallClock,
            database = database,
            seedCompanyDefaults = { seededDb, companyId ->
                seededDb.withTransaction {
                    categorySeeder.ensureUncategorized(seededDb, companyId)
                    val seeded = companyPresetRepository.seedDefaultsInTransaction(seededDb, companyId)
                    // Surface a Failure so withTransaction rolls the whole
                    // seed back (no marker, no partial rows). OnboardingRepository's
                    // best-effort wrapper keeps finish successful; the next
                    // dashboard/catalog/settings entry retries via ensureSeeded.
                    if (seeded is CatalogResult.Failure) {
                        throw IllegalStateException("Preset seeding failed: ${seeded.message}")
                    }
                }
            },
        )
        itemRepository = ItemRepository(
            transactionRunner = transactionRunner,
            itemDao = database.stockItemDao(),
            movementDao = database.stockMovementDao(),
            categoryDao = categoryDao,
            companyDao = companyDao,
            customPresetDao = database.companyCustomPresetDao(),
            presetResolver = presetResolver,
            categorySeeder = categorySeeder,
            reorderDefaultsRepository = reorderDefaultsRepository,
            outboxWriter = outboxWriter,
            clock = WallClock,
        )
        customPresetRepository = CustomPresetRepository(
            transactionRunner = transactionRunner,
            customPresetDao = database.companyCustomPresetDao(),
            companyPresetDao = database.companyPresetDao(),
            companyPresetRepository = companyPresetRepository,
            presetResolver = presetResolver,
            clock = WallClock,
            outboxWriter = outboxWriter,
        )
        categoryRepository = CategoryRepository(
            transactionRunner,
            categoryDao,
            outboxWriter,
            WallClock,
            softDelete,
            categorySeeder,
        )
        partyRepository = PartyRepository(
            transactionRunner = transactionRunner,
            partyDao = database.partyDao(),
            stockItemDao = database.stockItemDao(),
            invoiceDao = database.invoiceDao(),
            receiptAllocationDao = database.receiptAllocationDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
            softDelete = softDelete,
        )
        // Built here (M11 Task 9) because the customers graph
        // now consumes customerInvoices for purchase history;
        // Task 10 shell wiring reuses this instance for the
        // invoices feature host.
        invoiceRepository = InvoiceRepository(
            transactionRunner = transactionRunner,
            invoiceDao = database.invoiceDao(),
            invoiceLineDao = database.invoiceLineDao(),
            invoiceSerialDao = database.invoiceSerialDao(),
            invoiceDraftDao = database.invoiceDraftDao(),
            partyDao = database.partyDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
        )
        // Built here (M13 Task 5) so feature wiring (Task 6+)
        // consumes one graph-scoped instance; no UI reads it yet.
        receiptRepository = ReceiptRepository(
            transactionRunner = transactionRunner,
            receiptDao = database.receiptDao(),
            receiptAllocationDao = database.receiptAllocationDao(),
            invoiceDao = database.invoiceDao(),
            invoiceLineDao = database.invoiceLineDao(),
            invoiceSerialDao = database.invoiceSerialDao(),
            partyDao = database.partyDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
        )
        // Built here (M14 Task 9) so the ledgers host consumes one
        // graph-scoped instance; partyRepository is the ctor's LAST
        // parameter (Task 3 note) and is passed explicitly.
        ledgerRepository = LedgerRepository(
            transactionRunner = transactionRunner,
            partyDao = database.partyDao(),
            invoiceDao = database.invoiceDao(),
            receiptDao = database.receiptDao(),
            receiptAllocationDao = database.receiptAllocationDao(),
            partyRepository = partyRepository,
        )
        // Built here (M15 Task 7) so the daybook host consumes one
        // graph-scoped instance over the graph database's voucher
        // DAO (ledger repository single-construction precedent).
        daybookRepository = DaybookRepository(database.voucherDao(), transactionRunner)
        // Built here (M16 Task 6) so the purchase-orders host
        // consumes one graph-scoped instance over the graph
        // database's four PO DAOs (invoiceRepository wiring
        // precedent).
        purchaseOrderRepository = PurchaseOrderRepository(
            transactionRunner = transactionRunner,
            purchaseOrderDao = database.purchaseOrderDao(),
            purchaseOrderItemDao = database.purchaseOrderItemDao(),
            purchaseOrderReceiptDao = database.purchaseOrderReceiptDao(),
            purchaseOrderReceiptItemDao = database.purchaseOrderReceiptItemDao(),
            partyDao = database.partyDao(),
            stockItemDao = database.stockItemDao(),
            stockMovementDao = database.stockMovementDao(),
            voucherDao = database.voucherDao(),
            outboxWriter = outboxWriter,
            clock = WallClock,
        )
        // Built here (M18 Task 8) so the dashboard host, the
        // notification-center host and the bell badge consume ONE
        // graph-scoped notification instance (hoisted from the
        // MainActivity-local construction in Task 6); generation
        // cannot diverge between hosts. The dashboard and search
        // repositories are built alongside for their hosts.
        notificationRepository = DefaultNotificationRepository(database, WallClock)
        dashboardRepository = DefaultDashboardRepository(
            database = database,
            companyPresetRepository = companyPresetRepository,
            presetResolver = presetResolver,
            customPresetDao = customPresetDao,
        )
        globalSearchRepository = DefaultGlobalSearchRepository(database)
        // Built here (M19 Task 11) so the analytics host, the
        // insights host and the dashboard insight sections share
        // ONE graph-scoped analytics repository and dismissal
        // store (dashboard-host consumption precedent); dismissal
        // state cannot diverge between hosts.
        analyticsRepository = DefaultAnalyticsRepository(
            database = database,
            partyRepository = partyRepository,
            itemRepository = itemRepository,
            clock = WallClock,
        )
        dismissedInsightsRepository =
            DefaultDismissedInsightsRepository(database, WallClock)
        // Built here (M15 Task 5) so app start runs the one-time,
        // idempotent voucher backfill through the graph's single
        // transaction runner / outbox writer before routing.
        voucherBackfillRepository = VoucherBackfillRepository(
            transactionRunner,
            outboxWriter,
            WallClock,
        )
        // Built here (M20 Task 5) so the Settings Backup & Restore
        // flows consume one graph-scoped repository; the notice
        // store reuses the shared per-file DataStore registry.
        sessionManager = SessionManager(ElapsedRealtimeClock)
        backupRepository = BackupRepository(
            captureAdminCheck = { sessionManager.adminCheck(::activeRole) },
            context = appContext,
            databaseProvider = databaseProvider,
            keyManager = keyManager,
            hasCompletedOnboarding = onboardingRepository::hasCompletedOnboarding,
            noticeStore = DataStoreBackupNoticeStore(
                sharedDataStore(File(datastoreDir, "shoppi_backup.preferences_pb")),
            ),
            clock = WallClock,
            restartApp = { restartApp() },
        )
        // M22 Task 6: the SDK client is constructed only for a configured
        // build. The session store is the encrypted sync_state row owned by
        // Task 2; same gateway instance feeds auth and the downloader.
        if (cloudConfig.isConfigured) {
            cloudSessionStore = CloudSessionStore(syncStateDao, WallClock)
            val gateway = SupabaseCloudGateway(cloudConfig, cloudSessionStore)
            cloudAuthRepository = CloudAuthRepository(
                gateway,
                cloudSessionStore,
                WallClock,
                cloudConfig,
                // Wave #4 relink guard: only the matching live local company
                // row may relink to the detected cloud company (never replace a
                // different local store). The company-id guard also satisfies
                // the linked-store evidence (cursor-or-company-id) predicate.
                canRelinkLocalStore = { detectedCompanyId ->
                    try {
                        val local = companyDao.getFirstLiveCompany()
                        local != null && local.id == detectedCompanyId
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                },
                // Wave #5: relink heals sign-out-time NULL-stamped outbox ops.
                healNullStampedOutbox = { relinkedCompanyId ->
                    syncOutboxDao.stampNullCompany(relinkedCompanyId)
                },
                activeRelinkUser = { profile ->
                    localUserDao.findByCloudUserId(profile.authUserId)?.let { user ->
                        user.isActive && user.companyId == profile.companyId && user.role == profile.role
                    } == true
                },
                relinkTransaction = { block -> database.withTransaction { block() } },
            )
            cloudDownloader = CloudDownloader(gateway)
            // Link truth is read per call so a sign-out/relink cannot leave a
            // stale company filter on the next pass or on a scheduled trigger.
            val currentCompanyId: suspend () -> String? = {
                syncStateDao.getByKey(CloudSessionStore.KEY_CLOUD_COMPANY_ID)?.value
                    ?.takeIf { it.isNotBlank() }
            }
            // Single post-import bootstrap site (FIRST_RUN + SETTINGS_REPLACE):
            // a failure must never fail a committed import; next pass heals.
            cloudImportRepository = CloudImportRepository(transactionRunner, WallClock) { _, capturedHeadSeq ->
                try {
                    syncEngine.bootstrapCursor(capturedHeadSeq)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    syncStateDao.put(
                        SyncStateEntity(SyncStateKeys.SYNC_LAST_ERROR, "bootstrap", WallClock.nowMillis()),
                    )
                }
                // Seed recurring work here: Application onCreate registers the
                // triggers before init (so schedulingDeps is not yet available),
                // and this is the first moment the imported link is committed.
                try {
                    SyncScheduling.enqueuePeriodic(appContext)
                } catch (_: Exception) {
                    // Best-effort; the next foreground/connectivity trigger retries.
                }
            }
            // T8 fail-loud wiring: every writer/reader seam is a real impl.
            syncEngine = SyncEngine(
                outboxDao = syncOutboxDao,
                syncStateDao = syncStateDao,
                gateway = gateway,
                entityReader = ProductionMasterEntityReader(database),
                hasSession = { cloudSessionStore.load() != null },
                clock = WallClock,
                financialReader = ProductionFinancialEntityReader(database, currentCompanyId),
                financialWriter = ProductionFinancialEntityWriter(database, currentCompanyId),
                mergeWriter = ProductionRoomMergeWriter(database, currentCompanyId),
                hasLocalBusinessRows = { hasLocalBusinessRows(database, currentCompanyId()) },
                // Gate fix SECONDARY: live ack resync of master row_version.
                versionWriter = ProductionMasterVersionWriter(database),
            )
        }
    }

    private fun publishReadyGraph() {
        initialized = true
        publishSyncProvidersIfNeeded()
        syncUiScope.launch { sessionManager.monitorAccount(localUserDao::observeActiveRole) }
    }

    private fun sharedDataStore(file: File): DataStore<Preferences> =
        dataStores.getOrPut(file.absolutePath) {
            PreferenceDataStoreFactory.create(scope = sharedDataStoreScope) { file }
        }

    suspend fun lastUserId(): String? = appSettingDao.getByKey(KEY_LAST_USER_ID)?.value

    suspend fun quickUnlockId(): String? = DeviceIdentity.quickUnlockId(lastUserId(), ::activeRole)

    suspend fun rememberUserId(userId: String) {
        appSettingDao.put(
            AppSettingEntity(
                key = KEY_LAST_USER_ID,
                value = userId,
                updatedAt = WallClock.nowMillis(),
            ),
        )
    }

    /**
     * Forgets the remembered user on sign-out (audit decision D9):
     * the `last_user_id` row is DELETED via [AppSettingDao.deleteByKey],
     * never overwritten with "", so [lastUserId] returns null again
     * instead of an empty string to the biometric stored-user provider.
     * Distinct from the profile-menu Lock, which only locks the session
     * and keeps biometric quick-unlock armed.
     */
    suspend fun forgetLastUserId() {
        appSettingDao.deleteByKey(KEY_LAST_USER_ID)
    }

    /** M22 Task 6 router input: a live (non-tombstoned) company exists. */
    suspend fun hasLiveCompany(): Boolean = companyDao.getFirstLiveCompany() != null

    fun isCloudConfigured(): Boolean = cloudConfig.isConfigured

    /**
     * Seams for the R-PF2 [CloudFlowDependencies] host; :app composes them
     * through a CompositionLocal so :feature:cloud keeps no app dependency.
     * Call only when [isCloudConfigured] is true.
     */
    fun cloudFlowDependencies(): CloudFlowDependencies {
        check(isCloudConfigured()) { "Cloud flow requires a configured build" }
        // M22 T8: public Web Client ID from gitignored local.properties via
        // BuildConfig. Blank default => googleAvailable=false => no button.
        val googleWebClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID
        return CloudFlowDependencies(
            authRepository = cloudAuthRepository,
            downloader = cloudDownloader,
            importRepository = cloudImportRepository,
            passwordHasher = passwordHasher,
            clock = WallClock,
            googleIdTokenProvider = CredentialManagerGoogleIdTokenProvider(
                context = appContext,
                webClientId = googleWebClientId,
            ),
            googleWebClientId = googleWebClientId,
        )
    }

    /**
     * Settings ViewModel factory mirroring the Login/Onboarding/Shell
     * wiring in MainActivity: every seam is a graph accessor. The
     * preset library loads on IO (blocking asset IO) and failures
     * propagate to the ViewModel's loader-failure state; the version
     * and storage seams are measured at runtime (never fabricated).
     */
    fun createSettingsViewModel(
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        initialTab: SettingsTab? = null,
        backupRepository: BackupRepository = this.backupRepository,
    ): SettingsViewModel = SettingsViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { companyDao.getFirstLiveCompany()?.id },
        loadRole = { id ->
            activeRole(id)
        },
        companySettingsRepository = companySettingsRepository,
        reorderDefaultsRepository = reorderDefaultsRepository,
        companyPresetRepository = companyPresetRepository,
        loadPresetLibrary = ::loadPresetLibrary,
        categoryRepository = categoryRepository,
        savedStateHandle = savedStateHandle,
        userRepository = userRepository,
        customPresetRepository = customPresetRepository,
        loadVersionName = ::loadVersionName,
        loadStorageSizeBytes = ::loadStorageSizeBytes,
        initialTab = initialTab,
        backupRepository = backupRepository,
        backupTempFile = {
            File.createTempFile("shoppi-backup-", ".shoppi-backup", appContext.cacheDir)
        },
        // M22 T7: cloud link truth from sync_state + encrypted session via
        // CloudAuthRepository; unconfigured builds report configured=false so
        // the System block stays hidden and no dead entry point is rendered.
        loadCloudLink = {
            CloudLinkSnapshot(
                configured = isCloudConfigured(),
                // Fix round 1 / Important 3: session presence alone means
                // authenticated, not imported. Require the import-written
                // cloud_company_id so a dismissed BlockedChoice cannot render
                // the local company + signer email as a linked pair.
                linked = if (isCloudConfigured()) cloudAuthRepository.isImportedLink() else false,
                status = if (isCloudConfigured()) cloudAuthRepository.linkedCompanyStatus() else null,
                email = if (isCloudConfigured()) cloudAuthRepository.currentUserEmail() else null,
            )
        },
        cloudSignOut = { cloudAuthRepository.signOutForSettings() },
        // M23 T9: every sync seam is a graph accessor (CloudViewModel precedent).
        syncStatus = { syncStatusProvider.snapshot() },
        syncConflicts = { syncStatusProvider.conflicts() },
        syncNow = {
            syncUiScope.launch {
                try {
                    SyncScheduling.enqueueNow(appContext, SyncTrigger.MANUAL).let { }
                } catch (_: Exception) {
                    // Best-effort enqueue; the next trigger retries.
                }
            }.let { }
        },
        retryOp = { opId -> syncEngine.retryOp(opId).let { } },
        discardUpload = { opId -> syncEngine.discardConflict(opId).let { } },
        resolveVersionConflict = { opId -> syncEngine.resolveVersionConflict(opId).let { } },
        openInvoiceRenumber = { invoiceId -> syncRenumberHandler?.invoke(invoiceId).let { } },    )


    /**
     * Analytics ViewModel factory (M19 Task 11), mirroring
     * [createCatalogViewModel]: construction takes only the
     * graph analytics repository and clock; the host pushes
     * company/actor scope and role. The shell scopes the
     * instance to the Analytics nav destination.
     */
    fun createAnalyticsViewModel(): AnalyticsViewModel = AnalyticsViewModel(
        repository = analyticsRepository,
        clock = WallClock,
    )

    /**
     * Insights ViewModel factory (M19 Task 11), mirroring
     * [createAnalyticsViewModel] plus the graph dismissal store,
     * so an insights dismissal persists for the dashboard
     * sections (same store instance) and vice versa.
     */
    fun createInsightsViewModel(): InsightsViewModel = InsightsViewModel(
        repository = analyticsRepository,
        dismissedStore = dismissedInsightsRepository,
        clock = WallClock,
        computationDispatcher = Dispatchers.Default,
    )

    /**
     * Catalog list ViewModel factory (M8 Task 12 shell wiring),
     * mirroring [createSettingsViewModel]: every seam is a graph
     * accessor. The shell scopes the instance to the Stock Catalog
     * nav destination (created in MainActivity's catalog host).
     */
    fun createCatalogViewModel(): CatalogViewModel = CatalogViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { companyDao.getFirstLiveCompany()?.id },
        loadRole = { id ->
            activeRole(id)
        },
        catalogRepository = catalogRepository,
        categoryRepository = categoryRepository,
        customPresetDao = customPresetDao,
        presetResolver = presetResolver,
        itemRepository = itemRepository,
        partyRepository = partyRepository,
    )

    /**
     * Customers ViewModel factory (M10 Task 5): the suspend form
     * resolves the unlocked session actor (company + role, the
     * same plumbing as [createCatalogViewModel]'s session loaders)
     * and fails closed with null while locked or when the user /
     * company row is missing. The shell host resolves the actor
     * once, then creates the ViewModel through the (companyId,
     * role) overload so the instance stays nav-entry scoped.
     */
    suspend fun createCustomersViewModel(): CustomersViewModel? {
        val (companyId, role) = resolveSessionActor() ?: return null
        return createCustomersViewModel(companyId, role)
    }

    fun createCustomersViewModel(companyId: String, role: Role): CustomersViewModel =
        CustomersViewModel(partyRepository, invoiceRepository, companyId, role)

    /**
     * Suppliers ViewModel factory (M10 Task 7), mirroring
     * [createCustomersViewModel]: the suspend form resolves the
     * unlocked session actor (company + role) and fails closed
     * with null while locked or when the user / company row is
     * missing. The shell host resolves the actor once, then
     * creates the ViewModel through the (companyId, role)
     * overload so the instance stays nav-entry scoped.
     */
    suspend fun createSuppliersViewModel(): SuppliersViewModel? {
        val (companyId, role) = resolveSessionActor() ?: return null
        return createSuppliersViewModel(companyId, role)
    }

    fun createSuppliersViewModel(companyId: String, role: Role): SuppliersViewModel =
        SuppliersViewModel(partyRepository, purchaseOrderRepository, companyId, role)

    // No ledger VM factories here (fix round 1, receipts
    // precedent): LedgersNavHost creates its ViewModels per
    // destination from the graph repositories, exactly as
    // ReceiptsNavHost does - AppGraph only builds repositories
    // for the ledgers feature.

    /**
     * Item form ViewModel factory (M8 Task 12): the shell host keys
     * instances by mode so create (with an optional deep-link preset
     * preselect) and edit never share a stale instance.
     */
    fun createItemFormViewModel(mode: ItemFormMode): ItemFormViewModel = ItemFormViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { companyDao.getFirstLiveCompany()?.id },
        loadRole = { id ->
            activeRole(id)
        },
        mode = mode,
        companyPresetRepository = companyPresetRepository,
        itemRepository = itemRepository,
        customPresetRepository = customPresetRepository,
        categoryRepository = categoryRepository,
        reorderDefaultsRepository = reorderDefaultsRepository,
        presetResolver = presetResolver,
        partyRepository = partyRepository,
    )

    /**
     * (companyId, role) for the unlocked session actor, or null when
     * locked / the user row or company is missing. Used by the
     * settings custom-preset editor host, whose suspend callbacks
     * match the catalog editor sheet's seams exactly.
     */
    suspend fun resolveCatalogActor(): Pair<String, Role>? = resolveSessionActor()

    suspend fun activeRole(id: String): Role? =
        DeviceIdentity.activeRole(localUserDao.getById(id))

    suspend fun resolveSessionActor(): Pair<String, Role>? {
        val actor = sessionManager.state.value as? SessionState.Unlocked ?: return null
        val companyId = companyDao.getFirstLiveCompany()?.id ?: return null
        val role = activeRole(actor.userId) ?: return null
        if (sessionManager.state.value !== actor) return null
        return companyId to role
    }

    private fun storeNotReady(): CustomPresetResult.Failure =
        CustomPresetResult.Failure(CatalogFailure.STORAGE, "Store not ready.")

    suspend fun createCustomPresetForCatalogActor(
        input: CustomPresetInput,
    ): CustomPresetResult {
        val (companyId, role) = resolveCatalogActor() ?: return storeNotReady()
        return customPresetRepository.createCustomPreset(companyId, role, input)
    }

    suspend fun cloneCustomPresetForCatalogActor(
        systemKey: String,
        newLabel: String?,
        categoryId: String,
    ): CustomPresetResult {
        val (companyId, role) = resolveCatalogActor() ?: return storeNotReady()
        return customPresetRepository.cloneFromSystem(
            companyId, role, systemKey, newLabel, categoryId,
        )
    }

    suspend fun updateCustomPresetForCatalogActor(
        customId: String,
        patch: CustomPresetPatch,
    ): CustomPresetResult {
        val (companyId, role) = resolveCatalogActor() ?: return storeNotReady()
        return customPresetRepository.updateCustomPreset(companyId, role, customId, patch)
    }

    suspend fun archiveCustomPresetForCatalogActor(customId: String): CustomPresetResult {
        val (companyId, role) = resolveCatalogActor() ?: return storeNotReady()
        return customPresetRepository.archiveCustomPreset(companyId, role, customId)
    }

    suspend fun restoreCustomPresetForCatalogActor(customId: String): CustomPresetResult {
        val (companyId, role) = resolveCatalogActor() ?: return storeNotReady()
        return customPresetRepository.restoreCustomPreset(companyId, role, customId)
    }

    suspend fun loadPresetLibrary(): List<PresetSpineItem> = withContext(Dispatchers.IO) {
        PresetLibrary.load(appContext)
    }

    /**
     * Production restore restart (M20 Task 5 spike): schedule the
     * app's own launch intent (NEW_TASK | CLEAR_TASK) via an inexact
     * RTC AlarmManager alarm ~300 ms out, then exit this process.
     * The alarm survives [Runtime.exit] and relaunches Shoppi fresh
     * over the swapped database. Best-effort: any scheduling failure
     * still exits (the next manual launch opens the restored DB).
     */
    private fun restartApp() {
        try {
            val intent =
                appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
                    ?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    }
            if (intent != null) {
                val pendingIntent = PendingIntent.getActivity(
                    appContext,
                    0,
                    intent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                )
                val alarmManager =
                    appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                alarmManager?.set(
                    AlarmManager.RTC,
                    System.currentTimeMillis() + RESTART_DELAY_MS,
                    pendingIntent,
                )
            }
        } catch (e: Exception) {
            Log.e(APP_GRAPH_TAG, "Failed to schedule app restart")
        }
        Runtime.getRuntime().exit(0)
    }

    /** Measured package version; "" when the package lookup fails. */
    fun loadVersionName(): String = try {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName.orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: PackageManager.NameNotFoundException) {
        ""
    } catch (e: Exception) {
        Log.e(APP_GRAPH_TAG, "Failed to load version name")
        ""
    }

    /**
     * Measured size in bytes of the database file the provider opens
     * (this graph's [databaseName] under the app databases path), or
     * null when the file is missing/unmeasurable — never fabricated.
     */
    suspend fun loadStorageSizeBytes(): Long? = withContext(Dispatchers.IO) {
        try {
            val databaseFile = appContext.getDatabasePath(databaseName)
            if (databaseFile.isFile) {
                databaseFile.length().takeIf { it > 0 }
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_GRAPH_TAG, "Failed to measure database size")
            null
        }
    }

    /**
     * Persisted shell sidebar preference (key shell_sidebar_collapsed
     * in app_settings, mirroring lastUserId). Best-effort: a failed
     * read reports the expanded default and a failed write is dropped,
     * so a storage fault never breaks shell routing.
     */
    suspend fun shellSidebarCollapsed(): Boolean = try {
        appSettingDao.getByKey(KEY_SHELL_SIDEBAR_COLLAPSED)?.value == "true"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(APP_GRAPH_TAG, "Failed to load sidebar preference")
        false
    }

    suspend fun rememberShellSidebarCollapsed(collapsed: Boolean) {
        try {
            appSettingDao.put(
                AppSettingEntity(
                    key = KEY_SHELL_SIDEBAR_COLLAPSED,
                    value = collapsed.toString(),
                    updatedAt = WallClock.nowMillis(),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(APP_GRAPH_TAG, "Failed to save sidebar preference")
        }
    }

    private companion object {
        const val APP_GRAPH_TAG = "ShoppiAppGraph"
        const val KEY_LAST_USER_ID = DeviceIdentity.LAST_USER
        const val RESTART_DELAY_MS = 300L
        const val KEY_SHELL_SIDEBAR_COLLAPSED = "shell_sidebar_collapsed"

        // Guards init() and the DataStore registry below. DataStore
        // allows only one active instance per file, so stores are
        // shared per path if several graphs ever target the same file.
        val initMutex = Mutex()
        val sharedDataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStores = mutableMapOf<String, DataStore<Preferences>>()
    }
}

private val processGraphLock = Any()
@Volatile private var processGraphInstance: AppGraph? = null

/**
 * Wave #5 headless WorkManager fix: the process-wide [AppGraph] singleton used
 * by BOTH Application.onCreate (which initializes it so [com.shoppi.app.sync.SyncGraph]
 * providers are live without any Activity) and MainActivity (which reuses the
 * same instance; init() is mutex-guarded and idempotent).
 */
fun processAppGraph(context: Context): AppGraph = synchronized(processGraphLock) {
    processGraphInstance ?: AppGraph(context.applicationContext).also { processGraphInstance = it }
}

suspend fun initializeProcessAppGraph(context: Context): AppGraph =
    processAppGraph(context).init(allowFirstInstall = false)

/** Test seam: forget the process graph (never closes an already-open database). */
internal fun resetProcessAppGraphForTests() {
    synchronized(processGraphLock) { processGraphInstance = null }
}
