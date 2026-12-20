package com.shoppi.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-notnight")
class ThemePreviewScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun phonePreview() {
        capturePreview(darkTheme = false, fileName = "theme-phone.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp-land-notnight")
    fun tabletPreview() {
        capturePreview(darkTheme = false, fileName = "theme-tablet.png")
    }

    // Dark goldens are pending UI09 review on the integrated revision.
    // Plain testDebugUnitTest still runs the Compose assertions without image verification.
    @Test
    @Config(sdk = [36], qualifiers = "w390dp-h844dp-night")
    fun phonePreviewDark() {
        capturePreview(darkTheme = true, fileName = "theme-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp-land-night")
    fun tabletPreviewDark() {
        capturePreview(darkTheme = true, fileName = "theme-tablet-dark.png")
    }

    private fun capturePreview(darkTheme: Boolean, fileName: String) {
        compose.setContent {
            ShoppiTheme(darkTheme = darkTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    ThemePreviewScreen()
                }
            }
        }
        compose.onNodeWithText("Secondary action").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/$fileName")
    }
}
