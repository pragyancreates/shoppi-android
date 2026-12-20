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
        compose.setContent {
            ShoppiTheme {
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
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/login-phone.png")
    }

    @Test
    fun phoneLoginDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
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
        compose.onRoot().captureRoboImage("src/test/roborazzi/login-phone-dark.png")
    }
}