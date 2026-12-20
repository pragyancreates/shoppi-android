package com.shoppi.data.auth

/**
 * Contract for presenting a biometric prompt for quick unlock.
 *
 * The real platform implementation lands with the login screen (M4); this
 * contract lets callers depend on biometric availability and authentication
 * without Android framework types, and lets JVM tests substitute a fake.
 */
interface BiometricAuthenticator {

    /**
     * Reports whether the platform can present a biometric prompt right now,
     * i.e. suitable hardware is present and a biometric is enrolled.
     */
    fun isAvailable(): Boolean

    /**
     * Presents a biometric prompt and returns true only on a successful
     * authentication. Returns false for cancel and for failure; implementations
     * must not throw for common cancel paths.
     */
    suspend fun authenticate(): Boolean
}
