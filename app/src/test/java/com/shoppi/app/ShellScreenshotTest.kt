package com.shoppi.app

import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.app.shell.ShellViewModel
import com.shoppi.app.shell.ShoppiShell
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.WallClock
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class ShellScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun phoneDashboardLight() {
        compose.setContent { ShellContent(darkTheme = false) }
        settleShell()
        // Bottom-bar "Invoice" only appears once the admin role has
        // loaded into the ViewModel (visibleDestinations populated).
        compose.onNodeWithText("Invoice").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/shell-dashboard-phone-light.png")
    }

    @Test
    fun phoneDashboardDark() {
        compose.setContent { ShellContent(darkTheme = true) }
        settleShell()
        compose.onNodeWithText("Invoice").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/shell-dashboard-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun tabletDashboardLight() {
        compose.setContent { ShellContent(darkTheme = false) }
        settleShell()
        // Permanent sidebar only: admin-only Settings sits below the fold
        // in the scrollable sidebar (assertExists); Billing header is on screen.
        compose.onNodeWithText("Settings").assertExists()
        compose.onNodeWithText("Billing & Accounts").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/shell-dashboard-tablet-light.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun tabletDashboardDark() {
        compose.setContent { ShellContent(darkTheme = true) }
        settleShell()
        compose.onNodeWithText("Settings").assertExists()
        compose.onNodeWithText("Billing & Accounts").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/shell-dashboard-tablet-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w800dp-h800dp")
    fun mediumDashboardLight() {
        compose.setContent { ShellContent(darkTheme = false) }
        settleShell()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/shell-dashboard-medium-light.png")
    }

    @Composable
    private fun ShellContent(darkTheme: Boolean) {
        // Mirror MainActivity: shell sits on the theme background surface.
        ShoppiTheme(darkTheme = darkTheme) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
            ) {
                ShoppiShell(viewModel = adminShellViewModel(), onLock = {})
            }
        }
    }

    private fun adminShellViewModel(): ShellViewModel {
        val sessionManager = SessionManager(WallClock)
        sessionManager.unlock("user-admin")
        return ShellViewModel(
            sessionManager = sessionManager,
            loadRole = { Role.ADMIN },
            loadDisplayName = { "Store Owner" },
        )
    }

    private fun settleShell() {
        // ShellViewModel loads its role asynchronously on the main
        // dispatcher; flush it (and the nav enter animation) before
        // the node assertions/capture so baselines show the loaded shell.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }
}
