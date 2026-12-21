package com.shoppi.data.db

import android.content.Context
import com.shoppi.data.auth.DeviceIdentity
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.ShoppiDatabaseFactory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.security.MessageDigest

/** Only a disposable backup candidate may be migrated during proof. Never open
 * the sole copy with a create-capable helper to decide whether it is usable. */
internal object RecoveryValidator {
    fun checkpoint(database: ShoppiDatabase) {
        database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use {
            check(it.moveToFirst())
            check(it.getInt(0) == 0 && it.getInt(1) == 0 && it.getInt(2) == 0) {
                "Recovery checkpoint incomplete: busy=${it.getInt(0)}"
            }
        }
    }

    fun closedDigest(file: File): String {
        check(file.isFile && file.length() >= 512) { "Missing or truncated recovery store" }
        for (suffix in listOf("-wal", "-journal")) {
            val sidecar = File(file.path + suffix)
            check(!sidecar.exists() || (sidecar.isFile && sidecar.length() == 0L)) {
                "Recovery requires a checkpointed store"
            }
        }
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun prepareCandidate(context: Context, file: File, key: ByteArray, companyId: String): String {
        check(file.isFile && file.length() > 0)
        val db = ShoppiDatabaseFactory.create(context, key, file.absolutePath)
        try {
            check(db.companyDao().getById(companyId)?.onboardingCompletedAt != null)
            // Only the incoming copy loses quick unlock. Include the deletion in the sealed digest.
            DeviceIdentity.clearForRestore(db.appSettingDao())
            checkpoint(db)
        } finally {
            db.close()
        }
        val digest = closedDigest(file)
        revalidate(file, key, digest)
        return digest
    }

    suspend fun revalidate(file: File, key: ByteArray, expected: String) {
        currentCoroutineContext().ensureActive()
        check(closedDigest(file) == expected) { "Recovery bytes changed before open" }
        // SQLCipher's corruption handler can remove the path it opens. Give it
        // only a verified disposable copy, including for wrong-key failures.
        val probe = File.createTempFile("reproof-", ".db", file.parentFile)
        try {
            file.copyTo(probe, overwrite = true)
            check(closedDigest(probe) == expected)
            System.loadLibrary("sqlcipher")
            SQLiteDatabase.openDatabase(probe.path, key, null, SQLiteDatabase.OPEN_READONLY, null).use { db ->
                db.rawQuery("PRAGMA integrity_check", null).use {
                    check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext())
                }
                db.rawQuery("SELECT id FROM companies WHERE deleted_at IS NULL LIMIT 1", null).use {
                    check(it.moveToFirst()) { "No live company in recovery store" }
                }
            }
            check(closedDigest(probe) == expected) { "Recovery probe changed after close" }
            check(closedDigest(file) == expected) { "Recovery source changed during proof" }
            currentCoroutineContext().ensureActive()
        } finally {
            listOf("", "-wal", "-shm", "-journal").forEach { File(probe.path + it).delete() }
        }
    }
}
