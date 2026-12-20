package com.shoppi.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.backup.VerifiedBackup
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class SettingsBackupScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun systemState(backupState: BackupUiState = BackupUiState.Idle): SettingsUiState =
        SettingsUiState(
            access = SettingsAccess.Ready,
            currentUserRole = Role.ADMIN,
            activeTab = SettingsTab.System,
            appVersionName = "9.9.9-test",
            storageSizeBytes = 2048L,
            backupState = backupState,
        )

    private fun verified(companyId: String, companyName: String) = VerifiedBackup(
        candidateFile = File("candidate.db"),
        schemaVersion = 9,
        companyId = companyId,
        companyName = companyName,
        createdAtEpochMillis = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli(),
    )

    @Test
    fun systemTabShowsBackupSectionAndBothButtons() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = systemState(), onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("systemBackupSection").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("backupExportButton").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("backupRestoreButton").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("Backup & Restore").assertIsDisplayed()

        composeRule.onNodeWithTag("backupExportButton").performClick()
        composeRule.onNodeWithTag("backupRestoreButton").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.BackupExportClicked))
        assertTrue(events.contains(SettingsEvent.BackupRestoreClicked))
    }

    @Test
    fun exportDialogShortPassphraseErrorTextAndConfirmEvent() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(BackupUiState.ExportPassphrase(null)),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("backupExportDialog").assertIsDisplayed()
        composeRule.onNodeWithText(
            "If you forget this passphrase, nobody can restore this backup. " +
                "Shoppi cannot recover it for you.",
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("backupExportPassphraseField").performTextInput("short")
        composeRule.onNodeWithTag("backupExportConfirmField").performTextInput("short")
        composeRule.onNodeWithTag("backupExportConfirmButton").performClick()
        composeRule.waitForIdle()
        assertTrue(
            events.contains(SettingsEvent.BackupExportPassphraseConfirmed("short", "short")),
        )
    }

    @Test
    fun exportDialogShowsShortPassphraseErrorText() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(
                        BackupUiState.ExportPassphrase("Passphrase must be at least 8 characters."),
                    ),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("backupExportDialog").assertIsDisplayed()
        composeRule.onNodeWithText("Passphrase must be at least 8 characters.")
            .assertIsDisplayed()
    }

    @Test
    fun restoreConfirmWarningCopyForDifferentCompany() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(
                        BackupUiState.RestoreConfirm(
                            verified = verified("company-2", "Other Shop"),
                            passphrase = "backup-pass-123",
                            replaceWarning = true,
                        ),
                    ),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backupRestoreConfirmDialog").assertIsDisplayed()
        composeRule.onNodeWithText("Replace current shop data?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "The data currently on this device will be replaced by the backup " +
                "from Other Shop (2026-01-15). This cannot be undone.",
        ).assertIsDisplayed()
    }

    @Test
    fun restoreConfirmPlainCopyForSameCompany() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(
                        BackupUiState.RestoreConfirm(
                            verified = verified("company-1", "My Shop"),
                            passphrase = "backup-pass-123",
                            replaceWarning = false,
                        ),
                    ),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backupRestoreConfirmDialog").assertIsDisplayed()
        composeRule.onNodeWithText("Restore this backup?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "This will restore the backup from My Shop (2026-01-15).",
        ).assertIsDisplayed()
    }

    @Test
    fun buttonsDisabledWhileWorking() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(BackupUiState.Working),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backupExportButton").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("backupRestoreButton").assertIsNotEnabled()
    }

    @Test
    fun messageStateShowsTextAndDismissFiresConsumed() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(BackupUiState.Message("Backup exported")),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("systemBackupSection").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Backup exported").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss backup message").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.BackupMessageConsumed))
    }
}
