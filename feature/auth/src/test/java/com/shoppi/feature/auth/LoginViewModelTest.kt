package com.shoppi.feature.auth

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.BiometricAuthenticator
import com.shoppi.data.auth.LoginResult
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.auth.SessionState
import com.shoppi.data.clock.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var clock: FakeClock
    private lateinit var sessionManager: SessionManager
    private lateinit var login: FakeLogin
    private lateinit var biometric: FakeBiometricAuthenticator
    private lateinit var viewModel: LoginViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        clock = FakeClock(NOW)
        sessionManager = SessionManager(clock)
        login = FakeLogin()
        biometric = FakeBiometricAuthenticator()
        viewModel = LoginViewModel(
            login = login::login,
            sessionManager = sessionManager,
            biometricAuthenticator = biometric,
            clock = clock,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state is empty with biometric unavailable by default`() {
        assertThat(viewModel.uiState.value.identifier).isEmpty()
        assertThat(viewModel.uiState.value.password).isEmpty()
        assertThat(viewModel.uiState.value.loading).isFalse()
        assertThat(viewModel.uiState.value.error).isNull()
        assertThat(viewModel.uiState.value.lockedUntilMillis).isNull()
        assertThat(viewModel.uiState.value.biometricAvailable).isFalse()
    }

    @Test
    fun `initial state reflects biometric availability`() {
        biometric.available = true

        val vm = LoginViewModel(
            login = login::login,
            sessionManager = sessionManager,
            biometricAuthenticator = biometric,
            clock = clock,
        )

        assertThat(vm.uiState.value.biometricAvailable).isTrue()
    }

    @Test
    fun `no biometric authenticator means biometric unavailable`() {
        val vm = LoginViewModel(
            login = login::login,
            sessionManager = sessionManager,
            biometricAuthenticator = null,
            clock = clock,
        )

        assertThat(vm.uiState.value.biometricAvailable).isFalse()
    }

    @Test
    fun `field changes update state`() = runTest(dispatcher) {
        viewModel.onEvent(LoginEvent.IdentifierChanged("alice"))
        viewModel.onEvent(LoginEvent.PasswordChanged("secret"))

        assertThat(viewModel.uiState.value.identifier).isEqualTo("alice")
        assertThat(viewModel.uiState.value.password).isEqualTo("secret")
    }

    @Test
    fun `password finishes while stopped and cancelled prompt cannot reset expiry`() =
        runTest(dispatcher) {
            val password = CompletableDeferred<LoginResult>()
            val prompt = GatedBiometricAuthenticator()
            val vm = LoginViewModel(
                login = { _, _ -> password.await() },
                sessionManager = sessionManager,
                biometricAuthenticator = prompt,
                clock = clock,
                storedUserIdProvider = { "alice" },
            )
            vm.onEvent(LoginEvent.Biometric)
            vm.onEvent(LoginEvent.IdentifierChanged("alice"))
            vm.onEvent(LoginEvent.PasswordChanged("correct"))
            vm.onEvent(LoginEvent.Submit)
            advanceUntilIdle()
            sessionManager.onBackgrounded()
            clock.now += 240_000L
            prompt.release(false)
            password.complete(LoginResult.Success("alice"))
            advanceUntilIdle()
            assertThat(vm.uiState.value.loading).isFalse()
            assertThat(sessionManager.isLocked).isTrue()
            clock.now += 60_000L
            sessionManager.onForegrounded()
            assertThat(sessionManager.isLocked).isTrue()
        }

    @Test
    fun `expired return rejects queued password and biometric results but permits fresh login`() =
        runTest(dispatcher) {
            biometric.available = true
            biometric.nextAuthenticationResult = true
            val vm = LoginViewModel(
                login = login::login,
                sessionManager = sessionManager,
                biometricAuthenticator = biometric,
                clock = clock,
                storedUserIdProvider = { "alice" },
            )
            login.result = LoginResult.Success("alice")
            vm.onEvent(LoginEvent.IdentifierChanged("alice"))
            vm.onEvent(LoginEvent.PasswordChanged("correct"))
            vm.onEvent(LoginEvent.Submit)
            vm.onEvent(LoginEvent.Biometric)
            sessionManager.onBackgrounded()
            clock.now += 300_000L
            sessionManager.onForegrounded()
            advanceUntilIdle()
            assertThat(sessionManager.isLocked).isTrue()
            assertThat(vm.uiState.value.loading).isFalse()
            biometric.nextAuthenticationResult = false
            vm.onEvent(LoginEvent.Biometric)
            advanceUntilIdle()
            assertThat(sessionManager.isLocked).isTrue()
            vm.onEvent(LoginEvent.PasswordChanged("correct"))
            vm.onEvent(LoginEvent.Submit)
            advanceUntilIdle()
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Unlocked("alice"))
        }

    @Test
    fun `successful submit calls login unlocks session and clears password`() =
        runTest(dispatcher) {
            login.result = LoginResult.Success("user-1")
            viewModel.onEvent(LoginEvent.IdentifierChanged("alice"))
            viewModel.onEvent(LoginEvent.PasswordChanged("correct"))

            viewModel.onEvent(LoginEvent.Submit)
            advanceUntilIdle()

            assertThat(login.callCount).isEqualTo(1)
            assertThat(login.lastIdentifier).isEqualTo("alice")
            assertThat(login.lastPassword).isEqualTo("correct")
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
            assertThat(viewModel.uiState.value.loading).isFalse()
            assertThat(viewModel.uiState.value.password).isEmpty()
            assertThat(viewModel.uiState.value.error).isNull()
        }

    @Test
    fun `invalid credentials shows generic error and stays locked`() = runTest(dispatcher) {
        login.result = LoginResult.InvalidCredentials
        viewModel.onEvent(LoginEvent.IdentifierChanged("alice"))
        viewModel.onEvent(LoginEvent.PasswordChanged("wrong"))

        viewModel.onEvent(LoginEvent.Submit)
        advanceUntilIdle()

        assertThat(login.callCount).isEqualTo(1)
        assertThat(viewModel.uiState.value.error)
            .isEqualTo("Invalid email/username or password.")
        assertThat(viewModel.uiState.value.loading).isFalse()
        assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)
    }

    @Test
    fun blankSubmitDoesNotCallLoginOrConsumeAttempts() = runTest(dispatcher) {
        // Web login.tsx:71-74 returns before any auth call on a blank
        // identifier. Android's login() lambda owns failed-attempt/lockout
        // counters, so a blank submit must never reach it (S2 revalidation
        // and biometric state stay untouched).
        // Whitespace includes spaces, tabs, and newlines; .trim() removes all.
        viewModel.onEvent(LoginEvent.IdentifierChanged(" \t\n  "))
        viewModel.onEvent(LoginEvent.PasswordChanged("correct"))

        viewModel.onEvent(LoginEvent.Submit)
        advanceUntilIdle()

        assertThat(login.callCount).isEqualTo(0)
        assertThat(viewModel.uiState.value.error).isEqualTo("Enter email/username.")
        assertThat(viewModel.uiState.value.loading).isFalse()
        assertThat(viewModel.uiState.value.lockedUntilMillis).isNull()
        assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)

        // The rejected submit consumed no failed attempt: a valid submit
        // immediately afterwards still reaches login and succeeds.
        viewModel.onEvent(LoginEvent.IdentifierChanged("alice"))
        assertThat(viewModel.uiState.value.error).isNull()
        viewModel.onEvent(LoginEvent.Submit)
        advanceUntilIdle()
        assertThat(login.callCount).isEqualTo(1)
        assertThat(login.lastIdentifier).isEqualTo("alice")
        assertThat(sessionManager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
    }

    @Test
    fun `locked result sets lockedUntil and blocks submit until expiry`() =
        runTest(dispatcher) {
            val until = NOW + 30_000L
            login.result = LoginResult.Locked(until)
            viewModel.onEvent(LoginEvent.IdentifierChanged("alice"))
            viewModel.onEvent(LoginEvent.PasswordChanged("wrong"))

            viewModel.onEvent(LoginEvent.Submit)
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.lockedUntilMillis).isEqualTo(until)
            assertThat(viewModel.uiState.value.loading).isFalse()
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)

            viewModel.onEvent(LoginEvent.Submit)
            advanceUntilIdle()
            assertThat(login.callCount).isEqualTo(1)

            clock.now = until + 1
            viewModel.onEvent(LoginEvent.IdentifierChanged("alice2"))
            assertThat(viewModel.uiState.value.lockedUntilMillis).isNull()

            login.result = LoginResult.Success("user-1")
            viewModel.onEvent(LoginEvent.Submit)
            advanceUntilIdle()
            assertThat(login.callCount).isEqualTo(2)
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
        }

    @Test
    fun `lockout expired event clears lockout only at or after expiry`() =
        runTest(dispatcher) {
            val until = NOW + 30_000L
            login.result = LoginResult.Locked(until)
            viewModel.onEvent(LoginEvent.IdentifierChanged("alice"))
            viewModel.onEvent(LoginEvent.PasswordChanged("wrong"))
            viewModel.onEvent(LoginEvent.Submit)
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.lockedUntilMillis).isEqualTo(until)

            // S2 revalidation is intact: an early ticker fire must NOT
            // release the lock or consume another auth attempt.
            clock.now = until - 1
            viewModel.onEvent(LoginEvent.LockoutExpired)
            assertThat(viewModel.uiState.value.lockedUntilMillis).isEqualTo(until)
            assertThat(login.callCount).isEqualTo(1)

            // At expiry the screen ticker clears the lockout with no typing.
            clock.now = until
            viewModel.onEvent(LoginEvent.LockoutExpired)
            assertThat(viewModel.uiState.value.lockedUntilMillis).isNull()

            login.result = LoginResult.Success("user-1")
            viewModel.onEvent(LoginEvent.Submit)
            advanceUntilIdle()
            assertThat(login.callCount).isEqualTo(2)
        }

    @Test
    fun `without a known user biometric never prompts`() = runTest(dispatcher) {
        biometric.available = true
        biometric.nextAuthenticationResult = true
        viewModel.onEvent(LoginEvent.IdentifierChanged("alice"))
        assertThat(viewModel.uiState.value.biometricAvailable).isTrue()

        viewModel.onEvent(LoginEvent.Biometric)
        advanceUntilIdle()

        assertThat(biometric.authenticateCallCount).isEqualTo(0)
        assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)
    }

    @Test
    fun `after restore password must precede a fresh biometric request`() =
        runTest(dispatcher) {
            var rememberedUserId: String? = null
            val vm = LoginViewModel(
                login = login::login,
                sessionManager = sessionManager,
                biometricAuthenticator = biometric,
                clock = clock,
                storedUserIdProvider = { rememberedUserId },
                onPasswordLoginSuccess = { rememberedUserId = it },
            )
            biometric.available = true
            biometric.nextAuthenticationResult = true
            vm.onEvent(LoginEvent.Biometric)
            advanceUntilIdle()
            assertThat(biometric.authenticateCallCount).isEqualTo(0)
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)
            login.result = LoginResult.Success("user-1")
            vm.onEvent(LoginEvent.IdentifierChanged("alice"))
            vm.onEvent(LoginEvent.PasswordChanged("correct"))
            vm.onEvent(LoginEvent.Submit)
            advanceUntilIdle()
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
            assertThat(rememberedUserId).isEqualTo("user-1")

            sessionManager.lock()
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)

            vm.onEvent(LoginEvent.Biometric)
            advanceUntilIdle()

            assertThat(biometric.authenticateCallCount).isEqualTo(1)
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
        }

    @Test
    fun `biometric after sign out cannot unlock forgotten user`() = runTest(dispatcher) {
        var remembered: String? = null
        val vm = LoginViewModel(
            login = login::login,
            sessionManager = sessionManager,
            biometricAuthenticator = biometric,
            clock = clock,
            storedUserIdProvider = { remembered },
            onPasswordLoginSuccess = { remembered = it },
        )
        biometric.available = true
        biometric.nextAuthenticationResult = true
        login.result = LoginResult.Success("user-1")
        vm.onEvent(LoginEvent.IdentifierChanged("alice"))
        vm.onEvent(LoginEvent.PasswordChanged("correct"))
        vm.onEvent(LoginEvent.Submit)
        advanceUntilIdle()
        assertThat(sessionManager.state.value).isEqualTo(SessionState.Unlocked("user-1"))

        remembered = null // System Sign Out forgets persisted last user.
        sessionManager.lock()
        vm.onEvent(LoginEvent.Biometric)
        advanceUntilIdle()

        assertThat(biometric.authenticateCallCount).isEqualTo(0)
        assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)
    }

    @Test
    fun `biometric event is ignored when unavailable`() = runTest(dispatcher) {
        biometric.available = false
        biometric.nextAuthenticationResult = true

        viewModel.onEvent(LoginEvent.Biometric)
        advanceUntilIdle()

        assertThat(biometric.authenticateCallCount).isEqualTo(0)
        assertThat(viewModel.uiState.value.biometricAvailable).isFalse()
        assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)
    }

    @Test
    fun `same device biometric unlock works across login screen recreation`() =
        runTest(dispatcher) {
            val vm = LoginViewModel(
                login = login::login,
                sessionManager = sessionManager,
                biometricAuthenticator = biometric,
                clock = clock,
                storedUserIdProvider = { "stored-user-1" },
            )
            biometric.available = true
            biometric.nextAuthenticationResult = true

            vm.onEvent(LoginEvent.Biometric)
            advanceUntilIdle()

            assertThat(biometric.authenticateCallCount).isEqualTo(1)
            assertThat(sessionManager.state.value)
                .isEqualTo(SessionState.Unlocked("stored-user-1"))
        }

    @Test
    fun `a prompt cannot authorize a different or revoked account`() = runTest(dispatcher) {
        for (replacement in listOf("bob", null)) {
            var eligible: String? = "alice"
            val prompt = GatedBiometricAuthenticator()
            val vm = LoginViewModel(
                login = login::login,
                sessionManager = sessionManager,
                biometricAuthenticator = prompt,
                clock = clock,
                storedUserIdProvider = { eligible },
            )
            vm.onEvent(LoginEvent.Biometric)
            runCurrent()
            eligible = replacement
            prompt.release(true)
            advanceUntilIdle()
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Locked)
        }
    }

    @Test
    fun `duplicate biometric events while authenticate in flight are ignored`() =
        runTest(dispatcher) {
            val gated = GatedBiometricAuthenticator()
            val vm = LoginViewModel(
                login = login::login,
                sessionManager = sessionManager,
                biometricAuthenticator = gated,
                clock = clock,
                storedUserIdProvider = { "stored-user-1" },
            )

            vm.onEvent(LoginEvent.Biometric)
            runCurrent()
            vm.onEvent(LoginEvent.Biometric)
            runCurrent()

            assertThat(gated.authenticateCallCount).isEqualTo(1)

            gated.release(true)
            advanceUntilIdle()

            assertThat(gated.authenticateCallCount).isEqualTo(1)
            assertThat(sessionManager.state.value)
                .isEqualTo(SessionState.Unlocked("stored-user-1"))

            // Once the in-flight prompt finishes, a new event may prompt again.
            vm.onEvent(LoginEvent.Biometric)
            runCurrent()
            assertThat(gated.authenticateCallCount).isEqualTo(2)
            gated.release(true)
            advanceUntilIdle()
            assertThat(gated.authenticateCallCount).isEqualTo(2)
        }

    @Test
    fun `password success invokes onPasswordLoginSuccess and failure does not`() =
        runTest(dispatcher) {
            val successes = mutableListOf<String>()
            val vm = LoginViewModel(
                login = login::login,
                sessionManager = sessionManager,
                biometricAuthenticator = biometric,
                clock = clock,
                onPasswordLoginSuccess = { successes += it },
            )
            vm.onEvent(LoginEvent.IdentifierChanged("alice"))
            vm.onEvent(LoginEvent.PasswordChanged("wrong"))

            login.result = LoginResult.InvalidCredentials
            vm.onEvent(LoginEvent.Submit)
            advanceUntilIdle()
            assertThat(successes).isEmpty()

            login.result = LoginResult.Success("user-1")
            vm.onEvent(LoginEvent.Submit)
            advanceUntilIdle()

            assertThat(successes).containsExactly("user-1")
            assertThat(sessionManager.state.value).isEqualTo(SessionState.Unlocked("user-1"))
        }
    private class GatedBiometricAuthenticator : BiometricAuthenticator {

        var authenticateCallCount: Int = 0
            private set

        private var gate = CompletableDeferred<Boolean>()

        override fun isAvailable(): Boolean = true

        override suspend fun authenticate(): Boolean {
            authenticateCallCount += 1
            return gate.await()
        }

        fun release(result: Boolean) {
            gate.complete(result)
            gate = CompletableDeferred()
        }
    }
    private class FakeClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private class FakeLogin {
        var result: LoginResult = LoginResult.Success("user-1")
        var callCount: Int = 0
        var lastIdentifier: String? = null
        var lastPassword: String? = null

        suspend fun login(identifier: String, password: CharArray): LoginResult {
            callCount++
            lastIdentifier = identifier
            lastPassword = String(password)
            return result
        }
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
