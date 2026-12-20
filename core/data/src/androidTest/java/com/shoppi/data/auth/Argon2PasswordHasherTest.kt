package com.shoppi.data.auth

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Argon2PasswordHasherTest {

    private val hasher = Argon2PasswordHasher()

    @Test
    fun hashThenVerifyReturnsTrueForCorrectPassword() {
        val password = PASSWORD.toCharArray()
        try {
            val hash = hasher.hash(password)

            assertThat(password).isEqualTo(PASSWORD.toCharArray())
            assertThat(hasher.verify(password, hash.encoded)).isTrue()
        } finally {
            password.fill('\u0000')
        }
    }

    @Test
    fun verifyReturnsFalseForWrongPassword() {
        val password = PASSWORD.toCharArray()
        val wrongPassword = WRONG_PASSWORD.toCharArray()
        try {
            val hash = hasher.hash(password)

            assertThat(hasher.verify(wrongPassword, hash.encoded)).isFalse()
        } finally {
            password.fill('\u0000')
            wrongPassword.fill('\u0000')
        }
    }

    @Test
    fun twoHashesOfSamePasswordDifferDueToRandomSalt() {
        val password = PASSWORD.toCharArray()
        try {
            val first = hasher.hash(password)
            val second = hasher.hash(password)

            assertThat(first.encoded).isNotEqualTo(second.encoded)
            assertThat(hasher.verify(password, first.encoded)).isTrue()
            assertThat(hasher.verify(password, second.encoded)).isTrue()
        } finally {
            password.fill('\u0000')
        }
    }

    @Test
    fun encodedHashStartsWithArgon2idPrefix() {
        val password = PASSWORD.toCharArray()
        try {
            val hash = hasher.hash(password)

            assertThat(hash.encoded).startsWith("\$argon2id\$")
            assertThat(hash.encoded).contains("\$m=65536,t=3,p=1\$")
        } finally {
            password.fill('\u0000')
        }
    }

    @Test
    fun verifyReturnsFalseForMalformedOrForeignEncodedStrings() {
        val password = PASSWORD.toCharArray()
        try {
            assertThat(hasher.verify(password, "not-a-hash")).isFalse()
            assertThat(hasher.verify(password, "")).isFalse()
            assertThat(hasher.verify(password, "\$argon2id\$v=19\$m=65536,t=3,p=1\$AAAA\$BBBB")).isFalse()
            assertThat(hasher.verify(password, "\$2a\$10\$someforeignbcrypthashvaluehere")).isFalse()
        } finally {
            password.fill('\u0000')
        }
    }

    /**
     * Caller contract (see [PasswordHasher]): callers reject empty
     * passwords before calling the hasher. The hasher must not silently
     * accept an empty password either, so it rejects it explicitly
     * instead of hashing an empty byte array.
     */
    @Test
    fun emptyPasswordIsRejectedRatherThanSilentlyAccepted() {
        val empty = CharArray(0)
        try {
            assertThrows(IllegalArgumentException::class.java) {
                hasher.hash(empty)
            }
            assertThrows(IllegalArgumentException::class.java) {
                hasher.verify(empty, "\$argon2id\$v=19\$m=65536,t=3,p=1\$AAAA\$BBBB")
            }
        } finally {
            empty.fill('\u0000')
        }
    }

    private companion object {
        const val PASSWORD = "correct horse battery staple"
        const val WRONG_PASSWORD = "Tr0ub4dor&3 wrong"
    }
}
