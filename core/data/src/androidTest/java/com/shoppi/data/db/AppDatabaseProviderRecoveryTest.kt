package com.shoppi.data.db

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.TestDataStores
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.ShoppiDatabaseFactory
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AppDatabaseProviderRecoveryTest {

    private lateinit var context: Context
    private lateinit var testDataStores: TestDataStores
    private lateinit var provider: AppDatabaseProvider
    private lateinit var keyManager: DatabaseKeyManager
    private lateinit var keyStore: DataStore<Preferences>
    private lateinit var databaseName: String
    private val providersToClose = mutableListOf<AppDatabaseProvider>()
    private val databaseNamesToClean = mutableListOf<String>()

    @Before
    fun setUp() {
        System.loadLibrary("sqlcipher")
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        databaseName = "shoppi_recovery_test_" + suffix + ".db"
        databaseNamesToClean += databaseName
        testDataStores = TestDataStores()
        keyStore = testDataStores.create(File(context.cacheDir, "shoppi_recovery_keys_" + suffix + ".preferences_pb"))
        keyManager = DatabaseKeyManager(keyStore)
        provider = AppDatabaseProvider(context, keyManager, databaseName)
        providersToClose += provider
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
            listOf(".store-lock", ".established", ".restore-stage", ".restore-marker.new").forEach {
                File(dir, name + it).delete()
            }
            context.deleteDatabase(name)
        }
    }

    @Test
    fun transientKeyReadPreservesSoleCopyAndTwoReopensRecoverFinancialRows() = runBlocking {
        val (invoice, entry) = seedFinancialRows()
        checkTransientRead(invoice, entry)
    }

    private suspend fun seedFinancialRows(): Pair<InvoiceEntity, SyncOutboxEntity> {
        seedCompany("original", "First")
        val db = provider.database()
        val invoice = InvoiceEntity(
            id = "inv1", companyId = "original", invoiceNo = "A/1", invoiceDate = "2026-01-15",
            buyerName = "Acme", buyerNameKey = "acme", buyerContact = null, buyerAddress = null,
            buyerGstin = null, buyerState = null, buyerStateCode = null, placeOfSupply = null,
            placeOfSupplyCode = null, paymentTerms = "Cash / UPI", taxableSubtotalPaise = 30_000L,
            cgstTotalPaise = 0L, sgstTotalPaise = 0L, igstTotalPaise = 0L, grandTotalPaise = 30_000L,
            roundOffPaise = 0L, amountPaidPaise = 0L, partyId = null, sellerName = "First",
            sellerGstin = null, sellerAddressLine1 = null, sellerAddressLine2 = null, sellerCity = null,
            sellerState = null, sellerStateCode = null, sellerPincode = null, sellerPhone = null,
            sellerEmail = null, sellerBankName = null, sellerBankAccountHolder = null,
            sellerBankAccountNumber = null, sellerBankBranch = null, sellerBankIfsc = null,
            voucherId = null, idempotencyKey = "idem-inv1", payloadFingerprint = "fp",
            source = "app", createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        val entry = SyncOutboxEntity("op1", "invoice", "inv1", "insert", "{}", null, 1L, "PENDING", null)
        db.invoiceDao().insert(invoice)
        db.syncOutboxDao().insert(entry)
        provider.closeForRestore()
        return invoice to entry
    }

    @Test
    fun publicationAndCleanupInterruptionsRetainFinancialRows() = runBlocking {
        val (invoice, entry) = seedFinancialRows()
        val live = provider.databaseFile()
        val candidate = File(live.path + ".fixture")
        // Different encrypted bytes, same business rows. Assert the exact chosen file as well.
        live.copyTo(candidate)
        val other = ShoppiDatabaseFactory.create(context, keyManager.existingKey(), candidate.path)
        other.companyDao().insert(company("second", "Second"))
        RecoveryValidator.checkpoint(other)
        other.close()
        val digest = RecoveryValidator.closedDigest(candidate)
        try {
            for (point in Boundary.entries) {
                val original = live.readBytes()
                var hit = false
                provider.interrupt = {
                    if (it == point) {
                        hit = true
                        throw java.io.IOException("simulated storage failure: $point")
                    }
                }
                if (point.rollback) {
                    provider.interrupt = {
                        if (it == Boundary.ORIGINAL_MOVED) throw CancellationException()
                    }
                    check(runCatching { provider.installCandidate(candidate, digest, {}) {} }.isFailure)
                    provider.interrupt = {
                        if (it == point) {
                            hit = true
                            throw java.io.IOException("rollback interrupted")
                        }
                    }
                }
                val result = runCatching {
                    if (!point.rollback) provider.installCandidate(candidate, digest, {}) {}
                    provider.database()
                }
                check(hit && result.isFailure) { "Missed $point" }
                provider.interrupt = null
                assertThat(provider.availableForSync()).isFalse()
                repeat(2) {
                    val db = provider.database()
                    assertThat(db.invoiceDao().getById("original", "inv1")).isEqualTo(invoice)
                    assertThat(db.syncOutboxDao().pending(2)).containsExactly(entry)
                    assertThat(db.companyDao().getById("second") != null).isEqualTo(point.committed)
                    provider.closeForRestore()
                }
                check(!markerFile().exists() && !provider.rollbackFile().exists())
                live.writeBytes(original)
            }
        } finally {
            candidate.delete()
        }
    }

    @Test
    fun undoAfterRollbackDeletionStillRequiresOriginalDigest() = runBlocking {
        val (invoice, entry) = seedFinancialRows()
        val live = provider.databaseFile()
        val original = live.readBytes()
        moveLiveToRollback()
        writeMarker()
        provider.interrupt = {
            if (it == Boundary.ROLLBACK_REMOVED) throw java.io.IOException("interrupted cleanup")
        }
        check(runCatching { provider.database() }.isFailure)
        check(markerFile().exists() && !provider.rollbackFile().exists())
        provider.interrupt = null
        live.appendBytes(byteArrayOf(1))
        check(runCatching { provider.database() }.isFailure)
        check(markerFile().exists())
        live.writeBytes(original)
        repeat(2) {
            val db = provider.database()
            assertThat(db.invoiceDao().getById("original", "inv1")).isEqualTo(invoice)
            assertThat(db.syncOutboxDao().pending(2)).containsExactly(entry)
            provider.closeForRestore()
        }
    }

    @Test
    fun partialRollbackCopyAndFullDiskLeaveOriginalRecoverable() = runBlocking {
        val (invoice, entry) = seedFinancialRows()
        val live = provider.databaseFile()
        val original = live.readBytes()
        moveLiveToRollback()
        writeMarker()
        val stage = File(live.path + ".restore-stage")
        provider.interrupt = {
            if (it == Boundary.ROLLBACK_COPIED) stage.writeBytes(byteArrayOf(1))
        }
        check(runCatching { provider.database() }.isFailure)
        check(!live.exists() && markerFile().exists())
        check(provider.rollbackFile().readBytes().contentEquals(original))
        provider.interrupt = {
            if (it == Boundary.ROLLBACK_COPIED) throw android.system.ErrnoException("write", android.system.OsConstants.ENOSPC)
        }
        check(runCatching { provider.database() }.exceptionOrNull() is android.system.ErrnoException)
        check(!live.exists() && markerFile().exists())
        check(provider.rollbackFile().readBytes().contentEquals(original))
        provider.interrupt = null
        repeat(2) {
            val db = provider.database()
            assertThat(db.invoiceDao().getById("original", "inv1")).isEqualTo(invoice)
            assertThat(db.syncOutboxDao().pending(2)).containsExactly(entry)
            provider.closeForRestore()
        }
    }

    @Test
    fun headlessOpenAndLostKeyWithMissingMainCannotInitialize() = runBlocking {
        val worker = AppDatabaseProvider(context, keyManager, databaseName, allowFirstInstall = false)
        check(runCatching { worker.database() }.isFailure)
        check(!worker.databaseFile().exists())
        seedCompany("original", "First")
        provider.closeForRestore()
        check(provider.databaseFile().delete())
        keyManager.clearForTests()
        check(runCatching { provider.database() }.isFailure)
        check(!provider.databaseFile().exists())
    }

    @Test
    fun secondProcessExcludedUntilClose() = runBlocking {
        fun available(): Boolean {
            val uri = android.net.Uri.parse("content://${context.packageName}.recoveryprobe")
            val reply = checkNotNull(context.contentResolver.call(uri, "try", databaseName, null))
            check(reply.getInt("pid") != android.os.Process.myPid())
            return reply.getBoolean("available")
        }
        seedCompany("original", "First")
        val duplicate = AppDatabaseProvider(context, keyManager, databaseName)
        check(runCatching { duplicate.database() }.isFailure)
        check(!available())
        provider.closeForRestore()
        check(available())
    }

    @Test
    fun workerLeaseExcludesPublicationAndUnresolvedRollbackBlocksCachedAccess() = runBlocking {
        seedCompany("original", "First")
        provider.withStoreAccess {
            check(runCatching { provider.closeForRestore() }.isFailure)
        }
        provider.rollbackFile().createNewFile()
        check(runCatching { provider.database() }.isFailure)
        provider.withStoreAccess { error("worker bypass") }
        Unit
    }

    private suspend fun checkTransientRead(invoice: InvoiceEntity, entry: SyncOutboxEntity) {
        val closed = provider.databaseFile().readBytes()
        writeMarker()
        val flaky = object : DataStore<Preferences> by keyStore {
            var first = true
            override val data = flow {
                if (first) {
                    first = false
                    throw java.io.IOException("temporary key read")
                }
                emitAll(keyStore.data)
            }
        }
        val retry = AppDatabaseProvider(context, DatabaseKeyManager(flaky), databaseName)
        providersToClose += retry
        assertThat(runCatching { retry.database() }.exceptionOrNull()).isInstanceOf(java.io.IOException::class.java)
        assertThat(markerFile().exists()).isTrue()
        assertThat(provider.databaseFile().readBytes()).isEqualTo(closed)
        repeat(2) {
            val reopened = retry.database()
            assertThat(reopened.companyDao().getFirstLiveCompany()?.id).isEqualTo("original")
            assertThat(reopened.invoiceDao().getById("original", "inv1")).isEqualTo(invoice)
            assertThat(reopened.syncOutboxDao().pending(2)).containsExactly(entry)
            retry.closeForRestore()
        }
    }

    @Test
    fun restoreCloseRequiresReleasedReaderAndPersistsLaterCommit() = runBlocking {
        seedCompany("first", "First")
        val db = provider.database()
        val file = provider.databaseFile()
        val before = file.readBytes()
        SQLiteDatabase.openDatabase(
            file.path, keyManager.existingKey(), null, SQLiteDatabase.OPEN_READONLY, null,
        ).use { reader ->
            // SAVEPOINT starts a deferred transaction; a consumed cursor alone
            // releases its snapshot. Assert the old snapshot after another commit.
            reader.execSQL("SAVEPOINT pinned")
            fun count() = reader.rawQuery("SELECT count(*) FROM companies", null).use {
                check(it.moveToFirst())
                it.getInt(0)
            }
            assertThat(count()).isEqualTo(1)
            db.companyDao().insert(company("second", "Second"))
            assertThat(count()).isEqualTo(1)
            assertThat(file.readBytes()).isEqualTo(before)
            assertThat(File(file.path + "-wal").length()).isGreaterThan(0L)
            val failure = runCatching { provider.closeForRestore() }.exceptionOrNull()
            assertThat(failure).hasMessageThat().contains("busy=1")
            assertThat(db.isOpen).isTrue()
            reader.execSQL("RELEASE pinned")
        }
        provider.closeForRestore()
        assertThat(file.readBytes()).isNotEqualTo(before)
        assertThat(File(file.path + "-wal").length()).isEqualTo(0L)
        writeMarker()
        repeat(2) {
            assertThat(provider.database().companyDao().getById("second")?.name).isEqualTo("Second")
            provider.closeForRestore()
        }
    }

    @Test
    fun missingMainAfterSetupIsNotAFirstInstall() = runBlocking {
        seedCompany("existing", "Original")
        provider.closeForRestore()
        check(provider.databaseFile().delete())
        assertThat(runCatching { provider.database() }.isFailure).isTrue()
        assertThat(provider.databaseFile().exists()).isFalse()
        Unit
    }

    @Test
    fun missingAndEmptyRecoveryStoresAreNeverInitialized() = runBlocking {
        keyManager.getOrCreateKey()
        writeMarker()
        assertThat(runCatching { provider.database() }.isFailure).isTrue()
        assertThat(provider.databaseFile().exists()).isFalse()
        provider.databaseFile().createNewFile()
        assertThat(runCatching { provider.database() }.isFailure).isTrue()
        assertThat(provider.databaseFile().length()).isEqualTo(0L)
        assertThat(markerFile().exists()).isTrue()
    }

    @Test
    fun wrongKeyLeavesClosedLiveAndRollbackUntouched() = runBlocking {
        seedCompany("first", "First")
        provider.closeForRestore()
        val main = provider.databaseFile()
        val bytes = main.readBytes()
        main.copyTo(rollbackFile(""))
        writeMarker()
        val wrong = DatabaseKeyManager(testDataStores.create(File(context.cacheDir, "$databaseName.wrong.preferences_pb")))
        wrong.getOrCreateKey()
        val other = AppDatabaseProvider(context, wrong, databaseName)
        providersToClose += other
        assertThat(runCatching { other.database() }.isFailure).isTrue()
        assertThat(main.readBytes()).isEqualTo(bytes)
        assertThat(rollbackFile("").readBytes()).isEqualTo(bytes)
        assertThat(markerFile().exists()).isTrue()
        assertThat(provider.database().companyDao().getById("first")?.name).isEqualTo("First")
        Unit
    }

    @Test
    fun markerAndRollbackWithLiveMissingReinstatesOld() = runBlocking {
        seedCompany("company-old", "Old Traders")
        runBlocking { provider.closeForRestore() }
        moveLiveToRollback()
        writeMarker()
        assertThat(provider.databaseFile().exists()).isFalse()
        val db = provider.database()
        assertThat(db.companyDao().getFirstLiveCompany()?.name).isEqualTo("Old Traders")
        assertThat(markerFile().exists()).isFalse()
        Unit
    }

    @Test
    fun markerCorruptLiveReinstatesRollbackAndOpens() = runBlocking {
        seedCompany("company-old", "Old Traders")
        runBlocking { provider.closeForRestore() }
        moveLiveToRollback()
        provider.databaseFile().writeBytes(ByteArray(256) { 0x5A.toByte() })
        writeMarker()
        val db = provider.database()
        assertThat(db.companyDao().getFirstLiveCompany()?.name).isEqualTo("Old Traders")
        assertThat(markerFile().exists()).isFalse()
        assertThat(rollbackFile("").exists()).isFalse()
        Unit
    }

    @Test
    fun markerValidLiveOpensRestoredAndCleansMarkerAndRollback() = runBlocking {
        seedCompany("company-old", "Old Traders")
        runBlocking { provider.closeForRestore() }
        // Rollback = copy of the old live DB.
        Files.copy(provider.databaseFile().toPath(), rollbackFile("").toPath(), StandardCopyOption.REPLACE_EXISTING)
        // Restored live = a different valid DB seeded under another name with same key.
        val restoredName = "shoppi_recovery_restored_" + System.nanoTime() + ".db"
        databaseNamesToClean += restoredName
        val restored = ShoppiDatabaseFactory.create(context, keyManager.existingKey(), restoredName)
        try {
            restored.companyDao().insert(company("company-restored", "Restored Traders"))
        } finally {
            restored.close()
        }
        val restoredFile = context.getDatabasePath(restoredName)
        Files.copy(restoredFile.toPath(), provider.databaseFile().toPath(), StandardCopyOption.REPLACE_EXISTING)
        deleteSidecars(restoredFile)
        writeMarker()
        val db = provider.database()
        assertThat(db.companyDao().getFirstLiveCompany()?.name).isEqualTo("Restored Traders")
        assertThat(markerFile().exists()).isFalse()
        assertThat(rollbackFile("").exists()).isFalse()
        Unit
    }

    @Test
    fun markerCorruptLiveNoRollbackPreservesOnlyCopyAcrossRetries() = runBlocking {
        keyManager.getOrCreateKey()
        runBlocking { provider.closeForRestore() }
        provider.databaseFile().parentFile?.mkdirs()
        provider.databaseFile().writeBytes(ByteArray(256) { 0x5A.toByte() })
        File(provider.databaseFile().path + "-wal").writeBytes(ByteArray(64) { 0x5A.toByte() })
        writeMarker()
        assertThat(rollbackFile("").exists()).isFalse()

        val main = provider.databaseFile().readBytes()
        val wal = File(provider.databaseFile().path + "-wal")
        val frames = wal.readBytes()
        repeat(2) {
            assertThat(runCatching { provider.database() }.isFailure).isTrue()
            assertThat(markerFile().exists()).isTrue()
            assertThat(provider.databaseFile().readBytes()).isEqualTo(main)
            assertThat(wal.readBytes()).isEqualTo(frames)
        }
        Unit
    }

    @Test
    fun noMarkerNormalOpenAndNoRecoveryFiles() = runBlocking {
        seedCompany("company-old", "Old Traders")
        runBlocking { provider.closeForRestore() }
        assertThat(markerFile().exists()).isFalse()
        assertThat(rollbackFile("").exists()).isFalse()
        val db = provider.database()
        assertThat(db.companyDao().getFirstLiveCompany()?.name).isEqualTo("Old Traders")
        assertThat(markerFile().exists()).isFalse()
        assertThat(rollbackFile("").exists()).isFalse()
        Unit
    }

    @Test
    fun markerAndLiveMissing_corruptRollbackKeepsMarkerAndThrows() = runBlocking {
        keyManager.getOrCreateKey()
        provider.databaseFile().parentFile?.mkdirs()
        rollbackFile("").writeBytes(ByteArray(256) { 0x5A.toByte() })
        writeMarker()
        assertThat(provider.databaseFile().exists()).isFalse()

        var failure: Throwable? = null
        try {
            provider.database()
        } catch (e: Throwable) {
            failure = e
        }
        assertThat(failure).isNotNull()
        assertThat(markerFile().exists()).isTrue()
        assertThat(rollbackFile("").exists()).isTrue()
        Unit
    }

    @Test
    fun markerAndCorruptLiveAndCorruptRollback_retryFailureKeepsMarkerAndRollback() = runBlocking {
        keyManager.getOrCreateKey()
        provider.databaseFile().parentFile?.mkdirs()
        provider.databaseFile().writeBytes(ByteArray(256) { 0x5A.toByte() })
        rollbackFile("").writeBytes(ByteArray(256) { 0x5A.toByte() })
        writeMarker()

        var failure: Throwable? = null
        try {
            provider.database()
        } catch (e: Throwable) {
            failure = e
        }
        assertThat(failure).isNotNull()
        assertThat(markerFile().exists()).isTrue()
        assertThat(rollbackFile("").exists()).isTrue()
        Unit
    }

    @Test
    fun markerValidLive_cancellationDuringKeyLookupKeepsMarker() = runBlocking {
        seedCompany("company-old", "Old Traders")
        runBlocking { provider.closeForRestore() }
        writeMarker()
        assertThat(markerFile().exists()).isTrue()

        // No production seam is needed: a DataStore whose flow throws on
        // collection makes getOrCreateKey() cancel deterministically.
        val cancellingKeyManager = DatabaseKeyManager(CancellingKeyDataStore())
        val cancelledProvider = AppDatabaseProvider(context, cancellingKeyManager, databaseName)
        providersToClose += cancelledProvider

        var cancellationSeen = false
        try {
            cancelledProvider.database()
            fail("expected CancellationException during key lookup")
        } catch (e: CancellationException) {
            cancellationSeen = true
        }
        assertThat(cancellationSeen).isTrue()
        assertThat(markerFile().exists()).isTrue()
        Unit
    }

    @Test
    fun closeForRestoreRaceNeverReturnsClosedDatabase() = runBlocking {
        seedCompany("company-old", "Old Traders")
        runBlocking { provider.closeForRestore() }

        // The hook runs under the provider's mutex at hand-off. A close
        // attempted from another thread cannot complete until database() has
        // released that mutex, so the returned handle cannot be pre-closed.
        val closeFinished = CountDownLatch(1)
        provider.beforeReturnDatabaseHookForTest = { db ->
            Thread {
                runBlocking { provider.closeForRestore() }
                closeFinished.countDown()
            }.start()
            // Room opens lazily on first use; open the handle while the
            // provider mutex is still held so isOpen is meaningful here.
            db.openHelper.writableDatabase
            assertThat(closeFinished.await(100, TimeUnit.MILLISECONDS)).isFalse()
            assertThat(db.isOpen).isTrue()
        }
        val db = provider.database()
        provider.beforeReturnDatabaseHookForTest = null
        assertThat(closeFinished.await(5, TimeUnit.SECONDS)).isTrue()

        // After the concurrent close, a fresh call is a new, open instance
        // (Room opens lazily on first use).
        val fresh = provider.database()
        fresh.openHelper.writableDatabase
        assertThat(fresh.isOpen).isTrue()
        assertThat(fresh).isNotSameInstanceAs(db)
        Unit
    }

    private fun seedCompany(id: String, name: String) {
        val db = runBlocking { provider.database() }
        runBlocking { db.companyDao().insert(company(id, name)) }
    }

    private fun markerFile(): File {
        val dir = provider.databaseFile().parentFile
        return File(dir, databaseName + ".restore-marker")
    }

    private fun rollbackFile(suffix: String): File {
        val dir = provider.databaseFile().parentFile
        return File(dir, databaseName + ".rollback" + suffix)
    }

    private fun writeMarker() {
        markerFile().parentFile?.mkdirs()
        markerFile().writeBytes(ByteArray(0))
    }

    private fun moveLiveToRollback() {
        val livePath = provider.databaseFile().path
        listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
            val src = File(livePath + suffix)
            if (src.exists()) {
                Files.move(src.toPath(), rollbackFile(suffix).toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    private fun deleteSidecars(file: File) {
        File(file.path + "-wal").delete()
        File(file.path + "-shm").delete()
        File(file.path + "-journal").delete()
    }

    private fun company(id: String, name: String): CompanyEntity = CompanyEntity(
        id = id, name = name, gstin = null,
        phone = null, email = null, addressLine1 = null, addressLine2 = null,
        city = null, state = null, stateCode = null, pincode = null,
        invoicePrefix = "A/", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null,
        shopType = null, onboardingCompletedAt = 1L, cloudCompanyId = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    /** DataStore that cancels deterministically when getOrCreateKey() collects it. */
    private class CancellingKeyDataStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flow {
            throw CancellationException("injected cancellation during key lookup")
        }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            throw UnsupportedOperationException("not used by this test")
        }
    }
}
