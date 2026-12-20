package com.shoppi.feature.cloud

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.designsystem.theme.ShoppiTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Fix round 1: the Compose host must hand an Activity-backed context to the
 * provider. These tests pin the composition path and the app-context guard
 * without invoking a real Google/GMS selector prompt (no account is used).
 */
@RunWith(AndroidJUnit4::class)
class GoogleSignInContextTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<TestActivity>()

    @Test
    fun googleButtonHandsActivityBackedContextFromComposition() {
        var captured: GoogleSignInUiContext? = null
        composeRule.setContent {
            ShoppiTheme {
                CloudSignInScreen(
                    state = CloudUiState(step = CloudStep.SignIn, googleAvailable = true),
                    onEvent = { event ->
                        if (event is CloudEvent.GoogleSignIn) captured = event.uiContext
                    },
                )
            }
        }

        composeRule.onNodeWithTag("cloudGoogleSignInButton").performClick()

        val wrapper = captured as? AndroidGoogleSignInUiContext
        assertThat(wrapper).isNotNull()
        assertThat(composeRule.activity).isInstanceOf(Activity::class.java)
        assertThat(wrapper!!.context.findActivityContext()).isEqualTo(composeRule.activity)
    }

    @Test
    fun applicationContextIsRejectedBeforeAnySelectorLaunch() = runBlocking {
        val appContext = composeRule.activity.applicationContext
        val provider = CredentialManagerGoogleIdTokenProvider(
            context = appContext,
            webClientId = "synthetic-web-client-id",
        )

        // Returns null at the context guard: no Credential Manager call, so no
        // GMS UI is launched and no real account is involved.
        assertThat(provider.requestIdToken(AndroidGoogleSignInUiContext(appContext))).isNull()
    }
}

/** Minimal Activity hosting the Compose sign-in screen under test. */
class TestActivity : ComponentActivity()