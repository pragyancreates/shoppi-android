package com.shoppi.feature.auth

import com.shoppi.data.auth.BiometricAuthenticator

/**
 * Same safe-default pattern as core:data's FakeBiometricAuthenticator
 * (Task 12, in core:data's test source set): unavailable and cancelled
 * unless a test explicitly opts in.
 */
class FakeBiometricAuthenticator(
    var available: Boolean = false,
    var nextAuthenticationResult: Boolean = false,
) : BiometricAuthenticator {

    var authenticateCallCount: Int = 0
        private set

    override fun isAvailable(): Boolean = available

    override suspend fun authenticate(): Boolean {
        authenticateCallCount += 1
        return nextAuthenticationResult
    }
}