package com.shoppi.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.onboarding.OnboardingScreen
import com.shoppi.feature.onboarding.OnboardingStep
import com.shoppi.feature.onboarding.OnboardingUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * M20 Task 7: onboarding Welcome with the first-run restore entry
 * (T6). Sibling of OnboardingScreenshotTest (builder choice,
 * recorded in the task report) so recording can be scoped to this
 * class only and can never overwrite the pre-existing Welcome
 * baselines, which the T6 button addition has drifted (reported,
 * not re-recorded here). Fresh Welcome state needs no seeding:
 * restoreState defaults to Idle, so the restore button renders
 * enabled exactly as in production first launch.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class OnboardingWelcomeRestoreScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun welcomeRestorePhoneLight() {
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.Welcome),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithTag("onboardingRestoreButton").assertIsDisplayed()
        compose.onNodeWithText("Restore from backup").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-welcome-restore-phone-light.png")
    }

    @Test
    fun welcomeRestorePhoneDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.Welcome),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithTag("onboardingRestoreButton").assertIsDisplayed()
        compose.onNodeWithText("Restore from backup").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-welcome-restore-phone-dark.png")
    }
}
