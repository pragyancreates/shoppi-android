package com.shoppi.data.backup

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.TestDataStores
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.user.PermissionDeniedException
import com.shoppi.database.ShoppiDatabase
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
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream

/**
 * M20 Task 2: BackupRepository.exportBackup + AppDatabaseProvider surface.
 * Fresh temp database per test via AppDatabaseProvider + temp key manager,
 * mirroring EncryptedDatabaseRestartTest setup/teardown.
 */
@RunWith(AndroidJUnit4::class)
class BackupExportTest {

    private lateinit var context: Context
    private lateinit var testDataStores: TestDataStores
    private lateinit var provider: AppDatabaseProvider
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
        databaseName = "shoppi_backup_test_" + suffix + ".db"
        testDataStores = TestDataStores()
        val keyManager = DatabaseKeyManager(
            testDataStores.create(File(context.cacheDir, "shoppi_backup_keys_" + suffix + ".preferences_pb")),
        )
        noticeStore = DataStoreBackupNoticeStore(
            testDataStores.create(File(context.cacheDir, "shoppi_backup_notice_" + suffix + ".preferences_pb")),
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
    }

    @Test
    fun exportWithQuotePassphraseProducesValidZip() = runBlocking {
        seedBasic()
        val db = provider.database()
        // Row inserted after seeding, immediately before export (WAL-only until checkpoint).
        db.stockItemDao().insert(item(id = "item-late", sku = "SKU-LATE", name = "Late Item"))
        val dest = tempZip("backup_out_")
        val manifest = repository.exportBackup(Role.ADMIN, PASSPHRASE, dest)
        assertThat(manifest.formatVersion).isEqualTo(1)
        assertThat(manifest.schemaVersion).isEqualTo(SHOPPI_CURRENT_SCHEMA_VERSION)
        assertThat(manifest.companyId).isEqualTo("company-1")
        assertThat(manifest.companyName).isEqualTo("Acme Traders")
        assertThat(manifest.createdAtEpochMillis).isEqualTo(FIXED_NOW)
        val unzipped = unzip(dest)
        assertThat(unzipped.entryNames).containsExactly("manifest.json", "shoppi.db").inOrder()
        assertThat(unzipped.manifest).isEqualTo(manifest)
        assertThat(manifest.dbBytes).isEqualTo(unzipped.dbFile.length())
        assertThat(manifest.sha256Hex).isEqualTo(sha256Hex(unzipped.dbFile))
        openReadOnly(unzipped.dbFile, PASSPHRASE).use { raw ->
            raw.rawQuery("PRAGMA integrity_check", null).use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0)).isEqualTo("ok")
            }
            raw.rawQuery("SELECT name FROM stock_items WHERE id = 'item-late'", null).use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0)).isEqualTo("Late Item")
            }
            raw.rawQuery("SELECT name FROM companies WHERE id = 'company-1'", null).use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0)).isEqualTo("Acme Traders")
            }
        }
        assertThrows(SQLiteException::class.java) {
            openReadOnly(unzipped.dbFile, "wrong-passphrase").use { raw ->
                raw.rawQuery("SELECT name FROM companies LIMIT 1", null).use { c -> c.moveToFirst() }
            }
        }
        val leftovers = context.cacheDir.listFiles()?.filter { it.name.startsWith("backup-snapshot-") } ?: emptyList()
        assertThat(leftovers).isEmpty()
        Unit
    }

    @Test
    fun inventorRoleDeniedAndDestAbsent() {
        seedBasic()
        val dest = tempZip("inventor_")
        assertThrows(PermissionDeniedException::class.java) {
            runBlocking { repository.exportBackup(Role.INVENTOR, PASSPHRASE, dest) }
        }
        assertThat(dest.exists()).isFalse()
    }

    @Test
    fun emptyDbNoLiveCompanyThrows() {
        runBlocking { provider.database() }
        val dest = tempZip("empty_")
        val error = assertThrows(BackupException.NoLiveCompany::class.java) {
            runBlocking { repository.exportBackup(Role.ADMIN, PASSPHRASE, dest) }
        }
        assertThat(error.message).isEqualTo(NO_COMPANY_MESSAGE)
        assertThat(dest.exists()).isFalse()
    }

    @Test
    fun concurrentWriterSnapshotIntegrityAndPairConsistency() = runBlocking {
        seedBasic()
        val db = provider.database()
        seedBulk2000(db)
        val stop = AtomicBoolean(false)
        val pairsDone = AtomicInteger(0)
        val firstFailure = AtomicReference<String?>(null)
        val writer = Thread {
            var n = 0
            while (!stop.get()) {
                n++
                val idx = n
                try {
                    db.runInTransaction {
                        runBlocking {
                            db.categoryDao().insert(categoryPair(idx))
                            db.stockItemDao().insert(itemPair(idx))
                        }
                    }
                    pairsDone.incrementAndGet()
                } catch (e: Exception) {
                    firstFailure.compareAndSet(null, e.javaClass.name + ": " + e.message)
                }
            }
        }
        writer.isDaemon = true
        writer.start()
        Thread.sleep(300)
        val dest = tempZip("writer_")
        val manifest = repository.exportBackup(Role.ADMIN, PASSPHRASE, dest)
        stop.set(true)
        writer.join(15_000)
        assertThat(writer.isAlive).isFalse()
        assertThat(pairsDone.get()).isGreaterThan(0)
        val unzipped = unzip(dest)
        assertThat(manifest.sha256Hex).isEqualTo(sha256Hex(unzipped.dbFile))
        openReadOnly(unzipped.dbFile, PASSPHRASE).use { raw ->
            raw.rawQuery("PRAGMA integrity_check", null).use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0)).isEqualTo("ok")
            }
            val itemIds = mutableSetOf<String>()
            raw.rawQuery("SELECT id FROM stock_items WHERE id LIKE 'pair-item-%'", null).use { c ->
                while (c.moveToNext()) itemIds += c.getString(0)
            }
            val catIds = mutableSetOf<String>()
            raw.rawQuery("SELECT id FROM categories WHERE id LIKE 'pair-cat-%'", null).use { c ->
                while (c.moveToNext()) catIds += c.getString(0)
            }
            val mismatched = mutableListOf<String>()
            for (id in itemIds) {
                val n = id.removePrefix("pair-item-")
                if ("pair-cat-" + n !in catIds) mismatched += id
            }
            for (id in catIds) {
                val n = id.removePrefix("pair-cat-")
                if ("pair-item-" + n !in itemIds) mismatched += id
            }
            assertThat(mismatched).isEmpty()
        }
        Unit
    }

    @Test
    fun largeSeedExportShaMatches() = runBlocking {
        seedBasic()
        val db = provider.database()
        seedBulk2000(db)
        val dest = tempZip("large_")
        val manifest = repository.exportBackup(Role.ADMIN, PASSPHRASE, dest)
        val unzipped = unzip(dest)
        assertThat(manifest.dbBytes).isEqualTo(unzipped.dbFile.length())
        assertThat(manifest.sha256Hex).isEqualTo(sha256Hex(unzipped.dbFile))
        openReadOnly(unzipped.dbFile, PASSPHRASE).use { raw ->
            raw.rawQuery("SELECT COUNT(*) FROM stock_items", null).use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getLong(0)).isAtLeast(2000L)
            }
        }
        Unit
    }

    @Test
    fun destParentDirsCreated() = runBlocking {
        seedBasic()
        val dest = File(
            context.cacheDir,
            "deep_" + System.nanoTime() + "/a/b/backup.zip",
        )
        tempFiles += dest
        val manifest = repository.exportBackup(Role.ADMIN, PASSPHRASE, dest)
        assertThat(dest.exists()).isTrue()
        assertThat(manifest.schemaVersion).isEqualTo(SHOPPI_CURRENT_SCHEMA_VERSION)
        val unzipped = unzip(dest)
        assertThat(unzipped.entryNames).containsExactly("manifest.json", "shoppi.db").inOrder()
        Unit
    }

    @Test
    fun noticeStoreSaveConsumeOnce() = runBlocking {
        noticeStore.save("restore failed somewhere")
        assertThat(noticeStore.consume()).isEqualTo("restore failed somewhere")
        assertThat(noticeStore.consume()).isNull()
        Unit
    }

    @Test
    fun providerSurfaceDatabaseFileAndCloseForRestore() = runBlocking {
        assertThat(provider.databaseName).isEqualTo(databaseName)
        assertThat(provider.databaseFile().name).isEqualTo(databaseName)
        assertThat(provider.databaseFile().absolutePath)
            .isEqualTo(context.getDatabasePath(databaseName).absolutePath)
        seedBasic()
        val first = provider.database()
        provider.closeForRestore()
        val second = provider.database()
        assertThat(second).isNotSameInstanceAs(first)
        assertThat(second.companyDao().getById("company-1")?.name).isEqualTo("Acme Traders")
        Unit
    }

    private fun databaseBlocking(): ShoppiDatabase = runBlocking { provider.database() }

    private fun seedBasic() {
        val db = databaseBlocking()
        runBlocking {
            db.companyDao().insert(company())
            db.localUserDao().insert(user())
            db.categoryDao().insert(category())
            db.stockItemDao().insert(item(id = "item-before", sku = "SKU-BEFORE", name = "Before Item"))
        }
    }

    private fun seedBulk2000(db: ShoppiDatabase) {
        var i = 0
        while (i < 2000) {
            val chunkStart = i
            db.runInTransaction {
                runBlocking {
                    repeat(250) {
                        val n = chunkStart + it
                        db.stockItemDao().insert(
                            item(id = "bulk-" + n, sku = "SKU-BULK-" + n, name = "Bulk " + n),
                        )
                    }
                }
            }
            i += 250
        }
    }

    private fun tempZip(prefix: String): File {
        val file = File(context.cacheDir, prefix + System.nanoTime() + ".zip")
        tempFiles += file
        return file
    }

    private fun openReadOnly(file: File, passphrase: String): SQLiteDatabase =
        SQLiteDatabase.openDatabase(
            file.absolutePath, passphrase, null, SQLiteDatabase.OPEN_READONLY, null,
        )

    private data class Unzipped(
        val entryNames: List<String>,
        val dbFile: File,
        val manifest: BackupManifest,
    )

    private fun unzip(zipFile: File): Unzipped {
        val names = mutableListOf<String>()
        val dbOut = File(context.cacheDir, "extracted_" + System.nanoTime() + ".db")
        tempFiles += dbOut
        var manifest: BackupManifest? = null
        ZipInputStream(zipFile.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                names += entry.name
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
        return Unzipped(names, dbOut, manifest!!)
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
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

    private fun categoryPair(i: Int): CategoryEntity = CategoryEntity(
        id = "pair-cat-" + i, companyId = "company-1", name = "PairCat" + i, slug = "paircat" + i,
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

    private fun itemPair(i: Int): StockItemEntity = item(
        id = "pair-item-" + i, sku = "SKU-PAIR-" + i, name = "PairItem" + i,
    ).copy(categoryId = "pair-cat-" + i)

    private companion object {
        const val PASSPHRASE = "p@ss 'word"
        const val FIXED_NOW = 1_700_000_000_000L
    }
}
