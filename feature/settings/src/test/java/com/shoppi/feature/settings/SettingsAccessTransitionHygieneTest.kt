package com.shoppi.feature.settings

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.settings.CategoryResult
import com.shoppi.data.settings.CategoryWithCount
import com.shoppi.data.settings.PresetSpineItem
import com.shoppi.data.settings.ReorderDefaults
import com.shoppi.data.settings.SettingsResult
import com.shoppi.data.user.UserDraft
import com.shoppi.data.user.UserMutationResult
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CompletableDeferred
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

/**
 * Merge-hygiene regression tests (M7 Plan 06): section state must not
 * survive Locked / Restricted / NoCompany access transitions in the same
 * ViewModel instance, and a mutation started by admin A must not write
 * into admin B's state when it completes after the session changed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAccessTransitionHygieneTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var sessionManager: SessionManager
    private lateinit var fake: FakeHygiene

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        fake = FakeHygiene()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(): SettingsViewModel = SettingsViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { fake.companyId },
        loadRole = { Role.ADMIN },
        observeCompany = { fake.entityFlow },
        saveShopOwner = { id, _ -> SettingsResult.Success(id) },
        loadReorderDefaults = { fake.reorderLoadResult },
        saveReorderDefaults = { fake.reorderSaveGate?.await() ?: fake.reorderSaveResult },
        loadPresetLibrary = { fake.presetItems },
        ensurePresetsSeeded = {
            fake.seedCalls += 1
            com.shoppi.data.catalog.CatalogResult.Success()
        },
        observePresetEnabledKeys = { fake.enabledFlow },
        setPresetEnabled = { _, _, key, enabled ->
            fake.setEnabledCalls += key to enabled
            com.shoppi.data.catalog.CatalogResult.Success()
        },
        observeCategories = { fake.categoriesFlow },
        createCategory = { id, name ->
            fake.createCalls += 1
            fake.createGate?.await()
                ?: CategoryResult.Success("cat-new").also {
                    fake.categoriesFlow.value = fake.categoriesFlow.value +
                        CategoryWithCount(sampleCategory("cat-new", name.trim(), id), 0)
                }
        },
        renameCategory = { _, _, _ -> CategoryResult.Success("cat-1") },
        deleteCategory = { _, _ -> CategoryResult.Success("cat-1") },
        listUserEntities = { fake.usersFlow },
        addUser = { actorId, draft, password ->
            fake.addCalls += 1
            fake.lastAddActorId = actorId
            fake.lastAddDraft = draft
            fake.lastAddPassword = String(password)
            fake.addGate?.await() ?: UserMutationResult.Success
        },
        updateUserRole = { _, _, _ -> UserMutationResult.Success },
        setUserActive = { _, _, _ -> UserMutationResult.Success },
        resetUserPassword = { _, _, _ -> UserMutationResult.Success },
        deleteUserByActor = { _, _ -> UserMutationResult.Success },
        loadVersionName = { "1.2.3-hygiene" },
        loadStorageSizeBytes = { 999L },
    )

    private fun unlockAdminA() {
        sessionManager.unlock("admin-1")
    }

    private fun switchToAdminB() {
        sessionManager.lock()
        fake.categoriesFlow.value = listOf(
            CategoryWithCount(sampleCategory("cat-b1", "B Tools"), 0),
        )
        fake.usersFlow.value = listOf(
            sampleUser(id = "admin-2", username = "bossb", displayName = "Admin B"),
            sampleUser(id = "inventor-9", username = "buser", role = "inventor"),
        )
        sessionManager.unlock("admin-2")
    }

    @Test
    fun `admin A category editor and delete target do not resurrect for admin B`() =
        runTest(dispatcher) {
            unlockAdminA()
            val vm = newViewModel()
            advanceUntilIdle()
            assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Ready)
            assertThat(vm.uiState.value.categories.map { it.category.id })
                .containsExactly("cat-1")

            vm.onEvent(SettingsEvent.CategoryEditPressed("cat-1"))
            vm.onEvent(SettingsEvent.CategoryNameChanged("A draft"))
            vm.onEvent(SettingsEvent.CategoryDeletePressed("cat-1"))
            assertThat(vm.uiState.value.categoryEditor).isNotNull()
            assertThat(vm.uiState.value.categoryDeleteTarget?.category?.id)
                .isEqualTo("cat-1")

            sessionManager.lock()
            advanceUntilIdle()

            val locked = vm.uiState.value
            assertThat(locked.access).isEqualTo(SettingsAccess.Restricted)
            assertThat(locked.categoryEditor).isNull()
            assertThat(locked.categoryDeleteTarget).isNull()
            assertThat(locked.categories).isEmpty()

            switchToAdminB()
            advanceUntilIdle()

            val ready = vm.uiState.value
            assertThat(ready.access).isEqualTo(SettingsAccess.Ready)
            assertThat(ready.categoryEditor).isNull()
            assertThat(ready.categoryDeleteTarget).isNull()
            assertThat(ready.categories.map { it.category.id })
                .containsExactly("cat-b1")
        }

    @Test
    fun `users drafts are cleared when the company becomes null`() = runTest(dispatcher) {
        unlockAdminA()
        val vm = newViewModel()
        advanceUntilIdle()
        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Ready)
        assertThat(vm.uiState.value.appVersionName).isEqualTo("1.2.3-hygiene")
        assertThat(vm.uiState.value.storageSizeBytes).isEqualTo(999L)

        vm.onEvent(SettingsEvent.AddUserOpened)
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.DISPLAY_NAME, "New Person"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.USERNAME, "newperson"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.EMAIL, "user12@example.com"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.PASSWORD, "secret123"))
        vm.onEvent(SettingsEvent.UsersSearchChanged("rahul"))
        vm.onEvent(SettingsEvent.RoleChangeRequested("inventor-2"))
        vm.onEvent(SettingsEvent.ResetPasswordRequested("inventor-2"))
        vm.onEvent(SettingsEvent.ResetPasswordFieldChanged("resetpass123"))
        vm.onEvent(SettingsEvent.SignOutRequested)
        assertThat(vm.uiState.value.addUserForm.password).isEqualTo("secret123")
        assertThat(vm.uiState.value.usersSystemPendingConfirm)
            .isEqualTo(SettingsPendingConfirm.SignOut)
        assertThat(vm.uiState.value.roleChangeDraft).isNotNull()
        assertThat(vm.uiState.value.resetPasswordDraft?.password)
            .isEqualTo("resetpass123")

        fake.entityFlow.value = null
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.access).isEqualTo(SettingsAccess.NoCompany)
        assertThat(state.addUserForm).isEqualTo(AddUserFormState())
        assertThat(state.addUserForm.password).isEmpty()
        assertThat(state.showAddUser).isFalse()
        assertThat(state.addUserFieldErrors).isEmpty()
        assertThat(state.addUserError).isNull()
        assertThat(state.usersSystemPendingConfirm).isNull()
        assertThat(state.roleChangeDraft).isNull()
        assertThat(state.resetPasswordDraft).isNull()
        assertThat(state.usersSearchQuery).isEmpty()
        assertThat(state.users).isEmpty()
        assertThat(state.visibleUsers).isEmpty()
        assertThat(state.usersBusy).isFalse()
        assertThat(state.usersMessage).isNull()
        assertThat(state.appVersionName).isEmpty()
        assertThat(state.storageSizeBytes).isNull()
        assertThat(state.signOutRequested).isFalse()
    }

    @Test
    fun `reorder draft and preset pending disable are cleared on lock`() = runTest(dispatcher) {
        unlockAdminA()
        val vm = newViewModel()
        advanceUntilIdle()
        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Ready)
        assertThat(vm.uiState.value.reorderPointText).isEqualTo("10")

        vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.REORDER_POINT, "99"))
        val item = fake.presetItems.first { it.key == "washing_machine" }
        vm.onEvent(SettingsEvent.PresetToggleRequested(item, enabled = false))
        assertThat(vm.uiState.value.reorderPointText).isEqualTo("99")
        assertThat(vm.uiState.value.presetPendingDisable).isEqualTo(item)

        sessionManager.lock()
        advanceUntilIdle()

        val locked = vm.uiState.value
        assertThat(locked.access).isEqualTo(SettingsAccess.Restricted)
        assertThat(locked.reorderPointText).isEmpty()
        assertThat(locked.leadTimeDaysText).isEmpty()
        assertThat(locked.safetyMultiplierText).isEmpty()
        assertThat(locked.orderQuantityText).isEmpty()
        assertThat(locked.reorderErrors).isEmpty()
        assertThat(locked.reorderSaveState).isEqualTo(SettingsSaveState.Idle)
        assertThat(locked.reorderFeedback).isNull()
        assertThat(locked.presetPendingDisable).isNull()
        assertThat(locked.presetError).isNull()
        assertThat(locked.presetBusy).isFalse()
        assertThat(locked.presetEnabledKeys).isEmpty()
        assertThat(locked.presetGroups).isEmpty()
        assertThat(locked.presetLibraryState).isEqualTo(PresetLibraryState.Loading)
        assertThat(locked.companyShopType).isNull()

        switchToAdminB()
        advanceUntilIdle()

        val ready = vm.uiState.value
        assertThat(ready.access).isEqualTo(SettingsAccess.Ready)
        assertThat(ready.presetPendingDisable).isNull()
        // Reloaded factory defaults for B, never A's "99" draft.
        assertThat(ready.reorderPointText).isEqualTo("10")
    }

    @Test
    fun `stale category create completion does not touch next admin state`() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<CategoryResult>()
            fake.createGate = gate
            unlockAdminA()
            val vm = newViewModel()
            advanceUntilIdle()

            vm.onEvent(SettingsEvent.CategoryAddPressed)
            vm.onEvent(SettingsEvent.CategoryNameChanged("A Category"))
            vm.onEvent(SettingsEvent.CategorySavePressed)
            advanceUntilIdle()
            assertThat(fake.createCalls).isEqualTo(1)
            assertThat(vm.uiState.value.categoryEditor?.saving).isTrue()

            switchToAdminB()
            advanceUntilIdle()
            assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Ready)

            vm.onEvent(SettingsEvent.CategoryAddPressed)
            vm.onEvent(SettingsEvent.CategoryNameChanged("B draft"))

            gate.complete(CategoryResult.Success("cat-stale"))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertThat(state.categoryEditor).isNotNull()
            assertThat(state.categoryEditor?.draftName).isEqualTo("B draft")
            assertThat(state.categories.map { it.category.id })
                .containsExactly("cat-b1")
        }

    @Test
    fun `stale add user completion does not touch next admin state`() = runTest(dispatcher) {
        val gate = CompletableDeferred<UserMutationResult>()
        fake.addGate = gate
        unlockAdminA()
        val vm = newViewModel()
        advanceUntilIdle()

        fillValidAddForm(vm)
        vm.onEvent(SettingsEvent.AddUserSubmitted)
        advanceUntilIdle()
        assertThat(fake.addCalls).isEqualTo(1)
        assertThat(fake.lastAddActorId).isEqualTo("admin-1")
        assertThat(vm.uiState.value.usersBusy).isTrue()

        switchToAdminB()
        advanceUntilIdle()
        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Ready)

        fillValidAddForm(vm, displayName = "B Person")
        assertThat(vm.uiState.value.showAddUser).isTrue()

        gate.complete(UserMutationResult.Success)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.showAddUser).isTrue()
        assertThat(state.addUserForm.displayName).isEqualTo("B Person")
        assertThat(state.usersBusy).isFalse()
    }

    private fun fillValidAddForm(vm: SettingsViewModel, displayName: String = "A Person") {
        vm.onEvent(SettingsEvent.AddUserOpened)
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.DISPLAY_NAME, displayName))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.USERNAME, "someone"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.EMAIL, "user13@example.com"))
        vm.onEvent(SettingsEvent.AddUserFieldChanged(AddUserField.PASSWORD, "example123x"))
    }

    private class FakeHygiene {
        var companyId: String? = "company-1"
        var reorderLoadResult: ReorderDefaults = ReorderDefaults.FACTORY
        var reorderSaveResult: Boolean = true
        var reorderSaveGate: CompletableDeferred<Boolean>? = null
        val setEnabledCalls = mutableListOf<Pair<String, Boolean>>()
        var seedCalls = 0
        val enabledFlow = MutableStateFlow<Set<String>>(setOf("washing_machine", "atta"))
        val entityFlow = MutableStateFlow<CompanyEntity?>(sampleEntity())
        val categoriesFlow = MutableStateFlow<List<CategoryWithCount>>(
            listOf(CategoryWithCount(sampleCategory("cat-1", "Tools"), 0)),
        )
        var createCalls = 0
        var createGate: CompletableDeferred<CategoryResult>? = null
        var addCalls = 0
        var lastAddActorId: String? = null
        var lastAddDraft: UserDraft? = null
        var lastAddPassword: String? = null
        var addGate: CompletableDeferred<UserMutationResult>? = null
        val usersFlow = MutableStateFlow(defaultUsers())
        val presetItems: List<PresetSpineItem> = listOf(
            PresetSpineItem(
                key = "washing_machine",
                label = "Washing Machine",
                group = "home_appliances",
                shopType = "electronics",
            ),
            PresetSpineItem(
                key = "atta",
                label = "Atta / Flour",
                group = "grocery",
                shopType = "grocery",
            ),
        )
    }

    private companion object {
        fun sampleCategory(
            id: String,
            name: String,
            companyId: String = "company-1",
        ): CategoryEntity = CategoryEntity(
            id = id,
            companyId = companyId,
            name = name,
            slug = null,
            createdAt = 100L,
            updatedAt = 200L,
            rowVersion = 1L,
            deletedAt = null,
        )

        fun sampleUser(
            id: String,
            username: String = "adminuser",
            email: String = "user@gmail.com",
            displayName: String = "User $id",
            role: String = "admin",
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
            isActive = true,
            failedAttempts = 0,
            lockedUntil = null,
            lastLoginAt = null,
            createdAt = 1L,
            updatedAt = 1L,
            rowVersion = 1L,
            deletedAt = null,
        )

        fun defaultUsers(): List<LocalUserEntity> = listOf(
            sampleUser(id = "admin-1", username = "bossadmin", displayName = "Admin A"),
            sampleUser(
                id = "inventor-2",
                username = "rahul",
                displayName = "Rahul Inventor",
                role = "inventor",
            ),
        )

        fun sampleEntity(): CompanyEntity = CompanyEntity(
            id = "company-1",
            name = "M/S MAHANTA ELECTRONICS",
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
            shopType = "grocery",
            onboardingCompletedAt = 1L,
            cloudCompanyId = null,
            createdAt = 100L,
            updatedAt = 200L,
            rowVersion = 3L,
            deletedAt = null,
        )
    }
}
