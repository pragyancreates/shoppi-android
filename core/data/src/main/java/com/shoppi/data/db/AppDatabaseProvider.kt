package com.shoppi.data.db

import android.content.Context
import com.shoppi.data.cloud.sync.StoreSync
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.ShoppiDatabaseFactory
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

class AppDatabaseProvider(
    context: Context,
    private val keyManager: DatabaseKeyManager,
    val databaseName: String = "shoppi.db",
    private val requireRestartAfterInstall: Boolean = false,
    private val allowFirstInstall: Boolean = true,
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var cachedDatabase: ShoppiDatabase? = null
    private var ownership: Closeable? = null
    private var activeUsers = 0
    private var retiring = false

    @Volatile internal var beforeReturnDatabaseHookForTest: ((ShoppiDatabase) -> Unit)? = null
    internal var interrupt: ((Boundary) -> Unit)? = null

    fun databaseFile(): File = appContext.getDatabasePath(databaseName)
    fun restoreMarkerFile(): File = File(databaseFile().path + ".restore-marker")
    fun rollbackFile(suffix: String = ""): File = File(databaseFile().path + ".rollback" + suffix)
    private val journal by lazy {
        RestoreJournal(databaseFile(), restoreMarkerFile(), rollbackFile()) { interrupt?.invoke(it) }
    }

    private fun ready() = !retiring && ownership != null && cachedDatabase?.isOpen == true &&
        journal.clean() && databaseFile().length() > 0

    suspend fun availableForSync(): Boolean = mutex.withLock { ready() }

    /** Pin the open store for sync and raw snapshot reads. Do not hold the
     * provider mutex across a pass: transactions re-enter database(). */
    suspend fun <T> withStoreAccess(block: suspend () -> T): T? {
        mutex.withLock {
            if (!ready()) return null
            activeUsers++
        }
        return try {
            block()
        } finally {
            withContext(NonCancellable) { mutex.withLock { activeUsers-- } }
        }
    }

    private suspend fun <T> owned(block: suspend () -> T): T = mutex.withLock {
        check(!retiring) { "Database restart required" }
        if (ownership == null) ownership = checkNotNull(StoreLock.acquire(databaseFile())) {
            "Database in use by another provider"
        }
        try {
            block()
        } finally {
            if (cachedDatabase == null) release()
        }
    }

    private fun release() {
        val lock = ownership
        ownership = null
        lock?.close()
    }

    suspend fun database(): ShoppiDatabase = withContext(Dispatchers.IO) {
        owned {
            val db = cachedDatabase?.also { check(ready()) }
                ?: openLocked().also { cachedDatabase = it }
            beforeReturnDatabaseHookForTest?.invoke(db)
            db
        }
    }

    private suspend fun openLocked(): ShoppiDatabase {
        val live = databaseFile()
        val recovering = restoreMarkerFile().exists()
        if (recovering) {
            val key = keyManager.existingKey()
            journal.recover(key) {
                val probe = ShoppiDatabaseFactory.create(appContext, key.copyOf(), databaseName)
                try {
                    checkNotNull(probe.companyDao().getFirstLiveCompany())
                    RecoveryValidator.checkpoint(probe)
                } finally {
                    probe.close()
                }
            }
        }
        check(journal.clean()) { "Unresolved rollback" }
        val firstInstall = !live.exists()
        val key = if (firstInstall) {
            check(allowFirstInstall && !recovering && journal.pristine() && !journal.wasOpened()) {
                "Explicit recovery required"
            }
            keyManager.createFirstInstallKey()
        } else {
            check(live.isFile && live.length() > 0) { "Empty database" }
            keyManager.existingKey()
        }
        val opened = ShoppiDatabaseFactory.create(appContext, key, databaseName)
        try {
            // Materialize before caching: worker eligibility cannot precede the first read.
            val company = opened.companyDao().getFirstLiveCompany()
            if (recovering) checkNotNull(company)
            journal.rememberStore()
            return opened
        } catch (failure: Throwable) {
            opened.close()
            throw failure
        }
    }

    internal suspend fun keyForVerifiedImport(): ByteArray = owned {
        check(journal.clean())
        if (journal.pristine()) keyManager.getOrCreateKey() else keyManager.existingKey()
    }

    internal suspend fun installCandidate(
        candidate: File,
        digest: String,
        authorize: suspend () -> Unit = {},
        afterClose: () -> Unit,
    ) =
        StoreSync.restoreStore { closed ->
            owned {
                check(journal.clean())
                val key = keyManager.existingKey()
                authorize()
                closeLocked()
                closed()
                retiring = requireRestartAfterInstall
                afterClose()
                journal.install(candidate, digest, key)
            }
        }

    private fun closeLocked() {
        check(activeUsers == 0) { "Database in use" }
        cachedDatabase?.let {
            if (it.isOpen) RecoveryValidator.checkpoint(it)
            it.close()
            cachedDatabase = null
        }
    }

    suspend fun closeForRestore() = withContext(Dispatchers.IO) {
        StoreSync.restoreStore { closed ->
            mutex.withLock {
                if (cachedDatabase != null) {
                    closeLocked()
                    closed()
                }
                release()
            }
        }
    }
}
