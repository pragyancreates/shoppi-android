package com.shoppi.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsersSystemSectionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleUsers(): List<SettingsUser> = listOf(
        SettingsUser(
            id = "admin-1",
            displayName = "Store Owner",
            username = "bossadmin",
            email = "user8@example.com",
            role = Role.ADMIN,
            isActive = true,
            isSelf = true,
        ),
        SettingsUser(
            id = "inventor-2",
            displayName = "Rahul Inventor",
            username = "rahul",
            email = "rahul@gmail.com",
            role = Role.INVENTOR,
            isActive = true,
            isSelf = false,
        ),
        SettingsUser(
            id = "inactive-4",
            displayName = "Inactive User",
            username = "inactive",
            email = "user5@example.com",
            role = Role.INVENTOR,
            isActive = false,
            isSelf = false,
        ),
    )

    private fun usersState(
        users: List<SettingsUser> = sampleUsers(),
        showAddUser: Boolean = false,
        pendingConfirm: SettingsPendingConfirm? = null,
        roleChangeDraft: RoleChangeDraft? = null,
        resetPasswordDraft: ResetPasswordDraft? = null,
    ): SettingsUiState {
        val state = SettingsUiState(
            access = SettingsAccess.Ready,
            currentUserRole = Role.ADMIN,
            activeTab = SettingsTab.Users,
            users = users,
            visibleUsers = filterSettingsUsers(users, ""),
            showAddUser = showAddUser,
            usersSystemPendingConfirm = pendingConfirm,
            roleChangeDraft = roleChangeDraft,
            resetPasswordDraft = resetPasswordDraft,
            appVersionName = "9.9.9-test",
            storageSizeBytes = 2048L,
        )
        return state
    }

    private fun systemState(
        pendingConfirm: SettingsPendingConfirm? = null,
        storageBytes: Long? = 2048L,
    ): SettingsUiState = SettingsUiState(
        access = SettingsAccess.Ready,
        currentUserRole = Role.ADMIN,
        activeTab = SettingsTab.System,
        appVersionName = "9.9.9-test",
        storageSizeBytes = storageBytes,
        usersSystemPendingConfirm = pendingConfirm,
    )

    @Test
    fun usersSectionRendersSearchRowsAndInactiveChip() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = usersState(), onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Store Team & Roles (3)").assertIsDisplayed()
        composeRule.onNodeWithTag("usersSearchField").assertExists()
        composeRule.onNodeWithTag("addUserButton").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Rahul Inventor").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("userRow-rahul").assertExists()
        composeRule.onNodeWithText("@rahul", substring = true).assertExists()
        composeRule.onNodeWithText("rahul@gmail.com", substring = true).assertExists()
        // Two inventor-role rows share the label; the admin row is unique.
        assertTrue(
            composeRule.onAllNodesWithText("Inventor").fetchSemanticsNodes().size >= 2,
        )
        composeRule.onNodeWithText("Store Admin").assertExists()
        composeRule.onNodeWithText("Inactive").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("usersSearchField").performClick()
        composeRule.onNodeWithTag("usersSearchField").performTextInput("rah")
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.UsersSearchChanged("rah")))
    }

    @Test
    fun addUserSheetShowsWebFieldsAndDefaultInventorCopy() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = usersState(showAddUser = true),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Add New Store User").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Create an account for your staff or co-admin. " +
                "A real email address is required for authentication and recovery.",
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("addUserNameField").assertExists()
        composeRule.onNodeWithTag("addUserUsernameField").assertExists()
        composeRule.onNodeWithTag("addUserEmailField").assertExists()
        composeRule.onNodeWithTag("addUserPasswordField").assertExists()
        composeRule.onNodeWithTag("addUserRoleField").assertExists()
        // Default role is Inventor with the web supporting copy.
        composeRule.onNodeWithText("Inventor (Recommended for Staff)").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Can make invoices, add products. Cannot touch Settings or Tally Import.",
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("addUserRoleField").performClick()
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithText("Inventor").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText("Store Admin").fetchSemanticsNodes().isNotEmpty(),
        )

        composeRule.onNodeWithTag("addUserCancelButton").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.AddUserClosed))
    }

    @Test
    fun tappingAddUserOpensSheetViaEvent() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = usersState(), onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("addUserButton").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.AddUserOpened))
    }

    @Test
    fun deleteMenuTapRequestsConfirmWithoutExecuting() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = usersState(), onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithContentDescription("More actions for @rahul")[0]
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove user").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(events.contains(SettingsEvent.DeleteUserRequested("inventor-2")))
        assertTrue(events.none { it == SettingsEvent.ConfirmPendingConfirmed })
    }

    @Test
    fun deleteConfirmDialogConfirmDispatchesConfirmEvent() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = usersState(
                        pendingConfirm = SettingsPendingConfirm.DeleteUser(
                            userId = "inventor-2",
                            displayName = "Rahul Inventor",
                            username = "rahul",
                        ),
                    ),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Remove User @rahul?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Are you sure you want to remove Rahul Inventor? " +
                "They will no longer be able to log in to Shoppi on this device. " +
                "This removes the user from this device only; " +
                "it does not delete their store records.",
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("deleteUserConfirmDialog").assertExists()
        composeRule.onNodeWithText("Yes, Remove User").performClick()
        composeRule.waitForIdle()
        // DS contract: confirm fires onConfirm then onDismiss; the VM
        // clears the pending confirm on the first, so dismissal is a no-op.
        assertTrue(events.contains(SettingsEvent.ConfirmPendingConfirmed))
        assertTrue(
            events.indexOf(SettingsEvent.ConfirmPendingConfirmed) <
                events.indexOf(SettingsEvent.ConfirmPendingDismissed),
        )
    }

    @Test
    fun deleteConfirmDialogCancelDispatchesDismissWithoutConfirm() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = usersState(
                        pendingConfirm = SettingsPendingConfirm.DeleteUser(
                            userId = "inventor-2",
                            displayName = "Rahul Inventor",
                            username = "rahul",
                        ),
                    ),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.ConfirmPendingDismissed))
        assertTrue(events.none { it == SettingsEvent.ConfirmPendingConfirmed })
    }

    @Test
    fun systemSectionRendersSeededVersionAndStorage() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = systemState(), onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("System Information").assertIsDisplayed()
        composeRule.onNodeWithTag("systemVersionValue").assertTextEquals("9.9.9-test")
        composeRule.onNodeWithTag("systemStorageValue").assertTextEquals("2.0 KB")
        composeRule.onNodeWithTag("signOutButton").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.SignOutRequested))
        assertTrue(events.none { it == SettingsEvent.ConfirmPendingConfirmed })
    }

    @Test
    fun systemSectionNullStorageShowsDash() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(storageBytes = null),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("systemStorageValue").assertTextEquals("—")
    }

    @Test
    fun signOutConfirmDispatchesConfirmEvent() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(pendingConfirm = SettingsPendingConfirm.SignOut),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sign out?").assertIsDisplayed()
        composeRule.onNodeWithText("Sign out").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.ConfirmPendingConfirmed))
    }

    @Test
    fun signOutCancelDispatchesDismissWithoutConfirm() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = systemState(pendingConfirm = SettingsPendingConfirm.SignOut),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.ConfirmPendingDismissed))
        assertTrue(events.none { it == SettingsEvent.ConfirmPendingConfirmed })
    }
}
