package com.shoppi.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.cloud.sync.SyncReportRow
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M23 Task 9: sync status block + conflict report states (synthetic rows only). */
@RunWith(AndroidJUnit4::class)
class SystemSectionSyncTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun state(
        sync: SettingsSyncState = SettingsSyncState(),
        dark: Boolean = false,
    ): SettingsUiState = SettingsUiState(
        access = SettingsAccess.Ready,
        currentUserRole = Role.ADMIN,
        activeTab = SettingsTab.System,
        cloud = SettingsCloudState(
            configured = true,
            linked = true,
            companyName = "Synthetic Cloud Store",
        ),
        sync = sync,
    )

    private fun render(sync: SettingsSyncState, dark: Boolean = false, events: MutableList<SettingsEvent> = mutableListOf()) {
        composeRule.setContent {
            ShoppiTheme(darkTheme = dark) {
                SettingsScreen(state = state(sync, dark), onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun linkedBlockRendersCleanSyncStatusAndSyncNow() {
        val events = mutableListOf<SettingsEvent>()
        render(SettingsSyncState(linkedCompanyName = "Synthetic Cloud Store"), events = events)

        composeRule.onNodeWithTag("syncStatusBlock").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncStatusHeading").assertIsDisplayed()
        composeRule.onNodeWithText("Shoppi Cloud synced").assertIsDisplayed()
        composeRule.onNodeWithTag("syncLastSyncedValue").assertIsDisplayed()
        composeRule.onNodeWithText("Not synced yet").assertIsDisplayed()
        composeRule.onNodeWithTag("syncPendingLine").assertIsDisplayed()
        composeRule.onNodeWithText("All changes uploaded").assertIsDisplayed()
        composeRule.onNodeWithTag("syncConflictsButton").assertDoesNotExist()
        composeRule.onNodeWithTag("syncNowButton").performScrollTo().assertIsEnabled()

        composeRule.onNodeWithTag("syncNowButton").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.SyncNowPressed))
    }

    @Test
    fun pendingAndConflictLinesPluralizeAndOpenReport() {
        val events = mutableListOf<SettingsEvent>()
        render(SettingsSyncState(pendingCount = 3, conflictCount = 2), events = events)

        composeRule.onNodeWithText("3 changes waiting to upload").assertIsDisplayed()
        composeRule.onNodeWithText("2 sync problems need attention").assertIsDisplayed()
        composeRule.onNodeWithTag("syncConflictsButton").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.SyncReportOpened))
    }

    @Test
    fun singularLinesUseSingleForm() {
        render(SettingsSyncState(pendingCount = 1, conflictCount = 1))
        composeRule.onNodeWithText("1 change waiting to upload").assertIsDisplayed()
        composeRule.onNodeWithText("1 sync problem needs attention").assertIsDisplayed()
    }

    @Test
    fun suspendedNoticeSaysChangesUploadLaterNeverReadOnly() {
        render(SettingsSyncState(suspended = true))
        composeRule.onNodeWithTag("syncSuspendedNotice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("upload once the store is active again", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("cloud changes still download", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("read-only", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun reportRendersRowsAndKindActions() {
        val rows = listOf(
            row("finger", "FINGERPRINT_MISMATCH server text"),
            row("post", "post-push-edit Invoice changed locally"),
            row("number", "Invoice number INV-9 is already in use. Refresh the invoice number and try again."),
            row("version", "VERSION_MISMATCH stale"),
            row("other", "Some other refusal"),
        )
        render(SettingsSyncState(reportOpen = true, report = rows, conflictCount = 5))

        composeRule.onNodeWithTag("syncReportSection").assertIsDisplayed()
        composeRule.onNodeWithTag("syncReportRow-finger").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Different from the cloud copy").assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowRetry-finger").assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowDiscard-finger").assertIsDisplayed()

        composeRule.onNodeWithTag("syncRowHeadline-post").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowGuidance-post").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowDiscard-post").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowRetry-post").assertDoesNotExist()

        composeRule.onNodeWithText("Invoice number already used in Shoppi Cloud").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowRenumber-number").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowRetry-number").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Changed in Shoppi Cloud since your last sync").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowUseCloud-version").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowRetry-version").assertDoesNotExist()
        composeRule.onNodeWithTag("syncRowDiscard-version").assertDoesNotExist()

        composeRule.onNodeWithText("Couldn't upload this change").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncRowMessage-other").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun confirmDialogStatesResurrectWarningAndConfirms() {
        val events = mutableListOf<SettingsEvent>()
        render(
            SettingsSyncState(pendingConfirm = SyncPendingConfirm("number", SyncPendingConfirmKind.DISCARD)),
            events = events,
        )

        composeRule.onNodeWithTag("syncConfirmDialog").assertIsDisplayed()
        composeRule.onNodeWithText("Discard upload?").assertIsDisplayed()
        composeRule.onNodeWithText("come back on the next sync", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Discard upload").performClick()
        composeRule.waitForIdle()
        assertTrue(events.any { it is SettingsEvent.SyncConfirmConfirmed })
    }

    @Test
    fun emptyReportRendersHonestEmptyState() {
        render(SettingsSyncState(reportOpen = true))
        composeRule.onNodeWithTag("syncReportEmpty").assertIsDisplayed()
        composeRule.onNodeWithText("No sync problems.").assertIsDisplayed()
    }

    @Test
    fun darkVariantRendersStatusAndReport() {
        render(
            SettingsSyncState(pendingCount = 2, conflictCount = 1, suspended = true),
            dark = true,
        )
        composeRule.onNodeWithTag("syncStatusBlock").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("syncSuspendedNotice").assertIsDisplayed()
    }

    @Test
    fun conflictsRowActionIsNotShownWhenNoConflicts() {
        render(SettingsSyncState(pendingCount = 4, conflictCount = 0))
        composeRule.onNodeWithTag("syncConflictsButton").assertDoesNotExist()
    }

    @Test
    fun linkedBlockAppearEmitsRefreshOncePerAppearance() {
        val events = mutableListOf<SettingsEvent>()
        var current by mutableStateOf(state(SettingsSyncState(pendingCount = 1)))
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = current, onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()
        assertThat(events.count { it is SettingsEvent.SyncSectionAppeared }).isEqualTo(1)

        // A recomposition that keeps the block in place must not spam the seam.
        current = current.copy(sync = current.sync.copy(pendingCount = 7))
        composeRule.waitForIdle()
        assertThat(events.count { it is SettingsEvent.SyncSectionAppeared }).isEqualTo(1)
    }

    @Test
    fun collisionGuidanceAndFindInvoiceCopyAreHonest() {
        val row = row("number", "Invoice number INV-9 is already in use. Refresh the invoice number and try again.")
        render(SettingsSyncState(reportOpen = true, report = listOf(row), conflictCount = 1))

        composeRule.onNodeWithTag("syncRowRenumber-number").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Find invoice").assertIsDisplayed()
        composeRule.onNodeWithText("Edit number").assertDoesNotExist()
        composeRule.onNodeWithTag("syncRowRenumberGuidance-number").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(
            "Open the invoice and edit its number, then retry here.",
        ).assertIsDisplayed()
    }

    @Test
    fun statusReadFailureShowsHonestErrorOnlyBeforeFirstGoodSnapshot() {
        var current by mutableStateOf(state(SettingsSyncState(statusError = true)))
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = current, onEvent = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("syncStatusError").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Couldn't check sync status").assertIsDisplayed()
        composeRule.onNodeWithTag("syncPendingLine").assertDoesNotExist()
        composeRule.onNodeWithTag("syncConflictsButton").assertDoesNotExist()

        current = state(
            SettingsSyncState(statusLoaded = true, statusError = true, pendingCount = 3, conflictCount = 1),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("syncStatusError").assertDoesNotExist()
        composeRule.onNodeWithText("3 changes waiting to upload").assertIsDisplayed()
        composeRule.onNodeWithText("1 sync problem needs attention").assertIsDisplayed()
    }
    private fun row(opId: String, message: String) = SyncReportRow(
        opId = opId,
        entityType = "invoice",
        entityId = "$opId-entity",
        title = "INV-$opId",
        message = message,
        createdAtMillis = 1797508800000L,
    )
}