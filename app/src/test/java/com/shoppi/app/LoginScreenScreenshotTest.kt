package com.shoppi.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.auth.LoginScreen
import com.shoppi.feature.auth.LoginUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class LoginScreenScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun phoneLogin() {
        captureLogin(dark = false, file = "login-phone.png")
    }

    @Test
    fun phoneLoginDark() {
        captureLogin(dark = true, file = "login-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun tabletLogin() {
        captureLogin(dark = false, file = "login-tablet-integrated.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp-night")
    fun tabletLoginDark() {
        captureLogin(dark = true, file = "login-tablet-integrated-dark.png")
    }

    private fun captureLogin(dark: Boolean, file: String) {
        compose.setContent {
            ShoppiTheme(darkTheme = dark) {
                LoginScreen(
                    state = LoginUiState(
                        identifier = "user6@example.com",
                        password = "example123x",
                        biometricAvailable = true,
                    ),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithText("user6@example.com").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/$file")
    }
}
