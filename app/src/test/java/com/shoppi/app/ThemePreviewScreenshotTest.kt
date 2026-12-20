package com.shoppi.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class ThemePreviewScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun phonePreview() {
        compose.setContent { ShoppiTheme { ThemePreviewScreen() } }
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/theme-phone.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp-land")
    fun tabletPreview() {
        compose.setContent { ShoppiTheme { ThemePreviewScreen() } }
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/theme-tablet.png")
    }
}
