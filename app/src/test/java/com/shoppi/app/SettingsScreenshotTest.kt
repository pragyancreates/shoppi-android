package com.shoppi.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.data.settings.CategoryWithCount
import com.shoppi.data.settings.PresetGroupSpine
import com.shoppi.data.settings.PresetSpineItem
import com.shoppi.data.settings.ShopOwnerInput
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.settings.CategoryEditorState
import com.shoppi.feature.settings.PresetGroupUiState
import com.shoppi.feature.settings.PresetLibraryState
import com.shoppi.feature.settings.SettingsAccess
import com.shoppi.feature.settings.SettingsScreen
import com.shoppi.feature.settings.SettingsTab
import com.shoppi.feature.settings.SettingsUiState
import com.shoppi.feature.settings.SettingsUser
import com.shoppi.model.auth.Role
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class SettingsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    // Tall viewport (M6 onboarding-store-tall precedent): the shop-owner
    // form is long, and the live invoice-header preview sits below the
    // invoice-prefix field, so h844 would crop the preview out of frame.
    @Test
    @Config(sdk = [36], qualifiers = "w390dp-h1460dp")
    fun shopOwnerPhoneLight() {
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                SettingsScreen(state = shopOwnerState(), onEvent = {})
            }
        }
        compose.onNodeWithTag("sellerPreview").assertIsDisplayed()
        compose.onNodeWithText("MAHANTA ELECTRONICS").assertIsDisplayed()
        compose.onNodeWithText("GSTIN/UIN: 18ABCDE1235B1Z6").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/settings-shop-owner-phone-light.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w390dp-h1460dp")
    fun shopOwnerPhoneDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                SettingsScreen(state = shopOwnerState(), onEvent = {})
            }
        }
        compose.onNodeWithTag("sellerPreview").assertIsDisplayed()
        compose.onNodeWithText("MAHANTA ELECTRONICS").assertIsDisplayed()
        compose.onNodeWithText("GSTIN/UIN: 18ABCDE1235B1Z6").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/settings-shop-owner-phone-dark.png")
    }

    // Expanded width: the category editor renders as the adaptive-sheet
    // side panel (>= 600dp) over a dimmed categories list. This is the
    // M6 expanded-sheet pixel tripwire baseline.
    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun categoriesTabletLight() {
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                SettingsScreen(state = categoriesState(), onEvent = {})
            }
        }
        compose.onNodeWithTag("categoryEditorTitle").assertIsDisplayed()
        compose.onNodeWithTag("categoryNameField").assertIsDisplayed()
        compose.onNodeWithTag("categoriesCard").assertIsDisplayed()
        // No onRoot() assert here: the editor Dialog is a second root
        // (ComponentGallery overlays precedent captures the same way).
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/settings-categories-tablet-light.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun categoriesTabletDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                SettingsScreen(state = categoriesState(), onEvent = {})
            }
        }
        compose.onNodeWithTag("categoryEditorTitle").assertIsDisplayed()
        compose.onNodeWithTag("categoryNameField").assertIsDisplayed()
        compose.onNodeWithTag("categoriesCard").assertIsDisplayed()
        // No onRoot() assert here: the editor Dialog is a second root
        // (ComponentGallery overlays precedent captures the same way).
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/settings-categories-tablet-dark.png")
    }

    @Test
    fun presetsPhoneLight() {
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                SettingsScreen(state = presetsState(), onEvent = {})
            }
        }
        compose.onNodeWithText("1/3 presets on").assertIsDisplayed()
        compose.onNodeWithText("2/2 presets on").assertIsDisplayed()
        compose.onNodeWithTag("presetSwitch_mobile-covers").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/settings-presets-phone-light.png")
    }

    @Test
    fun usersPhoneDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                SettingsScreen(state = usersState(), onEvent = {})
            }
        }
        compose.onNodeWithText("Store Team & Roles (3)").assertIsDisplayed()
        compose.onNodeWithTag("userRow-owner").assertIsDisplayed()
        compose.onNodeWithText("You").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/settings-users-phone-dark.png")
    }

    private fun shopOwnerState(): SettingsUiState = SettingsUiState(
        access = SettingsAccess.Ready,
        currentUserRole = Role.ADMIN,
        activeTab = SettingsTab.ShopOwner,
        company = ShopOwnerInput(
            name = "Mahanta Electronics",
            gstin = "18ABCDE1235B1Z6",
            phone = "+91 98765 43210",
            email = "store@example.com",
            addressLine1 = "BOKO, VILL. DAKUWAPARA",
            city = "KAMRUP",
            state = "Assam",
            stateCode = "18",
            pincode = "781123",
            invoicePrefix = "MEA",
            bankName = "STATE BANK OF INDIA",
            bankAccountHolder = "Mahanta Electronics",
            bankAccountNumber = "50200012345678",
            bankBranch = "Boko Branch",
            bankIfsc = "SBIN0000003",
        ),
    )

    private fun categoriesState(): SettingsUiState {
        val categories = listOf("Mobile Phones", "Accessories", "Spare Parts").mapIndexed { index, name ->
            CategoryWithCount(
                category = CategoryEntity(
                    id = "cat-${index + 1}",
                    companyId = "company-1",
                    name = name,
                    slug = null,
                    createdAt = 1L,
                    updatedAt = 1L,
                    rowVersion = 1L,
                    deletedAt = null,
                ),
                itemCount = 0,
            )
        }
        return SettingsUiState(
            access = SettingsAccess.Ready,
            currentUserRole = Role.ADMIN,
            activeTab = SettingsTab.Categories,
            company = seededCompany(),
            categories = categories,
            categoryEditor = CategoryEditorState(
                editingCategoryId = "cat-1",
                draftName = "Mobile Phones",
            ),
        )
    }

    private fun presetsState(): SettingsUiState {
        val mixedGroup = PresetGroupUiState(
            group = PresetGroupSpine(
                key = "mobile_accessories",
                label = "Mobile & Accessories",
                shopType = "electronics",
                defaultEnabled = true,
            ),
            items = listOf(
                PresetSpineItem("mobile-phones", "Mobile Phones", "mobile_accessories", "electronics"),
                PresetSpineItem("mobile-covers", "Covers & Cases", "mobile_accessories", "electronics"),
                PresetSpineItem("mobile-chargers", "Chargers & Cables", "mobile_accessories", "electronics"),
            ),
        )
        val fullGroup = PresetGroupUiState(
            group = PresetGroupSpine(
                key = "grocery",
                label = "Grocery / Kirana",
                shopType = "grocery",
                defaultEnabled = true,
            ),
            items = listOf(
                PresetSpineItem("grocery-staples", "Staples & Rice", "grocery", "grocery"),
                PresetSpineItem("grocery-snacks", "Snacks & Biscuits", "grocery", "grocery"),
            ),
        )
        return SettingsUiState(
            access = SettingsAccess.Ready,
            currentUserRole = Role.ADMIN,
            activeTab = SettingsTab.Presets,
            company = seededCompany(),
            presetLibraryState = PresetLibraryState.Loaded,
            presetGroups = listOf(mixedGroup, fullGroup),
            // Enabled keys are company_presets membership since M8 T3
            // (the M7 presetDisabledKeys field is gone): first group
            // mixed (1/3 on, group switch OFF - web semantics, no
            // indeterminate state), grocery fully on (2/2).
            presetEnabledKeys = setOf("mobile-phones", "grocery-staples", "grocery-snacks"),
        )
    }

    private fun usersState(): SettingsUiState {
        val users = listOf(
            SettingsUser(
                id = "user-owner",
                displayName = "Store Owner",
                username = "owner",
                email = "user6@example.com",
                role = Role.ADMIN,
                isActive = true,
                isSelf = true,
            ),
            SettingsUser(
                id = "user-staff",
                displayName = "Rahul Sharma",
                username = "rahul",
                email = "rahul@example.com",
                role = Role.INVENTOR,
                isActive = true,
                isSelf = false,
            ),
            SettingsUser(
                id = "user-old",
                displayName = "Old Inventor",
                username = "oldinventor",
                email = "old@example.com",
                role = Role.INVENTOR,
                isActive = false,
                isSelf = false,
            ),
        )
        return SettingsUiState(
            access = SettingsAccess.Ready,
            currentUserRole = Role.ADMIN,
            activeTab = SettingsTab.Users,
            company = seededCompany(),
            users = users,
            visibleUsers = users,
        )
    }

    private fun seededCompany(): ShopOwnerInput = ShopOwnerInput(
        name = "Mahanta Electronics",
        gstin = "18ABCDE1235B1Z6",
        invoicePrefix = "MEA",
    )
}
