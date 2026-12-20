package com.shoppi.data.backup

import android.content.Context
import android.os.StatFs
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.ShoppiDatabaseFactory
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.backup.BACKUP_FORMAT_VERSION
import com.shoppi.model.backup.BackupManifest
import com.shoppi.model.backup.BackupManifestJson
import com.shoppi.model.backup.SHOPPI_CURRENT_SCHEMA_VERSION
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Backup-domain bound on the uncompressed database payload of a backup ZIP.
 * Single source shared by inspect/verify here and the first-run restore pick
 * copy in :feature:onboarding. Settings restore accepts these same files
 * without a separate per-screen cap, so no CSV/file-picker limit applies.
 */
const val MAX_BACKUP_DATABASE_BYTES: Long = 1L * 1024 * 1024 * 1024

/**
 * Manual backup export/restore (M20 Tasks 2-4, same file grows): Task 2
 * lands export, Task 3 lands inspect/verify alongside it; install (Task 4)
 * appends next.
 *
 * Export mechanics are builder-owned (spec §9) and pinned by device spike
 * (BackupExportTest, 2026-12-16, SQLCipher Android 4.21.0):
 * - WAL checkpoint must run OUTSIDE any transaction: inside BEGIN EXCLUSIVE
 *   / IMMEDIATE / a Room transaction it throws SQLITE_LOCKED (code 6).
 * - sqlcipher_export does not copy user_version (snapshot reads 0), so the
 *   live main.user_version is stamped onto the snapshot before DETACH.
 * - Room's pooled openHelper connection is unreliable for ATTACH-scoped
 *   statements (first-attach IllegalStateException; cross-connection
 *   "unknown database backup" under concurrent writers), so export runs on
 *   a dedicated raw SQLCipher connection keyed with the device key, under
 *   BEGIN EXCLUSIVE, COMMIT before DETACH (DETACH inside the transaction
 *   fails "database backup is locked").
 * - Snapshot creation retries up to [MAX_SNAPSHOT_ATTEMPTS] with a fresh
 *   temp file per attempt (a reused destination fails export with
 *   "table already exists"); CancellationException is never retried.
 * Passphrases live only in locals: never logged, never persisted.
 */
class BackupRepository(
    private val context: Context,
    private val databaseProvider: AppDatabaseProvider,
    private val keyManager: DatabaseKeyManager,
    private val hasCompletedOnboarding: suspend () -> Boolean,
    private val noticeStore: BackupNoticeStore,
    private val clock: Clock,
    private val restartApp: () -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /**
     * Free-space probe seam (R2): available bytes on [context]'s cache
     * volume by default; tests override to force the low-storage refusal.
     */
    internal var freeSpaceBytes: (File) -> Long = { dir -> StatFs(dir.absolutePath).availableBytes }

    /**
     * Post-close failure injection seam (M20 T4 R3): invoked immediately
     * after [AppDatabaseProvider.closeForRestore] and before any file
     * moves. Tests use it to delete the candidate so the swap move fails
     * post-close; production code never sets it.
     */
    internal var afterCloseHookForTest: (() -> Unit)? = null

    /**
     * Export a passphrase-encrypted backup ZIP ([manifest.json] +
     * [shoppi.db]) to [destFile], creating parent directories. The caller
     * owns streaming the result onward (SAF) and deleting [destFile].
     *
     * @throws com.shoppi.data.user.PermissionDeniedException for non-admin roles.
     * @throws BackupException.NoLiveCompany when no live company exists.
     */
    suspend fun exportBackup(role: Role, passphrase: String, destFile: File): BackupManifest {
        RolePermissions.require(role, Permission.BACKUP_RESTORE)
        return withContext(ioDispatcher) {
            val database = databaseProvider.database()
            val (companyId, companyName) = readLiveCompany(database)
                ?: throw BackupException.NoLiveCompany
            val snapshot = createSnapshot(passphrase)
            try {
                val (sha256Hex, dbBytes) = hashAndSize(snapshot.file)
                val manifest = BackupManifest(
                    createdAtEpochMillis = clock.nowMillis(),
                    schemaVersion = snapshot.schemaVersion,
                    companyId = companyId,
                    companyName = companyName,
                    appVersionName = null,
                    dbBytes = dbBytes,
                    sha256Hex = sha256Hex,
                )
                currentCoroutineContext().ensureActive()
                writeZip(destFile, manifest, snapshot.file)
                manifest
            } finally {
                deleteSnapshotFiles(snapshot.file)
            }
        }
    }

    /**
     * Verify a picked backup ZIP and extract its database to a candidate
     * file the caller owns (delete via [discardCandidate]); the picked ZIP
     * itself is never deleted. Verification order (pinned, M20 T3):
     * ZIP open + entries present -> bounded manifest extraction (<= 64 KiB)
     * -> manifest decode plus
     * format / dbBytes / sha validation -> free-space preflight with addExact
     * (before any db extraction or passphrase open) -> bounded db extraction
     * with running size check vs manifest dbBytes + SHA-256 check
     * -> raw read-only SQLCipher open with [passphrase], `user_version`
     * range check, `PRAGMA integrity_check` (first row must be "ok"),
     * live-company read. The returned schemaVersion comes
     * from the candidate FILE (manifest is untrusted; a manifest
     * schemaVersion mismatch is not fatal because the SHA check above
     * already binds payload integrity) and createdAt from the manifest.
     * On any failure the extracted candidate (and manifest temp) are
     * deleted and the live database is untouched; this never restarts.
     *
     * Open/read failures while proving the passphrase (raw open or the
     * first `PRAGMA user_version` read) map to
     * [BackupException.WrongPassphrase] -- SQLCipher reports both a wrong
     * key and a non-SQLCipher/plain payload that way ("not a database");
     * both pinned by BackupInspectTest. Failures after a successful
     * version read (integrity check, missing company table/row) map to
     * [BackupException.InvalidBackup] (or [BackupException.SchemaTooNew]
     * for an out-of-range version), never to WrongPassphrase.
     */
    suspend fun inspectBackup(pickedFile: File, passphrase: String): VerifiedBackup =
        withContext(ioDispatcher) {
            val uuid = UUID.randomUUID().toString()
            val candidateFile = File(context.cacheDir, CANDIDATE_PREFIX + uuid + ".db")
            val manifestTemp = File(context.cacheDir, CANDIDATE_PREFIX + uuid + MANIFEST_TEMP_SUFFIX)
            var verified = false
            try {
                val liveFile = databaseProvider.databaseFile()
                val liveBytes = if (liveFile.exists()) liveFile.length() else 0L
                val manifest = extractAndVerifyContainer(pickedFile, candidateFile, manifestTemp, liveBytes)
                val result = verifyCandidate(candidateFile, passphrase, manifest)
                verified = true
                result
            } finally {
                try {
                    manifestTemp.delete()
                } catch (_: Exception) {
                    // Best-effort manifest temp cleanup.
                }
                if (!verified) deleteCandidateFiles(candidateFile)
            }
        }

    /** Delete the verified candidate file (and its sidecars); idempotent. */
    fun discardCandidate(verified: VerifiedBackup) {
        deleteCandidateFiles(verified.candidateFile)
    }

    /** One-shot post-close restore-failure notice (read + cleared). */
    suspend fun consumePendingRestoreNotice(): String? = noticeStore.consume()

    /**
     * Install a verified backup (M20 T4, spec 5.3 phase 2 steps 1-7):
     * actor guard -> device key -> rekey candidate to the raw device key
     * -> proof-open via Room (migrations run on the candidate) -> write
     * marker -> close provider -> move live to rollback -> move candidate
     * into place -> restart. Pre-close failures throw typed errors with
     * live data untouched and no restart; any failure after close
     * reinstates rollback best-effort, saves [RESTORE_FAILED_NOTICE],
     * restarts and returns INSTALLED_RESTARTING (never throws post-close).
     * CancellationException propagates pre-close only.
     */
    suspend fun installVerifiedBackup(
        verified: VerifiedBackup,
        passphrase: String,
        actorRole: Role?,
    ): InstallOutcome = withContext(ioDispatcher) {
        if (actorRole != null) {
            RolePermissions.require(actorRole, Permission.BACKUP_RESTORE)
        } else if (hasCompletedOnboarding()) {
            throw BackupException.InvalidBackup()
        }
        currentCoroutineContext().ensureActive()
        val deviceKey = keyManager.getOrCreateKey()
        currentCoroutineContext().ensureActive()
        rekeyCandidate(verified.candidateFile, passphrase, deviceKey)
        currentCoroutineContext().ensureActive()
        proofOpenCandidate(verified, deviceKey)
        currentCoroutineContext().ensureActive()
        writeRestoreMarker()
        var closed = false
        try {
            databaseProvider.closeForRestore()
            closed = true
            afterCloseHookForTest?.invoke()
            moveLiveToRollback()
            moveStrict(verified.candidateFile, databaseProvider.databaseFile())
            val livePath = databaseProvider.databaseFile().path
            File(livePath + "-wal").delete()
            File(livePath + "-shm").delete()
            deleteCandidateFiles(verified.candidateFile)
        } catch (e: CancellationException) {
            if (!closed) throw e
            return@withContext handlePostCloseFailure()
        } catch (e: Exception) {
            if (!closed) throw e
            return@withContext handlePostCloseFailure()
        }
        try {
            restartApp()
        } catch (_: Exception) {
            // Restart seam is best-effort once the swap has completed.
        }
        InstallOutcome.INSTALLED_RESTARTING
    }

    private suspend fun handlePostCloseFailure(): InstallOutcome = withContext(NonCancellable) {
        reinstateRollbackBestEffort()
        try {
            noticeStore.save(RESTORE_FAILED_NOTICE)
        } catch (_: Exception) {
            // Best-effort notice; the relaunch still happens.
        }
        try {
            restartApp()
        } catch (_: Exception) {
            // Best-effort restart seam on the failure path.
        }
        InstallOutcome.INSTALLED_RESTARTING
    }

    /**
     * Rekey the passphrase-keyed candidate to this device's key.
     * Spike-pinned form (SQLCipher Android 4.21.0, Task 4): the brief's
     * expected PRAGMA rekey = "x'<hex>'" was disproven on device — it
     * yields a raw-key file openable only via the x'<hex>' TEXT form,
     * whereas ShoppiDatabaseFactory/provider open with the 32 key BYTES
     * (zetetic byte[] segment, sqlite3 key/rekey over the raw bytes).
     * SQLiteDatabase.changePassword(ByteArray) is the matching primitive:
     * after it, byte[] opens succeed and the backup passphrase fails.
     * Open failure maps to WrongPassphrase; rekey failure to InvalidBackup.
     */
    private fun rekeyCandidate(candidateFile: File, passphrase: String, deviceKey: ByteArray) {
        System.loadLibrary("sqlcipher")
        val raw = try {
            SQLiteDatabase.openDatabase(
                candidateFile.absolutePath, passphrase, null, SQLiteDatabase.OPEN_READWRITE, null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BackupException.WrongPassphrase
        }
        try {
            raw.changePassword(deviceKey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException.InvalidBackup()
        } finally {
            try {
                raw.close()
            } catch (_: Exception) {
                // Best-effort close of the dedicated connection.
            }
        }
    }

    /**
     * Proof-open the rekeyed candidate by absolute path as the Room
     * database name (temp-name spike, Task 4): migrations run on the
     * candidate in place, then the verified company row must exist with
     * onboardingCompletedAt set (OnboardingRepository predicate, narrowed
     * to the verified company via CompanyDao.getById).
     */
    private suspend fun proofOpenCandidate(verified: VerifiedBackup, deviceKey: ByteArray) {
        currentCoroutineContext().ensureActive()
        val proofDb = ShoppiDatabaseFactory.create(context, deviceKey, verified.candidateFile.absolutePath)
        try {
            val company = proofDb.companyDao().getById(verified.companyId)
            if (company == null || company.onboardingCompletedAt == null) {
                throw BackupException.InvalidBackup()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException.InvalidBackup()
        } finally {
            try {
                proofDb.close()
            } catch (_: Exception) {
                // Best-effort close of the proof database.
            }
        }
        currentCoroutineContext().ensureActive()
    }

    private fun writeRestoreMarker() {
        val marker = databaseProvider.restoreMarkerFile()
        marker.parentFile?.mkdirs()
        marker.outputStream().use { }
    }

    private fun moveLiveToRollback() {
        val livePath = databaseProvider.databaseFile().path
        for (suffix in FILE_SUFFIXES) {
            val src = File(livePath + suffix)
            if (src.exists()) moveStrict(src, databaseProvider.rollbackFile(suffix))
        }
    }

    private fun moveStrict(src: File, dest: File) {
        if (!src.exists()) throw IOException("Restore source file is missing")
        dest.parentFile?.mkdirs()
        if (dest.exists()) dest.delete()
        if (src.renameTo(dest)) return
        src.inputStream().use { input -> dest.outputStream().use { out -> input.copyTo(out) } }
        if (!src.delete()) throw IOException("Restore move cleanup failed")
    }

    private fun reinstateRollbackBestEffort() {
        val livePath = databaseProvider.databaseFile().path
        for (suffix in FILE_SUFFIXES) {
            try {
                val rollback = databaseProvider.rollbackFile(suffix)
                if (!rollback.exists()) continue
                val live = File(livePath + suffix)
                live.parentFile?.mkdirs()
                live.delete()
                if (!rollback.renameTo(live)) {
                    rollback.inputStream().use { input ->
                        live.outputStream().use { out -> input.copyTo(out) }
                    }
                    rollback.delete()
                }
            } catch (_: Exception) {
                // Best-effort reinstatement; startup recovery retries next launch.
            }
        }
    }

    private suspend fun extractAndVerifyContainer(
        pickedFile: File,
        candidateFile: File,
        manifestTemp: File,
        liveBytes: Long,
    ): BackupManifest {
        try {
            ZipFile(pickedFile).use { zip ->
                val manifestEntry = zip.getEntry(MANIFEST_ENTRY)
                    ?: throw BackupException.InvalidBackup()
                val dbEntry = zip.getEntry(DATABASE_ENTRY)
                    ?: throw BackupException.InvalidBackup()
                extractBounded(zip, manifestEntry, manifestTemp, MAX_MANIFEST_BYTES)
                val manifest = try {
                    BackupManifestJson.decodeFromString(
                        BackupManifest.serializer(),
                        manifestTemp.readText(Charsets.UTF_8),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw BackupException.InvalidBackup()
                }
                if (manifest.formatVersion != BACKUP_FORMAT_VERSION) {
                    throw BackupException.FormatTooNew
                }
                if (manifest.dbBytes !in 1..MAX_BACKUP_DATABASE_BYTES) {
                    throw BackupException.InvalidBackup()
                }
                if (!SHA256_HEX.matches(manifest.sha256Hex)) {
                    throw BackupException.InvalidBackup()
                }
                // Overlap-safe sizing: live + incoming must fit the cache
                // volume. Reject overflow explicitly instead of wrapping to
                // a small (passing) value before any db bytes are extracted.
                val requiredBytes = try {
                    Math.addExact(manifest.dbBytes, liveBytes)
                } catch (e: ArithmeticException) {
                    throw BackupException.InvalidBackup()
                }
                if (freeSpaceBytes(context.cacheDir) < requiredBytes) {
                    throw BackupException.LowStorage
                }
                val count = extractBounded(zip, dbEntry, candidateFile, manifest.dbBytes)
                if (count != manifest.dbBytes) throw BackupException.InvalidBackup()
                val (sha256Hex, _) = hashAndSize(candidateFile)
                if (!sha256Hex.equals(manifest.sha256Hex, ignoreCase = true)) {
                    throw BackupException.InvalidBackup()
                }
                return manifest
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException.InvalidBackup()
        }
    }

    /**
     * Stream one ZIP entry into [dest], refusing both a declared size above
     * [limitBytes] and an actual byte count that crosses the bound mid-stream.
     * Returns the number of bytes written. Cancellation is checked per chunk
     * and propagated; other failures are mapped by [extractAndVerifyContainer].
     */
    private suspend fun extractBounded(
        zip: ZipFile,
        entry: ZipEntry,
        dest: File,
        limitBytes: Long,
    ): Long {
        if (entry.size > limitBytes) throw BackupException.InvalidBackup()
        var count = 0L
        zip.getInputStream(entry).use { input ->
            BufferedOutputStream(FileOutputStream(dest)).use { out ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    currentCoroutineContext().ensureActive()
                    if (count + read > limitBytes) throw BackupException.InvalidBackup()
                    count += read
                    out.write(buffer, 0, read)
                }
            }
        }
        return count
    }

    private fun verifyCandidate(
        candidateFile: File,
        passphrase: String,
        manifest: BackupManifest,
    ): VerifiedBackup {
        System.loadLibrary("sqlcipher")
        val raw = try {
            SQLiteDatabase.openDatabase(
                candidateFile.absolutePath, passphrase, null, SQLiteDatabase.OPEN_READONLY, null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BackupException.WrongPassphrase
        }
        try {
            val schemaVersion = try {
                var version = -1
                raw.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) version = cursor.getInt(0)
                }
                version
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw BackupException.WrongPassphrase
            }
            if (schemaVersion > SHOPPI_CURRENT_SCHEMA_VERSION) {
                throw BackupException.SchemaTooNew
            }
            if (schemaVersion < 1) throw BackupException.InvalidBackup()
            // Version proof succeeded, so from here on the passphrase is
            // known-good: any read failure is a broken backup, not a wrong
            // key. A full integrity_check catches decrypted-but-corrupt
            // b-tree pages that the SHA-256 check cannot see once the
            // container itself is authentic.
            val integrityOk = try {
                raw.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0) == "ok"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!integrityOk) throw BackupException.InvalidBackup()
            val company = try {
                var found: Pair<String, String>? = null
                raw.rawQuery(
                    "SELECT id, name FROM companies WHERE deleted_at IS NULL LIMIT 1",
                    null,
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getString(0) ?: throw BackupException.InvalidBackup()
                        val name = cursor.getString(1) ?: throw BackupException.InvalidBackup()
                        found = id to name
                    }
                }
                found
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupException) {
                throw e
            } catch (e: Exception) {
                throw BackupException.InvalidBackup()
            }
            val (companyId, companyName) = company ?: throw BackupException.InvalidBackup()
            return VerifiedBackup(
                candidateFile = candidateFile,
                schemaVersion = schemaVersion,
                companyId = companyId,
                companyName = companyName,
                createdAtEpochMillis = manifest.createdAtEpochMillis,
            )
        } finally {
            try {
                raw.close()
            } catch (_: Exception) {
                // Best-effort close of the dedicated connection.
            }
        }
    }

    private fun deleteCandidateFiles(candidateFile: File) {
        candidateFile.delete()
        File(candidateFile.path + "-wal").delete()
        File(candidateFile.path + "-shm").delete()
        File(candidateFile.path + "-journal").delete()
    }

    private fun readLiveCompany(database: ShoppiDatabase): Pair<String, String>? {
        val writable = database.openHelper.writableDatabase
        writable.query(
            "SELECT id, name FROM companies WHERE deleted_at IS NULL LIMIT 1",
        ).use { cursor ->
            return if (cursor.moveToFirst()) {
                cursor.getString(0) to cursor.getString(1)
            } else {
                null
            }
        }
    }

    private data class Snapshot(val file: File, val schemaVersion: Int)

    private suspend fun createSnapshot(passphrase: String): Snapshot {
        val key = keyManager.getOrCreateKey()
        var lastError: Exception? = null
        repeat(MAX_SNAPSHOT_ATTEMPTS) {
            val snapshotFile = File(
                context.cacheDir,
                SNAPSHOT_PREFIX + UUID.randomUUID().toString() + ".db",
            )
            try {
                val schemaVersion = exportSnapshotOnce(key, passphrase, snapshotFile)
                return Snapshot(snapshotFile, schemaVersion)
            } catch (e: CancellationException) {
                deleteSnapshotFiles(snapshotFile)
                throw e
            } catch (e: Exception) {
                lastError = e
                deleteSnapshotFiles(snapshotFile)
            }
        }
        throw lastError ?: IllegalStateException("Backup snapshot export failed")
    }

    /**
     * One snapshot attempt on a dedicated raw connection. Returns the live
     * schema version stamped onto the snapshot. Always releases the
     * exclusive transaction and the attachment, best-effort, and closes the
     * connection.
     */
    private fun exportSnapshotOnce(key: ByteArray, passphrase: String, snapshotFile: File): Int {
        System.loadLibrary("sqlcipher")
        val liveFile = databaseProvider.databaseFile()
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY
        val raw = SQLiteDatabase.openDatabase(
            liveFile.absolutePath, key, null, flags, null,
        )
        var attached = false
        try {
            // Row-returning PRAGMAs must go through rawQuery: execSQL rejects them.
            raw.rawQuery("PRAGMA busy_timeout = " + BUSY_TIMEOUT_MS, null).use { it.moveToFirst() }
            // Checkpoint in autocommit (see class KDoc). A busy=1 row under
            // concurrent writers is fine: BEGIN EXCLUSIVE below is the
            // consistency mechanism, the snapshot reads through the WAL.
            raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            raw.execSQL("BEGIN EXCLUSIVE")
            var schemaVersion = -1
            try {
                raw.execSQL(
                    "ATTACH DATABASE '" + escapeSqlStringLiteral(snapshotFile.absolutePath) +
                        "' AS backup KEY '" + escapeSqlStringLiteral(passphrase) + "'",
                )
                attached = true
                raw.rawQuery("SELECT sqlcipher_export('backup')", null).use { it.moveToFirst() }
                raw.rawQuery("PRAGMA main.user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) schemaVersion = cursor.getInt(0)
                }
                check(schemaVersion >= 1) { "Live database user_version was not readable" }
                raw.rawQuery("PRAGMA backup.user_version = " + schemaVersion, null).use { it.moveToFirst() }
            } finally {
                if (raw.inTransaction()) raw.execSQL("COMMIT")
            }
            raw.execSQL("DETACH DATABASE backup")
            attached = false
            return schemaVersion
        } finally {
            if (attached) {
                try {
                    if (raw.inTransaction()) raw.execSQL("ROLLBACK")
                } catch (_: Exception) {
                    // Best-effort release; the retry loop recreates the snapshot.
                }
                try {
                    raw.execSQL("DETACH DATABASE backup")
                } catch (_: Exception) {
                    // Best-effort release; the retry loop recreates the snapshot.
                }
            }
            try {
                raw.close()
            } catch (_: Exception) {
                // Best-effort close of the dedicated connection.
            }
        }
    }

    private suspend fun hashAndSize(file: File): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val buffer = ByteArray(BUFFER_SIZE)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                currentCoroutineContext().ensureActive()
                digest.update(buffer, 0, read)
                bytes += read
            }
        }
        val hex = digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        return hex to bytes
    }

    private suspend fun writeZip(destFile: File, manifest: BackupManifest, snapshotFile: File) {
        destFile.parentFile?.mkdirs()
        val manifestJson = BackupManifestJson.encodeToString(
            BackupManifest.serializer(), manifest,
        )
        ZipOutputStream(BufferedOutputStream(FileOutputStream(destFile))).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
            zip.write(manifestJson.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(DATABASE_ENTRY))
            val buffer = ByteArray(BUFFER_SIZE)
            snapshotFile.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    currentCoroutineContext().ensureActive()
                    zip.write(buffer, 0, read)
                }
            }
            zip.closeEntry()
        }
    }

    private fun deleteSnapshotFiles(snapshotFile: File) {
        snapshotFile.delete()
        File(snapshotFile.path + "-wal").delete()
        File(snapshotFile.path + "-shm").delete()
        File(snapshotFile.path + "-journal").delete()
    }

    private companion object {
        const val SNAPSHOT_PREFIX = "backup-snapshot-"
        const val CANDIDATE_PREFIX = "backup-candidate-"
        const val MANIFEST_TEMP_SUFFIX = ".manifest.json"
        const val MAX_SNAPSHOT_ATTEMPTS = 3
        const val MANIFEST_ENTRY = "manifest.json"
        const val DATABASE_ENTRY = "shoppi.db"
        const val BUSY_TIMEOUT_MS = 5000
        val FILE_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
        const val BUFFER_SIZE = 64 * 1024
        const val MAX_MANIFEST_BYTES = 64L * 1024
        val SHA256_HEX = Regex("^[0-9a-f]{64}$")
    }
}

private fun escapeSqlStringLiteral(value: String): String = value.replace("'", "''")
