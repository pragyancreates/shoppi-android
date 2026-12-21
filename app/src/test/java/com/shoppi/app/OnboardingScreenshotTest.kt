package com.shoppi.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.onboarding.OnboardingScreen
import com.shoppi.feature.onboarding.OnboardingStep
import com.shoppi.feature.onboarding.OnboardingUiState
import com.shoppi.model.gst.ShopType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class OnboardingScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun phoneWelcome() {
        compose.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.Welcome),
                    onEvent = {},
                )
            }
        }
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-welcome-phone.png")
    }

    @Test
    fun phoneWelcomeDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.Welcome),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithText("Welcome to Shoppi").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-welcome-phone-dark.png")
    }

    @Test
    fun phoneAdminSetup() {
        captureAdminSetup(dark = false, file = "onboarding-admin-integrated-phone.png")
    }

    @Test
    fun phoneAdminSetupDark() {
        captureAdminSetup(dark = true, file = "onboarding-admin-integrated-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun tabletAdminSetup() {
        captureAdminSetup(dark = false, file = "onboarding-admin-integrated-tablet.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp-night")
    fun tabletAdminSetupDark() {
        captureAdminSetup(dark = true, file = "onboarding-admin-integrated-tablet-dark.png")
    }

    @Test
    fun phoneStoreDetails() {
        compose.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.StoreDetails,
                        companyName = "Mahanta Electronics",
                        gstin = "18ABCDE1235B1Z6",
                        phone = "+91 98765 43210",
                        addressLine1 = "BOKO, VILL. DAKUWAPARA",
                        city = "KAMRUP",
                        state = "Assam",
                        stateCode = "18",
                        pincode = "781123",
                        email = "store@example.com",
                        invoicePrefix = "MEA",
                    ),
                    onEvent = {},
                )
            }
        }
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-store-phone.png")
    }

    @Test
    fun phoneStoreDetailsDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.StoreDetails,
                        companyName = "Mahanta Electronics",
                        gstin = "18ABCDE1235B1Z6",
                        phone = "+91 98765 43210",
                        addressLine1 = "BOKO, VILL. DAKUWAPARA",
                        city = "KAMRUP",
                        state = "Assam",
                        stateCode = "18",
                        pincode = "781123",
                        email = "store@example.com",
                        invoicePrefix = "MEA",
                    ),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithText("Store details").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-store-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w390dp-h1460dp")
    fun phoneStoreDetailsTallDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.StoreDetails,
                        companyName = "Mahanta Electronics",
                        gstin = "18ABCDE1235B1Z6",
                        phone = "+91 98765 43210",
                        addressLine1 = "BOKO, VILL. DAKUWAPARA",
                        city = "KAMRUP",
                        state = "Assam",
                        stateCode = "18",
                        pincode = "781123",
                        email = "store@example.com",
                        invoicePrefix = "MEA",
                    ),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithText("Live invoice header preview").assertIsDisplayed()
        compose.onNodeWithText("MAHANTA ELECTRONICS").assertIsDisplayed()
        compose.onNodeWithText("GSTIN/UIN: 18ABCDE1235B1Z6").assertIsDisplayed()
        compose.onNodeWithTag("sellerPreview").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-store-tall-phone-dark.png")
    }

    @Test
    fun phoneReviewDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.Review,
                        companyName = "Mahanta Electronics",
                        gstin = "",
                        phone = "+91 98765 43210",
                        email = "store@example.com",
                        invoicePrefix = "MEA",
                        shopType = ShopType.ELECTRONICS,
                        adminDisplayName = "Store Admin",
                        adminUsername = "mahanta.admin",
                        adminEmail = "admin@example.com",
                        finishError = "Could not finish setup. Try again.",
                    ),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithTag("finishError").assertIsDisplayed()
        compose.onNodeWithText("Could not finish setup. Try again.").assertIsDisplayed()
        compose.onNodeWithTag("reviewWarnings").assertIsDisplayed()
        compose.onNodeWithText("\u2022 Your invoices will print without a GSTIN line.").assertIsDisplayed()
        compose.onNodeWithText("\u2022 Your invoices will print only the store name.").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-review-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun tabletProductTypes() {
        compose.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.ProductTypes,
                        shopType = ShopType.ELECTRONICS,
                    ),
                    onEvent = {},
                )
            }
        }
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-types-tablet.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun tabletProductTypesDark() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.ProductTypes,
                        shopType = ShopType.ELECTRONICS,
                    ),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithText("What do you sell?").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/onboarding-types-tablet-dark.png")
    }

    private fun captureAdminSetup(dark: Boolean, file: String) {
        compose.setContent {
            ShoppiTheme(darkTheme = dark) {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.AdminAccount,
                        companyName = "Mahanta Electronics",
                        adminDisplayName = "Store Admin",
                        adminUsername = "mahanta.admin",
                        adminEmail = "admin@example.com",
                        adminPassword = "example-pass!x",
                        adminPasswordConfirm = "example-pass!x",
                    ),
                    onEvent = {},
                )
            }
        }
        compose.onNodeWithText("Your account").assertIsDisplayed()
        compose.onNodeWithTag("adminDisplayNameField").assertIsDisplayed()
        compose.onRoot().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/$file")
    }
}
