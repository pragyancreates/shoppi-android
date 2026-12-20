package com.shoppi.app

import android.os.Looper
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.auth.LoginScreen
import com.shoppi.feature.auth.LoginUiState
import com.shoppi.feature.onboarding.OnboardingEvent
import com.shoppi.feature.onboarding.OnboardingRestoreState
import com.shoppi.feature.onboarding.OnboardingScreen
import com.shoppi.feature.onboarding.OnboardingStep
import com.shoppi.feature.onboarding.OnboardingUiState
import com.shoppi.feature.settings.BackupUiState
import com.shoppi.feature.settings.SettingsAccess
import com.shoppi.feature.settings.SettingsEvent
import com.shoppi.feature.settings.SettingsSaveState
import com.shoppi.feature.settings.SettingsScreen
import com.shoppi.feature.settings.SettingsTab
import com.shoppi.feature.settings.SettingsUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * D7 rollout pins (auth / onboarding / settings). Colour roles, insets and
 * animation specs are not semantics-visible, so those are pinned as source
 * checks; every property an assistive-technology user can observe (live
 * region, scroll reachability, Back consumption, dialog callbacks) is pinned
 * behaviourally on the host with Robolectric + Compose.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class D7ScreenUiStateTest {

    @get:Rule
    val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    // --- Login -------------------------------------------------------------

    @Test
    @Config(sdk = [36], qualifiers = "w360dp-h320dp")
    fun login_smallHeight_scrollsToFooterAndUsesImeInsets() {
        compose.setContent {
            ShoppiTheme {
                LoginScreen(
                    state = LoginUiState(
                        identifier = "user6@example.com",
                        password = "example123x",
                        biometricAvailable = true,
                    ),
                    onEvent = {},
                )
            }
        }
        settle()
        val footer = compose.onNodeWithText("Local sign-in. Your shop data stays on this device.")
        // Short viewport: the sign-in card fits but the footer is below the fold.
        footer.assertIsNotDisplayed()
        footer.performScrollTo()
        footer.assertIsDisplayed()

        val source = locate("feature/auth/src/main/java/com/shoppi/feature/auth/LoginScreen.kt").readText()
        val authChrome = locate(
            "core/designsystem/src/main/java/com/shoppi/designsystem/components/AuthChrome.kt",
        ).readText()
        assertThat(source).contains("ShoppiAuthScaffold(")
        assertThat(authChrome).contains("verticalScroll(rememberScrollState())")
        assertThat(authChrome).contains(".imePadding()")
        assertThat(source).doesNotContain("ShoppiBrandGreen")
        assertThat(source).doesNotContain("FontWeight")
    }

    @Test
    fun login_errorAndLockout_arePoliteLiveRegions() {
        compose.setContent {
            ShoppiTheme {
                LoginScreen(
                    state = LoginUiState(
                        error = "Could not sign in. Check your details.",
                        lockedUntilMillis = System.currentTimeMillis() + 60_000L,
                    ),
                    onEvent = {},
                )
            }
        }
        settle()
        compose.onNodeWithTag("loginError").assertIsDisplayed()
        compose.onNodeWithTag("lockoutMessage").assertIsDisplayed()
        assertThat(isPoliteLiveRegion("Could not sign in. Check your details.")).isTrue()
        assertThat(isPoliteLiveRegionAtTag("lockoutMessage")).isTrue()
    }

    // --- Onboarding --------------------------------------------------------

    @Test
    fun darkOnboardingProgress_inactiveSegmentsUseSurfaceVariantRole() {
        val source = locate(
            "feature/onboarding/src/main/java/com/shoppi/feature/onboarding/OnboardingScreen.kt",
        ).readText()
        // The light-only deprecated alias must not drive dark-theme progress.
        assertThat(source).doesNotContain("ShoppiMuted")
        assertThat(source).doesNotContain("ShoppiBrandGreen")
        assertThat(source).contains("MaterialTheme.colorScheme.surfaceVariant")
        assertThat(source).contains("MaterialTheme.colorScheme.onSurfaceVariant")
        // Step changes are announced, and transitions use ShoppiMotion only.
        assertThat(source).contains("AnimatedContent")
        assertThat(source).contains("ShoppiMotion.defaultEffects<Float>()")
        assertThat(source).doesNotContain("tween(")
        // Fix round 1: working dialog uses the DS wavy loading state, and
        // both AnimatedContent sites disable the library's default size spring.
        assertThat(source).doesNotContain("CircularProgressIndicator")
        assertThat(source).contains("ShoppiLoadingState(message = \"Restoring your backup…\")")
        assertThat(source.lines().count { it.contains("using null") }).isEqualTo(2)
    }

    @Test
    fun onboarding_progressStepChange_isPoliteLiveRegion() {
        compose.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.StoreDetails),
                    onEvent = {},
                )
            }
        }
        settle()
        compose.onNodeWithTag("onboardingProgress").assertIsDisplayed()
        assertThat(isPoliteLiveRegion("Step 2 of 5: Store details")).isTrue()
    }

    @Test
    fun onboarding_backHandler_consumesBackOnNonRootStep() {
        val events = mutableListOf<OnboardingEvent>()
        compose.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.StoreDetails),
                    onEvent = { events.add(it) },
                )
            }
        }
        settle()
        compose.activity.onBackPressedDispatcher.onBackPressed()
        settle()
        assertThat(events).containsExactly(OnboardingEvent.BackPressed)
    }

    @Test
    fun onboarding_backHandler_ignoresBackOnRootStep() {
        val events = mutableListOf<OnboardingEvent>()
        compose.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(step = OnboardingStep.Welcome),
                    onEvent = { events.add(it) },
                )
            }
        }
        settle()
        compose.activity.onBackPressedDispatcher.onBackPressed()
        settle()
        assertThat(events).isEmpty()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun onboardingRestorePassphraseDialog_cancelFiresDismissOnlyOnce() {
        var dismisses = 0
        var confirms = 0
        compose.setContent {
            ShoppiTheme {
                OnboardingScreen(
                    state = OnboardingUiState(
                        step = OnboardingStep.Welcome,
                        restoreState = OnboardingRestoreState.Passphrase(File("backup.zip"), null),
                    ),
                    onEvent = { event ->
                        when (event) {
                            OnboardingEvent.RestoreDismissed -> dismisses++
                            is OnboardingEvent.RestorePassphraseConfirmed -> confirms++
                            else -> Unit
                        }
                    },
                )
            }
        }
        settle()
        compose.onNodeWithTag("onboardingRestorePassphraseDialog").assertIsDisplayed()
        assertThat(isPoliteLiveRegion("Enter the passphrase for this backup.")).isTrue()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        assertThat(dismisses).isEqualTo(1)
        assertThat(confirms).isEqualTo(0)
    }

    // --- Settings ----------------------------------------------------------

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun settings_readyContent_isCenteredWithinMaxContentWidth() {
        compose.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = SettingsUiState(access = SettingsAccess.Ready),
                    onEvent = {},
                )
            }
        }
        settle()
        val content = compose.onNodeWithTag("settingsContent").getBoundsInRoot()
        val root = compose.onRoot().getBoundsInRoot()
        val contentWidth = content.right.value - content.left.value
        val rootWidth = root.right.value - root.left.value
        assertThat(contentWidth).isAtMost(840f)
        assertThat(contentWidth).isGreaterThan(0f)
        assertThat(content.left.value).isEqualTo((rootWidth - contentWidth) / 2f)
    }

    @Test
    fun settings_saveSnackbar_isPoliteLiveRegion() {
        compose.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = SettingsUiState(
                        access = SettingsAccess.Ready,
                        activeTab = SettingsTab.ShopOwner,
                        saveState = SettingsSaveState.Saved,
                    ),
                    onEvent = {},
                )
            }
        }
        settle()
        assertThat(isPoliteLiveRegion("Shop details saved.")).isTrue()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun settings_backupExportDialog_cancelFiresDismissOnlyOnce() {
        var dismisses = 0
        compose.setContent {
            ShoppiTheme {
                SettingsScreen(
                    state = SettingsUiState(
                        access = SettingsAccess.Ready,
                        activeTab = SettingsTab.System,
                        backupState = BackupUiState.ExportPassphrase(error = null),
                    ),
                    onEvent = { event ->
                        if (event == SettingsEvent.BackupDismissed) dismisses++
                    },
                )
            }
        }
        settle()
        compose.onNodeWithTag("backupExportDialog").assertIsDisplayed()
        assertThat(isPoliteLiveRegionAtTag("backupExportDialog")).isTrue()
        compose.onNodeWithText("Cancel").performClick()
        settle()
        assertThat(dismisses).isEqualTo(1)
    }

    @Test
    fun settingsTabsAndDialogs_useDsWiringOnly() {
        val settings = locate(
            "feature/settings/src/main/java/com/shoppi/feature/settings/SettingsScreen.kt",
        ).readText()
        assertThat(settings).contains("widthIn(max = 840.dp)")
        assertThat(settings).contains("AnimatedContent")
        assertThat(settings).contains("ShoppiMotion.defaultEffects<Float>()")
        assertThat(settings).contains("liveRegion = LiveRegionMode.Polite")
        assertThat(settings).contains("using null")

        val system = locate(
            "feature/settings/src/main/java/com/shoppi/feature/settings/sections/SystemSection.kt",
        ).readText()
        assertThat(system).doesNotContain("import androidx.compose.material3.AlertDialog")
        assertThat(system).doesNotContain("import androidx.compose.material3.IconButton")
        assertThat(system.lines().count { it.trimStart().startsWith("ShoppiAlertDialog(") }).isEqualTo(5)
        assertThat(system).doesNotContain("FontWeight")
        // Fix round 1: no raw spinner in either working dialog; the DS wavy
        // loading state preserves indeterminate progress semantics + copy.
        assertThat(system).doesNotContain("CircularProgressIndicator")
        assertThat(system.lines().count { it.contains("ShoppiLoadingState(message =") }).isEqualTo(2)

        val onboarding = locate(
            "feature/onboarding/src/main/java/com/shoppi/feature/onboarding/OnboardingScreen.kt",
        ).readText()
        assertThat(onboarding).doesNotContain("CircularProgressIndicator")
    }

    /** Walks up from the text node: a live-region modifier can sit on an ancestor. */
    private fun isPoliteLiveRegion(text: String): Boolean {
        var node: SemanticsNode? = compose.onNodeWithText(text).fetchSemanticsNode()
        return hasPoliteAncestor(node)
    }

    /** Same walk starting from a tagged node (dialog roots carry test tags). */
    private fun isPoliteLiveRegionAtTag(tag: String): Boolean {
        var node: SemanticsNode? = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return hasPoliteAncestor(node)
    }

    private fun hasPoliteAncestor(start: SemanticsNode?): Boolean {
        var node = start
        while (node != null) {
            if (node.config.contains(SemanticsProperties.LiveRegion)) {
                return node.config[SemanticsProperties.LiveRegion] == LiveRegionMode.Polite
            }
            node = node.parent
        }
        return false
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun locate(relative: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: error("Cannot locate $relative")
        }
        error("Cannot locate $relative from ${System.getProperty("user.dir") ?: "."}")
    }
}
