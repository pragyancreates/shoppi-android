package com.shoppi.feature.auth

data class LoginUiState(
    val identifier: String = "",
    val password: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val lockedUntilMillis: Long? = null,
    val biometricAvailable: Boolean = false,
)

sealed interface LoginEvent {
    data class IdentifierChanged(val value: String) : LoginEvent

    data class PasswordChanged(val value: String) : LoginEvent

    data object Submit : LoginEvent

    /** Sent by the screen's lockout ticker once the deadline is reached. */
    data object LockoutExpired : LoginEvent

    data object Biometric : LoginEvent
}