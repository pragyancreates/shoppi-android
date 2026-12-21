package com.shoppi.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.TestDataStores
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Role
import com.shoppi.model.backup.BackupManifest
import com.shoppi.model.backup.BackupManifestJson
import com.shoppi.model.backup.SHOPPI_CURRENT_SCHEMA_VERSION
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * M20 Task 3: BackupRepository.inspectBackup / discardCandidate.
 * Fixture is Task 2 exportBackup output unless a test says it hand-crafts
 * a candidate (user_version pins, plain SQLite, tombstoned company).
 * Every negative asserts the live DB file bytes (SHA-256) are unchanged,
 * restartApp was never invoked, and no new backup-candidate file remains.
 */
@RunWith(AndroidJUnit4::class)
class BackupInspectTest {

    private lateinit var context: Context
    private lateinit var testDataStores: TestDataStores
    private lateinit var provider: AppDatabaseProvider
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var repository: BackupRepository
    private lateinit var noticeStore: BackupNoticeStore
    private lateinit var databaseName: String
    private val restartCalls = AtomicInteger(0)
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        System.loadLibrary("sqlcipher")
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        databaseName = "shoppi_backup_inspect_test_" + suffix + ".db"
        testDataStores = TestDataStores()
        keyManager = DatabaseKeyManager(
            testDataStores.create(File(context.cacheDir, "shoppi_backup_keys_ims_" + suffix + ".preferences_pb")),
        )
        noticeStore = DataStoreBackupNoticeStore(
            testDataStores.create(File(context.cacheDir, "shoppi_backup_notice_ims_" + suffix + ".preferences_pb")),
        )
        provider = AppDatabaseProvider(context, keyManager, databaseName)
        repository = BackupRepository(
            captureAdminCheck = { {} },
            context = context,
            databaseProvider = provider,
            keyManager = keyManager,
            hasCompletedOnboarding = { true },
            noticeStore = noticeStore,
            clock = object : Clock {
                override fun nowMillis(): Long = FIXED_NOW
            },
            restartApp = { restartCalls.incrementAndGet() },
        )
    }

    @After
    fun tearDown() {
        runBlocking {
            try {
                provider.closeForRestore()
            } catch (_: Exception) {
            }
        }
        testDataStores.close()
        val dbPath = provider.databaseFile().path
        listOf("", "-wal", "-shm", "-journal").forEach { suffix -> File(dbPath + suffix).delete() }
        context.deleteDatabase(databaseName)
        tempFiles.forEach { file ->
            file.delete()
            File(file.path + "-wal").delete()
            File(file.path + "-shm").delete()
            File(file.path + "-journal").delete()
        }
        context.cacheDir.listFiles()
            ?.filter { it.name.startsWith("backup-candidate-") }
            ?.forEach { file ->
                file.delete()
                File(file.path + "-wal").delete()
                File(file.path + "-shm").delete()
                File(file.path + "-journal").delete()
            }
    }

    @Test
    fun happyInspectReturnsVerifiedCandidate() {
        runBlocking {
            seedBasic()
            val (zipFile, manifest) = exportFixture()
            val pickedBefore = zipFile.readBytes()
            val liveBefore = liveDigest()
            val verified = repository.inspectBackup(zipFile, PASSPHRASE)
            assertThat(verified.schemaVersion).isEqualTo(SHOPPI_CURRENT_SCHEMA_VERSION)
            assertThat(verified.companyId).isEqualTo("company-1")
            assertThat(verified.companyName).isEqualTo("Acme Traders")
            assertThat(verified.createdAtEpochMillis).isEqualTo(FIXED_NOW)
            assertThat(verified.createdAtEpochMillis).isEqualTo(manifest.createdAtEpochMillis)
            assertThat(verified.candidateFile.exists()).isTrue()
            assertThat(verified.candidateFile.parentFile).isEqualTo(context.cacheDir)
            assertThat(verified.candidateFile.name).startsWith("backup-candidate-")
            assertThat(verified.candidateFile.name).endsWith(".db")
            openReadOnly(verified.candidateFile, PASSPHRASE).use { raw ->
                raw.rawQuery("PRAGMA user_version", null).use { c ->
                    assertThat(c.moveToFirst()).isTrue()
                    assertThat(c.getInt(0)).isEqualTo(SHOPPI_CURRENT_SCHEMA_VERSION)
                }
            }
            assertThat(zipFile.exists()).isTrue()
            assertThat(zipFile.readBytes().toList()).isEqualTo(pickedBefore.toList())
            assertLiveUnchanged(liveBefore)
            Unit
        }
    }

    @Test
    fun schemaVersionConstantMatchesRoomDatabaseVersion() {
        runBlocking {
            // Functional substitute for the brief's reflection pin:
            // androidx.room.Database has RetentionPolicy.CLASS (BINARY
            // retention, room-common-jvm 2.8.5), so getAnnotation() can
            // never return it at runtime (proven on device: null). Room
            // generates RoomOpenDelegate(@Database.version) and stamps
            // that version as the file's user_version, which is exactly
            // the value inspect compares against the constant. A fresh
            // Room DB therefore pins constant == @Database.version
            // end-to-end.
            seedBasic()
            provider.closeForRestore()
            val raw = SQLiteDatabase.openDatabase(
                provider.databaseFile().absolutePath,
                keyManager.getOrCreateKey(),
                null,
                SQLiteDatabase.OPEN_READONLY,
                null,
            )
            raw.use { db ->
                db.rawQuery("PRAGMA user_version", null).use { c ->
                    assertThat(c.moveToFirst()).isTrue()
                    assertThat(c.getInt(0)).isEqualTo(SHOPPI_CURRENT_SCHEMA_VERSION)
                }
            }
            assertThat(SHOPPI_CURRENT_SCHEMA_VERSION).isEqualTo(11)
            Unit
        }
    }
    @Test
    fun garbageBytesPickedFileInvalidBackup() {
        seedBasic()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val picked = tempZip("garbage_")
        picked.writeBytes("this is not a zip file at all".toByteArray(Charsets.UTF_8))
        val error = assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertThat(error.message).isEqualTo(INVALID_BACKUP_MESSAGE)
        assertRefused(liveBefore, candidatesBefore)
        assertThat(picked.exists()).isTrue()
    }

    @Test
    fun zipMissingDbEntryInvalidBackup() {
        seedBasic()
        val (zipFile, _) = exportFixture()
        val unzipped = unzip(zipFile)
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val picked = tempZip("missing_db_")
        writeManifestOnlyZip(picked, unzipped.manifest)
        assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun flippedDbByteShaMismatchInvalidBackup() {
        seedBasic()
        val (zipFile, _) = exportFixture()
        val unzipped = unzip(zipFile)
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val flipped = unzipped.dbFile.readBytes()
        val last = flipped.lastIndex
        flipped[last] = (flipped[last].toInt() xor 0xFF).toByte()
        val picked = tempZip("flipped_")
        writeZipWithDbBytes(picked, unzipped.manifest, flipped)
        assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun manifestFormatVersion2FormatTooNew() {
        seedBasic()
        val (zipFile, _) = exportFixture()
        val unzipped = unzip(zipFile)
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val picked = tempZip("format2_")
        writeZipWithDbFile(picked, unzipped.manifest.copy(formatVersion = 2), unzipped.dbFile)
        val error = assertThrows(BackupException.FormatTooNew::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertThat(error.message).isEqualTo(TOO_NEW_MESSAGE)
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun craftedUserVersion12SchemaTooNew() {
        seedBasic()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        // Ceiling tracks the current schema (v11); v12 is the next unsupported version.
        val tooNewVersion = SHOPPI_CURRENT_SCHEMA_VERSION + 1
        val crafted = createEncryptedCandidate(
            userVersion = tooNewVersion,
            companyInsertSql = "INSERT INTO companies (id, name, deleted_at) " +
                "VALUES ('company-1', 'Acme Traders', NULL)",
        )
        val picked = tempZip("schema12_")
        writeZipWithDbFile(picked, manifestFor(crafted, schemaVersion = tooNewVersion), crafted)
        val error = assertThrows(BackupException.SchemaTooNew::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertThat(error.message).isEqualTo(TOO_NEW_MESSAGE)
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun craftedUserVersion0InvalidBackup() {
        seedBasic()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val crafted = createEncryptedCandidate(
            userVersion = 0,
            companyInsertSql = "INSERT INTO companies (id, name, deleted_at) " +
                "VALUES ('company-1', 'Acme Traders', NULL)",
        )
        val picked = tempZip("schema0_")
        writeZipWithDbFile(picked, manifestFor(crafted, schemaVersion = 0), crafted)
        assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun tombstonedCompanyOnlyInvalidBackup() {
        seedBasic()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val crafted = createEncryptedCandidate(
            userVersion = 9,
            companyInsertSql = "INSERT INTO companies (id, name, deleted_at) " +
                "VALUES ('company-1', 'Acme Traders', 123)",
        )
        val picked = tempZip("tombstoned_")
        writeZipWithDbFile(picked, manifestFor(crafted, schemaVersion = 9), crafted)
        assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun inspectRejectsCorruptEncryptedCandidateAsInvalidBackup() {
        seedBasic()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val crafted = createEncryptedCandidate(
            userVersion = 9,
            companyInsertSql = "INSERT INTO companies (id, name, deleted_at) " +
                "VALUES ('company-1', 'Acme Traders', NULL)",
        )
        // Corrupt a b-tree page belonging to a table the company SELECT
        // never touches. Open, user_version and the company read therefore
        // still succeed; only a full integrity_check can notice this.
        val junkRootPage = addTableAndGetRootPage(crafted, "junk")
        corruptEncryptedPage(crafted, junkRootPage)
        val picked = tempZip("corrupt_btree_")
        // SHA binds the corrupted bytes: the container check passes, so the
        // only thing that can refuse this candidate is integrity_check.
        writeZipWithDbFile(picked, manifestFor(crafted, schemaVersion = 9), crafted)
        val error = assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertThat(error.message).isEqualTo(INVALID_BACKUP_MESSAGE)
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun inspectMapsMissingCompanyToInvalidBackup() {
        seedBasic()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val crafted = createEncryptedCandidate(userVersion = 9, companyInsertSql = null)
        val picked = tempZip("no_company_")
        writeZipWithDbFile(picked, manifestFor(crafted, schemaVersion = 9), crafted)
        val error = assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertThat(error.message).isEqualTo(INVALID_BACKUP_MESSAGE)
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun plainUnencryptedSqlitePayloadRefused() {
        seedBasic()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val plain = createPlainCandidate()
        val picked = tempZip("plain_")
        writeZipWithDbFile(picked, manifestFor(plain, schemaVersion = 9), plain)
        val error = assertThrows(BackupException.WrongPassphrase::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertThat(error.message).isEqualTo(WRONG_PASSPHRASE_MESSAGE)
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun wrongPassphraseRefused() {
        seedBasic()
        val (zipFile, _) = exportFixture()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        val error = assertThrows(BackupException.WrongPassphrase::class.java) {
            runBlocking { repository.inspectBackup(zipFile, "not-the-passphrase") }
        }
        assertThat(error.message).isEqualTo(WRONG_PASSPHRASE_MESSAGE)
        assertRefused(liveBefore, candidatesBefore)
        assertThat(zipFile.exists()).isTrue()
    }

    @Test
    fun lowStorageSeamRefusedNoCandidateLeft() {
        seedBasic()
        val (zipFile, _) = exportFixture()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        repository.freeSpaceBytes = { 0L }
        val error = assertThrows(BackupException.LowStorage::class.java) {
            runBlocking { repository.inspectBackup(zipFile, PASSPHRASE) }
        }
        assertThat(error.message).isEqualTo(LOW_STORAGE_MESSAGE)
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun inspectRejectsOversizedManifestEntry() {
        seedBasic()
        val (zipFile, manifest) = exportFixture()
        val unzipped = unzip(zipFile)
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        // Valid JSON padded past the 64 KiB bound: rejection must come from
        // the extraction limit, not from a decode failure.
        val oversized = manifestJsonBytes(manifest) +
            " ".repeat(64 * 1024 + 1).toByteArray(Charsets.UTF_8)
        val picked = tempZip("oversized_manifest_")
        writeZipWithRawManifest(picked, oversized, unzipped.dbFile)
        assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertRefused(liveBefore, candidatesBefore)
        assertThat(picked.exists()).isTrue()
    }

    @Test
    fun inspectRejectsHugeDeclaredDbBytesBeforeExtraction() {
        seedBasic()
        val (zipFile, manifest) = exportFixture()
        val unzipped = unzip(zipFile)
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        var storageProbed = false
        repository.freeSpaceBytes = { _: File ->
            storageProbed = true
            Long.MAX_VALUE
        }
        val huge = manifest.copy(dbBytes = 1024L * 1024 * 1024 + 1)
        val picked = tempZip("huge_db_bytes_")
        writeZipWithDbFile(picked, huge, unzipped.dbFile)
        assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(picked, PASSPHRASE) }
        }
        assertThat(storageProbed).isFalse()
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun inspectRejectsMismatchedDbEntrySize() {
        seedBasic()
        val (zipFile, manifest) = exportFixture()
        val unzipped = unzip(zipFile)
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()

        // Actual entry larger than the declared dbBytes: the running bound
        // must reject mid-stream.
        val smallerDeclared = manifest.copy(dbBytes = unzipped.dbFile.length() - 1)
        val pickedSmaller = tempZip("smaller_declared_")
        writeZipWithDbFile(pickedSmaller, smallerDeclared, unzipped.dbFile)
        assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(pickedSmaller, PASSPHRASE) }
        }
        assertRefused(liveBefore, candidatesBefore)

        // Declared ZIP entry size larger than the manifest bound: rejected
        // from the entry header before any bytes are copied.
        val tinyDeclared = manifest.copy(dbBytes = 1L)
        val pickedTiny = tempZip("tiny_declared_")
        writeZipWithDbFile(pickedTiny, tinyDeclared, unzipped.dbFile)
        assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.inspectBackup(pickedTiny, PASSPHRASE) }
        }
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun inspectChecksLowStorageBeforeExtractingDb() {
        seedBasic()
        val (zipFile, _) = exportFixture()
        val liveBefore = liveDigest()
        val candidatesBefore = candidateNames()
        var candidateDbAtProbe = false
        repository.freeSpaceBytes = { dir: File ->
            candidateDbAtProbe = dir.listFiles()?.any { file ->
                file.name.startsWith("backup-candidate-") && file.name.endsWith(".db")
            } ?: false
            1024L
        }
        val error = assertThrows(BackupException.LowStorage::class.java) {
            runBlocking { repository.inspectBackup(zipFile, PASSPHRASE) }
        }
        assertThat(error.message).isEqualTo(LOW_STORAGE_MESSAGE)
        // The probe runs before any db extraction, so no candidate .db can
        // exist at that moment (the old post-extract check failed here).
        assertThat(candidateDbAtProbe).isFalse()
        assertRefused(liveBefore, candidatesBefore)
    }

    @Test
    fun manifestSchemaMismatchFileVersionWins() {
        runBlocking {
            seedBasic()
            val (zipFile, _) = exportFixture()
            val unzipped = unzip(zipFile)
            val picked = tempZip("schema_mismatch_")
            writeZipWithDbFile(picked, unzipped.manifest.copy(schemaVersion = 999), unzipped.dbFile)
            val verified = repository.inspectBackup(picked, PASSPHRASE)
            assertThat(verified.schemaVersion).isEqualTo(SHOPPI_CURRENT_SCHEMA_VERSION)
            assertThat(verified.candidateFile.exists()).isTrue()
            assertThat(restartCalls.get()).isEqualTo(0)
            repository.discardCandidate(verified)
            assertThat(verified.candidateFile.exists()).isFalse()
            Unit
        }
    }

    @Test
    fun discardCandidateDeletesAndIsIdempotent() {
        runBlocking {
            seedBasic()
            val (zipFile, _) = exportFixture()
            val verified = repository.inspectBackup(zipFile, PASSPHRASE)
            assertThat(verified.candidateFile.exists()).isTrue()
            repository.discardCandidate(verified)
            assertThat(verified.candidateFile.exists()).isFalse()
            repository.discardCandidate(verified)
            assertThat(verified.candidateFile.exists()).isFalse()
            assertThat(restartCalls.get()).isEqualTo(0)
            Unit
        }
    }

    private fun seedBasic() {
        val db = runBlocking { provider.database() }
        runBlocking {
            db.companyDao().insert(company())
            db.localUserDao().insert(user())
            db.categoryDao().insert(category())
            db.stockItemDao().insert(item(id = "item-1", sku = "SKU-1", name = "Item One"))
        }
    }

    private fun exportFixture(): Pair<File, BackupManifest> {
        val dest = tempZip("fixture_")
        val manifest = runBlocking { repository.exportBackup(Role.ADMIN, PASSPHRASE, dest) }
        return dest to manifest
    }

    private fun assertRefused(liveBeforeDigest: String, candidatesBefore: Set<String>) {
        assertLiveUnchanged(liveBeforeDigest)
        assertThat(candidateNames()).isEqualTo(candidatesBefore)
    }

    private fun assertLiveUnchanged(beforeDigest: String) {
        assertThat(liveDigest()).isEqualTo(beforeDigest)
        assertThat(restartCalls.get()).isEqualTo(0)
    }

    private fun liveDigest(): String = sha256Hex(provider.databaseFile())

    private fun candidateNames(): Set<String> =
        context.cacheDir.listFiles()
            ?.filter { it.name.startsWith("backup-candidate-") }
            ?.map { it.name }
            ?.toSet() ?: emptySet()

    private fun tempZip(prefix: String): File {
        val file = File(context.cacheDir, prefix + System.nanoTime() + ".zip")
        tempFiles += file
        return file
    }

    private fun tempDb(prefix: String): File {
        val file = File(context.cacheDir, prefix + System.nanoTime() + ".db")
        tempFiles += file
        return file
    }

    private fun openReadOnly(file: File, passphrase: String): SQLiteDatabase =
        SQLiteDatabase.openDatabase(
            file.absolutePath, passphrase, null, SQLiteDatabase.OPEN_READONLY, null,
        )

    private fun createEncryptedCandidate(userVersion: Int, companyInsertSql: String?): File {
        val file = tempDb("crafted_")
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY
        val raw = SQLiteDatabase.openDatabase(file.absolutePath, PASSPHRASE, null, flags, null)
        try {
            raw.execSQL(
                "CREATE TABLE companies (id TEXT PRIMARY KEY, name TEXT NOT NULL, deleted_at INTEGER)",
            )
            if (companyInsertSql != null) raw.execSQL(companyInsertSql)
            raw.rawQuery("PRAGMA user_version = " + userVersion, null).use { it.moveToFirst() }
        } finally {
            raw.close()
        }
        return file
    }

    /** Add a throwaway table and return its b-tree root page number. */
    private fun addTableAndGetRootPage(dbFile: File, tableName: String): Int {
        val raw = SQLiteDatabase.openDatabase(
            dbFile.absolutePath, PASSPHRASE, null,
            SQLiteDatabase.OPEN_READWRITE, null,
        )
        try {
            raw.execSQL("CREATE TABLE $tableName (id INTEGER PRIMARY KEY, payload TEXT)")
            repeat(8) { i -> raw.execSQL("INSERT INTO $tableName (payload) VALUES ('row-$i')") }
            raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            return raw.rawQuery(
                "SELECT rootpage FROM sqlite_master WHERE name = '$tableName'", null,
            ).use { cursor ->
                check(cursor.moveToFirst()) { "No rootpage for $tableName" }
                cursor.getInt(0)
            }
        } finally {
            raw.close()
        }
    }

    /**
     * Flip ciphertext bytes in one b-tree page AFTER the encrypted header
     * page. Page 1 (sqlite_master + user_version) and the companies page are
     * untouched, so raw open, the version read and the company SELECT all
     * still succeed; only a full integrity_check notices the damage.
     */
    private fun corruptEncryptedPage(dbFile: File, pageNumber: Int) {
        check(pageNumber > 1) { "Refusing to corrupt the header page" }
        val bytes = dbFile.readBytes()
        // SQLite page N (1-based) starts at byte (N-1) * pageSize.
        val base = (pageNumber - 1) * SQLITE_PAGE_SIZE
        check(base + 128 < bytes.size) { "Page $pageNumber is not present in the fixture" }
        for (offset in listOf(base + 64, base + 128)) {
            bytes[offset] = (bytes[offset].toInt() xor 0xFF).toByte()
        }
        dbFile.writeBytes(bytes)
    }

    private fun createPlainCandidate(): File {
        val file = tempDb("plain_db_")
        val raw = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file.absolutePath, null)
        try {
            raw.execSQL(
                "CREATE TABLE companies (id TEXT PRIMARY KEY, name TEXT NOT NULL, deleted_at INTEGER)",
            )
            raw.execSQL(
                "INSERT INTO companies (id, name, deleted_at) VALUES ('company-1', 'Acme Traders', NULL)",
            )
            raw.rawQuery("PRAGMA user_version = 10", null).use { it.moveToFirst() }
        } finally {
            raw.close()
        }
        return file
    }

    private fun manifestFor(dbFile: File, schemaVersion: Int): BackupManifest =
        BackupManifest(
            formatVersion = 1,
            createdAtEpochMillis = FIXED_NOW,
            schemaVersion = schemaVersion,
            companyId = "company-1",
            companyName = "Acme Traders",
            appVersionName = null,
            dbBytes = dbFile.length(),
            sha256Hex = sha256Hex(dbFile),
        )

    private fun writeZipWithRawManifest(dest: File, manifestBytes: ByteArray, dbFile: File) {
        ZipOutputStream(BufferedOutputStream(dest.outputStream())).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifestBytes)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("shoppi.db"))
            dbFile.inputStream().use { input -> input.copyTo(zip) }
            zip.closeEntry()
        }
    }

    private fun writeZipWithDbBytes(dest: File, manifest: BackupManifest, dbBytes: ByteArray) {
        ZipOutputStream(BufferedOutputStream(dest.outputStream())).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifestJsonBytes(manifest))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("shoppi.db"))
            zip.write(dbBytes)
            zip.closeEntry()
        }
    }

    private fun writeZipWithDbFile(dest: File, manifest: BackupManifest, dbFile: File) {
        ZipOutputStream(BufferedOutputStream(dest.outputStream())).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifestJsonBytes(manifest))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("shoppi.db"))
            dbFile.inputStream().use { input -> input.copyTo(zip) }
            zip.closeEntry()
        }
    }

    private fun writeManifestOnlyZip(dest: File, manifest: BackupManifest) {
        ZipOutputStream(BufferedOutputStream(dest.outputStream())).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifestJsonBytes(manifest))
            zip.closeEntry()
        }
    }

    private fun manifestJsonBytes(manifest: BackupManifest): ByteArray =
        BackupManifestJson.encodeToString(BackupManifest.serializer(), manifest)
            .toByteArray(Charsets.UTF_8)

    private data class Unzipped(val manifest: BackupManifest, val dbFile: File)

    private fun unzip(zipFile: File): Unzipped {
        val dbOut = tempDb("extracted_")
        var manifest: BackupManifest? = null
        ZipInputStream(zipFile.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                when (entry.name) {
                    "shoppi.db" -> dbOut.outputStream().use { out -> zip.copyTo(out) }
                    "manifest.json" -> {
                        val text = zip.readBytes().toString(Charsets.UTF_8)
                        manifest = BackupManifestJson.decodeFromString(BackupManifest.serializer(), text)
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return Unzipped(manifest!!, dbOut)
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun company(): CompanyEntity = CompanyEntity(
        id = "company-1", name = "Acme Traders", gstin = "18ABCDE1234F1Z5",
        phone = null, email = null, addressLine1 = null, addressLine2 = null,
        city = null, state = null, stateCode = null, pincode = null,
        invoicePrefix = "A/", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null,
        shopType = null, onboardingCompletedAt = 1L, cloudCompanyId = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun user(): LocalUserEntity = LocalUserEntity(
        id = "user-1", companyId = "company-1", username = "alice",
        email = "alice@example.com", displayName = "Alice", role = "admin",
        passwordHash = "hash", passwordSalt = "salt", passwordParams = "params",
        isActive = true, failedAttempts = 0, lockedUntil = null, lastLoginAt = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun category(): CategoryEntity = CategoryEntity(
        id = "cat-1", companyId = "company-1", name = "General", slug = "general",
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun item(id: String, sku: String, name: String): StockItemEntity = StockItemEntity(
        id = id, companyId = "company-1", sku = sku, barcode = null, barcodeKey = null,
        name = name, brand = null, modelNo = null, categoryId = "cat-1",
        sourceName = "direct", hsnSac = null, gstRateBp = 1800L, unit = "pcs",
        currentStockMilli = 0L, reorderPointMilli = 0L, costPricePaise = 100L,
        sellingPricePaise = 150L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = "{}", presetKey = null,
        modelNoNotApplicable = true, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private companion object {
        const val PASSPHRASE = "p@ss 'word"
        const val FIXED_NOW = 1_700_000_000_000L
        const val SQLITE_PAGE_SIZE = 4096
    }
}
