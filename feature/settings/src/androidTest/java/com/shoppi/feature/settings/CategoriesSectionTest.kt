package com.shoppi.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.settings.CategoryResult
import com.shoppi.data.settings.CategoryWithCount
import com.shoppi.data.settings.SettingsResult
import com.shoppi.data.settings.ShopOwnerInput
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Categories section screen tests (M7 T4). Stateless event tests pin the
 * web CategoryManager copy and the sheet/dialog wiring; the expanded-width
 * test uses the requiredWidth(700.dp) host technique from the Task 2 sheet
 * test (ShoppiDisplayComponentsTest) to force the >= 600dp side-panel
 * branch on phone hardware, whose scrim test tag proves the branch.
 */
@RunWith(AndroidJUnit4::class)
class CategoriesSectionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleCategory(id: String, name: String): CategoryEntity = CategoryEntity(
        id = id,
        companyId = "company-1",
        name = name,
        slug = null,
        createdAt = 100L,
        updatedAt = 200L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun toolsWithCount() = CategoryWithCount(sampleCategory("cat-1", "Tools"), 0)

    private fun readyCategoriesState(
        categories: List<CategoryWithCount> = emptyList(),
        editor: CategoryEditorState? = null,
        deleteTarget: CategoryWithCount? = null,
    ): SettingsUiState = SettingsUiState(
        access = SettingsAccess.Ready,
        currentUserRole = Role.ADMIN,
        activeTab = SettingsTab.Categories,
        company = ShopOwnerInput(name = "Test Shop"),
        categories = categories,
        categoryEditor = editor,
        categoryDeleteTarget = deleteTarget,
    )

    @Test
    fun emptyStateRendersWebCopyAndAddFiresEvent() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(state = readyCategoriesState(), onEvent = { events += it })
            }
        }
        composeRule.waitForIdle()

        // Web CategoryManager empty copy (CategoryManager.tsx:79).
        composeRule.onNodeWithTag("categoriesEmptyState").assertIsDisplayed()
        composeRule.onNodeWithText("No categories yet").assertIsDisplayed()
        composeRule.onNodeWithText("Categories help organize your inventory items.")
            .assertIsDisplayed()

        composeRule.onNodeWithText("Add Category").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.CategoryAddPressed))
    }

    @Test
    fun rowShowsHonestCountAndTapFiresEdit() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = readyCategoriesState(categories = listOf(toolsWithCount())),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Tools").assertIsDisplayed()
        // Honest repository count: 0 until M8 items exist (never faked).
        composeRule.onNodeWithText("0 items").assertIsDisplayed()
        composeRule.onNodeWithText("1 categories").assertIsDisplayed()

        composeRule.onNodeWithTag("categoryRow-cat-1").performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.CategoryEditPressed("cat-1")))
    }

    @Test
    fun addSheetNameChangeAndSaveFireEvents() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = readyCategoriesState(
                        categories = listOf(toolsWithCount()),
                        editor = CategoryEditorState(),
                    ),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("categoryNameField")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("categoryNameField").assertIsDisplayed()

        composeRule.onNodeWithTag("categoryNameField").performTextReplacement("Hardware")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saveCategoryButton").assertIsDisplayed()
        // Semantics OnClick, not a touch: the sheet is still settling in
        // its own window on this stateless mount, so a center touch can
        // miss the moving button (the VM-driven save-flow test below
        // covers the real touch path end to end).
        val saveNode = composeRule.onNodeWithTag("saveCategoryButton")
            .fetchSemanticsNode()
        composeRule.runOnIdle {
            saveNode.config[SemanticsActions.OnClick].action!!.invoke()
        }
        composeRule.waitForIdle()

        assertTrue(events.contains(SettingsEvent.CategoryNameChanged("Hardware")))
        assertTrue(events.contains(SettingsEvent.CategorySavePressed))
    }

    @Test
    fun editSheetShowsDraftErrorAndDeleteEntry() {
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = readyCategoriesState(
                        categories = listOf(toolsWithCount()),
                        editor = CategoryEditorState(
                            editingCategoryId = "cat-1",
                            draftName = "Tools",
                            error = "Category already exists",
                        ),
                    ),
                    onEvent = {},
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("categoryNameField")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Repository error surfaces verbatim as the field error (web copy).
        composeRule.onNodeWithText("Category already exists").assertIsDisplayed()
        composeRule.onNodeWithTag("deleteCategoryButton").assertIsDisplayed()
    }

    @Test
    fun deleteConfirmGatesTapCancelMakesNoConfirm() {
        val events = mutableListOf<SettingsEvent>()
        composeRule.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = readyCategoriesState(
                        categories = listOf(toolsWithCount()),
                        editor = CategoryEditorState(
                            editingCategoryId = "cat-1",
                            draftName = "Tools",
                        ),
                        deleteTarget = toolsWithCount(),
                    ),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithText("Delete", substring = false)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Web dialog title + description (CategoryManager.tsx:155-160):
        // a category with no linked items states that plainly.
        composeRule.onNodeWithText("Delete \"Tools\"?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "This category has no linked items. This action cannot be undone.",
        ).assertIsDisplayed()

        // Two "Cancel" labels exist (dialog + editor sheet behind it);
        // the dialog window's node comes first in semantics order (the
        // same [0] precedent as the tab-label match in SettingsScreenTest).
        val dialogCancel = composeRule.onAllNodesWithText("Cancel")[0]
            .fetchSemanticsNode()
        composeRule.runOnIdle {
            dialogCancel.config[SemanticsActions.OnClick].action!!.invoke()
        }
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.CategoryDeleteDismissed))
        assertFalse(events.contains(SettingsEvent.CategoryDeleteConfirmed))

        composeRule.onNodeWithText("Delete", substring = false).performClick()
        composeRule.waitForIdle()
        assertTrue(events.contains(SettingsEvent.CategoryDeleteConfirmed))
    }

    @Test
    fun expandedWidthRendersSidePanelForm() {
        composeRule.setContent {
            ShoppiTheme {
                // Force the expanded (>=600dp) branch on phone hardware,
                // the Task 2 sheet-test overflow technique.
                Box(modifier = Modifier.requiredWidth(700.dp).requiredHeight(800.dp)) {
                    SettingsScreen(
                        state = readyCategoriesState(
                            categories = listOf(toolsWithCount()),
                            editor = CategoryEditorState(),
                        ),
                        onEvent = {},
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("shoppi-adaptive-sheet-scrim")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Side-panel form (DS-expanded branch scrim) with the editor inside.
        composeRule.onNodeWithTag("shoppi-adaptive-sheet-scrim").assertExists()
        composeRule.onNodeWithTag("categoryNameField").assertIsDisplayed()
        composeRule.onNodeWithTag("saveCategoryButton").assertIsDisplayed()
    }

    @Test
    fun saveFlowViaViewModelClosesSheetAndShowsRow() {
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        sessionManager.unlock("admin-1")
        val entityFlow = MutableStateFlow<CompanyEntity?>(sampleEntity())
        val categoriesFlow = MutableStateFlow<List<CategoryWithCount>>(emptyList())
        val viewModel = SettingsViewModel(
            sessionManager = sessionManager,
            loadCompanyId = { "company-1" },
            loadRole = { Role.ADMIN },
            observeCompany = { entityFlow },
            saveShopOwner = { id, _ -> SettingsResult.Success(id) },
            observeCategories = { categoriesFlow },
            createCategory = { id, name ->
                categoriesFlow.value = categoriesFlow.value + CategoryWithCount(
                    category = sampleCategory("cat-new", name.trim()),
                    itemCount = 0,
                )
                CategoryResult.Success("cat-new")
            },
            renameCategory = { _, categoryId, _ -> CategoryResult.Success(categoryId) },
            deleteCategory = { _, categoryId -> CategoryResult.Success(categoryId) },
        )
        composeRule.setContent {
            ShoppiTheme {
                SettingsRoute(viewModel = viewModel, onSignOut = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Categories")[0].performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithText("No categories yet")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Add Category").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("categoryNameField")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("categoryNameField").performTextReplacement("Tools")
        composeRule.onNodeWithTag("saveCategoryButton").performClick()

        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("categoryNameField")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithText("Tools").assertIsDisplayed()
        composeRule.onNodeWithText("0 items").assertIsDisplayed()
        assertEquals(1, eventsCategoryRows())
    }

    private fun eventsCategoryRows(): Int =
        composeRule.onAllNodesWithTag("categoryRow-cat-new").fetchSemanticsNodes().size

    private fun sampleEntity(): CompanyEntity = CompanyEntity(
        id = "company-1",
        name = "Test Shop",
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
        rowVersion = 1L,
        deletedAt = null,
    )
}
