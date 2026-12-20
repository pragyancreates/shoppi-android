package com.shoppi.app.biometric

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

class AndroidBiometricAuthenticatorProviderTest {

    @Test
    fun nullProviderIsUnavailable() {
        val authenticator = AndroidBiometricAuthenticator { null }

        assertThat(authenticator.isAvailable()).isFalse()
    }

    @Test
    fun nullProviderAuthenticateReturnsFalsePromptly() {
        val authenticator = AndroidBiometricAuthenticator { null }

        val result = runBlocking {
            withTimeout(AUTHENTICATE_TIMEOUT_MILLIS) { authenticator.authenticate() }
        }

        assertThat(result).isFalse()
    }

    private companion object {
        const val AUTHENTICATE_TIMEOUT_MILLIS = 5_000L
    }
}
