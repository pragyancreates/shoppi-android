package com.shoppi.app.shell

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.WallClock
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicInteger

/**
 * C9 contract (1): ShoppiShell must host exactly one NavHost. Changing
 * the width from compact to expanded changes the chrome (drawer →
 * sidebar/rail) but must keep the current destination and its nav
 * back-stack entry alive; a fresh NavHost per width branch resets to
 * Dashboard and recreates every screen ViewModel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w400dp-h800dp")
class ShoppiShellAdaptiveTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun widthCrossingKeepsCurrentDestinationAndNavHostEntry() {
        val widthDp = mutableIntStateOf(400)
        val hostEntries = AtomicInteger(0)
        val sessionManager = SessionManager(WallClock).apply { unlock("user-admin") }
        val viewModel = ShellViewModel(
            sessionManager = sessionManager,
            loadRole = { Role.ADMIN },
        )

        compose.setContent {
            ShoppiTheme {
                Box(Modifier.requiredSize(widthDp.intValue.dp, 800.dp)) {
                    ShoppiShell(
                        viewModel = viewModel,
                        onLock = {},
                        catalogContent = { _, _, _ ->
                            // remember is scoped to the NavHost destination
                            // entry: a second value means the entry was recreated.
                            val entry = remember { hostEntries.incrementAndGet() }
                            Text("CATALOG HOST")
                            Text("HOST ENTRY $entry")
                        },
                    )
                }
            }
        }
        settle()

        // Compact bottom bar navigates to Stock Catalog.
        compose.onNodeWithText("Stock").assertIsDisplayed()
        compose.onNodeWithText("Stock").performClick()
        compose.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        compose.onNodeWithText("HOST ENTRY 1").assertIsDisplayed()

        // Cross the expanded breakpoint: the shell chrome changes, but
        // the same NavHost entry (and its back stack) must survive.
        compose.runOnIdle { widthDp.intValue = 1000 }
        settle()

        compose.onNodeWithText("CATALOG HOST").assertIsDisplayed()
        compose.onNodeWithText("HOST ENTRY 1").assertIsDisplayed()
        assertThat(hostEntries.get()).isEqualTo(1)
    }

    /**
     * The modal drawer wraps every width so the NavHost keeps its composition
     * identity, but its content is composed only at compact width. If the
     * drawer is left Open while crossing to expanded, the scrim survives with
     * no drawer content behind it and swallows every shell interaction (its
     * onClose is a no-op when gestures are disabled). Leaving compact must
     * close/snap the drawer; returning must start closed.
     */
    @Test
    fun widthCrossingWithOpenDrawerDoesNotTrapShell() {
        val widthDp = mutableIntStateOf(400)
        val sessionManager = SessionManager(WallClock).apply { unlock("user-admin") }
        val viewModel = ShellViewModel(
            sessionManager = sessionManager,
            loadRole = { Role.ADMIN },
        )
        compose.setContent {
            ShoppiTheme {
                Box(Modifier.requiredSize(widthDp.intValue.dp, 800.dp)) {
                    ShoppiShell(
                        viewModel = viewModel,
                        onLock = {},
                        catalogContent = { _, _, _ -> Text("CATALOG HOST") },
                    )
                }
            }
        }
        settle()

        // Compact bottom bar "More" opens the modal drawer; "Shoppi" is the
        // compact drawer title (the expanded sidebar is not composed yet).
        compose.onNodeWithText("More").performClick()
        settle()
        compose.onNodeWithText("Shoppi").assertIsDisplayed()

        // Widen past the compact breakpoint while the drawer is still open.
        compose.runOnIdle { widthDp.intValue = 1000 }
        settle()

        // No full-screen scrim may survive with the drawer content unmounted:
        // M3's scrim is a clickable Canvas that fills the whole drawer host,
        // and its onClose is a no-op while gestures are disabled — so an
        // open scrim here swallows every shell interaction.
        val blockingScrims = compose.onAllNodes(hasClickAction(), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .filter { it.boundsInRoot.width >= 900f && it.boundsInRoot.height >= 700f }
        assertThat(blockingScrims).isEmpty()

        // Returning to compact must start closed.
        compose.runOnIdle { widthDp.intValue = 400 }
        settle()
        // The drawer content is still composed when closed (M3 lays it out
        // off-screen), so assert it is not DISPLAYED rather than absent.
        compose.onNodeWithText("Shoppi").assertIsNotDisplayed()
    }

    /**
     * R1: the settled-open pin above crosses AFTER the open animation finishes.
     * A real rotation can land mid-animation, when M3's isOpen (settled value)
     * is still Closed and a guarded snap would skip; the in-flight open() then
     * settles Open against the expanded-width placeholder and re-installs the
     * scrim. Cross immediately after the More tap, with no settle in between.
     */
    @Test
    fun widthCrossingMidDrawerAnimationDoesNotTrapShell() {
        val widthDp = mutableIntStateOf(400)
        val sessionManager = SessionManager(WallClock).apply { unlock("user-admin") }
        val viewModel = ShellViewModel(
            sessionManager = sessionManager,
            loadRole = { Role.ADMIN },
        )
        compose.setContent {
            ShoppiTheme {
                Box(Modifier.requiredSize(widthDp.intValue.dp, 800.dp)) {
                    ShoppiShell(
                        viewModel = viewModel,
                        onLock = {},
                        catalogContent = { _, _, _ -> Text("CATALOG HOST") },
                    )
                }
            }
        }
        settle()

        compose.onNodeWithText("More").performClick()
        // Deliberately no settle(): the drawer open() coroutine is still in
        // flight while the width leaves compact.
        widthDp.intValue = 1000
        settle()

        val blockingScrims = compose.onAllNodes(hasClickAction(), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .filter { it.boundsInRoot.width >= 900f && it.boundsInRoot.height >= 700f }
        assertThat(blockingScrims).isEmpty()

        widthDp.intValue = 400
        settle()
        compose.onNodeWithText("Shoppi").assertIsNotDisplayed()
    }

    @Test
    fun shellDisposalAndRecompositionTakesSeedsOnlyOnce() {
        // Mirrors the lock -> unlock path: HomeShell is disposed and
        // recomposed while MainActivity (and its holder) stay alive.
        val holder = DeepLinkSeedHolder(
            LaunchDeepLinkSeeds(catalogRequest = CatalogOpenRequest(newItem = true)),
        )
        val deliveries = mutableListOf<LaunchDeepLinkSeeds>()
        val hostShown = mutableStateOf(true)
        compose.setContent {
            if (hostShown.value) SeedTakingHost(holder) { deliveries += it }
        }
        settle()

        compose.runOnIdle { hostShown.value = false } // lock: shell leaves composition
        settle()
        compose.runOnIdle { hostShown.value = true } // unlock: recomposes with same holder
        settle()

        assertThat(deliveries).hasSize(1)
        assertThat(deliveries.single().catalogRequest?.newItem).isTrue()
    }

    @Composable
    private fun SeedTakingHost(
        holder: DeepLinkSeedHolder,
        onTake: (LaunchDeepLinkSeeds) -> Unit,
    ) {
        val seeds = remember(holder) { holder.takeOnce() }
        LaunchedEffect(seeds) { if (seeds != null) onTake(seeds) }
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }
}
