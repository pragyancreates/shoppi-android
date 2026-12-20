package com.shoppi.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M22 Task 7: System-section Shoppi Cloud block states (synthetic fakes only). */
@RunWith(AndroidJUnit4::class)
class SystemSectionCloudTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun state(
        cloud: SettingsCloudState = SettingsCloudState(),
        access: SettingsAccess = SettingsAccess.Ready,
    ): SettingsUiState = SettingsUiState(
        access = access,
        currentUserRole = if (access == SettingsAccess.Ready) Role.ADMIN else Role.INVENTOR,
        activeTab = SettingsTab.System,
        cloud = cloud,
    )

    @Test
    fun unconfiguredBlockIsAbsent() {
        composeRule.setContent {
            ShoppiTheme { SettingsScreen(state = state(), onEvent = {}) }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cloudBlock").assertDoesNotExist()
        composeRule.onNodeWithText("Sign in to Shoppi Cloud").assertDoesNotExist()
    }

    @Test
    fun unlinkedEntryRendersSignInAndNoSyncPromise() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = state(SettingsCloudState(configured = true, linked = false)),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cloudBlock").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Sign in to Shoppi Cloud").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudSignInButton").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("syncs with Shoppi Cloud when a connection is available.", substring = true).assertExists()
        composeRule.onNodeWithTag("cloudSignOutButton").assertDoesNotExist()

        composeRule.onNodeWithTag("cloudSignInButton").performClick()
        composeRule.waitForIdle()
        org.junit.Assert.assertTrue(events.contains(SettingsEvent.CloudSignInRequested))
    }

    @Test
    fun linkedRendersCompanyEmailSuspendedNoticeAndSignOut() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = state(
                        SettingsCloudState(
                            configured = true,
                            linked = true,
                            companyName = "Synthetic Cloud Store",
                            email = "owner@example.invalid",
                            suspended = true,
                        ),
                    ),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cloudBlock").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("cloudCompanyRow").assertIsDisplayed()
        composeRule.onNodeWithText("Synthetic Cloud Store").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudEmailRow").assertIsDisplayed()
        composeRule.onNodeWithText("owner@example.invalid").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudSuspendedNotice").assertIsDisplayed()
        composeRule.onNodeWithText("suspended or archived", substring = true).assertExists()
        composeRule.onNodeWithText("works offline on its local copy", substring = true).assertExists()
        composeRule.onNodeWithTag("cloudSignOutButton").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("cloudSignOutButton").performClick()
        composeRule.waitForIdle()
        org.junit.Assert.assertTrue(events.contains(SettingsEvent.CloudSignOutRequested))
    }

    @Test
    fun offlineSignOutNoticeRendersAfterFlipToUnlinked() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = state(
                        SettingsCloudState(
                            configured = true,
                            linked = false,
                            message = CLOUD_OFFLINE_SIGNOUT_NOTICE,
                        ),
                    ),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cloudBlock").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("cloudOfflineNotice").assertIsDisplayed()
        composeRule.onNodeWithText(CLOUD_OFFLINE_SIGNOUT_NOTICE, substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("cloudSignInButton").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudSignOutButton").assertDoesNotExist()
    }

    @Test
    fun signedInButNotImportedShowsUnlinkedEntry() {
        // AppGraph gates linked on import-written cloud_company_id: a session
        // (with a known signer email) but no import stays unlinked, so the
        // local company name must not be paired with the signer as "linked".
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = state(
                        SettingsCloudState(
                            configured = true,
                            linked = false,
                            companyName = "Local Store",
                            email = "signer@example.invalid",
                        ),
                    ),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cloudBlock").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("cloudSignInButton").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudCompanyRow").assertDoesNotExist()
        composeRule.onNodeWithTag("cloudEmailRow").assertDoesNotExist()
        composeRule.onNodeWithTag("cloudSignOutButton").assertDoesNotExist()
    }

    @Test
    fun inventorStateHasNoCloudBlock() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = state(
                        cloud = SettingsCloudState(configured = true, linked = true),
                        access = SettingsAccess.Restricted,
                    ),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cloudBlock").assertDoesNotExist()
    }
}
