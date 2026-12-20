package com.shoppi.app.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.di.AppGraph
import com.shoppi.data.backup.BackupException
import com.shoppi.data.user.PermissionDeniedException
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.model.auth.Role
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * M20 Task 7 wiring proof: the production graph instance exports and
 * inspects a backup end to end. No restore install is attempted here
 * (the production restart seam exits the process); install+restart is
 * pinned by the :core:data T4 fake-seam tests and the gate rows.
 * Setup/teardown mirror AppGraphTest; seeding mirrors the :core:data
 * BackupExportTest company/user factories.
 */
@RunWith(AndroidJUnit4::class)
class BackupWiringTest {

    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private lateinit var databaseName: String
    private lateinit var keyStoreFileName: String
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        databaseName = "shoppi_backup_wiring_test_" + suffix + ".db"
        keyStoreFileName = "shoppi_backup_wiring_test_" + suffix + ".preferences_pb"
        graph = AppGraph(
            context = context,
            databaseName = databaseName,
            keyStoreFileName = keyStoreFileName,
        )
        runBlocking {
            graph.init()
            graph.companyDao.insert(company())
            graph.localUserDao.insert(user())
        }
    }

    @After
    fun tearDown() {
        try {
            if (::graph.isInitialized) {
                runBlocking { graph.databaseProvider.database() }.close()
            }
        } catch (_: Exception) {
        }
        try {
            context.deleteDatabase(databaseName)
        } catch (_: Exception) {
        }
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        if (::keyStoreFileName.isInitialized) {
            File(File(context.filesDir, "datastore"), keyStoreFileName).delete()
        }
        tempFiles.forEach { file ->
            file.delete()
            File(file.path + "-wal").delete()
            File(file.path + "-shm").delete()
            File(file.path + "-journal").delete()
        }
    }

    @Test
    fun graphInitializesWithBackupRepository() {
        assertThat(graph.backupRepository).isNotNull()
    }

    @Test
    fun graphBackupRepositoryExportsAndInspectsSeededCompany() = runBlocking {
        val dest = tempZip("wiring_export_")
        val manifest = graph.backupRepository.exportBackup(Role.ADMIN, PASSPHRASE, dest)
        assertThat(dest.exists()).isTrue()
        assertThat(dest.length()).isGreaterThan(0L)
        assertThat(manifest.companyId).isEqualTo(COMPANY_ID)
        assertThat(manifest.companyName).isEqualTo(COMPANY_NAME)

        val verified = graph.backupRepository.inspectBackup(dest, PASSPHRASE)
        tempFiles += verified.candidateFile
        assertThat(verified.companyId).isEqualTo(COMPANY_ID)
        assertThat(verified.companyName).isEqualTo(COMPANY_NAME)
        Unit
    }

    @Test
    fun inspectWithWrongPassphraseThrowsWrongPassphrase() = runBlocking {
        val dest = tempZip("wiring_wrong_")
        graph.backupRepository.exportBackup(Role.ADMIN, PASSPHRASE, dest)
        assertThrows(BackupException.WrongPassphrase::class.java) {
            runBlocking { graph.backupRepository.inspectBackup(dest, WRONG_PASSPHRASE) }
        }
        Unit
    }

    @Test
    fun exportAsInventorThrowsPermissionDenied() {
        val dest = tempZip("wiring_inventor_")
        assertThrows(PermissionDeniedException::class.java) {
            runBlocking { graph.backupRepository.exportBackup(Role.INVENTOR, PASSPHRASE, dest) }
        }
        assertThat(dest.exists()).isFalse()
    }

    private fun tempZip(prefix: String): File {
        val file = File(context.cacheDir, prefix + System.nanoTime() + ".zip")
        tempFiles += file
        return file
    }

    private fun company(): CompanyEntity = CompanyEntity(
        id = COMPANY_ID, name = COMPANY_NAME, gstin = "18ABCDE1234F1Z5",
        phone = null, email = null, addressLine1 = null, addressLine2 = null,
        city = null, state = null, stateCode = null, pincode = null,
        invoicePrefix = "A/", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null,
        shopType = null, onboardingCompletedAt = 1L, cloudCompanyId = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun user(): LocalUserEntity = LocalUserEntity(
        id = "user-1", companyId = COMPANY_ID, username = "alice",
        email = "alice@example.com", displayName = "Alice", role = "admin",
        passwordHash = "hash", passwordSalt = "salt", passwordParams = "params",
        isActive = true, failedAttempts = 0, lockedUntil = null, lastLoginAt = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private companion object {
        const val COMPANY_ID = "company-1"
        const val COMPANY_NAME = "Acme Traders"
        const val PASSPHRASE = "backup-passphrase-1"
        const val WRONG_PASSPHRASE = "wrong-passphrase-1"
    }
}
