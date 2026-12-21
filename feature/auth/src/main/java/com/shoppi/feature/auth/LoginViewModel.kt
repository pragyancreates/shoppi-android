package com.shoppi.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.auth.AuthRepository
import com.shoppi.data.auth.BiometricAuthenticator
import com.shoppi.data.auth.LoginResult
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel for the local login screen.
 *
 * The public constructor takes the [AuthRepository] per the Task 15
 * brief. [AuthRepository] is final and its [com.shoppi.data.db.TransactionRunner]
 * needs a real encrypted database, so tests cannot substitute a fake
 * repository; the internal primary constructor therefore takes the login
 * operation itself, and the public constructor delegates to it with
 * `authRepository::login`. Callers outside this module only ever see the
 * brief's constructor.
 *
 * Behaviour:
 * - Successful login unlocks the [sessionManager] with the returned
 *   userId, clears the password from state, and invokes
 *   [onPasswordLoginSuccess] so the userId can be persisted as the last
 *   user; the ViewModel itself retains no userId for the biometric path.
 * - [LoginResult.InvalidCredentials] shows one generic error for unknown
 *   identifiers, wrong passwords, and inactive users alike, so the UI
 *   cannot be used to enumerate accounts.
 * - A blank/whitespace identifier is rejected as a local validation error
 *   before [login] is called, so no failed attempt or lockout counter is
 *   consumed; biometric state is untouched.
 * - [LoginResult.Locked] stores `lockedUntilMillis`; Submit events are
 *   ignored while `clock.nowMillis() < lockedUntilMillis`. The screen's
 *   ticker sends [LoginEvent.LockoutExpired] at the deadline; the VM
 *   revalidates against the clock before clearing the lock from state, so
 *   it also still clears on the next field/submit event once expired.
 * - Biometric availability is recomputed on init and on every event.
 *   A successful biometric prompt resolves only the persisted last user
 *   from [storedUserIdProvider] and unlocks it; if that user is absent
 *   (for example after sign-out forgets it) the prompt is a no-op. The
 *   persisted provider is the single source of truth, so a user forgotten
 *   on sign-out cannot be re-unlocked by biometrics. Duplicate Biometric
 *   events while one authenticate call is in flight are ignored.
 */
class LoginViewModel internal constructor(
    private val sessionManager: SessionManager,
    private val biometricAuthenticator: BiometricAuthenticator?,
    internal val clock: Clock,
    private val login: suspend (identifier: String, password: CharArray) -> LoginResult,
    private val storedUserIdProvider: suspend () -> String? = { null },
    private val onPasswordLoginSuccess: suspend (String) -> Unit = {},
) : ViewModel() {

    constructor(
        authRepository: AuthRepository,
        sessionManager: SessionManager,
        biometricAuthenticator: BiometricAuthenticator? = null,
        clock: Clock,
        storedUserIdProvider: suspend () -> String? = { null },
        onPasswordLoginSuccess: suspend (String) -> Unit = {},
    ) : this(
        sessionManager,
        biometricAuthenticator,
        clock,
        authRepository::login,
        storedUserIdProvider,
        onPasswordLoginSuccess,
    )

    private val _uiState = MutableStateFlow(
        LoginUiState(biometricAvailable = isBiometricAvailable()),
    )
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    private var biometricInFlight = false

    fun onEvent(event: LoginEvent) {
        when (event) {
            is LoginEvent.IdentifierChanged -> _uiState.update {
                it.copy(
                    identifier = event.value,
                    error = null,
                    lockedUntilMillis = clearedIfExpired(it.lockedUntilMillis),
                    biometricAvailable = isBiometricAvailable(),
                )
            }

            is LoginEvent.PasswordChanged -> _uiState.update {
                it.copy(
                    password = event.value,
                    error = null,
                    lockedUntilMillis = clearedIfExpired(it.lockedUntilMillis),
                    biometricAvailable = isBiometricAvailable(),
                )
            }

            LoginEvent.Submit -> submit()
            // The screen ticker owns the deadline countdown, but the VM
            // re-validates against the clock before clearing (S2: never
            // release a lock early or skip a still-live lockout).
            LoginEvent.LockoutExpired -> _uiState.update {
                it.copy(lockedUntilMillis = clearedIfExpired(it.lockedUntilMillis))
            }

            LoginEvent.Biometric -> biometric()
        }
    }

    private fun submit() {
        val current = _uiState.value
        if (current.loading) return
        val lockedUntil = current.lockedUntilMillis
        if (lockedUntil != null && lockedUntil > clock.nowMillis()) return

        val identifier = current.identifier.trim()
        if (identifier.isEmpty()) {
            // Local validation only: never reach login(), which owns the
            // failed-attempt/lockout counters, and never clear a live lockout.
            // Mirrors web login.tsx:71-74 (blank identifier returns early).
            // Biometric state is deliberately untouched (S1 invariants).
            _uiState.update { it.copy(error = BLANK_IDENTIFIER_ERROR) }
            return
        }

        _uiState.update {
            it.copy(
                loading = true,
                error = null,
                lockedUntilMillis = null,
                biometricAvailable = isBiometricAvailable(),
            )
        }

        // UiState keeps the password as a String per the brief; convert to
        // a CharArray for the repository call and wipe our copy afterwards.
        // AuthRepository does not clear the caller's array.
        val password = current.password.toCharArray()

        val completeUnlock = sessionManager.beginUnlock()
        viewModelScope.launch {
            val result = try {
                login(identifier, password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        loading = false,
                        error = GENERIC_FAILURE_ERROR,
                        biometricAvailable = isBiometricAvailable(),
                    )
                }
                return@launch
            } finally {
                password.fill('\u0000')
            }

            when (result) {
                is LoginResult.Success -> {
                    if (!completeUnlock(result.userId)) {
                        _uiState.update { it.copy(loading = false, password = "") }
                        return@launch
                    }
                    // Best-effort persistence of the last user: the login
                    // already succeeded, so a storage failure here must
                    // not fail the sign-in.
                    try {
                        onPasswordLoginSuccess(result.userId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                    _uiState.update {
                        it.copy(
                            loading = false,
                            password = "",
                            error = null,
                            lockedUntilMillis = null,
                            biometricAvailable = isBiometricAvailable(),
                        )
                    }
                }

                LoginResult.InvalidCredentials -> _uiState.update {
                    it.copy(
                        loading = false,
                        error = INVALID_CREDENTIALS_ERROR,
                        biometricAvailable = isBiometricAvailable(),
                    )
                }

                is LoginResult.Locked -> _uiState.update {
                    it.copy(
                        loading = false,
                        error = null,
                        lockedUntilMillis = result.untilMillis,
                        biometricAvailable = isBiometricAvailable(),
                    )
                }
            }
        }
    }

    private fun biometric() {
        if (biometricInFlight) return
        val authenticator = biometricAuthenticator ?: return
        if (!authenticator.isAvailable()) {
            _uiState.update { it.copy(biometricAvailable = false) }
            return
        }

        biometricInFlight = true
        val completeUnlock = sessionManager.beginUnlock()
        viewModelScope.launch {
            try {
                val authenticated = authenticator.authenticate()
                _uiState.update {
                    it.copy(biometricAvailable = isBiometricAvailable())
                }
                if (authenticated) {
                    val userId = storedUserIdOrNull()
                    if (userId != null) {
                        completeUnlock(userId)
                    }
                }
            } finally {
                biometricInFlight = false
            }
        }
    }

    private suspend fun storedUserIdOrNull(): String? = try {
        storedUserIdProvider()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun isBiometricAvailable(): Boolean =
        biometricAuthenticator?.isAvailable() == true

    private fun clearedIfExpired(lockedUntilMillis: Long?): Long? =
        if (lockedUntilMillis != null && lockedUntilMillis <= clock.nowMillis()) {
            null
        } else {
            lockedUntilMillis
        }

    private companion object {
        const val BLANK_IDENTIFIER_ERROR = "Enter email/username."
        const val INVALID_CREDENTIALS_ERROR = "Invalid email/username or password."
        const val GENERIC_FAILURE_ERROR = "Something went wrong. Please try again."
    }
}
