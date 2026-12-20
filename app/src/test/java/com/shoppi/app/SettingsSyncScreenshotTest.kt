package com.shoppi.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.data.cloud.sync.SyncReportRow
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.settings.SettingsAccess
import com.shoppi.feature.settings.SettingsCloudState
import com.shoppi.feature.settings.SettingsScreen
import com.shoppi.feature.settings.SettingsTab
import com.shoppi.feature.settings.SettingsUiState
import com.shoppi.feature.settings.SettingsSyncState
import com.shoppi.model.auth.Role
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * M23 Task 9: Settings sync status + report baselines. Sibling of
 * SettingsSystemBackupScreenshotTest (same v2 rule, NATIVE graphics,
 * tall viewport, scoped filenames so no existing baseline is overwritten).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h1460dp")
class SettingsSyncScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun syncLinkedCleanLight() = capture("settings-sync-linked-clean-phone-light.png", clean(), false)

    @Test
    fun syncLinkedCleanDark() = capture("settings-sync-linked-clean-phone-dark.png", clean(), true)

    @Test
    fun syncPendingLight() = capture("settings-sync-pending-phone-light.png", pending(), false)

    @Test
    fun syncPendingDark() = capture("settings-sync-pending-phone-dark.png", pending(), true)

    @Test
    fun syncConflictsBlockLight() = capture("settings-sync-conflicts-block-phone-light.png", conflictsBlock(), false)

    @Test
    fun syncConflictsBlockDark() = capture("settings-sync-conflicts-block-phone-dark.png", conflictsBlock(), true)

    @Test
    fun syncSuspendedLight() = capture("settings-sync-suspended-phone-light.png", suspended(), false)

    @Test
    fun syncSuspendedDark() = capture("settings-sync-suspended-phone-dark.png", suspended(), true)

    @Test
    fun syncReportPopulatedLight() = capture("settings-sync-report-populated-phone-light.png", report(), false)

    @Test
    fun syncReportPopulatedDark() = capture("settings-sync-report-populated-phone-dark.png", report(), true)

    @Test
    fun syncReportEmptyLight() = capture("settings-sync-report-empty-phone-light.png", emptyReport(), false)

    @Test
    fun syncReportEmptyDark() = capture("settings-sync-report-empty-phone-dark.png", emptyReport(), true)

    private fun capture(file: String, sync: SettingsSyncState, dark: Boolean) {
        compose.setContent {
            ShoppiTheme(darkTheme = dark) {
                SettingsScreen(state = state(sync), onEvent = {})
            }
        }
        val tag = if (sync.reportOpen) "syncReportSection" else "syncStatusBlock"
        compose.onNodeWithTag(tag).assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun state(sync: SettingsSyncState) = SettingsUiState(
        access = SettingsAccess.Ready,
        currentUserRole = Role.ADMIN,
        activeTab = SettingsTab.System,
        appVersionName = "1.0.0",
        storageSizeBytes = 2048L,
        cloud = SettingsCloudState(
            configured = true,
            linked = true,
            companyName = "Synthetic Cloud Store",
            email = "owner@example.invalid",
        ),
        sync = sync,
    )

    private fun clean() = SettingsSyncState(
        linkedCompanyName = "Synthetic Cloud Store",
        lastSyncedLabel = "2026-12-17",
        lastResultLabel = "Last sync finished",
    )

    private fun pending() = clean().copy(pendingCount = 3)

    private fun conflictsBlock() = clean().copy(pendingCount = 2, conflictCount = 2)

    private fun suspended() = clean().copy(pendingCount = 1, suspended = true)

    private fun report() = clean().copy(
        reportOpen = true,
        conflictCount = 5,
        report = listOf(
            row("finger", "FINGERPRINT_MISMATCH server text"),
            row("post", "post-push-edit Invoice changed locally"),
            row("number", "Invoice number INV-9 is already in use. Refresh the invoice number and try again."),
            row("version", "VERSION_MISMATCH stale"),
            row("other", "Some other refusal"),
        ),
    )

    private fun emptyReport() = clean().copy(reportOpen = true)

    private fun row(opId: String, message: String) = SyncReportRow(
        opId = opId,
        entityType = "invoice",
        entityId = "$opId-entity",
        title = "INV-$opId",
        message = message,
        createdAtMillis = 1797508800000L,
    )
}