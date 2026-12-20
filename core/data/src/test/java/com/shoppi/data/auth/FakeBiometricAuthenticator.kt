package com.shoppi.data.auth

/**
 * Deterministic [BiometricAuthenticator] fake for JVM tests.
 *
 * Safe defaults: unavailable, and the next authentication is cancelled
 * ([nextAuthenticationResult] = false). A test must explicitly opt in to
 * availability and/or a successful authentication, so an unconfigured fake
 * can never accidentally report a biometric prompt as possible or successful.
 *
 * [isAvailable] and [authenticate] are controlled independently: flipping
 * [available] only changes what [isAvailable] reports, and flipping
 * [nextAuthenticationResult] only changes what the next [authenticate] call
 * returns. This lets a test model state changing between calls on the same
 * instance.
 */
class FakeBiometricAuthenticator(
    var available: Boolean = false,
    var nextAuthenticationResult: Boolean = false,
) : BiometricAuthenticator {

    /** Number of times [authenticate] has been called on this instance. */
    var authenticateCallCount: Int = 0
        private set

    override fun isAvailable(): Boolean = available

    override suspend fun authenticate(): Boolean {
        authenticateCallCount += 1
        return nextAuthenticationResult
    }
}
