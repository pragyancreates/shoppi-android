package com.shoppi.app.cloud

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.cloud.CloudSignInScreen
import com.shoppi.feature.cloud.CloudStep
import com.shoppi.feature.cloud.CloudUiState
import com.shoppi.feature.cloud.ModeChoiceScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * M22 Task 6 Roborazzi baselines. Follows DashboardScreenshotTest / :app's
 * LoginScreenScreenshotTest: stateless feature screens in :app (only :app
 * applies the Roborazzi plugin), phone (390dp) + tablet (1280dp true width).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class CloudScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun modeChoicePhone() {
        capture(modeChoice = true, dark = false, file = "cloud-mode-choice-phone.png")
    }

    @Test
    fun modeChoicePhoneDark() {
        capture(modeChoice = true, dark = true, file = "cloud-mode-choice-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun modeChoiceTablet() {
        capture(modeChoice = true, dark = false, file = "cloud-mode-choice-tablet.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp-night")
    fun modeChoiceTabletDark() {
        capture(modeChoice = true, dark = true, file = "cloud-mode-choice-tablet-dark.png")
    }

    @Test
    fun signInPhone() {
        capture(modeChoice = false, dark = false, file = "cloud-sign-in-phone.png")
    }

    @Test
    fun signInPhoneDark() {
        capture(modeChoice = false, dark = true, file = "cloud-sign-in-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun signInTablet() {
        capture(modeChoice = false, dark = false, file = "cloud-sign-in-tablet.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp-night")
    fun signInTabletDark() {
        capture(modeChoice = false, dark = true, file = "cloud-sign-in-tablet-dark.png")
    }

    private fun capture(modeChoice: Boolean, dark: Boolean, file: String) {
        compose.setContent {
            ShoppiTheme(darkTheme = dark) {
                if (modeChoice) {
                    ModeChoiceScreen(onLocal = {}, onCloud = {})
                } else {
                    CloudSignInScreen(
                        state = CloudUiState(
                            step = CloudStep.SignIn,
                            email = "owner@example.invalid",
                            password = "example-pass!x",
                        ),
                        onEvent = {},
                    )
                }
            }
        }
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/$file")
    }
}
