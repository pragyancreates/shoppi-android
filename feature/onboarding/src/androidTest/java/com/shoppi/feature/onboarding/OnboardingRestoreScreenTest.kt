package com.shoppi.feature.onboarding

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.backup.BackupException
import com.shoppi.data.backup.InstallOutcome
import com.shoppi.data.backup.VerifiedBackup
import com.shoppi.data.onboarding.FinishOnboardingResult
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * First-run restore device UI (M20 Task 6), mirroring the existing
 * onboarding androidTest fixtures. The SAF picker itself cannot be driven
 * in a compose test (Settings T5 precedent), so the pick-to-dialog seam is
 * exercised by firing RestoreFileChosen with an in-test fixture file: a
 * Task-2-shaped ZIP container (manifest.json + shoppi.db entries) written
 * into the test context cacheDir, inspected through the faked backup seam.
 * SQLCipher verification of the encrypted payload is pinned in :core:data
 * (Tasks 3-4) and is not duplicated across the module boundary here.
 */
@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class OnboardingRestoreScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var fixtureFile: File? = null

    @After
    fun tearDown() {
        fixtureFile?.delete()
        fixtureFile = null
    }

    private fun verified() = VerifiedBackup(
        candidateFile = File("candidate.db"),
        schemaVersion = 9,
        companyId = "company-9",
        companyName = "My Shop",
        createdAtEpochMillis = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli(),
    )

    private fun writeFixtureBackup(): File {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "onboarding-restore-fixture.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(
                "{\"formatVersion\":1,\"createdAtEpochMillis\":1768478400000,\"schemaVersion\":9,\"companyId\":\"company-9\",\"companyName\":\"My Shop\",\"appVersionName\":null,\"dbBytes\":3,\"sha256Hex\":\"0000\"}"
                    .toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("shoppi.db"))
            zip.write(byteArrayOf(1, 2, 3))
            zip.closeEntry()
        }
        fixtureFile = file
        return file
    }

    private fun restoreViewModel(
        inspect: suspend (File, String) -> VerifiedBackup,
    ): OnboardingViewModel = OnboardingViewModel(
        loadDraft = { null },
        saveDraft = { },
        clearDraft = { },
        finish = { _, _ ->
            FinishOnboardingResult.Success(companyId = "company-1", userId = "user-1")
        },
        backupInspect = inspect,
        backupInstall = { _, _, _ -> InstallOutcome.INSTALLED_RESTARTING },
        backupDiscard = { },
        consumeBackupNotice = { null },
    )

    @Test
    fun welcomeShowsRestoreButtonAndTapEmitsRestoreBackupClicked() {
        val events = mutableListOf<OnboardingEvent>()
        composeRule.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("onboardingRestoreButton")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithText("Restore from backup").assertIsDisplayed()

        composeRule.onNodeWithTag("onboardingRestoreButton").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(OnboardingEvent.RestoreBackupClicked))
    }

    @Test
    fun restoreMessageRendersOnWelcomeWithTagAndDismissEmitsEvent() {
        val events = mutableListOf<OnboardingEvent>()
        composeRule.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(
                        restoreMessage = "Restore did not complete. Your previous data is unchanged.",
                    ),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("onboardingRestoreMessage")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(
            "Restore did not complete. Your previous data is unchanged.",
        ).assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Dismiss restore message").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(OnboardingEvent.RestoreMessageDismissed))
    }

    @Test
    fun wrongPassphraseErrorRendersThenRetryShowsConfirmDialog() {
        val fixture = writeFixtureBackup()
        val viewModel = restoreViewModel(
            inspect = { _, passphrase ->
                if (passphrase == "correct-pass-123") {
                    verified()
                } else {
                    throw BackupException.WrongPassphrase
                }
            },
        )
        composeRule.setContent {
            ShoppiTheme {
                OnboardingRoute(viewModel = viewModel, onFinished = { _ -> })
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("onboardingRestoreButton")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.runOnIdle {
            viewModel.onEvent(OnboardingEvent.RestoreFileChosen(fixture))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("onboardingRestorePassphraseDialog").assertIsDisplayed()

        composeRule.onNodeWithTag("onboardingRestorePassphraseField")
            .performTextInput("wrong-pass-123")
        composeRule.onNodeWithTag("onboardingRestorePassphraseConfirmButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(
            "Incorrect passphrase \u2014 this backup could not be opened.",
        ).assertIsDisplayed()
        assertTrue(fixture.exists())

        composeRule.onNodeWithTag("onboardingRestorePassphraseField")
            .performTextReplacement("correct-pass-123")
        composeRule.onNodeWithTag("onboardingRestorePassphraseConfirmButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("onboardingRestoreConfirmDialog").assertIsDisplayed()
        composeRule.onNodeWithText("Restore this backup?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "This will restore the backup from My Shop (2026-01-15).",
        ).assertIsDisplayed()

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("onboardingRestoreConfirmDialog").assertDoesNotExist()
        assertFalse(fixture.exists())
        composeRule.runOnIdle {
            assertEquals(
                OnboardingRestoreState.Idle,
                viewModel.uiState.value.restoreState,
            )
        }
    }

    @Test
    fun passphraseCancelDeletesPickAndReturnsToIdle() {
        val fixture = writeFixtureBackup()
        val viewModel = restoreViewModel(inspect = { _, _ -> verified() })
        composeRule.setContent {
            ShoppiTheme {
                OnboardingRoute(viewModel = viewModel, onFinished = { _ -> })
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            viewModel.onEvent(OnboardingEvent.RestoreFileChosen(fixture))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("onboardingRestorePassphraseDialog").assertIsDisplayed()

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("onboardingRestorePassphraseDialog").assertDoesNotExist()
        assertFalse(fixture.exists())
        composeRule.runOnIdle {
            assertEquals(
                OnboardingRestoreState.Idle,
                viewModel.uiState.value.restoreState,
            )
        }
    }
}
