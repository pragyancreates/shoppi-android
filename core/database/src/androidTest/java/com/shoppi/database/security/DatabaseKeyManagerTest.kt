package com.shoppi.database.security

import android.content.Context
import android.database.sqlite.SQLiteException
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DatabaseKeyManagerTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var manager: DatabaseKeyManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dataStoreFile = File(context.cacheDir, "shoppi_security_test_" + System.nanoTime() + ".preferences_pb")
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { dataStoreFile },
        )
        manager = DatabaseKeyManager(dataStore)
    }

    @After
    fun tearDown() {
        runBlocking { manager.clearForTests() }
        dataStoreScope.cancel()
        dataStoreFile.delete()
    }

    @Test
    fun keyIs32BytesAndStableAcrossCalls() = runBlocking {
        val first = manager.getOrCreateKey()
        val second = manager.getOrCreateKey()

        assertThat(first.size).isEqualTo(32)
        assertThat(second.toList()).isEqualTo(first.toList())
    }

    @Test
    fun halfPresentKeyPrefsThrowWithoutOverwriting() {
        val ciphertextKey = stringPreferencesKey(KEY_CIPHERTEXT)
        val ivKey = stringPreferencesKey(KEY_IV)

        // Only ciphertext present: must fail loudly, leaving the lone pref untouched.
        runBlocking { dataStore.edit { it[ciphertextKey] = "ciphertext-only" } }
        assertThrows(IllegalStateException::class.java) { runBlocking { manager.getOrCreateKey() } }
        runBlocking {
            val prefs = dataStore.data.first()
            assertThat(prefs[ciphertextKey]).isEqualTo("ciphertext-only")
            assertThat(prefs[ivKey]).isNull()
        }

        // Only IV present: same contract, no ciphertext invented.
        runBlocking {
            dataStore.edit {
                it.remove(ciphertextKey)
                it[ivKey] = "iv-only"
            }
        }
        assertThrows(IllegalStateException::class.java) { runBlocking { manager.getOrCreateKey() } }
        runBlocking {
            val prefs = dataStore.data.first()
            assertThat(prefs[ciphertextKey]).isNull()
            assertThat(prefs[ivKey]).isEqualTo("iv-only")
        }
    }

    @Test
    fun blankOrUndecodableKeyPrefsThrowWithoutOverwriting() {
        val ciphertextKey = stringPreferencesKey(KEY_CIPHERTEXT)
        val ivKey = stringPreferencesKey(KEY_IV)

        runBlocking {
            dataStore.edit {
                it[ciphertextKey] = ""
                it[ivKey] = "AAAA"
            }
        }
        assertThrows(IllegalStateException::class.java) { runBlocking { manager.getOrCreateKey() } }
        runBlocking {
            val prefs = dataStore.data.first()
            assertThat(prefs[ciphertextKey]).isEqualTo("")
            assertThat(prefs[ivKey]).isEqualTo("AAAA")
        }

        runBlocking { dataStore.edit { it[ciphertextKey] = "not!base64" } }
        assertThrows(IllegalStateException::class.java) { runBlocking { manager.getOrCreateKey() } }
        runBlocking {
            val prefs = dataStore.data.first()
            assertThat(prefs[ciphertextKey]).isEqualTo("not!base64")
            assertThat(prefs[ivKey]).isEqualTo("AAAA")
        }
    }

    @Test
    fun clearForTestsChangesKey() = runBlocking {
        val before = manager.getOrCreateKey()

        manager.clearForTests()
        val after = manager.getOrCreateKey()

        assertThat(after.size).isEqualTo(32)
        assertThat(after.toList()).isNotEqualTo(before.toList())
    }

    @Test
    fun storedCiphertextDoesNotContainRawKey() = runBlocking {
        val key = manager.getOrCreateKey()

        val ciphertextBase64 = dataStore.data.first()[stringPreferencesKey(KEY_CIPHERTEXT)]
        assertThat(ciphertextBase64).isNotNull()
        val ciphertext = Base64.decode(ciphertextBase64, Base64.NO_WRAP)

        assertThat(ciphertextBase64).doesNotContain(Base64.encodeToString(key, Base64.NO_WRAP))
        assertThat(containsSubsequence(ciphertext, key)).isFalse()
    }

    @Test
    fun wrongKeyCannotOpenDatabase() {
        System.loadLibrary("sqlcipher")
        val key = runBlocking { manager.getOrCreateKey() }
        val dbFile = File(context.cacheDir, "wrong_key_test_" + System.nanoTime() + ".db")
        try {
            SQLiteDatabase.openOrCreateDatabase(dbFile, key, null, null, null).use { db ->
                db.execSQL("CREATE TABLE t (id INTEGER PRIMARY KEY, v TEXT)")
                db.execSQL("INSERT INTO t (v) VALUES ('hello')")
            }

            SQLiteDatabase.openOrCreateDatabase(dbFile, key, null, null, null).use { db ->
                db.rawQuery("SELECT v FROM t", null).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getString(0)).isEqualTo("hello")
                }
            }

            val wrongKey = key.copyOf().also { candidate ->
                candidate[0] = (candidate[0].toInt() xor 0x01).toByte()
            }
            assertThrows(SQLiteException::class.java) {
                SQLiteDatabase.openOrCreateDatabase(dbFile, wrongKey, null, null, null).use { db ->
                    db.rawQuery("SELECT v FROM t", null).use { cursor -> cursor.moveToFirst() }
                }
            }
        } finally {
            dbFile.delete()
            File(dbFile.path + "-journal").delete()
            File(dbFile.path + "-wal").delete()
            File(dbFile.path + "-shm").delete()
        }
    }

    private fun containsSubsequence(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        return (0..haystack.size - needle.size).any { start ->
            (0 until needle.size).all { offset -> haystack[start + offset] == needle[offset] }
        }
    }

    private companion object {
        const val KEY_CIPHERTEXT = "db_key_ciphertext"
        const val KEY_IV = "db_key_iv"
    }
}