package com.shoppi.feature.catalog

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CatalogResult
import com.shoppi.data.catalog.CustomPresetResult
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.clock.Clock
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.catalog.form.ItemFormMode
import com.shoppi.feature.catalog.form.ItemFormRoute
import com.shoppi.feature.catalog.form.ItemFormViewModel
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetDefinition
import com.shoppi.model.preset.PresetFieldDef
import com.shoppi.model.preset.PresetFieldType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Preset picker UI tests (M8 Task 8) with fake seams: section split,
 * archived-custom exclusion, empty state, enable prompt, and the
 * admin-only "Create custom preset" affordance. Search ranking
 * semantics are pinned in the JVM PresetPickerSearchTest.
 */
@RunWith(AndroidJUnit4::class)
class PresetPickerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun definition(
        key: String,
        label: String,
        group: String = "home_appliances",
        shopType: String = "electronics",
    ) = PresetDefinition(
        key = key, label = label, displayNoun = label,
        shopType = shopType, group = group, categorySlug = "cat",
        aliases = emptyList(), keywords = emptyList(),
        fields = listOf(PresetFieldDef("finish", "Finish", PresetFieldType.TEXT)),
        hasBrand = true, hasModelNo = true, modelNoRequired = false,
        defaultHsn = null, defaultGstPercent = 18, defaultUnit = "Nos",
        defaultIsStockTracked = true, keyFields = emptyList(),
    )

    private val systemPresets = listOf(
        definition("charger", "Charger", group = "mobile_accessories"),
        definition("television", "Television"),
        definition("water_purifier", "Water Purifier", group = "general_commercial"),
    )

    private fun custom(key: String, label: String, isActive: Boolean) = CompanyCustomPresetEntity(
        id = "row-$key", companyId = "company-1", key = key, label = label,
        basePresetKey = null, fieldsJson = "[]", defaultHsn = null,
        defaultGstPercent = 18, defaultUnit = "Nos", defaultIsStockTracked = true,
        hasModelNo = true, categoryId = "cat-1", isActive = isActive,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private val customs = listOf(
        custom("custom_solar", "Solar Panel", isActive = true),
        custom("custom_old", "Old Panel", isActive = false),
    )

    private val categories = listOf(
        CategoryEntity(
            id = "cat-1", companyId = "company-1", name = "General", slug = "general",
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        ),
    )

    private class FakeEnable {
        val enabledKeys = MutableStateFlow(setOf("charger", "custom_solar"))
        val calls = mutableListOf<String>()
    }

    private fun fakeViewModel(
        role: Role,
        enable: FakeEnable,
    ): ItemFormViewModel {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 1_700_000_000_000L
        }).apply { unlock("user-1") }
        return ItemFormViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { role },
            loadSystemPresets = { systemPresets },
            ensureSeededEnabledKeys = { enable.enabledKeys.value },
            observeEnabledKeys = { enable.enabledKeys },
            observeCustoms = { flowOf(customs) },
            observeCategories = { flowOf(categories) },
            getItem = { _, _ -> null as StockItemEntity? },
            loadReorderPointRaw = { "10" },
            createItem = { _, _, _ -> ItemResult.Success("fake-item") },
            updateItem = { _, _, _, _, _ -> ItemResult.Success("fake-item") },
            archiveItem = { _, _, _ -> ItemResult.Success("fake-item") },
            enableSystemPreset = { _, _, key ->
                enable.calls += key
                if (!enable.enabledKeys.value.contains(key)) {
                    enable.enabledKeys.value = enable.enabledKeys.value + key
                }
                CatalogResult.Success()
            },
            enableCustomPreset = { _, _, key ->
                enable.calls += key
                CatalogResult.Success()
            },
            createCustomPreset = { _, _, _ ->
                CustomPresetResult.Failure(
                    com.shoppi.data.catalog.CatalogFailure.STORAGE, "unused",
                )
            },
            cloneFromSystem = { _, _, _, _, _ ->
                CustomPresetResult.Failure(
                    com.shoppi.data.catalog.CatalogFailure.STORAGE, "unused",
                )
            },
            updateCustomPreset = { _, _, _, _ ->
                CustomPresetResult.Failure(
                    com.shoppi.data.catalog.CatalogFailure.STORAGE, "unused",
                )
            },
            archiveCustomPreset = { _, _, _ ->
                CustomPresetResult.Failure(
                    com.shoppi.data.catalog.CatalogFailure.STORAGE, "unused",
                )
            },
            restoreCustomPreset = { _, _, _ ->
                CustomPresetResult.Failure(
                    com.shoppi.data.catalog.CatalogFailure.STORAGE, "unused",
                )
            },
            nowMillis = { 1_700_000_000_000L },
            mode = ItemFormMode.Create(),
        )
    }

    private fun render(viewModel: ItemFormViewModel) {
        composeRule.setContent {
            ShoppiTheme {
                ItemFormRoute(
                    viewModel = viewModel,
                    onDismiss = {},
                    onSaved = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = 12_000) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun pickerSectionsExcludeArchivedCustoms() {
        val enable = FakeEnable()
        render(fakeViewModel(Role.ADMIN, enable))
        waitForTag("presetPickerSearch")

        composeRule.onNodeWithText("Enabled for your store").assertIsDisplayed()
        composeRule.onNodeWithText("All presets").assertIsDisplayed()
        composeRule.onNodeWithTag("presetRow-charger").assertIsDisplayed()
        composeRule.onNodeWithTag("presetRow-custom_solar").assertIsDisplayed()
        composeRule.onNodeWithTag("presetRow-water_purifier").assertIsDisplayed()
        assertThat(
            composeRule.onAllNodesWithTag("presetRow-custom_old").fetchSemanticsNodes(),
        ).isEmpty()
        composeRule.onAllNodesWithTag("createCustomPresetButton").fetchSemanticsNodes().isNotEmpty()
            .also { assertTrue(it) }
    }

    @Test
    fun pickerEmptyStateUsesWebCopy() {
        render(fakeViewModel(Role.ADMIN, FakeEnable()))
        waitForTag("presetPickerSearch")
        composeRule.onNodeWithTag("presetPickerSearch").performTextReplacement("zzzzqq")
        composeRule.waitForIdle()
        composeRule.onNodeWithText(
            "No presets match “zzzzqq”. Create a custom preset to add this kind of item.",
        ).assertIsDisplayed()
    }

    @Test
    fun disabledPresetPromptEnablesThenSelects() {
        val enable = FakeEnable()
        render(fakeViewModel(Role.ADMIN, enable))
        waitForTag("presetPickerSearch")
        composeRule.onNodeWithTag("presetRow-water_purifier").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Add Water Purifier to your store?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "This preset becomes available in quick-add and the enabled list. " +
                "You can disable it later in Settings → Presets.",
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Add preset").performClick()
        composeRule.waitForIdle()
        // Web enable success toast (PresetPicker.tsx:141).
        composeRule.waitUntil(timeoutMillis = 12_000) {
            composeRule.onAllNodesWithText("Water Purifier added to your store")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.waitUntil(timeoutMillis = 12_000) {
            composeRule.onAllNodesWithTag("nameField").fetchSemanticsNodes().isNotEmpty()
        }
        assertThat(enable.calls).containsExactly("water_purifier")
        assertThat(enable.enabledKeys.value).contains("water_purifier")
        composeRule.onNodeWithText("Add Water Purifier").assertIsDisplayed()
    }

    @Test
    fun inventorDoesNotSeeCreateCustomPresetAction() {
        render(fakeViewModel(Role.INVENTOR, FakeEnable()))
        waitForTag("presetPickerSearch")
        assertThat(
            composeRule.onAllNodesWithTag("createCustomPresetButton").fetchSemanticsNodes(),
        ).isEmpty()
        composeRule.onNodeWithTag("presetRow-charger").assertIsDisplayed()
    }
}