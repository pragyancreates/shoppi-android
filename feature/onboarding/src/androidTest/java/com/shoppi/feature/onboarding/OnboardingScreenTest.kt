package com.shoppi.feature.onboarding

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.onboarding.FinishOnboardingResult
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.gst.ShopType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class OnboardingScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun welcomeRendersAndGetStartedAdvances() {
        val viewModel = OnboardingViewModel(
            loadDraft = { null },
            saveDraft = { },
            clearDraft = { },
            finish = { _, _ ->
                FinishOnboardingResult.Success(companyId = "company-1", userId = "user-1")
            },
        )
        composeRule.setContent {
            ShoppiTheme {
                OnboardingRoute(viewModel = viewModel, onFinished = { _ -> })
            }
        }

        composeRule.onNodeWithText("Shoppi").assertIsDisplayed()
        composeRule.onNodeWithText("Welcome to Shoppi").assertIsDisplayed()
        composeRule.onNodeWithText("GSTIN is optional.").assertIsDisplayed()
        composeRule.onNodeWithTag("getStartedButton").assertIsDisplayed()

        composeRule.onNodeWithTag("getStartedButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("companyNameField").assertIsDisplayed()
        composeRule.onNodeWithText("Store details").assertIsDisplayed()
    }

    @Test
    fun doneSignInDeliversFinishedUserId() {
        var finishedUserId: String? = null
        var finishedCalls = 0
        val viewModel = OnboardingViewModel(
            loadDraft = { null },
            saveDraft = { },
            clearDraft = { },
            finish = { _, _ ->
                FinishOnboardingResult.Success(companyId = "company-1", userId = "user-1")
            },
        )
        composeRule.setContent {
            ShoppiTheme {
                OnboardingRoute(
                    viewModel = viewModel,
                    onFinished = { userId ->
                        finishedUserId = userId
                        finishedCalls += 1
                    },
                )
            }
        }

        composeRule.runOnIdle {
            viewModel.onEvent(OnboardingEvent.ContinuePressed)
            viewModel.onEvent(
                OnboardingEvent.StoreDetailsChanged(
                    name = "Acme Store",
                    gstin = "",
                    phone = "",
                    email = "",
                    addressLine1 = "",
                    addressLine2 = "",
                    city = "",
                    state = "",
                    stateCode = "",
                    pincode = "",
                    invoicePrefix = "INV",
                ),
            )
            viewModel.onEvent(OnboardingEvent.ContinuePressed)
            viewModel.onEvent(
                OnboardingEvent.AdminAccountChanged(
                    displayName = "Alice Admin",
                    username = "alice",
                    email = "alice@example.com",
                    password = "password1",
                    confirmPassword = "password1",
                ),
            )
            viewModel.onEvent(OnboardingEvent.ContinuePressed)
            viewModel.onEvent(OnboardingEvent.ContinuePressed)
            viewModel.onEvent(OnboardingEvent.FinishPressed)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("doneSignInButton").assertIsDisplayed()
        composeRule.onNodeWithTag("doneSignInButton").performClick()
        composeRule.waitForIdle()

        // The finished id must reach the caller at Done so it can be
        // remembered for first-login biometric unlock, with no
        // intervening password login.
        assertEquals(1, finishedCalls)
        assertEquals("user-1", finishedUserId)
    }

    @Test
    fun productTypeCardSelectionEmitsShopTypeSelected() {
        val events = mutableListOf<OnboardingEvent>()
        composeRule.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.ProductTypes),
                    onEvent = { events += it },
                )
            }
        }

        composeRule.onNodeWithText("What do you sell?").assertIsDisplayed()
        composeRule.onNodeWithText("Grocery / Kirana").assertIsDisplayed()
        composeRule.onNodeWithText("Mixed / Custom").assertIsDisplayed()

        composeRule.onNodeWithTag("shopTypeCard:grocery").performClick()

        assertEquals(
            listOf(OnboardingEvent.ShopTypeSelected(ShopType.GROCERY)),
            events,
        )
    }

    @Test
    fun reviewShowsEnteredValues() {
        composeRule.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.Review,
                        companyName = "Acme Store",
                        gstin = "18ABCDE1235B1Z6",
                        phone = "+91 98765 43210",
                        email = "store@example.com",
                        addressLine1 = "Line 1",
                        city = "Guwahati",
                        state = "Assam",
                        stateCode = "18",
                        pincode = "781001",
                        invoicePrefix = "INV",
                        shopType = ShopType.ELECTRONICS,
                        adminDisplayName = "Alice Admin",
                        adminUsername = "alice",
                        adminEmail = "alice@example.com",
                    ),
                    onEvent = { },
                )
            }
        }

        composeRule.onNodeWithText("Check your setup").assertIsDisplayed()
        composeRule.onNodeWithText("Acme Store", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("18ABCDE1235B1Z6", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("alice@example.com", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Electronics & Electrical", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("finishButton").assertIsDisplayed()
    }

    @Test
    fun systemBackInvokesWizardBack() {
        val events = mutableListOf<OnboardingEvent>()
        composeRule.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.StoreDetails),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        // System Back is mapped to the wizard's own Back event; the VM decides
        // whether that exits (Welcome/Done are no-ops per existing semantics).
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()

        assertEquals(listOf(OnboardingEvent.BackPressed), events)
    }

    @Test
    fun dialogBackTakesPrecedenceOverWizardBack() {
        val events = mutableListOf<OnboardingEvent>()
        composeRule.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.StoreDetails,
                        restoreState = OnboardingRestoreState.Passphrase(
                            File("dialog-pick.zip"),
                            null,
                        ),
                    ),
                    onEvent = { events += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()

        // The dialog consumes the first Back; the wizard BackHandler is
        // disabled while a restore dialog is showing.
        assertEquals(listOf(OnboardingEvent.RestoreDismissed), events)
    }

    @Test
    fun storeNameTypingEmitsStoreDetailsChanged() {
        val events = mutableListOf<OnboardingEvent>()
        composeRule.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.StoreDetails),
                    onEvent = { events += it },
                )
            }
        }

        composeRule.onNodeWithTag("companyNameField").performTextInput("Acme")
        composeRule.waitForIdle()

        assertTrue(events.isNotEmpty())
        // The stateless harness does not feed state back, so per-keystroke
        // events replace the field value each time; assert some event
        // carried the typed text rather than depending on the last one.
        assertTrue(
            events.filterIsInstance<OnboardingEvent.StoreDetailsChanged>()
                .any { it.name == "Acme" },
        )
    }
}
