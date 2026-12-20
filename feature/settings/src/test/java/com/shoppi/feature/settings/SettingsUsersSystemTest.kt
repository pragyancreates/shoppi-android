package com.shoppi.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.user.PermissionDeniedException
import com.shoppi.data.user.UserDraft
import com.shoppi.data.user.UserFailure
import com.shoppi.data.user.UserMutationResult
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsUsersSystemTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var sessionManager: SessionManager
    private lateinit var fake: FakeUsers

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        fake = FakeUsers()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(
        role: Role? = Role.ADMIN,
        versionName: String = "9.9.9-test",
        storageBytes: Long? = 12345L,
    ): SettingsViewModel = SettingsViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { "company-1" },
        loadRole = { role },
        observeCompany = { MutableStateFlow(sampleCompany()) },
        saveShopOwner = { id, _ -> com.shoppi.data.settings.SettingsResult.Success(id) },
        savedStateHandle = SavedStateHandle(),
        listUserEntities = { companyId ->
            fake.listCalls += 1
            fake.lastListCompanyId = companyId
            fake.usersFlow
        },
        addUser = { actorId, draft, password ->
            fake.addCalls += 1
            fake.lastAddActorId = actorId
            fake.lastAddDraft = draft
            fake.lastAddPassword = String(password)
            fake.addResult
        },
        updateUserRole = { actorId, targetId, newRole ->
            fake.updateRoleCalls += 1
            fake.lastRoleActorId = actorId
            fake.lastRoleTargetId = targetId
            fake.lastRoleNewRole = newRole
            fake.updateRoleResult ?: throw fake.updateRoleError!!
        },
        setUserActive = { actorId, targetId, active ->
            fake.setActiveCalls += 1
            fake.lastSetActiveActorId = actorId
            fake.lastSetActiveTargetId = targetId
            fake.lastSetActiveValue = active
            fake.setActiveError?.let { throw it }
            fake.setActiveResult
        },
        resetUserPassword = { actorId, targetId, password ->
            fake.resetCalls += 1
            fake.lastResetActorId = actorId
            fake.lastResetTargetId = targetId
            fake.lastResetPassword = String(password)
            fake.resetResult
        },
        deleteUserByActor = { actorId, targetId ->
            fake.deleteCalls += 1
            fake.lastDeleteActorId = actorId
            fake.lastDeleteTargetId = targetId
            fake.deleteResult
        },
        loadVersionName = { versionName },
        loadStorageSizeBytes = { storageBytes },
    )

    private fun unlockAdmin() {
        sessionManager.unlock("admin-1")
    }

    @Test
    fun `admin loads hash-free DTOs with self flag`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(fake.listCalls).isEqualTo(1)
        assertThat(fake.lastListCompanyId).isEqualTo("company-1")
        assertThat(state.users.map { it.id })
            .containsExactly("admin-1", "inventor-2", "admin-3", "inactive-4").inOrder()
        assertThat(state.users.first { it.id == "admin-1" }.isSelf).isTrue()
        assertThat(state.users.first { it.id == "inventor-2" }.isSelf).isFalse()
        assertThat(state.users.first { it.id == "inactive-4" }.isActive).isFalse()
        assertThat(state.users.first { it.id == "inventor-2" }.role).isEqualTo(Role.INVENTOR)
    }

    @Test
    fun `DTO type carries no password or hash field`() {
        val fieldNames = SettingsUser::class.java.declaredFields.map { it.name.lowercase() }
        assertThat(fieldNames.any { "password" in it || "hash" in it }).isFalse()
    }

    @Test
    fun `inventor never loads users`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(role = Role.INVENTOR)
        advanceUntilIdle()

        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Restricted)
        assertThat(fake.listCalls).isEqualTo(0)
        assertThat(vm.uiState.value.users).isEmpty()
    }

    @Test
    fun `inactive actor users are not exposed`() = runTest(dispatcher) {
        fake.usersFlow.value = listOf(
            sampleUser(id = "admin-1", role = "admin", isActive = false),
            sampleUser(id = "inventor-2", username = "rahul", role = "inventor"),
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        assertThat(vm.uiState.value.users).isEmpty()
        assertThat(vm.uiState.value.visibleUsers).isEmpty()
        assertThat(vm.uiState.value.usersMessage)
            .isEqualTo("You don't have permission to manage users.")
    }

    @Test
    fun `search filters name username email and role storage plus label`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.UsersSearchChanged("rahul"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.visibleUsers.map { it.id }).containsExactly("inventor-2")

        vm.onEvent(SettingsEvent.UsersSearchChanged("USER8@EXAMPLE.COM"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.visibleUsers.map { it.id }).containsExactly("admin-1")

        // Role display label (both inventor-role users, active or not).
        vm.onEvent(SettingsEvent.UsersSearchChanged("Inventor"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.visibleUsers.map { it.id })
            .containsExactly("inventor-2", "inactive-4").inOrder()

        // Role storage value.
        vm.onEvent(SettingsEvent.UsersSearchChanged("admin"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.visibleUsers.map { it.id })
            .containsExactly("admin-1", "admin-3").inOrder()

        vm.onEvent(SettingsEvent.UsersSearchChanged("  "))
        advanceUntilIdle()
        assertThat(vm.uiState.value.visibleUsers).hasSize(4)
    }

    @Test
    fun `unknown stored role row is skipped without crashing load`() = runTest(dispatcher) {
        fake.usersFlow.value = listOf(
            sampleUser(id = "admin-1", role = "admin"),
            sampleUser(id = "odd-9", username = "odd", role = "superuser"),
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        assertThat(vm.uiState.value.users.map { it.id }).containsExactly("admin-1")
    }

    @Test
    fun `add user validation blocks bad fields and makes no repo call`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.AddUserOpened)
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.DISPLAY_NAME, "   "))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.USERNAME, "rahul"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.EMAIL, "not-an-email"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.PASSWORD, "short"))
        vm.onEvent(SettingsEvent.AddUserSubmitted)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.addUserFieldErrors["displayName"]).isNotNull()
        assertThat(state.addUserFieldErrors["email"])
            .isEqualTo("Please enter a valid email address (e.g. user@gmail.com).")
        assertThat(state.addUserFieldErrors["password"])
            .isEqualTo("Password must be at least 8 characters.")
        assertThat(state.showAddUser).isTrue()
        assertThat(fake.addCalls).isEqualTo(0)
    }

    @Test
    fun `username field lowercases and strips all spaces`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.AddUserOpened)
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.USERNAME, "A B"))
        assertThat(vm.uiState.value.addUserForm.username).isEqualTo("ab")

        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.USERNAME, "  A  B C "))
        assertThat(vm.uiState.value.addUserForm.username).isEqualTo("abc")
    }

    @Test
    fun `add user success sends normalized draft and untrimmed password`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.AddUserOpened)
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.DISPLAY_NAME, "  Rahul Sharma "))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.USERNAME, "Rahul Dev"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.EMAIL, " Rahul@Gmail.COM "))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.PASSWORD, "  pass1234  "))
        vm.onEvent(SettingsEvent.AddUserSubmitted)
        advanceUntilIdle()

        assertThat(fake.addCalls).isEqualTo(1)
        assertThat(fake.lastAddActorId).isEqualTo("admin-1")
        assertThat(fake.lastAddDraft).isEqualTo(
            UserDraft(
                displayName = "Rahul Sharma",
                username = "rahuldev",
                email = "rahul@gmail.com",
                role = Role.INVENTOR,
            ),
        )
        // Password is never trimmed (audit row 24 / section 4d).
        assertThat(fake.lastAddPassword).isEqualTo("  pass1234  ")
        val state = vm.uiState.value
        assertThat(state.showAddUser).isFalse()
        assertThat(state.addUserForm).isEqualTo(AddUserFormState())
        assertThat(state.addUserForm.role).isEqualTo(Role.INVENTOR)
    }

    @Test
    fun `duplicate username message surfaces verbatim and sheet stays open`() = runTest(dispatcher) {
        fake.addResult = UserMutationResult.Failure(
            UserFailure.DUPLICATE_USERNAME,
            "Username already exists",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        fillValidAddForm(vm)
        vm.onEvent(SettingsEvent.AddUserSubmitted)
        advanceUntilIdle()

        assertThat(fake.addCalls).isEqualTo(1)
        assertThat(vm.uiState.value.addUserError).isEqualTo("Username already exists")
        assertThat(vm.uiState.value.showAddUser).isTrue()
    }

    @Test
    fun `duplicate email message surfaces verbatim`() = runTest(dispatcher) {
        fake.addResult = UserMutationResult.Failure(
            UserFailure.DUPLICATE_EMAIL,
            "Email already exists",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        fillValidAddForm(vm)
        vm.onEvent(SettingsEvent.AddUserSubmitted)
        advanceUntilIdle()

        assertThat(vm.uiState.value.addUserError).isEqualTo("Email already exists")
        assertThat(vm.uiState.value.showAddUser).isTrue()
    }

    @Test
    fun `last admin delete message surfaces verbatim`() = runTest(dispatcher) {
        fake.deleteResult = UserMutationResult.Failure(
            UserFailure.LAST_ADMIN,
            "The last active admin cannot be deleted",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.DeleteUserRequested("admin-3"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.usersSystemPendingConfirm)
            .isEqualTo(SettingsPendingConfirm.DeleteUser("admin-3", "Second Admin", "boss"))
        assertThat(fake.deleteCalls).isEqualTo(0)

        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()
        assertThat(fake.deleteCalls).isEqualTo(1)
        assertThat(vm.uiState.value.usersMessage)
            .isEqualTo("The last active admin cannot be deleted")
        assertThat(vm.uiState.value.usersSystemPendingConfirm).isNull()
    }

    @Test
    fun `last admin deactivate message surfaces verbatim`() = runTest(dispatcher) {
        fake.setActiveResult = UserMutationResult.Failure(
            UserFailure.LAST_ADMIN,
            "The last active admin cannot be deactivated",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SetActiveRequested("admin-3", active = false))
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()

        assertThat(fake.setActiveCalls).isEqualTo(1)
        assertThat(fake.lastSetActiveValue).isFalse()
        assertThat(vm.uiState.value.usersMessage)
            .isEqualTo("The last active admin cannot be deactivated")
    }

    @Test
    fun `last admin demote message surfaces verbatim`() = runTest(dispatcher) {
        fake.updateRoleResult = UserMutationResult.Failure(
            UserFailure.LAST_ADMIN,
            "The last active admin cannot be demoted",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.RoleChangeRequested("admin-3"))
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.RoleChangeRoleSelected(Role.INVENTOR))
        vm.onEvent(SettingsEvent.RoleChangeSaveRequested)
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()

        assertThat(fake.updateRoleCalls).isEqualTo(1)
        assertThat(vm.uiState.value.usersMessage)
            .isEqualTo("The last active admin cannot be demoted")
    }

    @Test
    fun `self delete deactivate and demote are blocked in the VM`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.DeleteUserRequested("admin-1"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.usersMessage).isEqualTo("You cannot delete your own account.")
        assertThat(vm.uiState.value.usersSystemPendingConfirm).isNull()
        assertThat(fake.deleteCalls).isEqualTo(0)

        vm.onEvent(SettingsEvent.SetActiveRequested("admin-1", active = false))
        advanceUntilIdle()
        assertThat(vm.uiState.value.usersMessage)
            .isEqualTo("You can't deactivate your own account.")
        assertThat(fake.setActiveCalls).isEqualTo(0)

        vm.onEvent(SettingsEvent.RoleChangeRequested("admin-1"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.usersMessage)
            .isEqualTo("You can't change the role of your own account.")
        assertThat(vm.uiState.value.roleChangeDraft).isNull()
        assertThat(fake.updateRoleCalls).isEqualTo(0)
    }

    @Test
    fun `permission denied maps to friendly message without crash`() = runTest(dispatcher) {
        fake.setActiveError = PermissionDeniedException(Role.INVENTOR, Permission.MANAGE_USERS)
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SetActiveRequested("inventor-2", active = false))
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.usersMessage)
            .isEqualTo("You don't have permission to manage users.")
        assertThat(vm.uiState.value.usersSystemPendingConfirm).isNull()
        assertThat(vm.uiState.value.usersBusy).isFalse()
    }

    @Test
    fun `confirm cancel makes no repo call and confirm makes exactly one`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.DeleteUserRequested("inventor-2"))
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.ConfirmPendingDismissed)
        advanceUntilIdle()
        assertThat(fake.deleteCalls).isEqualTo(0)
        assertThat(vm.uiState.value.usersSystemPendingConfirm).isNull()

        vm.onEvent(SettingsEvent.DeleteUserRequested("inventor-2"))
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()
        assertThat(fake.deleteCalls).isEqualTo(1)
        assertThat(fake.lastDeleteActorId).isEqualTo("admin-1")
        assertThat(fake.lastDeleteTargetId).isEqualTo("inventor-2")
    }

    @Test
    fun `role change unchanged save is a no-op and changed save confirms`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.RoleChangeRequested("inventor-2"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.roleChangeDraft?.selectedRole).isEqualTo(Role.INVENTOR)

        vm.onEvent(SettingsEvent.RoleChangeSaveRequested)
        advanceUntilIdle()
        assertThat(vm.uiState.value.usersSystemPendingConfirm).isNull()
        assertThat(fake.updateRoleCalls).isEqualTo(0)
        assertThat(vm.uiState.value.roleChangeDraft).isNotNull()

        vm.onEvent(SettingsEvent.RoleChangeRoleSelected(Role.ADMIN))
        vm.onEvent(SettingsEvent.RoleChangeSaveRequested)
        advanceUntilIdle()
        assertThat(vm.uiState.value.usersSystemPendingConfirm)
            .isEqualTo(SettingsPendingConfirm.RoleChange("inventor-2", "Rahul Inventor", "rahul", Role.ADMIN))
        assertThat(fake.updateRoleCalls).isEqualTo(0)

        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()
        assertThat(fake.updateRoleCalls).isEqualTo(1)
        assertThat(fake.lastRoleNewRole).isEqualTo(Role.ADMIN)
        assertThat(vm.uiState.value.roleChangeDraft).isNull()
    }

    @Test
    fun `set active confirm calls repo with desired value`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SetActiveRequested("inactive-4", active = true))
        advanceUntilIdle()
        assertThat(vm.uiState.value.usersSystemPendingConfirm)
            .isEqualTo(SettingsPendingConfirm.SetActive("inactive-4", "Inactive User", "inactive", true))

        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()
        assertThat(fake.setActiveCalls).isEqualTo(1)
        assertThat(fake.lastSetActiveValue).isTrue()
    }

    @Test
    fun `reset password validates length then sends untrimmed password`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.ResetPasswordRequested("inventor-2"))
        advanceUntilIdle()
        assertThat(vm.uiState.value.resetPasswordDraft?.userId).isEqualTo("inventor-2")

        vm.onEvent(SettingsEvent.ResetPasswordFieldChanged("short"))
        vm.onEvent(SettingsEvent.ResetPasswordSubmitted)
        advanceUntilIdle()
        assertThat(vm.uiState.value.resetPasswordDraft?.error)
            .isEqualTo("Password must be at least 8 characters.")
        assertThat(fake.resetCalls).isEqualTo(0)

        vm.onEvent(SettingsEvent.ResetPasswordFieldChanged("  newpass123  "))
        vm.onEvent(SettingsEvent.ResetPasswordSubmitted)
        advanceUntilIdle()
        assertThat(fake.resetCalls).isEqualTo(1)
        assertThat(fake.lastResetPassword).isEqualTo("  newpass123  ")
        assertThat(vm.uiState.value.resetPasswordDraft).isNull()
        assertThat(vm.uiState.value.usersMessage).isNull()
    }

    @Test
    fun `storage failure message surfaces verbatim on mutation`() = runTest(dispatcher) {
        fake.deleteResult = UserMutationResult.Failure(
            UserFailure.STORAGE,
            "Could not save user. Please try again.",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.DeleteUserRequested("inventor-2"))
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.usersMessage)
            .isEqualTo("Could not save user. Please try again.")
    }

    @Test
    fun `system info loads from injected seams`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(versionName = "9.9.9-test", storageBytes = 12345L)
        advanceUntilIdle()

        assertThat(vm.uiState.value.appVersionName).isEqualTo("9.9.9-test")
        assertThat(vm.uiState.value.storageSizeBytes).isEqualTo(12345L)
    }

    @Test
    fun `null storage seam stays null`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(storageBytes = null)
        advanceUntilIdle()

        assertThat(vm.uiState.value.storageSizeBytes).isNull()
    }

    @Test
    fun `sign out is requested only after confirm`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SignOutRequested)
        advanceUntilIdle()
        assertThat(vm.uiState.value.usersSystemPendingConfirm)
            .isEqualTo(SettingsPendingConfirm.SignOut)
        assertThat(vm.uiState.value.signOutRequested).isFalse()

        vm.onEvent(SettingsEvent.ConfirmPendingConfirmed)
        advanceUntilIdle()
        assertThat(vm.uiState.value.signOutRequested).isTrue()
        assertThat(vm.uiState.value.usersSystemPendingConfirm).isNull()

        vm.onEvent(SettingsEvent.SignOutConsumed)
        advanceUntilIdle()
        assertThat(vm.uiState.value.signOutRequested).isFalse()
    }

    @Test
    fun `sign out cancel does not request sign out`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SignOutRequested)
        advanceUntilIdle()
        vm.onEvent(SettingsEvent.ConfirmPendingDismissed)
        advanceUntilIdle()

        assertThat(vm.uiState.value.signOutRequested).isFalse()
        assertThat(vm.uiState.value.usersSystemPendingConfirm).isNull()
    }

    private fun fillValidAddForm(vm: SettingsViewModel) {
        vm.onEvent(SettingsEvent.AddUserOpened)
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.DISPLAY_NAME, "Rahul Sharma"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.USERNAME, "rahul"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.EMAIL, "rahul@gmail.com"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.PASSWORD, "example123x"))
    }

    private class FakeUsers {
        var listCalls = 0
        var lastListCompanyId: String? = null
        var addCalls = 0
        var lastAddActorId: String? = null
        var lastAddDraft: UserDraft? = null
        var lastAddPassword: String? = null
        var addResult: UserMutationResult = UserMutationResult.Success
        var updateRoleCalls = 0
        var lastRoleActorId: String? = null
        var lastRoleTargetId: String? = null
        var lastRoleNewRole: Role? = null
        var updateRoleResult: UserMutationResult? = UserMutationResult.Success
        var updateRoleError: Throwable? = null
        var setActiveCalls = 0
        var lastSetActiveActorId: String? = null
        var lastSetActiveTargetId: String? = null
        var lastSetActiveValue: Boolean? = null
        var setActiveResult: UserMutationResult = UserMutationResult.Success
        var setActiveError: Throwable? = null
        var resetCalls = 0
        var lastResetActorId: String? = null
        var lastResetTargetId: String? = null
        var lastResetPassword: String? = null
        var resetResult: UserMutationResult = UserMutationResult.Success
        var deleteCalls = 0
        var lastDeleteActorId: String? = null
        var lastDeleteTargetId: String? = null
        var deleteResult: UserMutationResult = UserMutationResult.Success
        val usersFlow = MutableStateFlow(defaultUsers())
    }

    private companion object {
        fun sampleUser(
            id: String,
            username: String = "adminuser",
            email: String = "user@gmail.com",
            displayName: String = "User $id",
            role: String = "admin",
            isActive: Boolean = true,
        ): LocalUserEntity = LocalUserEntity(
            id = id,
            companyId = "company-1",
            username = username,
            email = email,
            displayName = displayName,
            role = role,
            passwordHash = "hash-that-must-not-leak",
            passwordSalt = "",
            passwordParams = "",
            isActive = isActive,
            failedAttempts = 0,
            lockedUntil = null,
            lastLoginAt = null,
            createdAt = 1L,
            updatedAt = 1L,
            rowVersion = 1L,
            deletedAt = null,
        )

        fun defaultUsers(): List<LocalUserEntity> = listOf(
            sampleUser(
                id = "admin-1",
                username = "bossadmin",
                email = "user8@example.com",
                displayName = "Store Owner",
                role = "admin",
            ),
            sampleUser(
                id = "inventor-2",
                username = "rahul",
                email = "rahul@gmail.com",
                displayName = "Rahul Inventor",
                role = "inventor",
            ),
            sampleUser(
                id = "admin-3",
                username = "boss",
                email = "user7@example.com",
                displayName = "Second Admin",
                role = "admin",
            ),
            sampleUser(
                id = "inactive-4",
                username = "inactive",
                email = "user5@example.com",
                displayName = "Inactive User",
                role = "inventor",
                isActive = false,
            ),
        )

        fun sampleCompany(): CompanyEntity = CompanyEntity(
            id = "company-1",
            name = "M/S MAHANTA ELECTRONICS & APPLIANCES",
            gstin = null,
            phone = null,
            email = null,
            addressLine1 = null,
            addressLine2 = null,
            city = null,
            state = null,
            stateCode = null,
            pincode = null,
            invoicePrefix = "MEA",
            bankName = null,
            bankAccountHolder = null,
            bankAccountNumber = null,
            bankBranch = null,
            bankIfsc = null,
            shopType = "mixed",
            onboardingCompletedAt = 1L,
            cloudCompanyId = null,
            createdAt = 100L,
            updatedAt = 200L,
            rowVersion = 3L,
            deletedAt = null,
        )
    }
}
