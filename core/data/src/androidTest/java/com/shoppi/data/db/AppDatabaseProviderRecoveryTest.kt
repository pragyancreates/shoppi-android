package com.shoppi.data.db

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.TestDataStores
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.security.DatabaseKeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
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
        keyManager = DatabaseKeyManager(
            testDataStores.create(File(context.cacheDir, "shoppi_recovery_keys_" + suffix + ".preferences_pb")),
        )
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
            context.deleteDatabase(name)
        }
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
        val restoredProvider = AppDatabaseProvider(context, keyManager, restoredName)
        providersToClose += restoredProvider
        seedCompanyInto(restoredProvider, "company-restored", "Restored Traders")
        runBlocking { restoredProvider.closeForRestore() }
        val restoredFile = restoredProvider.databaseFile()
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
    fun markerCorruptLiveNoRollbackDeletesCorruptAndOpensFresh() = runBlocking {
        runBlocking { provider.closeForRestore() }
        provider.databaseFile().parentFile?.mkdirs()
        provider.databaseFile().writeBytes(ByteArray(256) { 0x5A.toByte() })
        File(provider.databaseFile().path + "-wal").writeBytes(ByteArray(64) { 0x5A.toByte() })
        writeMarker()
        assertThat(rollbackFile("").exists()).isFalse()

        val db = provider.database()
        assertThat(db.companyDao().getFirstLiveCompany()).isNull()
        assertThat(markerFile().exists()).isFalse()

        db.companyDao().insert(company("company-fresh", "Fresh Traders"))
        runBlocking { provider.closeForRestore() }
        val relaunched = AppDatabaseProvider(context, keyManager, databaseName)
        providersToClose += relaunched
        val db2 = relaunched.database()
        assertThat(db2.companyDao().getFirstLiveCompany()?.name).isEqualTo("Fresh Traders")
        assertThat(markerFile().exists()).isFalse()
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

    private fun seedCompanyInto(p: AppDatabaseProvider, id: String, name: String) {
        val db = runBlocking { p.database() }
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
