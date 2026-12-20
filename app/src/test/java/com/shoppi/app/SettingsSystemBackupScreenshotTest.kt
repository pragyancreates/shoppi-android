package com.shoppi.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.settings.SettingsAccess
import com.shoppi.feature.settings.SettingsScreen
import com.shoppi.feature.settings.SettingsTab
import com.shoppi.feature.settings.SettingsUiState
import com.shoppi.model.auth.Role
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * M20 Task 7: Settings System tab with the Backup & Restore block.
 * Sibling of SettingsScreenshotTest (builder choice, recorded in the
 * task report) so recording can be scoped to this class only and can
 * never overwrite a pre-existing baseline. Tall viewport (shop-owner
 * precedent): the System card stacks About/Storage/Backup/Sign Out,
 * and the backup block must be in frame without scroll state.
 * State mirrors the T5 SettingsBackupScreenTest System fixture.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h1460dp")
class SettingsSystemBackupScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun systemBackupPhoneLight() {
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                SettingsScreen(state = systemState(), onEvent = {})
            }
        }
        compose.onNodeWithTag("systemBackupSection").assertIsDisplayed()
        compose.onNodeWithText("Backup & Restore").assertIsDisplayed()
        compose.onNodeWithTag("backupExportButton").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("backupRestoreButton").assertIsDisplayed().assertIsEnabled()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/settings-system-backup-phone-light.png")
    }

    @Test
    fun systemBackupPhoneDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                SettingsScreen(state = systemState(), onEvent = {})
            }
        }
        compose.onNodeWithTag("systemBackupSection").assertIsDisplayed()
        compose.onNodeWithText("Backup & Restore").assertIsDisplayed()
        compose.onNodeWithTag("backupExportButton").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("backupRestoreButton").assertIsDisplayed().assertIsEnabled()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/settings-system-backup-phone-dark.png")
    }

    private fun systemState(): SettingsUiState = SettingsUiState(
        access = SettingsAccess.Ready,
        currentUserRole = Role.ADMIN,
        activeTab = SettingsTab.System,
        appVersionName = "1.0.0",
        storageSizeBytes = 2048L,
    )
}
