package com.shoppi.data.db

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.ShoppiDatabaseFactory
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class AppDatabaseProvider(
    context: Context,
    private val keyManager: DatabaseKeyManager,
    val databaseName: String = "shoppi.db",
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()

    @Volatile
    private var cachedDatabase: ShoppiDatabase? = null

    @Volatile
    internal var beforeReturnDatabaseHookForTest: ((ShoppiDatabase) -> Unit)? = null

    fun databaseFile(): File = appContext.getDatabasePath(databaseName)
    fun restoreMarkerFile(): File = File(databaseFile().path + ".restore-marker")
    fun rollbackFile(suffix: String = ""): File = File(databaseFile().path + ".rollback" + suffix)

    suspend fun availableForSync(): Boolean = mutex.withLock {
        cachedDatabase != null && !restoreMarkerFile().exists() && databaseFile().isFile
    }

    suspend fun database(): ShoppiDatabase = mutex.withLock {
        val db = cachedDatabase?.also { check(!restoreMarkerFile().exists()) }
            ?: openLocked().also { cachedDatabase = it }
        beforeReturnDatabaseHookForTest?.invoke(db)
        db
    }

    private suspend fun openLocked(): ShoppiDatabase {
        val live = databaseFile()
        val marker = restoreMarkerFile()
        if (!marker.exists()) {
            check((sidecars + "").none { rollbackFile(it).exists() }) { "Unresolved rollback" }
            if (live.exists()) {
                check(live.isFile && live.length() > 0) { "Empty database" }
                return ShoppiDatabaseFactory.create(appContext, keyManager.existingKey(), databaseName)
            }
            check(sidecars.none { File(live.path + it).exists() })
            val fresh = ShoppiDatabaseFactory.create(appContext, keyManager.createFirstInstallKey(), databaseName)
            try {
                // Room is lazy. Materialize the first store before handing out
                // a handle so a normal close cannot leave just the new key.
                fresh.companyDao().getFirstLiveCompany()
                return fresh
            } catch (failure: Throwable) {
                fresh.close()
                throw failure
            }
        }

        val key = keyManager.existingKey()
        // Empty markers predate candidate digests. Never infer corruption from
        // an exception: only an absent or sub-page main can select rollback.
        check(marker.isFile && marker.length() in listOf(0L, 64L))
        val expected = marker.readText()
        val rollback = rollbackFile()
        if (!live.exists() || (expected.isEmpty() && live.isFile && live.length() in 1L..511L)) {
            check(sidecars.none { File(live.path + it).exists() })
            val digest = RecoveryValidator.closedDigest(rollback)
            RecoveryValidator.revalidate(rollback, key, digest)
            val stage = File.createTempFile("rollback-", ".db", live.parentFile)
            try {
                rollback.inputStream().use { input ->
                    stage.outputStream().use { output ->
                        input.copyTo(output)
                        output.fd.sync()
                    }
                }
                check(RecoveryValidator.closedDigest(stage) == digest)
                currentCoroutineContext().ensureActive()
                Os.rename(stage.path, live.path)
                syncDirectory()
            } finally {
                stage.delete()
            }
            check(RecoveryValidator.closedDigest(live) == digest)
        } else {
            RecoveryValidator.revalidate(live, key, expected.ifEmpty { RecoveryValidator.closedDigest(live) })
        }

        val opened = ShoppiDatabaseFactory.create(appContext, key, databaseName)
        try {
            checkNotNull(opened.companyDao().getFirstLiveCompany())
            currentCoroutineContext().ensureActive()
            for (suffix in sidecars + "") {
                val file = rollbackFile(suffix)
                if (file.exists()) check(file.delete())
            }
            syncDirectory()
            check(marker.delete())
            syncDirectory()
            return opened
        } catch (failure: Throwable) {
            opened.close()
            throw failure
        }
    }

    private fun syncDirectory() {
        val directory = Os.open(databaseFile().parent!!, OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(directory)
        } finally {
            Os.close(directory)
        }
    }

    // Drain sync before taking the provider lock for either restore entry point.
    private suspend fun withRestoreLock(action: () -> Unit) =
        com.shoppi.data.cloud.sync.StoreSync.changeLink(restore = true) {
            mutex.withLock { action() }
        }

    /** Keep graph and worker opens outside the entire in-process swap. */
    internal suspend fun installCandidate(candidate: File, digest: String, afterClose: () -> Unit) = withRestoreLock {
        val marker = restoreMarkerFile()
        check(!marker.exists() && (sidecars + "").none { rollbackFile(it).exists() })
        closeLocked()
        afterClose()
        val live = databaseFile()
        check(RecoveryValidator.closedDigest(candidate) == digest)
        if (live.exists()) RecoveryValidator.closedDigest(live)
        check(sidecars.none { File(live.path + it).exists() })
        marker.parentFile?.mkdirs()
        check(marker.createNewFile())
        syncDirectory()
        if (live.exists()) {
            Os.rename(live.path, rollbackFile().path)
            syncDirectory()
        }
        marker.outputStream().use {
            it.write(digest.toByteArray())
            it.fd.sync()
        }
        Os.rename(candidate.path, live.path)
        syncDirectory()
    }

    private fun closeLocked() {
        cachedDatabase?.let {
            if (it.isOpen) RecoveryValidator.checkpoint(it)
            it.close()
            cachedDatabase = null
        }
    }

    suspend fun closeForRestore() = withRestoreLock { closeLocked() }

    private val sidecars = listOf("-wal", "-shm", "-journal")
}
