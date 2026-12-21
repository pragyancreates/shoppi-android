package com.shoppi.data.backup

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.TestDataStores
import com.shoppi.data.auth.Argon2PasswordHasher
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.sync.ProductionRoomMergeWriter
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.user.PermissionDeniedException
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.security.DatabaseKeyManager
import com.shoppi.model.auth.Role
import com.shoppi.model.backup.BackupManifest
import com.shoppi.model.backup.BackupManifestJson
import com.shoppi.model.backup.SHOPPI_CURRENT_SCHEMA_VERSION
import kotlinx.coroutines.CancellationException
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

@RunWith(AndroidJUnit4::class)
class BackupRestoreTest {

    private lateinit var context: Context
    private lateinit var testDataStores: TestDataStores
    private lateinit var provider: AppDatabaseProvider
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var repository: BackupRepository
    private lateinit var noticeStore: BackupNoticeStore
    private lateinit var databaseName: String
    private val restartCalls = AtomicInteger(0)
    private val tempFiles = mutableListOf<File>()
    private val providersToClose = mutableListOf<AppDatabaseProvider>()
    private val databaseNamesToClean = mutableListOf<String>()
    private var hashedPassword: String = ""
    private var captureCheck: () -> suspend () -> Unit = { {} }

    @Before
    fun setUp() {
        System.loadLibrary("sqlcipher")
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        databaseName = "shoppi_restore_test_" + suffix + ".db"
        databaseNamesToClean += databaseName
        testDataStores = TestDataStores()
        keyManager = DatabaseKeyManager(
            testDataStores.create(File(context.cacheDir, "shoppi_restore_keys_" + suffix + ".preferences_pb")),
        )
        noticeStore = DataStoreBackupNoticeStore(
            testDataStores.create(File(context.cacheDir, "shoppi_restore_notice_" + suffix + ".preferences_pb")),
        )
        provider = AppDatabaseProvider(context, keyManager, databaseName)
        providersToClose += provider
        repository = makeRepository(provider, keyManager) { true }
    }

    @After
    fun tearDown() {
        providersToClose.forEach { p ->
            runBlocking {
                try { p.closeForRestore() } catch (_: Exception) { }
            }
        }
        testDataStores.close()
        databaseNamesToClean.forEach { name ->
            val dbPath = context.getDatabasePath(name).path
            listOf("", "-wal", "-shm", "-journal").forEach { s -> File(dbPath + s).delete() }
            val dir = context.getDatabasePath(name).parentFile
            listOf("", "-wal", "-shm", "-journal").forEach { s -> File(dir, name + ".rollback" + s).delete() }
            File(dir, name + ".restore-marker").delete()
            context.deleteDatabase(name)
        }
        tempFiles.forEach { file ->
            file.delete()
            File(file.path + "-wal").delete()
            File(file.path + "-shm").delete()
            File(file.path + "-journal").delete()
        }
        val candidates = context.cacheDir.listFiles()?.filter { it.name.startsWith("backup-candidate-") } ?: emptyList()
        candidates.forEach { it.delete() }
    }

    private fun makeRepository(
        p: AppDatabaseProvider,
        km: DatabaseKeyManager,
        hasCompleted: suspend () -> Boolean,
    ): BackupRepository = BackupRepository(
        captureAdminCheck = { captureCheck() },
        context = context,
        databaseProvider = p,
        keyManager = km,
        hasCompletedOnboarding = hasCompleted,
        noticeStore = noticeStore,
        clock = object : Clock {
            override fun nowMillis(): Long = FIXED_NOW
        },
        restartApp = { restartCalls.incrementAndGet() },
    )

    private fun freshProvider(prefix: String): Pair<AppDatabaseProvider, DatabaseKeyManager> {
        val name = prefix + System.nanoTime() + ".db"
        databaseNamesToClean += name
        val km = DatabaseKeyManager(
            testDataStores.create(File(context.cacheDir, prefix + "keys_" + System.nanoTime() + ".preferences_pb")),
        )
        val p = AppDatabaseProvider(context, km, name)
        providersToClose += p
        return p to km
    }

    @Test
    fun changedCandidateIsRejectedBeforeOpeningLiveOrConsumingRollback() = runBlocking {
        seedBasic()
        val zip = tempZip("preopen_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zip)
        tamperLive()
        val verified = repository.inspectBackup(zip, PASSPHRASE)
        repository.installVerifiedBackup(verified, PASSPHRASE, Role.ADMIN)
        val live = provider.databaseFile()
        val closed = sha256Hex(live)
        val marker = provider.restoreMarkerFile().readText()
        assertThat(marker).contains(closed)
        val rollback = sha256Hex(provider.rollbackFile())
        live.appendBytes(byteArrayOf(1))
        val altered = sha256Hex(live)
        assertThat(altered).isNotEqualTo(closed)
        assertThat(File(live.path + "-wal").exists()).isFalse()
        repeat(2) {
            val failure = runCatching { provider.database() }.exceptionOrNull()
            assertThat(failure).hasMessageThat().contains("before open")
            assertThat(sha256Hex(live)).isEqualTo(altered)
            assertThat(sha256Hex(provider.rollbackFile())).isEqualTo(rollback)
            assertThat(provider.restoreMarkerFile().readText()).isEqualTo(marker)
        }
    }

    @Test
    fun revocationAfterProofLeavesLiveDatabaseOpenAndUnchanged() = runBlocking {
        seedBasic()
        val zip = tempZip("revoke_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zip)
        tamperLive()
        val db = provider.database()
        val dao = db.localUserDao()
        val sync = ProductionRoomMergeWriter(db) { "company-1" }
        val session = com.shoppi.data.auth.SessionManager(object : Clock {
            override fun nowMillis() = FIXED_NOW
        })
        for (change in listOf("demote", "disable", "logout")) {
            dao.update(user())
            session.unlock("user-1")
            val verified = repository.inspectBackup(zip, PASSPHRASE)
            var reads = 0
            captureCheck = {
                session.adminCheck { id ->
                    if (++reads == 2) {
                        when (change) {
                            "demote" -> sync.inTransaction {
                                sync.upsert("user_profiles", user().copy(role = "inventor"))
                            }
                            "disable" -> dao.update(user().copy(isActive = false))
                            else -> session.lock()
                        }
                    }
                    dao.getById(id)?.takeIf { it.isActive }?.let { Role.fromStorage(it.role) }
                }
            }
            val failure = runCatching {
                repository.installVerifiedBackup(verified, PASSPHRASE, Role.ADMIN)
            }.exceptionOrNull()
            if (change == "demote") {
                assertThat(failure).isInstanceOf(PermissionDeniedException::class.java)
            } else {
                assertThat(failure).isInstanceOf(IllegalStateException::class.java)
            }
            assertThat(reads).isEqualTo(2)
            assertThat(db.isOpen).isTrue()
            assertThat(db.stockItemDao().getById("item-junk")).isNotNull()
            assertThat(restartCalls.get()).isEqualTo(0)
            repository.discardCandidate(verified)
        }
        session.unlock("user-1")
        captureCheck = {
            session.adminCheck { id ->
                dao.getById(id)?.takeIf { it.isActive }?.let { Role.fromStorage(it.role) }
            }
        }
        val approved = repository.inspectBackup(zip, PASSPHRASE)
        repository.installVerifiedBackup(approved, PASSPHRASE, Role.ADMIN)
        assertThat(restartCalls.get()).isEqualTo(1)
        assertThat(provider.database().stockItemDao().getById("item-junk")).isNull()
        Unit
    }

    @Test
    fun roundTripRestoresExportedData() = runBlocking {
        // Single real Argon2 hash for this test only (64 MiB native per hash;
        // hashing in @Before for every test pressures the full-suite process).
        hashedPassword = Argon2PasswordHasher().hash(USER_PASSWORD.toCharArray()).encoded
        seedBasic()
        val zipFile = tempZip("restore_src_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        tamperLive()
        val verified = repository.inspectBackup(zipFile, PASSPHRASE)
        val outcome = repository.installVerifiedBackup(verified, PASSPHRASE, Role.ADMIN)
        assertThat(outcome).isEqualTo(InstallOutcome.INSTALLED_RESTARTING)
        assertThat(restartCalls.get()).isEqualTo(1)
        val restored = provider.database()
        assertThat(restored.companyDao().getFirstLiveCompany()?.name).isEqualTo("Acme Traders")
        assertThat(restored.stockItemDao().getById("item-before")?.name).isEqualTo("Before Item")
        assertThat(restored.stockItemDao().getById("item-junk")).isNull()
        val restoredUser = restored.localUserDao().getById("user-1")
        assertThat(restoredUser).isNotNull()
        val hasher = Argon2PasswordHasher()
        assertThat(hasher.verify(USER_PASSWORD.toCharArray(), restoredUser!!.passwordHash)).isTrue()
        assertThat(hasher.verify("wrong-password".toCharArray(), restoredUser.passwordHash)).isFalse()
        Unit
    }

    @Test
    fun secondInstallOpensWithNewDeviceKeyAndPassphraseFails() = runBlocking {
        seedBasic()
        val source = provider.database().appSettingDao()
        source.put(AppSettingEntity("last_user_id", "source-user", FIXED_NOW))
        val zipFile = tempZip("second_src_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        val oldKey = keyManager.getOrCreateKey()
        val (provider2, keyManager2) = freshProvider("shoppi_second_")
        val repo2 = makeRepository(provider2, keyManager2) { false }
        val verified = repo2.inspectBackup(zipFile, PASSPHRASE)
        val outcome = repo2.installVerifiedBackup(verified, PASSPHRASE, Role.ADMIN)
        assertThat(outcome).isEqualTo(InstallOutcome.INSTALLED_RESTARTING)
        val newKey = keyManager2.getOrCreateKey()
        assertThat(newKey.contentEquals(oldKey)).isFalse()
        val db2 = provider2.database()
        assertThat(db2.appSettingDao().getByKey("last_user_id")).isNull()
        assertThat(source.getByKey("last_user_id")?.value).isEqualTo("source-user")
        assertThat(db2.companyDao().getFirstLiveCompany()?.name).isEqualTo("Acme Traders")
        assertThat(db2.stockItemDao().getById("item-before")?.name).isEqualTo("Before Item")
        assertThrows(SQLiteException::class.java) {
            openReadOnly(provider2.databaseFile(), PASSPHRASE).use { raw ->
                raw.rawQuery("SELECT name FROM companies LIMIT 1", null).use { c -> c.moveToFirst() }
            }
        }
        Unit
    }

    @Test
    fun actorlessFreshInstallAllowed() = runBlocking {
        seedBasic()
        val zipFile = tempZip("actorless_src_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        val (provider2, keyManager2) = freshProvider("shoppi_actorless_")
        val repo2 = makeRepository(provider2, keyManager2) { false }
        val verified = repo2.inspectBackup(zipFile, PASSPHRASE)
        val outcome = repo2.installVerifiedBackup(verified, PASSPHRASE, null)
        assertThat(outcome).isEqualTo(InstallOutcome.INSTALLED_RESTARTING)
        assertThat(provider2.database().companyDao().getFirstLiveCompany()?.name).isEqualTo("Acme Traders")
        Unit
    }

    @Test
    fun v8CandidateMigratesToCurrentVersionOnInstall() = runBlocking {
        seedBasic()
        val zipFile = tempZip("v8_src_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        val extracted = unzipDb(zipFile)
        downgradeToV8(extracted)
        val v8Zip = tempZip("v8_")
        writeZipWithDbFile(v8Zip, manifestFor(extracted, 8), extracted)
        val verified = repository.inspectBackup(v8Zip, PASSPHRASE)
        assertThat(verified.schemaVersion).isEqualTo(8)
        val outcome = repository.installVerifiedBackup(verified, PASSPHRASE, Role.ADMIN)
        assertThat(outcome).isEqualTo(InstallOutcome.INSTALLED_RESTARTING)
        val db = provider.database()
        assertThat(db.companyDao().getFirstLiveCompany()?.name).isEqualTo("Acme Traders")
        assertThat(db.stockItemDao().getById("item-before")?.name).isEqualTo("Before Item")
        var version = -1
        db.openHelper.writableDatabase.query("PRAGMA user_version").use { c ->
            if (c.moveToFirst()) version = c.getInt(0)
        }
        assertThat(version).isEqualTo(SHOPPI_CURRENT_SCHEMA_VERSION)
        Unit
    }

    @Test
    fun inventorDeniedPreCloseLiveUntouched() = runBlocking {
        seedBasic()
        val zipFile = tempZip("inventor_src_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        val verified = repository.inspectBackup(zipFile, PASSPHRASE)
        val before = sha256Hex(provider.databaseFile())
        assertThrows(PermissionDeniedException::class.java) {
            runBlocking { repository.installVerifiedBackup(verified, PASSPHRASE, Role.INVENTOR) }
        }
        assertThat(sha256Hex(provider.databaseFile())).isEqualTo(before)
        assertThat(restartCalls.get()).isEqualTo(0)
        assertThat(verified.candidateFile.exists()).isTrue()
        Unit
    }

    @Test
    fun actorlessWithCompletedOnboardingRefusedPreClose() = runBlocking {
        seedBasic()
        val zipFile = tempZip("completed_src_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        val verified = repository.inspectBackup(zipFile, PASSPHRASE)
        val before = sha256Hex(provider.databaseFile())
        val completedRepo = makeRepository(provider, keyManager) { true }
        val error = assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { completedRepo.installVerifiedBackup(verified, PASSPHRASE, null) }
        }
        assertThat(error.message).isEqualTo(INVALID_BACKUP_MESSAGE)
        assertThat(sha256Hex(provider.databaseFile())).isEqualTo(before)
        assertThat(restartCalls.get()).isEqualTo(0)
        Unit
    }

    @Test
    fun rejectedCandidateNeverMovesLiveAndIsDiscarded() = runBlocking {
        seedBasic()
        val zipFile = tempZip("rejected_restore_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        val verified = repository.inspectBackup(zipFile, PASSPHRASE)
        // The passphrase is correct: rekey succeeds, but the candidate is
        // no longer installable once its only live company is gone. Proof
        // open must reject with InvalidBackup (never WrongPassphrase)
        // before any rollback/file move, then the caller discards it.
        val raw = SQLiteDatabase.openDatabase(
            verified.candidateFile.absolutePath, PASSPHRASE, null,
            SQLiteDatabase.OPEN_READWRITE, null,
        )
        try {
            raw.execSQL("DELETE FROM companies")
            raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        } finally {
            raw.close()
        }
        val before = sha256Hex(provider.databaseFile())
        val error = assertThrows(BackupException.InvalidBackup::class.java) {
            runBlocking { repository.installVerifiedBackup(verified, PASSPHRASE, Role.ADMIN) }
        }
        assertThat(error.message).isEqualTo(INVALID_BACKUP_MESSAGE)
        assertThat(sha256Hex(provider.databaseFile())).isEqualTo(before)
        assertThat(restartCalls.get()).isEqualTo(0)
        // Pre-close rejection leaves candidate cleanup to the caller.
        assertThat(verified.candidateFile.exists()).isTrue()
        repository.discardCandidate(verified)
        assertThat(verified.candidateFile.exists()).isFalse()
        Unit
    }

    @Test
    fun postCloseFailureReinstatesRollbackAndNoticesOnce() = runBlocking {
        seedBasic()
        val zipFile = tempZip("postclose_src_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        tamperLive()
        val verified = repository.inspectBackup(zipFile, PASSPHRASE)
        repository.afterCloseHookForTest = { verified.candidateFile.delete() }
        val outcome = repository.installVerifiedBackup(verified, PASSPHRASE, Role.ADMIN)
        assertThat(outcome).isEqualTo(InstallOutcome.INSTALLED_RESTARTING)
        assertThat(restartCalls.get()).isEqualTo(1)
        val db = provider.database()
        assertThat(db.stockItemDao().getById("item-before")).isNull()
        assertThat(db.stockItemDao().getById("item-junk")?.name).isEqualTo("Junk Item")
        assertThat(repository.consumePendingRestoreNotice()).isEqualTo(RESTORE_FAILED_NOTICE)
        assertThat(repository.consumePendingRestoreNotice()).isNull()
        Unit
    }

    @Test
    fun cancellationPreClosePropagatesAndSkipsRestart() = runBlocking {
        seedBasic()
        val zipFile = tempZip("cancel_src_")
        repository.exportBackup(Role.ADMIN, PASSPHRASE, zipFile)
        val verified = repository.inspectBackup(zipFile, PASSPHRASE)
        val cancellingRepo = makeRepository(provider, keyManager) { throw CancellationException("test-cancel") }
        assertThrows(CancellationException::class.java) {
            runBlocking { cancellingRepo.installVerifiedBackup(verified, PASSPHRASE, null) }
        }
        assertThat(restartCalls.get()).isEqualTo(0)
        Unit
    }

    private fun seedBasic() {
        val db = runBlocking { provider.database() }
        runBlocking {
            db.companyDao().insert(company())
            db.localUserDao().insert(user())
            db.categoryDao().insert(category())
            db.stockItemDao().insert(item(id = "item-before", sku = "SKU-BEFORE", name = "Before Item"))
        }
    }

    private fun tamperLive() {
        val db = runBlocking { provider.database() }
        runBlocking {
            val itemBefore = db.stockItemDao().getById("item-before")!!
            db.stockItemDao().update(itemBefore.copy(deletedAt = 2L, updatedAt = 2L))
            db.stockItemDao().insert(item(id = "item-junk", sku = "SKU-JUNK", name = "Junk Item"))
        }
    }

    private fun downgradeToV8(dbFile: File) {
        System.loadLibrary("sqlcipher")
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY
        val raw = SQLiteDatabase.openDatabase(dbFile.absolutePath, PASSPHRASE, null, flags, null)
        try {
            raw.execSQL("DROP TABLE IF EXISTS notifications")
            // The source export is a v11 DB; make the fixture a true v8 shape.
            // v8/v9 schemas have no local_users.cloud_user_id (see 8.json/9.json),
            // so leaving it would make MIGRATION_9_10 fail with a duplicate column.
            raw.execSQL("DROP INDEX IF EXISTS `index_local_users_cloud_user_id`")
            raw.execSQL("ALTER TABLE `local_users` DROP COLUMN `cloud_user_id`")
            // v11 added outbox protocol columns + their index (MIGRATION_10_11);
            // drop them too or the proof-open migration hits duplicate columns.
            raw.execSQL("DROP INDEX IF EXISTS `index_sync_outbox_status_next_attempt_at`")
            raw.execSQL("ALTER TABLE `sync_outbox` DROP COLUMN `company_id`")
            raw.execSQL("ALTER TABLE `sync_outbox` DROP COLUMN `attempt_count`")
            raw.execSQL("ALTER TABLE `sync_outbox` DROP COLUMN `next_attempt_at`")
            raw.rawQuery("PRAGMA user_version = 8", null).use { it.moveToFirst() }
            raw.execSQL("UPDATE room_master_table SET identity_hash = '" + V8_IDENTITY + "' WHERE id = 42")
            raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        } finally {
            raw.close()
        }
    }

    private fun tempZip(prefix: String): File {
        val file = File(context.cacheDir, prefix + System.nanoTime() + ".zip")
        tempFiles += file
        return file
    }

    private fun openReadOnly(file: File, passphrase: String): SQLiteDatabase =
        SQLiteDatabase.openDatabase(file.absolutePath, passphrase, null, SQLiteDatabase.OPEN_READONLY, null)

    private fun unzipDb(zipFile: File): File {
        val dbOut = File(context.cacheDir, "v8extract_" + System.nanoTime() + ".db")
        tempFiles += dbOut
        ZipInputStream(zipFile.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "shoppi.db") {
                    dbOut.outputStream().use { out -> zip.copyTo(out) }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return dbOut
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

    private fun writeZipWithDbFile(dest: File, manifest: BackupManifest, dbFile: File) {
        ZipOutputStream(BufferedOutputStream(dest.outputStream())).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            val json = BackupManifestJson.encodeToString(BackupManifest.serializer(), manifest)
            zip.write(json.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("shoppi.db"))
            dbFile.inputStream().use { input -> input.copyTo(zip) }
            zip.closeEntry()
        }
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
        passwordHash = hashedPassword.ifEmpty { "hash" }, passwordSalt = "salt", passwordParams = "params",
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
        const val USER_PASSWORD = "correct-horse-battery"
        const val FIXED_NOW = 1_700_000_000_000L
        const val V8_IDENTITY = "07545d0fe070f10814e322f6be82485d"
    }
}
