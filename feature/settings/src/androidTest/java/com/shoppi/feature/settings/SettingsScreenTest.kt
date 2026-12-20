package com.shoppi.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.settings.SettingsResult
import com.shoppi.data.settings.ShopOwnerInput
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleInput(): ShopOwnerInput = ShopOwnerInput(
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

    private fun readyState(
        company: ShopOwnerInput = sampleInput(),
        activeTab: SettingsTab = SettingsTab.ShopOwner,
    ): SettingsUiState = SettingsUiState(
        access = SettingsAccess.Ready,
        currentUserRole = Role.ADMIN,
        activeTab = activeTab,
        company = company,
    )

    @Test
    fun customPresetEntriesInvokeHostCallbacks() {
        val active = customEntity(key = "custom_gadget", label = "Gadget", isActive = true)
        val archived = customEntity(key = "custom_ac", label = "My AC", isActive = false)
        var edited: CompanyCustomPresetEntity? = null
        var restored: CompanyCustomPresetEntity? = null
        var created = false
        val state = readyState(activeTab = SettingsTab.Presets).copy(
            presetLibraryState = PresetLibraryState.Loaded,
            presetGroups = emptyList(),
            customPresets = listOf(active, archived),
        )
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = state,
                    onEvent = {},
                    onCreateCustomPreset = { created = true },
                    onEditCustomPreset = { edited = it },
                    onRestoreCustomPreset = { restored = it },
                )
            }
        }
        composeRule.onNodeWithText("Custom presets").assertIsDisplayed()
        composeRule.onNodeWithTag("editCustomPreset_custom_gadget")
            .performScrollTo().performClick()
        assertEquals(active, edited)
        composeRule.onNodeWithTag("restoreCustomPreset_custom_ac")
            .performScrollTo().performClick()
        assertEquals(archived, restored)
        composeRule.onNodeWithTag("createCustomPresetButton")
            .performScrollTo().performClick()
        assertTrue(created)
    }

    private fun customEntity(key: String, label: String, isActive: Boolean): CompanyCustomPresetEntity =
        CompanyCustomPresetEntity(
            id = "row-" + key,
            companyId = "company-1",
            key = key,
            label = label,
            basePresetKey = null,
            fieldsJson = "[]",
            defaultHsn = null,
            defaultGstPercent = 18,
            defaultUnit = "Nos",
            defaultIsStockTracked = true,
            hasModelNo = true,
            categoryId = "cat-1",
            isActive = isActive,
            createdAt = 1L,
            updatedAt = 1L,
            rowVersion = 1L,
            deletedAt = null,
        )

    @Test
    fun seededValuesRenderInShopOwnerForm() {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        sessionManager.unlock("admin-1")
        val entityFlow = MutableStateFlow<CompanyEntity?>(sampleEntity())
        val viewModel = SettingsViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            observeCompany = { entityFlow },
            saveShopOwner = { id, _ -> SettingsResult.Success(id) },
        )
        composeRule.setContent {
            ShoppiTheme {
                SettingsRoute(viewModel = viewModel, onSignOut = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settingsTitle").assertIsDisplayed()
        composeRule.onNodeWithTag("storeNameField").assertExists()
        composeRule.onNodeWithTag("gstinField").assertExists()
        composeRule.onNodeWithTag("bankNameField").assertExists()
        composeRule.onNodeWithTag("bankAccountNumberField").assertExists()
        composeRule.onNodeWithTag("sellerPreviewGstin").assertExists()
        // Seeded values render (store name also appears in the preview, so
        // count matches across the tree instead of taking a single node).
        assertTrue(
            composeRule.onAllNodesWithText("M/S MAHANTA ELECTRONICS & APPLIANCES")
                .fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText("STATE BANK OF INDIA")
                .fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithText("50200012345678")
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun previewLinesMirrorWebSellerHeader() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = readyState(), onEvent = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sellerPreview").assertExists()
        // Uppercase store name, formatted address, and GSTIN/UIN line only.
        composeRule.onNodeWithTag("sellerPreviewName")
            .assertTextEquals("M/S MAHANTA ELECTRONICS & APPLIANCES")
        composeRule.onNodeWithTag("sellerPreviewAddress")
            .assertTextEquals("BOKO, VILL. DAKUWAPARA, Shop / building, KAMRUP, Assam, 781123")
        composeRule.onNodeWithTag("sellerPreviewGstin")
            .assertTextEquals("GSTIN/UIN: 18ABCDE1235B1Z6")
    }

    @Test
    fun previewUpdatesOnTyping() {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        sessionManager.unlock("admin-1")
        val entityFlow = MutableStateFlow<CompanyEntity?>(sampleEntity())
        val viewModel = SettingsViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            observeCompany = { entityFlow },
            saveShopOwner = { id, _ -> SettingsResult.Success(id) },
        )
        composeRule.setContent {
            ShoppiTheme {
                SettingsRoute(viewModel = viewModel, onSignOut = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("storeNameField").performTextReplacement("New Shop")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sellerPreviewName").assertTextEquals("NEW SHOP")
    }

    @Test
    fun blankPreviewOmitsAddressAndGstinLines() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = readyState(company = ShopOwnerInput(name = "")),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Web/onboarding uppercase the fallback placeholder too.
        composeRule.onNodeWithTag("sellerPreviewName").assertTextEquals("YOUR STORE NAME")
        composeRule.onNodeWithTag("sellerPreviewAddress").assertDoesNotExist()
        composeRule.onNodeWithTag("sellerPreviewGstin").assertDoesNotExist()
    }

    @Test
    fun saveClickFiresSavePressed() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = readyState(), onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("saveShopDetailsButton")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(events.contains(SettingsEvent.SavePressed))
    }

    @Test
    fun restrictedStateRendersWebCopy() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = SettingsUiState(
                        access = SettingsAccess.Restricted,
                        currentUserRole = Role.INVENTOR,
                    ),
                    onEvent = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Access Restricted").assertIsDisplayed()
        composeRule.onNodeWithText(
            "The Settings tab is restricted to Store Admins. " +
                "As an Inventor, you have full access to Invoicing, Stock Catalog, " +
                "Customers, and Daybook.",
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("storeNameField").assertDoesNotExist()
    }

    @Test
    fun presetsTabShowsPresetsSectionNotPlaceholder() {
        // Stale-test correction (merge hygiene): since Task 5 the Presets tab
        // renders the real PresetsSection, so the scaffold-era placeholder
        // assertion can never pass on the merged tree. The tab-click
        // contract below is unchanged.
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = readyState(activeTab = SettingsTab.Presets),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settingsPlaceholder").assertDoesNotExist()
        composeRule.onNodeWithTag("presetLibraryLoading").assertExists()
        composeRule.onNodeWithTag("storeNameField").assertDoesNotExist()

        // Tab bar remains functional for future sections. The label matches
        // both the tab and the placeholder title; take the tab (first).
        composeRule.onAllNodesWithText("Presets")[0].performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf(SettingsEvent.TabSelected(SettingsTab.Presets)),
            events,
        )
    }

    private fun sampleEntity(): CompanyEntity = CompanyEntity(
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
}
