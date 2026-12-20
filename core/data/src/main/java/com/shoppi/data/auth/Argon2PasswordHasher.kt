package com.shoppi.data.auth

import com.lambdapioneer.argon2kt.Argon2Exception
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import java.security.SecureRandom

/**
 * PasswordHasher backed by Argon2id via Argon2Kt (memory-hard:
 * 64 MiB, 3 iterations, parallelism 1, 16-byte random salt).
 *
 * Encoded hashes start with the Argon2id prefix and embed their own
 * parameters, so verify re-derives using the parameters stored
 * in the encoded value.
 *
 * verify returns false rather than throwing for malformed or
 * foreign encoded strings (including non-Argon2id hashes). It
 * still rejects an empty password as documented on PasswordHasher.
 * Passwords and hashes are never logged, and neither exception
 * messages nor this class include their contents.
 */
class Argon2PasswordHasher : PasswordHasher {

    private val argon2Kt = Argon2Kt()
    private val secureRandom = SecureRandom()

    override fun hash(password: CharArray): PasswordHash {
        require(password.isNotEmpty()) { "Password must not be empty" }

        val passwordBytes = password.toUtf8Bytes()
        val salt = ByteArray(SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        try {
            val result = argon2Kt.hash(
                mode = Argon2Mode.ARGON2_ID,
                password = passwordBytes,
                salt = salt,
                tCostInIterations = T_COST_IN_ITERATIONS,
                mCostInKibibyte = M_COST_IN_KIBIBYTE,
                parallelism = PARALLELISM,
                hashLengthInBytes = HASH_LENGTH_IN_BYTES,
            )
            return PasswordHash(result.encodedOutputAsString())
        } finally {
            passwordBytes.fill(0)
            salt.fill(0)
        }
    }

    override fun verify(password: CharArray, encoded: String): Boolean {
        require(password.isNotEmpty()) { "Password must not be empty" }
        if (!encoded.startsWith(ENCODED_PREFIX)) return false

        val passwordBytes = password.toUtf8Bytes()
        try {
            return argon2Kt.verify(
                mode = Argon2Mode.ARGON2_ID,
                encoded = encoded,
                password = passwordBytes,
            )
        } catch (e: Argon2Exception) {
            return false
        } catch (e: IllegalArgumentException) {
            return false
        } finally {
            passwordBytes.fill(0)
        }
    }

    private fun CharArray.toUtf8Bytes(): ByteArray =
        String(this).toByteArray(Charsets.UTF_8)

    private companion object {
        const val ENCODED_PREFIX = "\$argon2id\$"
        const val SALT_LENGTH_BYTES = 16
        const val T_COST_IN_ITERATIONS = 3
        const val M_COST_IN_KIBIBYTE = 65_536
        const val PARALLELISM = 1
        const val HASH_LENGTH_IN_BYTES = 32
    }
}
