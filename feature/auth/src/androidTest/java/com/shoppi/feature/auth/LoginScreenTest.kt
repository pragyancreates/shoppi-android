package com.shoppi.feature.auth

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.auth.LoginResult
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.auth.SessionState
import com.shoppi.data.clock.Clock
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class LoginScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var clock: FakeClock
    private lateinit var sessionManager: SessionManager
    private lateinit var login: FakeLogin
    private lateinit var biometric: FakeBiometricAuthenticator
    private lateinit var viewModel: LoginViewModel

    @Before
    fun setUp() {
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

    private fun setLoginContent() {
        composeRule.setContent {
            ShoppiTheme {
                LoginRoute(viewModel = viewModel)
            }
        }
    }

    private fun typeCredentials(identifier: String = "alice", password: String = "correct") {
        composeRule.onNodeWithTag("identifierField").performTextInput(identifier)
        composeRule.onNodeWithTag("passwordField").performTextInput(password)
    }

    @Test
    fun fieldsRender() {
        setLoginContent()

        composeRule.onNodeWithTag("identifierField").assertIsDisplayed()
        composeRule.onNodeWithTag("passwordField").assertIsDisplayed()
        composeRule.onNodeWithTag("signInButton").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("Sign in").assertIsDisplayed()
        composeRule.onNodeWithText("Email or username").assertIsDisplayed()
        // "Password" matches both the label and the empty-field placeholder,
        // so the field itself is asserted by tag above instead.
    }

    @Test
    fun submitCallsAuth() {
        login.result = LoginResult.Success("user-1")
        setLoginContent()
        typeCredentials()

        composeRule.onNodeWithTag("signInButton").performClick()
        composeRule.waitForIdle()

        assertEquals(1, login.callCount)
        assertEquals("alice", login.lastIdentifier)
        assertEquals("correct", login.lastPassword)
    }

    @Test
    fun invalidCredentialsShowsError() {
        login.result = LoginResult.InvalidCredentials
        setLoginContent()
        typeCredentials(password = "wrong")

        composeRule.onNodeWithTag("signInButton").performClick()
        composeRule.waitForIdle()

        val politeError = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        composeRule.onNodeWithTag("loginError").assertIsDisplayed().assert(politeError)
        composeRule.onAllNodes(politeError, useUnmergedTree = true).assertCountEquals(1)
        composeRule.onNodeWithText("Invalid email/username or password.").assertIsDisplayed()
        assertEquals(SessionState.Locked, sessionManager.state.value)
    }

    @Test
    fun lockoutDisablesSubmitAndShowsUntilTime() {
        val until = NOW + 30_000L
        login.result = LoginResult.Locked(until)
        setLoginContent()
        typeCredentials(password = "wrong")

        composeRule.onNodeWithTag("signInButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("signInButton").assertIsNotEnabled()
        composeRule.onNodeWithTag("lockoutMessage").assertIsDisplayed()
        val expectedTime = SimpleDateFormat("d MMM yyyy, h:mm:ss a", Locale.US).format(Date(until))
        composeRule.onNodeWithText(
            "Too many failed attempts. Try again after $expectedTime.",
            substring = true,
        ).assertIsDisplayed()
    }

    @Test
    fun lockoutExpiryReEnablesSignInWithoutTyping() {
        val until = clock.nowMillis() + 30_000L
        login.result = LoginResult.Locked(until)
        setLoginContent()
        typeCredentials(password = "wrong")

        composeRule.onNodeWithTag("signInButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("signInButton").assertIsNotEnabled()
        composeRule.onNodeWithTag("lockoutMessage").assertIsDisplayed()

        // Advance the injected fake clock past expiry. The screen ticker must
        // clear lockout on its own, with no field typing and no extra submit.
        clock.now = until + 1
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("lockoutMessage").fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithTag("signInButton").assertIsEnabled()
        composeRule.onNodeWithTag("lockoutMessage").assertDoesNotExist()
        assertEquals(1, login.callCount)
    }

    @Test
    fun successUnlocksSession() {
        login.result = LoginResult.Success("user-1")
        setLoginContent()
        typeCredentials()

        composeRule.onNodeWithTag("signInButton").performClick()
        composeRule.waitForIdle()

        assertEquals(SessionState.Unlocked("user-1"), sessionManager.state.value)
    }

    @Test
    fun biometricButtonIsHiddenWhenUnavailable() {
        biometric.available = false
        setLoginContent()

        composeRule.onNodeWithTag("biometricButton").assertDoesNotExist()
        composeRule.onNodeWithText("Use fingerprint", substring = true).assertDoesNotExist()
    }

    @Test
    fun biometricButtonIsShownWhenAvailable() {
        biometric.available = true
        viewModel = LoginViewModel(
            login = login::login,
            sessionManager = sessionManager,
            biometricAuthenticator = biometric,
            clock = clock,
        )
        setLoginContent()

        composeRule.onNodeWithTag("biometricButton").assertIsDisplayed()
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
/** Same safe-default pattern as core:data's FakeBiometricAuthenticator (Task 12). */
private class FakeBiometricAuthenticator(
    var available: Boolean = false,
    var nextAuthenticationResult: Boolean = false,
) : com.shoppi.data.auth.BiometricAuthenticator {

    var authenticateCallCount: Int = 0
        private set

    override fun isAvailable(): Boolean = available

    override suspend fun authenticate(): Boolean {
        authenticateCallCount += 1
        return nextAuthenticationResult
    }
}
