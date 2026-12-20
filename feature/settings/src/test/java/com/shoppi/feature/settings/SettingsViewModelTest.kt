package com.shoppi.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.settings.CategoryFailure
import com.shoppi.data.settings.CategoryResult
import com.shoppi.data.settings.CategoryWithCount
import com.shoppi.data.settings.ReorderDefaults
import com.shoppi.data.settings.SettingsFailure
import com.shoppi.data.settings.SettingsResult
import com.shoppi.data.settings.ShopOwnerInput
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var sessionManager: SessionManager
    private lateinit var fake: FakeCompanySettings

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        fake = FakeCompanySettings()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(
        role: Role? = Role.ADMIN,
        companyId: String? = "company-1",
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): SettingsViewModel = SettingsViewModel(
        sessionManager = sessionManager,
        loadCompanyId = {
            fake.loadCompanyIdCalls += 1
            companyId
        },
        loadRole = { role },
        observeCompany = { id ->
            fake.observeCalls += 1
            fake.lastObservedCompanyId = id
            fake.entityFlow
        },
        saveShopOwner = { id, input ->
            fake.saveCalls += 1
            fake.lastSaveCompanyId = id
            fake.lastSavedInput = input
            fake.saveGate?.await()
            fake.saveResult
        },
        loadReorderDefaults = {
            fake.reorderLoadAttempts += 1
            fake.reorderLoadFailure?.let { throw it }
            ReorderDefaults(7.0, 3, 2.5, 9.0)
        },
        saveReorderDefaults = { defaults ->
            fake.reorderSaveCalls += 1
            fake.lastReorderSaved = defaults
            true
        },
        savedStateHandle = savedStateHandle,
    )

    private fun unlockAdmin() {
        sessionManager.unlock("admin-1")
    }

    @Test
    fun `admin loads full company into form including bank fields`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.access).isEqualTo(SettingsAccess.Ready)
        assertThat(state.currentUserRole).isEqualTo(Role.ADMIN)
        assertThat(state.company).isEqualTo(sampleInput())
        // Bank fields seeded from the entity, never blanked.
        assertThat(state.company?.bankName).isEqualTo("STATE BANK OF INDIA")
        assertThat(state.company?.bankAccountHolder)
            .isEqualTo("M/S MAHANTA ELECTRONICS & APPLIANCES")
        assertThat(state.company?.bankAccountNumber).isEqualTo("50200012345678")
        assertThat(state.company?.bankBranch).isEqualTo("Boko Branch")
        assertThat(state.company?.bankIfsc).isEqualTo("SBIN0000003")
        assertThat(fake.observeCalls).isEqualTo(1)
        assertThat(fake.lastObservedCompanyId).isEqualTo("company-1")
    }

    @Test
    fun `custom presets seam populates state for the presets section`() = runTest(dispatcher) {
        unlockAdmin()
        val custom = CompanyCustomPresetEntity(
            id = "row-custom_gadget",
            companyId = "company-1",
            key = "custom_gadget",
            label = "Gadget",
            basePresetKey = null,
            fieldsJson = "[]",
            defaultHsn = null,
            defaultGstPercent = 18,
            defaultUnit = "Nos",
            defaultIsStockTracked = true,
            hasModelNo = true,
            categoryId = "cat-1",
            isActive = true,
            createdAt = 1L,
            updatedAt = 1L,
            rowVersion = 1L,
            deletedAt = null,
        )
        val vm = SettingsViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            observeCompany = { fake.entityFlow },
            saveShopOwner = { id, _ -> SettingsResult.Success(id) },
            observeCustomPresets = { flowOf(listOf(custom)) },
        )
        advanceUntilIdle()
        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Ready)
        assertThat(vm.uiState.value.customPresets).containsExactly(custom)
    }

    @Test
    fun `inventor is restricted and repositories are never called`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(role = Role.INVENTOR)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.access).isEqualTo(SettingsAccess.Restricted)
        assertThat(state.currentUserRole).isEqualTo(Role.INVENTOR)
        assertThat(state.company).isNull()
        assertThat(fake.loadCompanyIdCalls).isEqualTo(0)
        assertThat(fake.observeCalls).isEqualTo(0)
        assertThat(fake.saveCalls).isEqualTo(0)

        vm.onEvent(SettingsEvent.SavePressed)
        advanceUntilIdle()
        assertThat(fake.saveCalls).isEqualTo(0)
    }

    @Test
    fun `null role is restricted and repositories are never called`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(role = null)
        advanceUntilIdle()

        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Restricted)
        assertThat(vm.uiState.value.company).isNull()
        assertThat(fake.loadCompanyIdCalls).isEqualTo(0)
        assertThat(fake.observeCalls).isEqualTo(0)
        assertThat(fake.saveCalls).isEqualTo(0)
    }

    @Test
    fun `locked session is restricted and repositories are never called`() = runTest(dispatcher) {
        // SessionManager starts Locked; never unlocked here.
        val vm = newViewModel()
        advanceUntilIdle()

        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Restricted)
        assertThat(fake.loadCompanyIdCalls).isEqualTo(0)
        assertThat(fake.observeCalls).isEqualTo(0)
        assertThat(fake.saveCalls).isEqualTo(0)
    }

    @Test
    fun `null company id yields NoCompany without observing`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(companyId = null)
        advanceUntilIdle()

        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.NoCompany)
        assertThat(vm.uiState.value.company).isNull()
        assertThat(fake.observeCalls).isEqualTo(0)
        assertThat(fake.saveCalls).isEqualTo(0)
    }

    @Test
    fun `invalid save surfaces field errors and makes no repository call`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.FieldChanged(ShopOwnerField.NAME, "   "))
        vm.onEvent(SettingsEvent.FieldChanged(ShopOwnerField.GSTIN, "BAD"))
        vm.onEvent(SettingsEvent.SavePressed)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.fieldErrors["name"]).isEqualTo("Store Name is required.")
        assertThat(state.fieldErrors["gstin"])
            .isEqualTo("Enter a 15-character GSTIN or leave it blank.")
        assertThat(state.saveState).isEqualTo(SettingsSaveState.Idle)
        assertThat(fake.saveCalls).isEqualTo(0)
    }

    @Test
    fun `valid save sends exact trimmed input with bank fields intact from seed`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            vm.onEvent(
                SettingsEvent.FieldChanged(ShopOwnerField.PHONE, "  +91 98765 43210  "),
            )
            vm.onEvent(SettingsEvent.SavePressed)
            advanceUntilIdle()

            assertThat(fake.saveCalls).isEqualTo(1)
            assertThat(fake.lastSaveCompanyId).isEqualTo("company-1")
            // Repository normalization is trim-based (Task 1); the VM sends the
            // trimmed input, bank fields exactly as seeded from the entity.
            assertThat(fake.lastSavedInput).isEqualTo(
                sampleInput().copy(phone = "+91 98765 43210"),
            )
            assertThat(vm.uiState.value.saveState).isEqualTo(SettingsSaveState.Saved)
            assertThat(vm.uiState.value.fieldErrors).isEmpty()
        }

    @Test
    fun `repository failure surfaces message without field errors`() = runTest(dispatcher) {
        fake.saveResult = SettingsResult.Failure(
            reason = SettingsFailure.STORAGE,
            message = "Could not save store details. Please try again.",
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.SavePressed)
        advanceUntilIdle()

        val saveState = vm.uiState.value.saveState
        assertThat(saveState).isInstanceOf(SettingsSaveState.Error::class.java)
        assertThat((saveState as SettingsSaveState.Error).message)
            .isEqualTo("Could not save store details. Please try again.")
        assertThat(vm.uiState.value.fieldErrors).isEmpty()
    }

    @Test
    fun `tab selection persists in SavedStateHandle and restores`() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        unlockAdmin()
        val vm = newViewModel(savedStateHandle = handle)
        advanceUntilIdle()
        assertThat(vm.uiState.value.activeTab).isEqualTo(SettingsTab.ShopOwner)

        vm.onEvent(SettingsEvent.TabSelected(SettingsTab.Presets))
        assertThat(vm.uiState.value.activeTab).isEqualTo(SettingsTab.Presets)
        assertThat(handle.get<String>("activeTab")).isEqualTo("Presets")

        val restored = newViewModel(savedStateHandle = handle)
        advanceUntilIdle()
        assertThat(restored.uiState.value.activeTab).isEqualTo(SettingsTab.Presets)
    }

    @Test
    fun `unknown saved tab falls back to ShopOwner`() = runTest(dispatcher) {
        val handle = SavedStateHandle(mapOf("activeTab" to "whatsapp"))
        unlockAdmin()
        val vm = newViewModel(savedStateHandle = handle)
        advanceUntilIdle()

        assertThat(vm.uiState.value.activeTab).isEqualTo(SettingsTab.ShopOwner)
    }

    @Test
    fun `stale state code is canonicalized from seeded state name`() = runTest(dispatcher) {
        fake.entityFlow.value = sampleEntity().copy(stateCode = "99")
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        assertThat(vm.uiState.value.company?.state).isEqualTo("Assam")
        assertThat(vm.uiState.value.company?.stateCode).isEqualTo("18")
    }

    @Test
    fun `state code edits are ignored while state is canonical`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.FieldChanged(ShopOwnerField.STATE_CODE, "99"))
        assertThat(vm.uiState.value.company?.stateCode).isEqualTo("18")
    }

    @Test
    fun `selecting a state sets canonical name and code`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(
            SettingsEvent.StateSelected(
                com.shoppi.model.gst.IndianStates.all.first { it.name == "Kerala" },
            ),
        )
        assertThat(vm.uiState.value.company?.state).isEqualTo("Kerala")
        assertThat(vm.uiState.value.company?.stateCode).isEqualTo("32")
    }

    @Test
    fun settings_observeCompanyDoesNotClobberTypedDraft() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        // A typed name is a local edit; an invalid GSTIN produces a
        // field error. A later company emission must not clobber either.
        vm.onEvent(SettingsEvent.FieldChanged(ShopOwnerField.GSTIN, "BAD"))
        vm.onEvent(SettingsEvent.SavePressed)
        advanceUntilIdle()
        val errorsBefore = vm.uiState.value.fieldErrors
        assertThat(errorsBefore).isNotEmpty()
        vm.onEvent(SettingsEvent.FieldChanged(ShopOwnerField.NAME, "Typed Shop Name"))
        assertThat(vm.uiState.value.company?.name).isEqualTo("Typed Shop Name")

        fake.entityFlow.value = sampleEntity().copy(
            name = "Repository Name",
            email = "fresh@example.com",
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        // Dirty field preserved; pristine field refreshed from the repo.
        assertThat(state.company?.name).isEqualTo("Typed Shop Name")
        assertThat(state.company?.email).isEqualTo("fresh@example.com")
        // Field errors survive the emission (no silent clearing).
        assertThat(state.fieldErrors).isEqualTo(errorsBefore)
    }

    @Test
    fun categoryDeleteFailureShowsErrorAndKeepsDialog() = runTest(dispatcher) {
        val category = CategoryEntity(
            id = "cat-1", companyId = "company-1", name = "Old", slug = "old",
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        val failMessage = "Could not delete category. Please try again."
        unlockAdmin()
        val vm = SettingsViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            observeCompany = { fake.entityFlow },
            saveShopOwner = { id, _ -> SettingsResult.Success(id) },
            observeCategories = { flowOf(listOf(CategoryWithCount(category, 0))) },
            deleteCategory = { _, _ ->
                CategoryResult.Failure(CategoryFailure.STORAGE, failMessage)
            },
        )
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CategoryDeletePressed("cat-1"))
        assertThat(vm.uiState.value.categoryDeleteTarget).isNotNull()
        vm.onEvent(SettingsEvent.CategoryDeleteConfirmed)
        advanceUntilIdle()

        // Failure keeps the dialog open and surfaces the repository message.
        assertThat(vm.uiState.value.categoryDeleteTarget).isNotNull()
        assertThat(vm.uiState.value.categoryDeleteError).isEqualTo(failMessage)
    }

    @Test
    fun settings_savePreservesEditsTypedDuringInFlightSave() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.FieldChanged(ShopOwnerField.NAME, "Saved Name"))
        val gate = CompletableDeferred<Unit>()
        fake.saveGate = gate
        vm.onEvent(SettingsEvent.SavePressed)
        advanceUntilIdle()
        assertThat(vm.uiState.value.saveState).isEqualTo(SettingsSaveState.Saving)

        // Fields stay enabled while Saving; these edits happen after the
        // save snapshot and must survive the post-save company emission.
        vm.onEvent(SettingsEvent.FieldChanged(ShopOwnerField.NAME, "Mid Save Edit"))
        vm.onEvent(SettingsEvent.FieldChanged(ShopOwnerField.EMAIL, "mid@example.com"))
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(fake.lastSavedInput?.name).isEqualTo("Saved Name")
        assertThat(vm.uiState.value.company?.name).isEqualTo("Mid Save Edit")
        assertThat(vm.uiState.value.company?.email).isEqualTo("mid@example.com")

        fake.entityFlow.value = sampleEntity().copy(
            name = "Repo Name",
            email = "repo@example.com",
        )
        advanceUntilIdle()
        val state = vm.uiState.value
        assertThat(state.company?.name).isEqualTo("Mid Save Edit")
        assertThat(state.company?.email).isEqualTo("mid@example.com")
        // Still dirty: a second emission must also preserve them.
        fake.entityFlow.value = sampleEntity().copy(name = "Repo Name 2")
        advanceUntilIdle()
        assertThat(vm.uiState.value.company?.name).isEqualTo("Mid Save Edit")
    }

    @Test
    fun reorderLoadFailurePersistsThroughEditAndBlocksSave() = runTest(dispatcher) {
        fake.reorderLoadFailure = IllegalStateException("reorder db gone")
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        val failed = vm.uiState.value.reorderSaveState
        assertThat(failed).isInstanceOf(SettingsSaveState.Error::class.java)
        assertThat((failed as SettingsSaveState.Error).message)
            .isEqualTo("Could not load reorder defaults. Please try again.")

        // Editing a field must NOT clear the load Error: every field was
        // seeded from the factory, and saving now would persist those
        // unloaded values.
        vm.onEvent(
            SettingsEvent.ReorderFieldChanged(ReorderField.REORDER_POINT, "5"),
        )
        advanceUntilIdle()
        assertThat(vm.uiState.value.reorderSaveState).isEqualTo(failed)
        vm.onEvent(SettingsEvent.ReorderSavePressed)
        advanceUntilIdle()
        assertThat(fake.reorderSaveCalls).isEqualTo(0)
    }

    @Test
    fun reorderRetryAfterFailureLoadsValuesAndEnablesSave() = runTest(dispatcher) {
        fake.reorderLoadFailure = IllegalStateException("reorder db gone")
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()
        assertThat(vm.uiState.value.reorderSaveState)
            .isInstanceOf(SettingsSaveState.Error::class.java)
        val attemptsAfterFailure = fake.reorderLoadAttempts

        // Next Ready emission retries because the success guard was reset.
        fake.reorderLoadFailure = null
        // Distinct entity so MutableStateFlow actually emits a new Ready
        // company (a fresh but equal data class would be suppressed).
        fake.entityFlow.value = sampleEntity().copy(email = "retry@example.com")
        advanceUntilIdle()

        assertThat(fake.reorderLoadAttempts).isGreaterThan(attemptsAfterFailure)
        assertThat(vm.uiState.value.reorderSaveState)
            .isNotInstanceOf(SettingsSaveState.Error::class.java)
        assertThat(vm.uiState.value.reorderPointText).isEqualTo("7")
        assertThat(vm.uiState.value.leadTimeDaysText).isEqualTo("3")

        vm.onEvent(SettingsEvent.ReorderSavePressed)
        advanceUntilIdle()
        assertThat(fake.reorderSaveCalls).isEqualTo(1)
        assertThat(fake.lastReorderSaved).isEqualTo(
            ReorderDefaults(7.0, 3, 2.5, 9.0),
        )
    }

    private class FakeCompanySettings {
        var loadCompanyIdCalls = 0
        var observeCalls = 0
        var saveCalls = 0
        var lastObservedCompanyId: String? = null
        var lastSaveCompanyId: String? = null
        var lastSavedInput: ShopOwnerInput? = null
        var saveResult: SettingsResult = SettingsResult.Success("company-1")
        var saveGate: CompletableDeferred<Unit>? = null
        var reorderLoadAttempts = 0
        var reorderLoadFailure: Throwable? = null
        var reorderSaveCalls = 0
        var lastReorderSaved: ReorderDefaults? = null
        val entityFlow = MutableStateFlow<CompanyEntity?>(sampleEntity())
    }

    private companion object {
        fun sampleEntity(): CompanyEntity = CompanyEntity(
            id = "company-1",
            name = "M/S MAHANTA ELECTRONICS & APPLIANCES",
            gstin = "18ABCDE1235B1Z6",
            phone = "+91 98765 43210",
            email = "store@example.com",
            addressLine1 = "BOKO, VILL. DAKUWAPARA",
            addressLine2 = "Shop / building",
            city = "KAMRUP",
            state = "Assam",
            stateCode = "18",
            pincode = "781123",
            invoicePrefix = "MEA",
            bankName = "STATE BANK OF INDIA",
            bankAccountHolder = "M/S MAHANTA ELECTRONICS & APPLIANCES",
            bankAccountNumber = "50200012345678",
            bankBranch = "Boko Branch",
            bankIfsc = "SBIN0000003",
            shopType = "mixed",
            onboardingCompletedAt = 1L,
            cloudCompanyId = "cloud-1",
            createdAt = 100L,
            updatedAt = 200L,
            rowVersion = 3L,
            deletedAt = null,
        )

        fun sampleInput(): ShopOwnerInput = ShopOwnerInput(
            name = "M/S MAHANTA ELECTRONICS & APPLIANCES",
            gstin = "18ABCDE1235B1Z6",
            phone = "+91 98765 43210",
            email = "store@example.com",
            addressLine1 = "BOKO, VILL. DAKUWAPARA",
            addressLine2 = "Shop / building",
            city = "KAMRUP",
            state = "Assam",
            stateCode = "18",
            pincode = "781123",
            invoicePrefix = "MEA",
            bankName = "STATE BANK OF INDIA",
            bankAccountHolder = "M/S MAHANTA ELECTRONICS & APPLIANCES",
            bankAccountNumber = "50200012345678",
            bankBranch = "Boko Branch",
            bankIfsc = "SBIN0000003",
        )
    }
}
