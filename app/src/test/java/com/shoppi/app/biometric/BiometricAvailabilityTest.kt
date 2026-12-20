package com.shoppi.app.biometric

import androidx.biometric.BiometricManager
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BiometricAvailabilityTest {

    @Test
    fun successResultIsAvailable() {
        assertThat(biometricAvailable(BiometricManager.BIOMETRIC_SUCCESS)).isTrue()
    }

    @Test
    fun noHardwareResultIsUnavailable() {
        assertThat(biometricAvailable(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE)).isFalse()
    }

    @Test
    fun hardwareUnavailableResultIsUnavailable() {
        assertThat(biometricAvailable(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE)).isFalse()
    }

    @Test
    fun noneEnrolledResultIsUnavailable() {
        assertThat(biometricAvailable(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED)).isFalse()
    }

    @Test
    fun securityUpdateRequiredResultIsUnavailable() {
        assertThat(biometricAvailable(BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED))
            .isFalse()
    }

    @Test
    fun unknownResultIsUnavailable() {
        assertThat(biometricAvailable(-1)).isFalse()
        assertThat(biometricAvailable(999)).isFalse()
    }
}
