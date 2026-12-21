package com.shoppi.feature.cloud

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudAuthOutcome
import com.shoppi.data.cloud.CloudCompanyDto
import com.shoppi.data.cloud.CloudCompanySnapshot
import com.shoppi.data.cloud.CloudCounts
import com.shoppi.data.cloud.CloudDownload
import com.shoppi.data.cloud.CloudDownloadProgress
import com.shoppi.data.cloud.CloudImportMapper
import com.shoppi.data.cloud.CloudImportResult
import com.shoppi.data.cloud.CloudImportSummary
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.CloudProfileDto
import com.shoppi.data.cloud.CloudReconciliation
import com.shoppi.data.cloud.ImportTarget
import com.shoppi.data.cloud.MappedImport
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** M22 Task 6: Compose UI states against a fake VM seam (LoginScreenTest precedent). */
@RunWith(AndroidJUnit4::class)
class CloudSignInScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var signInOutcome: CloudAuthOutcome = signedIn()
    private var signInCalls = 0
    private var chooseLocalCalls = 0
    private var dismissCalls = 0
    private var finishedCalls = 0
    // M22 T8: Google button gating + fake token provider (no real account).
    private var googleAvailable = false
    private var googleIdTokenCalls = 0
    private lateinit var vm: CloudViewModel

    @Before
    fun setUp() {
        signInOutcome = signedIn()
        signInCalls = 0
        chooseLocalCalls = 0
        dismissCalls = 0
        finishedCalls = 0
        googleAvailable = false
        googleIdTokenCalls = 0
        vm = newViewModel(ImportTarget.FIRST_RUN)
    }

    private fun setContent() {
        composeRule.setContent {
            ShoppiTheme {
                CloudFlowRoute(
                    viewModel = vm,
                    target = ImportTarget.FIRST_RUN,
                    onFinished = { finishedCalls++ },
                    onDismiss = { dismissCalls++ },
                    onChooseLocal = { chooseLocalCalls++ },
                )
            }
        }
    }

    @Test
    fun modeChoiceShowsBothCardsAndCloudNavigatesToSignIn() {
        setContent()

        composeRule.onNodeWithText("This tablet only").assertIsDisplayed()
        composeRule.onNodeWithText("Sign in to Shoppi Cloud").assertIsDisplayed()
        composeRule.onNodeWithTag("localModeButton").performClick()
        assertEquals(1, chooseLocalCalls)

        composeRule.onNodeWithTag("cloudModeButton").performClick()
        composeRule.onNodeWithTag("cloudEmailField").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudPasswordField").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudSignInButton").assertIsDisplayed()
    }

    @Test
    fun signInFormSubmitsAndShowsGenericError() {
        signInOutcome = CloudAuthOutcome.InvalidCredentials
        setContent()
        composeRule.onNodeWithTag("cloudModeButton").performClick()
        composeRule.onNodeWithTag("cloudEmailField").performTextInput("wrong@example.invalid")
        composeRule.onNodeWithTag("cloudPasswordField").performTextInput("wrong-pass")

        composeRule.onNodeWithTag("cloudSignInButton").performClick()
        composeRule.waitForIdle()

        assertEquals(1, signInCalls)
        val politeError = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        composeRule.onNodeWithTag("cloudSignInError").assertIsDisplayed().assert(politeError)
        composeRule.onAllNodes(politeError, useUnmergedTree = true).assertCountEquals(1)
        composeRule.onNodeWithText("Invalid email or password.").assertIsDisplayed()
    }

    @Test
    fun offlineStateShowsLocalEscape() {
        signInOutcome = CloudAuthOutcome.NetworkError
        setContent()
        composeRule.onNodeWithTag("cloudModeButton").performClick()
        composeRule.onNodeWithTag("cloudEmailField").performTextInput("owner@example.invalid")
        composeRule.onNodeWithTag("cloudPasswordField").performTextInput("cloud-pass")
        composeRule.onNodeWithTag("cloudSignInButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cloudOfflineMessage").assertIsDisplayed()
        composeRule.onNodeWithTag("localEscapeButton").assertIsDisplayed()
        composeRule.onNodeWithText("No connection").assertIsDisplayed()
    }

    @Test
    fun dataFoundShowsTitleCountsAndDownloadAction() {
        setContent()
        composeRule.onNodeWithTag("cloudModeButton").performClick()
        composeRule.onNodeWithTag("cloudEmailField").performTextInput("owner@example.invalid")
        composeRule.onNodeWithTag("cloudPasswordField").performTextInput("cloud-pass")
        composeRule.onNodeWithTag("cloudSignInButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dataFoundTitle").assertIsDisplayed()
        composeRule.onNodeWithText("Data found on the cloud").assertIsDisplayed()
        composeRule.onNodeWithTag("dataFoundCounts").assertIsDisplayed()
        composeRule.onNodeWithTag("dataFoundCounts").assertTextContains("2 items", substring = true)
        composeRule.onNodeWithTag("dataFoundCounts").assertTextContains("4 invoices", substring = true)
        composeRule.onNodeWithTag("downloadButton").assertIsDisplayed()
        composeRule.onNodeWithText("Download to this tablet").assertIsDisplayed()

        composeRule.onNodeWithTag("downloadButton").performClick()
        composeRule.onNodeWithTag("unlockPasswordField").assertIsDisplayed()
        composeRule.onNodeWithTag("unlockConfirmField").assertIsDisplayed()
        composeRule.onNodeWithTag("unlockSubmitButton").assertIsDisplayed()
    }

    @Test
    fun googleButtonIsHiddenWhenWebClientIdIsBlank() {
        setContent()
        composeRule.onNodeWithTag("cloudModeButton").performClick()

        composeRule.onNodeWithTag("cloudEmailField").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudGoogleSignInButton").assertDoesNotExist()
    }

    @Test
    fun configuredGoogleButtonSendsEventAndCancellationStaysOnSignIn() {
        googleAvailable = true
        vm = newViewModel(ImportTarget.FIRST_RUN)
        setContent()
        composeRule.onNodeWithTag("cloudModeButton").performClick()

        composeRule.onNodeWithTag("cloudGoogleSignInButton").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudGoogleSignInButton").performClick()
        composeRule.waitForIdle()

        assertEquals(1, googleIdTokenCalls)
        composeRule.onNodeWithTag("cloudEmailField").assertIsDisplayed()
        composeRule.onNodeWithTag("cloudSignInError").assertDoesNotExist()
        assertEquals(0, signInCalls)
    }

    @Test
    fun downloadProgressChangesFromUnknownToKnownWithoutLosingItsLabel() {
        val state = mutableStateOf(CloudUiState(step = CloudStep.Downloading))
        composeRule.setContent {
            ShoppiTheme { DownloadingScreen(state.value) }
        }
        val indicator = composeRule.onNodeWithTag("cloudDownloadProgress")
        indicator.assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo.Indeterminate,
        ))
        indicator.assertTextContains("Preparing your store…")
        composeRule.runOnIdle {
            state.value = state.value.copy(progress = CloudDownloadProgress("Items", 3, 4))
        }
        indicator.assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo(0.75f, 0f..1f),
        ))
        indicator.assertTextContains("Items: 3 / 4")
    }

    private fun newViewModel(target: ImportTarget): CloudViewModel {
        val clock = object : Clock {
            override fun nowMillis(): Long = 1_764_000_000_000L
        }
        val counts = CloudCounts(2, 3, 4, 0, 0, 0)
        val download = CloudDownload(
            company = CloudCompanyDto(id = COMPANY_ID, name = "Synthetic Store"),
            profiles = listOf(
                CloudProfileDto(id = SIGNER_ID, username = "signer", email = "signer@example.invalid", role = "admin"),
            ),
            categories = emptyList(),
            companyPresets = emptyList(),
            customPresets = emptyList(),
            parties = emptyList(),
            items = emptyList(),
            counts = counts,
        )
        val master = CloudImportMapper.mapMaster(download, SIGNER_ID, "fake-hash", { "random-hash" }, clock.nowMillis())
        val mapped = MappedImport(
            master,
            CloudImportMapper.mapFinancial(download, master, clock.nowMillis()),
            CloudReconciliation.deriveFromDownload(download),
        )
        return CloudViewModel(
            target = target,
            clock = clock,
            signIn = { _, _ ->
                signInCalls++
                signInOutcome
            },
            signOut = {},
            fetchCounts = { counts },
            download = { _, _ -> download },
            hash = { "fake-hash" },
            randomUserPasswordHash = { "random-hash" },
            map = { _, _, _, _ -> mapped },
            importStore = { _, _, _ ->
                CloudImportResult.Success(
                    CloudImportSummary(COMPANY_ID, counts, 0, 0, 0, 0, 0),
                )
            },
            googleIdTokenProvider = object : GoogleIdTokenProvider {
                override suspend fun requestIdToken(uiContext: GoogleSignInUiContext): String? {
                    googleIdTokenCalls++
                    return null // cancelled picker; no account is ever used here
                }
            },
            signInWithGoogle = { _ -> signInOutcome },
            googleAvailable = googleAvailable,
        )
    }

    private fun signedIn() = CloudAuthOutcome.SignedIn(
        profile = CloudProfile(
            authUserId = SIGNER_ID,
            companyId = COMPANY_ID,
            username = "signer",
            email = "signer@example.invalid",
            fullName = "Synthetic Owner",
            role = "admin",
        ),
        company = CloudCompanySnapshot(
            id = COMPANY_ID,
            name = "Synthetic Store",
            status = "active",
            onboardingCompletedAtEpochMs = null,
            shopType = "retail",
        ),
    )

    private companion object {
        const val SIGNER_ID = "signer-1"
        const val COMPANY_ID = "synthetic-company"
    }
}
