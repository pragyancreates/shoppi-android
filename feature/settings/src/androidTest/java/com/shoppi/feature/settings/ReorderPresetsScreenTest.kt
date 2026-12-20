package com.shoppi.feature.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.catalog.CatalogResult
import com.shoppi.data.settings.PresetSpineItem
import com.shoppi.data.settings.ReorderDefaults
import com.shoppi.data.settings.SettingsResult
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReorderPresetsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun reorderFieldsRenderLoadedDefaults() {
        val state = SettingsUiState(
            access = SettingsAccess.Ready,
            currentUserRole = Role.ADMIN,
            activeTab = SettingsTab.ReorderDefaults,
            reorderPointText = "10",
            leadTimeDaysText = "7",
            safetyMultiplierText = "1.5",
            orderQuantityText = "25",
        )
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = state, onEvent = {})
            }
        }
        composeRule.waitForIdle()

        fun assertFieldText(tag: String, expected: String) {
            composeRule.onNodeWithTag(tag).assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.EditableText,
                    AnnotatedString(expected),
                ),
            )
        }
        assertFieldText("reorderPointField", "10")
        assertFieldText("leadTimeDaysField", "7")
        assertFieldText("safetyMultiplierField", "1.5")
        assertFieldText("orderQuantityField", "25")
        composeRule.onNodeWithText("Global defaults applied to new items unless overridden.")
            .assertIsDisplayed()
    }

    @Test
    fun presetSwitchTapOffOpensConfirmWithWebTitleAndConfirmPersists() {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        sessionManager.unlock("admin-1")
        val setEnabledCalls = mutableListOf<Pair<String, Boolean>>()
        val enabledFlow = MutableStateFlow<Set<String>>(
            setOf("washing_machine", "refrigerator", "atta"),
        )
        val viewModel = SettingsViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            observeCompany = { MutableStateFlow(sampleEntity(shopType = "grocery")) },
            saveShopOwner = { id, _ -> SettingsResult.Success(id) },
            loadReorderDefaults = { ReorderDefaults.FACTORY },
            saveReorderDefaults = { true },
            loadPresetLibrary = { presetItems() },
            ensurePresetsSeeded = { CatalogResult.Success() },
            observePresetEnabledKeys = { enabledFlow },
            setPresetEnabled = { _, _, key, enabled ->
                setEnabledCalls += key to enabled
                val updated = enabledFlow.value.toMutableSet()
                if (enabled) updated.add(key) else updated.remove(key)
                enabledFlow.value = updated
                CatalogResult.Success()
            },
        )
        viewModel.onEvent(SettingsEvent.TabSelected(SettingsTab.Presets))
        composeRule.setContent {
            ShoppiTheme {
                SettingsRoute(viewModel = viewModel, onSignOut = {})
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("presetSwitch_washing_machine")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("presetSwitch_washing_machine")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Disable Washing Machine?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Items keep this preset; it will no longer appear in Add Item or on the " +
                "homepage. Nothing is deleted.",
        ).assertIsDisplayed()
        // No persistence before confirmation.
        org.junit.Assert.assertTrue(setEnabledCalls.isEmpty())

        composeRule.onNodeWithText("Disable preset").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            setEnabledCalls.contains("washing_machine" to false)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Disable Washing Machine?").assertDoesNotExist()
    }

    @Test
    fun groupSwitchOnWhenAllEnabledTapOffShowsWebGroupConfirmAndPersistsAll() {
        val (viewModel, setEnabledCalls) = presetGroupViewModel(
            setOf("washing_machine", "refrigerator", "atta"),
        )
        composeRule.setContent {
            ShoppiTheme {
                SettingsRoute(viewModel = viewModel, onSignOut = {})
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("presetGroupSwitch_home_appliances")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // All presets enabled -> group switch ON (web checked = allEnabled).
        composeRule.onNodeWithTag("presetGroupSwitch_home_appliances").assertIsOn()

        composeRule.onNodeWithTag("presetGroupSwitch_home_appliances")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Disable all Home Appliances presets?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "2 of 2 presets in this group are on. Items keep their presets; these presets " +
                "will no longer appear in Add Item or on the homepage.",
        ).assertIsDisplayed()
        // No persistence before confirmation.
        org.junit.Assert.assertTrue(setEnabledCalls.isEmpty())

        // Header "Disable group" buttons share the confirm label; the dialog
        // button is composed last, above the scrim.
        val disableGroupButtons = composeRule.onAllNodesWithText("Disable group")
        disableGroupButtons[disableGroupButtons.fetchSemanticsNodes().size - 1].performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            setEnabledCalls.contains("washing_machine" to false) &&
                setEnabledCalls.contains("refrigerator" to false)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Disable all Home Appliances presets?").assertDoesNotExist()
        composeRule.onNodeWithTag("presetGroupSwitch_home_appliances").assertIsOff()
        composeRule.onNodeWithTag("presetSwitch_washing_machine").assertIsOff()
        composeRule.onNodeWithTag("presetSwitch_refrigerator").assertIsOff()
    }

    @Test
    fun mixedGroupSwitchIsOffAndTapEnablesAllImmediately() {
        val (viewModel, setEnabledCalls) = presetGroupViewModel(setOf("washing_machine"))
        composeRule.setContent {
            ShoppiTheme {
                SettingsRoute(viewModel = viewModel, onSignOut = {})
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("presetGroupSwitch_home_appliances")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // Mixed group -> web renders the switch OFF (checked = allEnabled, no indeterminate).
        composeRule.onNodeWithTag("presetGroupSwitch_home_appliances").assertIsOff()

        composeRule.onNodeWithTag("presetGroupSwitch_home_appliances")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            setEnabledCalls.contains("washing_machine" to true) &&
                setEnabledCalls.contains("refrigerator" to true)
        }
        composeRule.waitForIdle()
        // Enabling is immediate: no confirmation dialog.
        composeRule.onNodeWithText("Disable all Home Appliances presets?").assertDoesNotExist()
        composeRule.onNodeWithTag("presetGroupSwitch_home_appliances").assertIsOn()
    }

    private fun presetGroupViewModel(
        seededEnabled: Set<String>,
    ): Pair<SettingsViewModel, MutableList<Pair<String, Boolean>>> {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        sessionManager.unlock("admin-1")
        val setEnabledCalls = mutableListOf<Pair<String, Boolean>>()
        val enabledFlow = MutableStateFlow(seededEnabled)
        val viewModel = SettingsViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            observeCompany = { MutableStateFlow(sampleEntity(shopType = "grocery")) },
            saveShopOwner = { id, _ -> SettingsResult.Success(id) },
            loadReorderDefaults = { ReorderDefaults.FACTORY },
            saveReorderDefaults = { true },
            loadPresetLibrary = { presetItems() },
            ensurePresetsSeeded = { CatalogResult.Success() },
            observePresetEnabledKeys = { enabledFlow },
            setPresetEnabled = { _, _, key, enabled ->
                setEnabledCalls += key to enabled
                val updated = enabledFlow.value.toMutableSet()
                if (enabled) updated.add(key) else updated.remove(key)
                enabledFlow.value = updated
                CatalogResult.Success()
            },
        )
        viewModel.onEvent(SettingsEvent.TabSelected(SettingsTab.Presets))
        return viewModel to setEnabledCalls
    }

    private fun presetItems(): List<PresetSpineItem> = listOf(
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
            key = "atta",
            label = "Atta / Flour",
            group = "grocery",
            shopType = "grocery",
        ),
    )

    private fun sampleEntity(shopType: String?): CompanyEntity = CompanyEntity(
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
