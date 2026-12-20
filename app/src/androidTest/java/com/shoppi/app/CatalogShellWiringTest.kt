package com.shoppi.app

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.catalog.CatalogFailure
import com.shoppi.data.catalog.CustomPresetResult
import com.shoppi.data.catalog.ItemResult
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.catalog.form.CustomPresetEditorSheet
import com.shoppi.feature.settings.PresetLibraryState
import com.shoppi.feature.settings.SettingsAccess
import com.shoppi.feature.settings.SettingsScreen
import com.shoppi.feature.settings.SettingsTab
import com.shoppi.feature.settings.SettingsUiState
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetDefinition
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Task 12 wiring pins that do not need a full activity launch:
 * the catalog deep-link parser, the Settings custom-preset Edit
 * entry opening the production editor sheet in EDIT mode, and the
 * create-Undo snackbar helper (archive + web copy).
 */
@RunWith(AndroidJUnit4::class)
class CatalogShellWiringTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun bareStockCatalogLinkParsesToNull() {
        assertThat(parseCatalogDeepLinkRequest(Uri.parse("shoppi://stock-catalog"))).isNull()
    }

    @Test
    fun combinedCatalogLinkParsesAllParams() {
        val request = parseCatalogDeepLinkRequest(
            Uri.parse("shoppi://stock-catalog?newItem=true&preset=television&item=item-1"),
        )
        assertThat(request).isNotNull()
        assertThat(request?.newItem).isTrue()
        assertThat(request?.presetKey).isEqualTo("television")
        assertThat(request?.itemId).isEqualTo("item-1")
        assertThat(request?.nonce).isEqualTo(1L)
    }

    @Test
    fun legacyNewItemHostImpliesNewItem() {
        val request = parseCatalogDeepLinkRequest(Uri.parse("shoppi://new-item"))
        assertThat(request?.newItem).isTrue()
        assertThat(request?.presetKey).isNull()
        assertThat(request?.itemId).isNull()
    }

    @Test
    fun unrelatedHostsParseToNull() {
        assertThat(parseCatalogDeepLinkRequest(Uri.parse("shoppi://settings?tab=users"))).isNull()
        assertThat(parseCatalogDeepLinkRequest(Uri.parse("shoppi://dashboard"))).isNull()
        assertThat(parseCatalogDeepLinkRequest(null)).isNull()
    }

    @Test
    fun blankPresetParamIsDropped() {
        val request = parseCatalogDeepLinkRequest(
            Uri.parse("shoppi://stock-catalog?newItem=true&preset="),
        )
        assertThat(request?.newItem).isTrue()
        assertThat(request?.presetKey).isNull()
    }

    @Test
    fun settingsCustomPresetEditEntryOpensEditorEditMode() {
        val custom = fakeCustom(key = "custom_gadget", label = "Gadget", isActive = true)
        var edited: CompanyCustomPresetEntity? = null
        composeRule.setContent {
            ShoppiTheme {
                var showingEditor by remember { mutableStateOf(false) }
                if (!showingEditor) {
                    SettingsScreen(
                        state = settingsPresetsState(custom),
                        onEvent = {},
                        onEditCustomPreset = {
                            edited = it
                            showingEditor = true
                        },
                    )
                } else {
                    // The production editor sheet MainActivity hosts,
                    // opened by the entry above with the tapped
                    // custom: edit mode shows the edit title, the
                    // prefilled label and the edit-only Archive
                    // affordance.
                    CustomPresetEditorSheet(
                    categories = listOf(fakeCategory()),
                    systemPresets = listOf(fakePreset()),
                    initialCustom = edited,
                    onDismiss = {},
                    onSaved = {},
                    createCustom = { CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
                    cloneCustom = { _, _, _ -> CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
                    updateCustom = { id, _ -> CustomPresetResult.Success(custom.copy(id = id)) },
                    archiveCustom = { CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
                    restoreCustom = { CustomPresetResult.Failure(CatalogFailure.STORAGE, "unused") },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("editCustomPreset_custom_gadget")
            .performScrollTo().performClick()
        // The adaptive sheet animates in; wait for its title node
        // rather than asserting on first idle.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Edit custom preset").fetchSemanticsNodes().isNotEmpty()
        }
        // Existence, not displayed: the adaptive sheet may sit at
        // peek height in the test activity, clipping the title.
        composeRule.onNodeWithText("Edit custom preset").assertExists()
        composeRule.onNodeWithTag("customPresetArchiveButton").assertExists()
        composeRule.onNodeWithTag("customPresetLabelField").assertExists()
        composeRule.onNodeWithText("Gadget").assertExists()
        assertThat(edited).isEqualTo(custom)
    }

    @Test
    fun createUndoSnackbarArchivesCreatedItemAndConfirms() {
        val archived = mutableListOf<String>()
        var refreshes = 0
        composeRule.setContent {
            ShoppiTheme {
                val hostState = remember { SnackbarHostState() }
                LaunchedEffect(Unit) {
                    showCreateUndoSnackbar(
                        hostState = hostState,
                        archiveCreated = { id ->
                            archived += id
                            ItemResult.Success(id)
                        },
                        itemId = "item-9",
                        onArchived = { refreshes++ },
                    )
                }
                SnackbarHost(hostState = hostState) { data ->
                    ShoppiSnackbar(
                        text = data.visuals.message,
                        actionLabel = data.visuals.actionLabel,
                        onAction = { data.performAction() },
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Item created").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Item creation undone").fetchSemanticsNodes().isNotEmpty()
        }
        assertThat(archived).containsExactly("item-9")
        assertThat(refreshes).isEqualTo(1)
    }

    private fun settingsPresetsState(custom: CompanyCustomPresetEntity): SettingsUiState =
        SettingsUiState(
            access = SettingsAccess.Ready,
            currentUserRole = Role.ADMIN,
            activeTab = SettingsTab.Presets,
            presetLibraryState = PresetLibraryState.Loaded,
            presetGroups = emptyList(),
            customPresets = listOf(custom),
        )

    private fun fakeCustom(key: String, label: String, isActive: Boolean): CompanyCustomPresetEntity =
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
            categoryId = "cat-ac",
            isActive = isActive,
            createdAt = 1L,
            updatedAt = 1L,
            rowVersion = 1L,
            deletedAt = null,
        )

    private fun fakeCategory(): CategoryEntity = CategoryEntity(
        id = "cat-ac",
        companyId = "company-1",
        name = "Air Conditioners",
        slug = "air-conditioners",
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun fakePreset(): PresetDefinition = PresetDefinition(
        key = "television",
        label = "Television",
        displayNoun = "TV",
        shopType = "electronics",
        group = "home_appliances",
        categorySlug = "televisions",
        aliases = listOf("tv"),
        keywords = emptyList(),
        fields = emptyList(),
        hasBrand = true,
        hasModelNo = true,
        modelNoRequired = false,
        defaultHsn = "8528",
        defaultGstPercent = 18,
        defaultUnit = "Nos",
        defaultIsStockTracked = true,
        keyFields = emptyList(),
    )
}
