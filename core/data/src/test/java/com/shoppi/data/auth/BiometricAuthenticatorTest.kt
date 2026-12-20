package com.shoppi.data.auth

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

class BiometricAuthenticatorTest {

    @Test
    fun `fake is unavailable by default`() {
        val authenticator: BiometricAuthenticator = FakeBiometricAuthenticator()

        assertThat(authenticator.isAvailable()).isFalse()
    }

    @Test
    fun `fake reports unavailable when configured so`() {
        val authenticator: BiometricAuthenticator =
            FakeBiometricAuthenticator(available = false)

        assertThat(authenticator.isAvailable()).isFalse()
    }

    @Test
    fun `fake reports available when configured so`() {
        val authenticator: BiometricAuthenticator =
            FakeBiometricAuthenticator(available = true)

        assertThat(authenticator.isAvailable()).isTrue()
    }

    @Test
    fun `authenticate returns true on success`() = runBlocking {
        val authenticator: BiometricAuthenticator =
            FakeBiometricAuthenticator(
                available = true,
                nextAuthenticationResult = true,
            )

        assertThat(authenticator.authenticate()).isTrue()
    }

    @Test
    fun `authenticate returns false on cancel`() = runBlocking {
        val authenticator: BiometricAuthenticator =
            FakeBiometricAuthenticator(
                available = true,
                nextAuthenticationResult = false,
            )

        assertThat(authenticator.authenticate()).isFalse()
    }

    @Test
    fun `authenticate defaults to cancel until configured otherwise`() = runBlocking {
        val authenticator: BiometricAuthenticator = FakeBiometricAuthenticator()

        assertThat(authenticator.authenticate()).isFalse()
    }

    @Test
    fun `authenticate call count increments per call`() = runBlocking {
        val fake = FakeBiometricAuthenticator(nextAuthenticationResult = true)

        assertThat(fake.authenticateCallCount).isEqualTo(0)

        fake.authenticate()
        assertThat(fake.authenticateCallCount).isEqualTo(1)

        fake.authenticate()
        assertThat(fake.authenticateCallCount).isEqualTo(2)
    }

    @Test
    fun `availability and result can be flipped between calls`() = runBlocking {
        val fake =
            FakeBiometricAuthenticator(
                available = false,
                nextAuthenticationResult = false,
            )
        val authenticator: BiometricAuthenticator = fake

        assertThat(authenticator.isAvailable()).isFalse()
        assertThat(authenticator.authenticate()).isFalse()

        fake.available = true
        fake.nextAuthenticationResult = true

        assertThat(authenticator.isAvailable()).isTrue()
        assertThat(authenticator.authenticate()).isTrue()
        assertThat(fake.authenticateCallCount).isEqualTo(2)
    }
}
