package com.shoppi.database.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class DatabaseKeyManager(
    private val dataStore: DataStore<Preferences>,
) {

    private enum class KeyUse { FIRST_INSTALL, EXISTING, CREATE_OR_LOAD }

    suspend fun getOrCreateKey(): ByteArray = loadKey(KeyUse.CREATE_OR_LOAD)

    suspend fun existingKey(): ByteArray = loadKey(KeyUse.EXISTING)

    suspend fun createFirstInstallKey(): ByteArray = loadKey(KeyUse.FIRST_INSTALL)

    private suspend fun loadKey(use: KeyUse): ByteArray = mutex.withLock {
        val preferences = dataStore.data.first()
        val ciphertextBase64 = preferences[KEY_CIPHERTEXT]
        val ivBase64 = preferences[KEY_IV]

        if (ciphertextBase64 == null && ivBase64 == null) {
            check(use != KeyUse.EXISTING) { "Existing database key unavailable" }
            val dbKey = ByteArray(DB_KEY_BYTES).also { SecureRandom().nextBytes(it) }
            val (ciphertext, iv) = encrypt(dbKey)
            dataStore.edit { editable ->
                editable[KEY_CIPHERTEXT] = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
                editable[KEY_IV] = Base64.encodeToString(iv, Base64.NO_WRAP)
            }
            return@withLock dbKey
        }

        // A partially-written key state almost certainly belongs to an existing DB.
        // Never overwrite it: doing so would silently orphan that database.
        if (ciphertextBase64.isNullOrBlank() || ivBase64.isNullOrBlank()) {
            throw IllegalStateException(CORRUPT_PREFS_MESSAGE)
        }

        check(use != KeyUse.FIRST_INSTALL) { "Database missing for an existing key" }
        val ciphertext = decodeBase64(ciphertextBase64)
        val iv = decodeBase64(ivBase64)
        return@withLock decrypt(ciphertext = ciphertext, iv = iv)
    }

    suspend fun clearForTests() = mutex.withLock {
        dataStore.edit { preferences ->
            preferences.remove(KEY_CIPHERTEXT)
            preferences.remove(KEY_IV)
        }
    }

    private fun decodeBase64(encoded: String): ByteArray = try {
        Base64.decode(encoded, Base64.NO_WRAP)
    } catch (_: IllegalArgumentException) {
        // Fixed message and no cause logging: never surface key material.
        throw IllegalStateException(CORRUPT_PREFS_MESSAGE)
    }

    private fun encrypt(plaintext: ByteArray): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateWrappingKey())
        return cipher.doFinal(plaintext) to cipher.iv
    }

    private fun decrypt(ciphertext: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateWrappingKey(),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        return cipher.doFinal(ciphertext)
    }

    private fun getOrCreateWrappingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getEntry(KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry
        existing?.let { return it.secretKey }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val parameterSpec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(WRAPPING_KEY_BITS)
            .build()
        return keyGenerator.apply { init(parameterSpec) }.generateKey()
    }

    private companion object {
        const val KEYSTORE_ALIAS = "shoppi_db_key_wrap_v1"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val CIPHER_ALGORITHM = "AES/GCM/NoPadding"
        const val DB_KEY_BYTES = 32
        const val WRAPPING_KEY_BITS = 256
        const val GCM_TAG_BITS = 128
        const val CORRUPT_PREFS_MESSAGE = "Corrupt database key preferences"
        val KEY_CIPHERTEXT = stringPreferencesKey("db_key_ciphertext")
        val KEY_IV = stringPreferencesKey("db_key_iv")
        val mutex = Mutex()
    }
}
