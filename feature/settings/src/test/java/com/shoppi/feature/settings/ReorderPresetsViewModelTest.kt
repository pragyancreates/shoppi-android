package com.shoppi.feature.settings

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.catalog.CatalogFailure
import com.shoppi.data.catalog.CatalogResult
import com.shoppi.data.settings.PresetSpineItem
import com.shoppi.data.settings.ReorderDefaults
import com.shoppi.data.settings.SettingsResult
import com.shoppi.database.entity.CompanyEntity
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
class ReorderPresetsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var sessionManager: SessionManager
    private lateinit var fake: FakeReorderPresets

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        fake = FakeReorderPresets()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newViewModel(
        role: Role? = Role.ADMIN,
        shopType: String? = "grocery",
    ): SettingsViewModel {
        fake.entityFlow.value = sampleEntity(shopType = shopType)
        return SettingsViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { role },
            observeCompany = { fake.entityFlow },
            saveShopOwner = { id, _ -> SettingsResult.Success(id) },
            loadReorderDefaults = {
                fake.reorderLoadCalls += 1
                fake.reorderLoadResult
            },
            saveReorderDefaults = { defaults ->
                fake.reorderSaveCalls += 1
                fake.lastSavedDefaults = defaults
                fake.reorderSaveResult
            },
            loadPresetLibrary = {
                fake.presetLoadCalls += 1
                fake.presetLoadError?.let { throw it }
                fake.presetItems
            },
            ensurePresetsSeeded = {
                fake.seedCalls += 1
                if (fake.seedFails) {
                    CatalogResult.Failure(
                        CatalogFailure.STORAGE,
                        "Could not load preset preferences.",
                    )
                } else {
                    CatalogResult.Success()
                }
            },
            observePresetEnabledKeys = { fake.enabledFlow },
            setPresetEnabled = { _, _, key, enabled ->
                fake.setEnabledCalls += key to enabled
                fake.setEnabledError?.let { throw it }
                if (key == fake.setEnabledFailOnKey) throw RuntimeException("disk full")
                val updated = fake.enabledFlow.value.toMutableSet()
                if (enabled) updated.add(key) else updated.remove(key)
                fake.enabledFlow.value = updated
                CatalogResult.Success()
            },
        )
    }

    private fun unlockAdmin() {
        sessionManager.unlock("admin-1")
    }

    @Test
    fun `reorder defaults load into draft fields on ready`() = runTest(dispatcher) {
        fake.reorderLoadResult = ReorderDefaults(
            reorderPoint = 12.0,
            leadTimeDays = 5,
            safetyMultiplier = 2.0,
            orderQuantity = 30.0,
        )
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.reorderPointText).isEqualTo("12")
        assertThat(state.leadTimeDaysText).isEqualTo("5")
        assertThat(state.safetyMultiplierText).isEqualTo("2")
        assertThat(state.orderQuantityText).isEqualTo("30")
        assertThat(fake.reorderLoadCalls).isEqualTo(1)
    }

    @Test
    fun `out of bounds reorder values are rejected with inline errors and no repository call`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.REORDER_POINT, "-1"))
            vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.LEAD_TIME_DAYS, "0"))
            vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.SAFETY_MULTIPLIER, "0.5"))
            vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.ORDER_QUANTITY, "0"))
            vm.onEvent(SettingsEvent.ReorderSavePressed)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertThat(fake.reorderSaveCalls).isEqualTo(0)
            assertThat(state.reorderSaveState).isEqualTo(SettingsSaveState.Idle)
            assertThat(state.reorderErrors.keys).containsExactly(
                "reorderPoint", "leadTimeDays", "safetyMultiplier", "orderQuantity",
            )
            assertThat(state.reorderErrors).containsExactlyEntriesIn(
                mapOf(
                    "reorderPoint" to "Must be 0 or more.",
                    "leadTimeDays" to "Must be 1 or more.",
                    "safetyMultiplier" to "Must be 1 or more.",
                    "orderQuantity" to "Must be 1 or more.",
                ),
            )
        }

    @Test
    fun `fractional lead time days are rejected without repository call`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.LEAD_TIME_DAYS, "2.5"))
            vm.onEvent(SettingsEvent.ReorderSavePressed)
            advanceUntilIdle()

            assertThat(fake.reorderSaveCalls).isEqualTo(0)
            assertThat(vm.uiState.value.reorderErrors.keys).containsExactly("leadTimeDays")
        }

    @Test
    fun `valid reorder save persists exact parsed values`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.REORDER_POINT, "3.5"))
        vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.LEAD_TIME_DAYS, "14"))
        vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.SAFETY_MULTIPLIER, "2.5"))
        vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.ORDER_QUANTITY, "40"))
        vm.onEvent(SettingsEvent.ReorderSavePressed)
        advanceUntilIdle()

        assertThat(fake.reorderSaveCalls).isEqualTo(1)
        assertThat(fake.lastSavedDefaults).isEqualTo(
            ReorderDefaults(
                reorderPoint = 3.5,
                leadTimeDays = 14,
                safetyMultiplier = 2.5,
                orderQuantity = 40.0,
            ),
        )
        val state = vm.uiState.value
        assertThat(state.reorderSaveState).isEqualTo(SettingsSaveState.Saved)
        assertThat(state.reorderFeedback).isEqualTo("Reorder defaults saved")
        assertThat(state.reorderErrors).isEmpty()
    }

    @Test
    fun `reset restores factory defaults and persists them`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.ReorderFieldChanged(ReorderField.REORDER_POINT, "99"))
        vm.onEvent(SettingsEvent.ReorderResetPressed)
        advanceUntilIdle()

        assertThat(fake.lastSavedDefaults).isEqualTo(ReorderDefaults.FACTORY)
        val state = vm.uiState.value
        assertThat(state.reorderPointText).isEqualTo("10")
        assertThat(state.leadTimeDaysText).isEqualTo("7")
        assertThat(state.safetyMultiplierText).isEqualTo("1.5")
        assertThat(state.orderQuantityText).isEqualTo("25")
        assertThat(state.reorderFeedback).isEqualTo("Defaults restored")
    }

    @Test
    fun `presets groups are ordered shop type first`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(shopType = "grocery")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.presetLibraryState).isEqualTo(PresetLibraryState.Loaded)
        assertThat(state.companyShopType).isEqualTo("grocery")
        assertThat(state.presetGroups.map { it.group.key }).containsExactly(
            "grocery", "home_appliances", "pharmacy", "stationery",
        ).inOrder()
        assertThat(state.presetGroups.first().items.map { it.key })
            .containsExactly("atta").inOrder()
    }

    @Test
    fun `null shop type keeps registry group order`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(shopType = null)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.companyShopType).isNull()
        assertThat(state.presetGroups.map { it.group.key }).containsExactly(
            "home_appliances", "grocery", "pharmacy", "stationery",
        ).inOrder()
    }

    @Test
    fun `disabling a preset requires confirmation and persists only after confirm`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val item = fake.presetItems.first { it.key == "washing_machine" }
            vm.onEvent(SettingsEvent.PresetToggleRequested(item, enabled = false))
            advanceUntilIdle()

            assertThat(vm.uiState.value.presetPendingDisable).isEqualTo(item)
            assertThat(fake.setEnabledCalls).isEmpty()
            assertThat(vm.uiState.value.presetEnabledKeys).contains("washing_machine")

            vm.onEvent(SettingsEvent.PresetDisableConfirmed)
            advanceUntilIdle()

            assertThat(fake.setEnabledCalls).containsExactly("washing_machine" to false).inOrder()
            assertThat(vm.uiState.value.presetPendingDisable).isNull()
            assertThat(vm.uiState.value.presetEnabledKeys).doesNotContain("washing_machine")
        }

    @Test
    fun `cancelling disable confirmation leaves enabled set unchanged`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        val item = fake.presetItems.first { it.key == "washing_machine" }
        vm.onEvent(SettingsEvent.PresetToggleRequested(item, enabled = false))
        vm.onEvent(SettingsEvent.PresetDisableDismissed)
        advanceUntilIdle()

        assertThat(fake.setEnabledCalls).isEmpty()
        assertThat(vm.uiState.value.presetPendingDisable).isNull()
        assertThat(vm.uiState.value.presetEnabledKeys).contains("washing_machine")
    }

    @Test
    fun `enabling a preset persists immediately without confirmation`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        // notebook starts disabled: absent from the observed enabled set.
        assertThat(vm.uiState.value.presetEnabledKeys).doesNotContain("notebook")
        val item = fake.presetItems.first { it.key == "notebook" }
        vm.onEvent(SettingsEvent.PresetToggleRequested(item, enabled = true))
        advanceUntilIdle()

        assertThat(fake.setEnabledCalls).containsExactly("notebook" to true).inOrder()
        assertThat(vm.uiState.value.presetPendingDisable).isNull()
        assertThat(vm.uiState.value.presetEnabledKeys).contains("notebook")
    }

    @Test
    fun `preset library load failure surfaces Error state and retry recovers`() =
        runTest(dispatcher) {
            fake.presetLoadError = IllegalStateException("asset missing")
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val errorState = vm.uiState.value.presetLibraryState
            assertThat(errorState).isInstanceOf(PresetLibraryState.Error::class.java)
            assertThat((errorState as PresetLibraryState.Error).message)
                .contains("asset missing")
            assertThat(vm.uiState.value.presetGroups).isEmpty()

            fake.presetLoadError = null
            vm.onEvent(SettingsEvent.PresetLibraryRetryPressed)
            advanceUntilIdle()

            assertThat(fake.presetLoadCalls).isEqualTo(2)
            assertThat(vm.uiState.value.presetLibraryState).isEqualTo(PresetLibraryState.Loaded)
            assertThat(vm.uiState.value.presetGroups.map { it.group.key })
                .contains("grocery")
        }

    @Test
    fun `setEnabled storage exception surfaces honest error and leaves set unchanged`() =
        runTest(dispatcher) {
            fake.setEnabledError = RuntimeException("disk full")
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val item = fake.presetItems.first { it.key == "notebook" }
            vm.onEvent(SettingsEvent.PresetToggleRequested(item, enabled = true))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertThat(state.presetError).contains("disk full")
            assertThat(state.presetEnabledKeys).doesNotContain("notebook")
        }

    @Test
    fun `disable confirm storage failure shows web fallback copy`() = runTest(dispatcher) {
        fake.setEnabledError = RuntimeException()
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        val item = fake.presetItems.first { it.key == "washing_machine" }
        vm.onEvent(SettingsEvent.PresetToggleRequested(item, enabled = false))
        vm.onEvent(SettingsEvent.PresetDisableConfirmed)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.presetError).isEqualTo("That change could not be saved.")
        assertThat(state.presetPendingDisable).isNull()
        assertThat(state.presetEnabledKeys).contains("washing_machine")
    }

    @Test
    fun `restricted user never loads reorder defaults or preset library`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newViewModel(role = Role.INVENTOR)
        advanceUntilIdle()

        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Restricted)
        assertThat(fake.reorderLoadCalls).isEqualTo(0)
        assertThat(fake.presetLoadCalls).isEqualTo(0)
        assertThat(fake.setEnabledCalls).isEmpty()
        assertThat(fake.seedCalls).isEqualTo(0)
    }

    @Test
    fun `disabling a group requires confirmation and persists every key only after confirm`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val group = vm.uiState.value.presetGroups.first { it.group.key == "home_appliances" }
            assertThat(group.items.map { it.key })
                .containsExactly("washing_machine", "refrigerator", "air_conditioner").inOrder()
            vm.onEvent(SettingsEvent.PresetGroupToggleRequested(group, enabled = false))
            advanceUntilIdle()

            assertThat(vm.uiState.value.presetPendingGroupDisable).isEqualTo(group)
            assertThat(fake.setEnabledCalls).isEmpty()
            assertThat(vm.uiState.value.presetEnabledKeys).contains("washing_machine")

            vm.onEvent(SettingsEvent.PresetGroupDisableConfirmed)
            advanceUntilIdle()

            assertThat(fake.setEnabledCalls).containsExactly(
                "washing_machine" to false,
                "refrigerator" to false,
                "air_conditioner" to false,
            ).inOrder()
            val state = vm.uiState.value
            assertThat(state.presetPendingGroupDisable).isNull()
            assertThat(state.presetEnabledKeys).containsExactly("atta", "paracetamol")
            assertThat(state.presetBusy).isFalse()
            assertThat(state.presetError).isNull()
        }

    @Test
    fun `cancelling group disable confirmation leaves disabled set unchanged`() =
        runTest(dispatcher) {
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val group = vm.uiState.value.presetGroups.first { it.group.key == "home_appliances" }
            vm.onEvent(SettingsEvent.PresetGroupToggleRequested(group, enabled = false))
            vm.onEvent(SettingsEvent.PresetGroupDisableDismissed)
            advanceUntilIdle()

            assertThat(fake.setEnabledCalls).isEmpty()
            assertThat(vm.uiState.value.presetPendingGroupDisable).isNull()
            assertThat(vm.uiState.value.presetEnabledKeys).contains("washing_machine")
        }

    @Test
    fun `enabling a group persists every key immediately without confirmation`() =
        runTest(dispatcher) {
            fake.enabledFlow.value = emptySet()
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val group = vm.uiState.value.presetGroups.first { it.group.key == "home_appliances" }
            vm.onEvent(SettingsEvent.PresetGroupToggleRequested(group, enabled = true))
            advanceUntilIdle()

            assertThat(fake.setEnabledCalls).containsExactly(
                "washing_machine" to true,
                "refrigerator" to true,
                "air_conditioner" to true,
            ).inOrder()
            val state = vm.uiState.value
            assertThat(state.presetPendingGroupDisable).isNull()
            assertThat(state.presetEnabledKeys).containsExactly(
                "washing_machine", "refrigerator", "air_conditioner",
            )
            assertThat(state.presetError).isNull()
        }

    @Test
    fun `group disable storage failure mid group stops and reflects persisted truth`() =
        runTest(dispatcher) {
            fake.setEnabledFailOnKey = "refrigerator"
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val group = vm.uiState.value.presetGroups.first { it.group.key == "home_appliances" }
            vm.onEvent(SettingsEvent.PresetGroupToggleRequested(group, enabled = false))
            vm.onEvent(SettingsEvent.PresetGroupDisableConfirmed)
            advanceUntilIdle()

            // Stops at the failing key: air_conditioner is never attempted.
            assertThat(fake.setEnabledCalls).containsExactly(
                "washing_machine" to false,
                "refrigerator" to false,
            ).inOrder()
            val state = vm.uiState.value
            assertThat(state.presetError).contains("disk full")
            assertThat(state.presetBusy).isFalse()
            // Persisted truth only: washing_machine persisted, the rest did not.
            assertThat(state.presetEnabledKeys).doesNotContain("washing_machine")
            assertThat(state.presetEnabledKeys).contains("refrigerator")
            assertThat(state.presetEnabledKeys).contains("air_conditioner")
        }

    @Test
    fun `group disable confirm failure without message uses web fallback copy`() =
        runTest(dispatcher) {
            fake.setEnabledFailOnKey = "washing_machine"
            fake.setEnabledError = RuntimeException()
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val group = vm.uiState.value.presetGroups.first { it.group.key == "home_appliances" }
            vm.onEvent(SettingsEvent.PresetGroupToggleRequested(group, enabled = false))
            vm.onEvent(SettingsEvent.PresetGroupDisableConfirmed)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertThat(state.presetError).isEqualTo("That change could not be saved.")
            assertThat(state.presetPendingGroupDisable).isNull()
            assertThat(state.presetEnabledKeys).contains("washing_machine")
        }

    @Test
    fun `group enable storage failure without message uses web group fallback copy`() =
        runTest(dispatcher) {
            fake.setEnabledError = RuntimeException()
            fake.enabledFlow.value = emptySet()
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            val group = vm.uiState.value.presetGroups.first { it.group.key == "home_appliances" }
            vm.onEvent(SettingsEvent.PresetGroupToggleRequested(group, enabled = true))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertThat(state.presetError).isEqualTo("Could not enable this group.")
            assertThat(state.presetEnabledKeys).isEmpty()
        }

    @Test
    fun `toggles are ignored while a group persist is in flight`() = runTest(dispatcher) {
        fake.enabledFlow.value = emptySet()
        unlockAdmin()
        val vm = newViewModel()
        advanceUntilIdle()

        val group = vm.uiState.value.presetGroups.first { it.group.key == "home_appliances" }
        vm.onEvent(SettingsEvent.PresetGroupToggleRequested(group, enabled = true))
        // Busy is set synchronously; the queued persist has not run yet.
        assertThat(vm.uiState.value.presetBusy).isTrue()

        val notebook = fake.presetItems.first { it.key == "notebook" }
        vm.onEvent(SettingsEvent.PresetToggleRequested(notebook, enabled = true))
        vm.onEvent(SettingsEvent.PresetGroupToggleRequested(group, enabled = false))
        advanceUntilIdle()

        assertThat(fake.setEnabledCalls).containsExactly(
            "washing_machine" to true,
            "refrigerator" to true,
            "air_conditioner" to true,
        ).inOrder()
        assertThat(vm.uiState.value.presetPendingGroupDisable).isNull()
        assertThat(vm.uiState.value.presetPendingDisable).isNull()
        assertThat(vm.uiState.value.presetBusy).isFalse()
    }


    @Test
    fun `failed preset seeding surfaces error and retries on next company emission`() =
        runTest(dispatcher) {
            fake.seedFails = true
            unlockAdmin()
            val vm = newViewModel()
            advanceUntilIdle()

            assertThat(fake.seedCalls).isEqualTo(1)
            assertThat(vm.uiState.value.presetError)
                .isEqualTo("Could not load preset preferences.")
            // Seeding failure must not mark the guard done: reorder/library
            // loads happened once, but the seed retries on the next emission.
            assertThat(fake.reorderLoadCalls).isEqualTo(1)

            fake.seedFails = false
            fake.entityFlow.value = sampleEntity(shopType = "grocery").copy(name = "Other Traders")
            advanceUntilIdle()

            assertThat(fake.seedCalls).isEqualTo(2)
            assertThat(vm.uiState.value.presetError).isNull()
            assertThat(fake.reorderLoadCalls).isEqualTo(1)
        }

    private class FakeReorderPresets {
        var reorderLoadCalls = 0
        var reorderSaveCalls = 0
        var lastSavedDefaults: ReorderDefaults? = null
        var reorderLoadResult: ReorderDefaults = ReorderDefaults.FACTORY
        var reorderSaveResult: Boolean = true

        var presetLoadCalls = 0
        var presetLoadError: Exception? = null
        var setEnabledError: Exception? = null
        var setEnabledFailOnKey: String? = null
        val setEnabledCalls = mutableListOf<Pair<String, Boolean>>()
        var seedCalls = 0
        var seedFails = false
        val enabledFlow = MutableStateFlow<Set<String>>(
            setOf("washing_machine", "refrigerator", "air_conditioner", "atta", "paracetamol"),
        )
        val entityFlow = MutableStateFlow<CompanyEntity?>(sampleEntity(shopType = "grocery"))
        val presetItems: List<PresetSpineItem> = listOf(
            PresetSpineItem(
                key = "washing_machine",
                label = "Washing Machine",
                group = "home_appliances",
                shopType = "electronics",
            ),
            PresetSpineItem(
                key = "refrigerator",
                label = "Refrigerator",
                group = "home_appliances",
                shopType = "electronics",
            ),
            PresetSpineItem(
                key = "air_conditioner",
                label = "Air Conditioner",
                group = "home_appliances",
                shopType = "electronics",
            ),
            PresetSpineItem(
                key = "atta",
                label = "Atta / Flour",
                group = "grocery",
                shopType = "grocery",
            ),
            PresetSpineItem(
                key = "paracetamol",
                label = "Paracetamol",
                group = "pharmacy",
                shopType = "pharmacy",
            ),
            PresetSpineItem(
                key = "notebook",
                label = "Notebook",
                group = "stationery",
                shopType = "stationery",
            ),
        )
    }

    private companion object {
        fun sampleEntity(shopType: String?): CompanyEntity = CompanyEntity(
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
            shopType = shopType,
            onboardingCompletedAt = 1L,
            cloudCompanyId = "cloud-1",
            createdAt = 100L,
            updatedAt = 200L,
            rowVersion = 3L,
            deletedAt = null,
        )
    }
}
