package com.shoppi.data.db

import android.content.Context
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.ShoppiDatabaseFactory
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class AppDatabaseProvider(
    context: Context,
    private val keyManager: DatabaseKeyManager,
    val databaseName: String = DEFAULT_DATABASE_NAME,
) {

    private val appContext: Context = context.applicationContext
    private val mutex = Mutex()

    @Volatile
    private var cachedDatabase: ShoppiDatabase? = null

    /**
     * Test-only hook invoked under [mutex] immediately before a handle is
     * returned, so a test can observe the handle at hand-off (a plain
     * post-return isOpen check is racy: a concurrent close may legitimately
     * close the handle right after it was handed over).
     */
    @Volatile
    internal var beforeReturnDatabaseHookForTest: ((ShoppiDatabase) -> Unit)? = null

    /**
     * Both the cache read and [closeForRestore] take [mutex], so a caller is
     * never handed a handle that is being closed concurrently.
     */
    suspend fun database(): ShoppiDatabase = mutex.withLock {
        val db = cachedDatabase ?: createWithRecoveryLocked()
        beforeReturnDatabaseHookForTest?.invoke(db)
        db
    }

    fun databaseFile(): File = appContext.getDatabasePath(databaseName)

    /** Restore marker beside the live DB (M20 Task 4): shoppi.db.restore-marker. */
    fun restoreMarkerFile(): File = File(databasesDir(), databaseName + RESTORE_MARKER_SUFFIX)

    /** Rollback file beside the live DB: shoppi.db.rollback plus sidecar suffix. */
    fun rollbackFile(suffix: String = ""): File = File(databasesDir(), databaseName + ROLLBACK_SUFFIX + suffix)

    private fun databasesDir(): File =
        databaseFile().parentFile ?: File(appContext.filesDir, "databases")

    private fun liveFile(suffix: String): File = File(databaseFile().path + suffix)

    /**
     * First-open startup recovery (spec 5.3 step 6, M20 Task 4), run under
     * [mutex] on a cache miss. The restore marker is authoritative until a
     * replacement database has been opened AND sanity-read successfully:
     * neither a failed reinstatement nor cancellation may clear it.
     *
     * - No marker: today's behaviour (plain create + cache).
     * - Marker + live missing: the rollback is the only copy of the data; if
     *   it cannot be reinstated, fail with the marker left in place. Otherwise
     *   open + sanity-read without clearing the marker, then delete marker +
     *   rollback and cache only on success.
     * - Marker + live present: open + sanity-read; on success delete marker +
     *   rollback and cache. On failure close the handle, reinstate the rollback
     *   (or delete the corrupt live files when there is no rollback main file)
     *   WITHOUT deleting the marker, then retry open + sanity once. Second
     *   failure propagates with marker and rollback intact.
     *
     * CancellationException always propagates with the marker left in place.
     * Closing an open handle is synchronous and therefore unaffected by the
     * coroutine's cancelled state; marker/rollback deletion is never wrapped
     * in NonCancellable and only ever runs after a proven-good sanity read.
     */
    private suspend fun createWithRecoveryLocked(): ShoppiDatabase {
        val marker = restoreMarkerFile()
        if (!marker.exists()) {
            return createDatabaseLocked().also { cachedDatabase = it }
        }
        if (!databaseFile().exists()) {
            if (!reinstateRollbackBestEffort()) {
                throw IllegalStateException("Restore rollback unavailable")
            }
            return openProvenLocked()
        }

        return try {
            openProvenLocked()
        } catch (e: CancellationException) {
            // CancellationException is an Exception: catch it first so no
            // reinstatement/retry runs and the marker stays put.
            throw e
        } catch (e: Exception) {
            // Keep the marker: a failed retry must not lose the restore signal.
            if (rollbackFile("").exists()) {
                reinstateRollbackBestEffort()
            } else {
                deleteLiveFilesBestEffort()
            }
            try {
                openProvenLocked()
            } catch (retryCancellation: CancellationException) {
                throw retryCancellation
            } catch (retryFailure: Exception) {
                // Second failure: leave marker (and rollback) in place.
                throw retryFailure
            }
        }
    }

    /**
     * Open the live DB and sanity-read it. Only a proven-good handle is cached,
     * and only then are the marker and rollback cleared. Any failure closes an
     * open handle and propagates without touching the marker.
     */
    private suspend fun openProvenLocked(): ShoppiDatabase {
        var opened: ShoppiDatabase? = null
        try {
            val created = createDatabaseLocked()
            opened = created
            created.companyDao().getFirstLiveCompany()
            deleteMarkerBestEffort()
            deleteRollbackBestEffort()
            cachedDatabase = created
            return created
        } catch (e: CancellationException) {
            closeQuietly(opened)
            throw e
        } catch (e: Exception) {
            closeQuietly(opened)
            throw e
        }
    }

    private suspend fun createDatabaseLocked(): ShoppiDatabase =
        ShoppiDatabaseFactory.create(
            appContext,
            keyManager.getOrCreateKey(),
            databaseName,
        )

    /**
     * Copy each rollback file back over its live counterpart. The rollback is
     * deliberately NOT consumed: a failed open/retry must still have the old
     * DB available. Returns true only when the main rollback file existed and
     * was copied successfully.
     */
    private fun reinstateRollbackBestEffort(): Boolean {
        var mainReinstated = false
        for (suffix in FILE_SUFFIXES) {
            val rollback = rollbackFile(suffix)
            if (!rollback.exists()) continue
            try {
                val live = liveFile(suffix)
                live.parentFile?.mkdirs()
                if (live.exists() && !live.delete()) {
                    if (suffix.isEmpty()) mainReinstated = false
                    continue
                }
                rollback.inputStream().use { input ->
                    live.outputStream().use { out -> input.copyTo(out) }
                }
                if (suffix.isEmpty()) mainReinstated = true
            } catch (_: Exception) {
                if (suffix.isEmpty()) mainReinstated = false
            }
        }
        return mainReinstated
    }

    private fun deleteLiveFilesBestEffort() {
        for (suffix in FILE_SUFFIXES) {
            try {
                liveFile(suffix).delete()
            } catch (_: Exception) {
                // Best-effort corrupt-live cleanup before the retry create.
            }
        }
    }

    private fun deleteRollbackBestEffort() {
        for (suffix in FILE_SUFFIXES) {
            try {
                rollbackFile(suffix).delete()
            } catch (_: Exception) {
                // Best-effort cleanup after a successful sanity read.
            }
        }
    }

    private fun deleteMarkerBestEffort() {
        try {
            restoreMarkerFile().delete()
        } catch (_: Exception) {
            // Best-effort marker cleanup.
        }
    }

    private fun closeQuietly(database: ShoppiDatabase?) {
        try {
            database?.close()
        } catch (_: Exception) {
            // Best-effort close before file reinstatement.
        }
    }

    /**
     * Close and forget the cached database (M20 restore swap, Task 4):
     * after this call the next [database] builds a fresh instance over
     * whatever file is then on disk. Mutex-guarded against [database].
     */
    suspend fun closeForRestore() = com.shoppi.data.cloud.sync.StoreSync.changeLink(restore = true) {
        mutex.withLock {
            cachedDatabase?.close()
            cachedDatabase = null
        }
    }

    private companion object {
        const val DEFAULT_DATABASE_NAME = "shoppi.db"
        const val RESTORE_MARKER_SUFFIX = ".restore-marker"
        const val ROLLBACK_SUFFIX = ".rollback"
        val FILE_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
    }
}
