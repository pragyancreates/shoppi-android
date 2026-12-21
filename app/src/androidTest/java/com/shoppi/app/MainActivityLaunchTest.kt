package com.shoppi.app

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.di.AppGraph
import com.shoppi.app.di.AppStartState
import com.shoppi.data.auth.SessionState
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.StockItemEntity
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class MainActivityLaunchTest {

    @Test
    fun launchReachesRoutingStateAndRetainsSameGraphAcrossRecreate() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val firstGraph = awaitRoutingGraph(scenario)

            assertThat(firstGraph).isNotNull()
            assertThat(firstGraph.sessionManager).isNotNull()

            scenario.recreate()

            val secondGraph = awaitRoutingGraph(scenario)
            assertThat(secondGraph).isSameInstanceAs(firstGraph)
            assertThat(secondGraph.sessionManager).isSameInstanceAs(firstGraph.sessionManager)
        } finally {
            scenario.close()
        }
    }

    private fun awaitRoutingGraph(
        scenario: ActivityScenario<MainActivity>,
    ): com.shoppi.app.di.AppGraph {
        val graphRef = AtomicReference<com.shoppi.app.di.AppGraph?>()
        val stateRef = AtomicReference<AppStartState>(AppStartState.Loading)
        val deadlineNanos = System.nanoTime() + ROUTING_TIMEOUT_NANOS
        while (System.nanoTime() < deadlineNanos) {
            scenario.onActivity { activity ->
                graphRef.set(activity.appGraph)
                stateRef.set(activity.currentStartState)
            }
            val graph = graphRef.get()
            if (graph != null && stateRef.get() != AppStartState.Loading) {
                return graph
            }
            Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        throw AssertionError(
            "MainActivity did not reach a routing state within timeout; " +
                "last state=${stateRef.get()}, graph=${graphRef.get()}",
        )
    }

    private companion object {
        const val POLL_INTERVAL_MILLIS = 100L
        val ROUTING_TIMEOUT_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(15)
    }
}

/**
 * Task 3 (Plan 04 / M5): unlocked sessions must reach the app shell
 * (Task 2 [com.shoppi.app.shell.ShoppiShell]) instead of the M4 home
 * placeholder, Lock from the profile menu must return to the M4
 * Login start state, and an unlocked session whose user row is
 * missing must fail closed to Login. Seeding goes through the
 * activity graph (the existing harness accessor); recreate re-runs
 * the retained-graph bootstrap so the seeded onboarding completion
 * is re-read exactly as on a cold start.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityShellLaunchTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun unlockedSessionReachesShellDashboardWithDisplayName() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Shell Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        awaitDashboardDisplayed()
        // M21 gate fix: the dashboard greeting itself must carry the
        // persisted display name from the first dashboard composition
        // (never the "there" fallback). The user menu alone is not
        // enough: previously the menu loaded the name asynchronously
        // while the greeting was already stuck on "there".
        composeRule.waitUntil(timeoutMillis = ROUTING_TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithText("Shell Admin", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Shell Admin", substring = true).assertIsDisplayed()
        composeRule.onAllNodesWithText(", there.", substring = true)
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
        composeRule.onNodeWithContentDescription("User menu").performClick()
        // The display name loads asynchronously from the user row;
        // wait for the menu to show it rather than racing the load.
        composeRule.waitUntil(timeoutMillis = ROUTING_TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithText("Shell Admin").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Shell Admin").assertIsDisplayed()
    }

    @Test
    fun lockFromProfileReturnsToLogin() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Lock Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()
        awaitDashboardDisplayed()

        composeRule.onNodeWithContentDescription("User menu").performClick()
        composeRule.onNodeWithText("Lock now").performClick()

        val deadlineNanos = System.nanoTime() + ROUTING_TIMEOUT_NANOS
        var locked = false
        while (System.nanoTime() < deadlineNanos && !locked) {
            runCatching { composeRule.waitForIdle() }
            locked = runCatching {
                currentActivity().currentStartState == AppStartState.Login &&
                    graph.sessionManager.state.value == SessionState.Locked
            }.getOrDefault(false)
            if (!locked) Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        assertThat(locked).isTrue()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(DASHBOARD_PLACEHOLDER_TEXT)
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
    }

    @Test
    fun lockFromProfileKeepsRememberedUser() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Keep Admin")
        }
        runBlocking { graph.rememberUserId(userId) }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()
        awaitDashboardDisplayed()

        composeRule.onNodeWithContentDescription("User menu").performClick()
        composeRule.onNodeWithText("Lock now").performClick()

        val deadlineNanos = System.nanoTime() + ROUTING_TIMEOUT_NANOS
        var locked = false
        while (System.nanoTime() < deadlineNanos && !locked) {
            runCatching { composeRule.waitForIdle() }
            locked = runCatching {
                currentActivity().currentStartState == AppStartState.Login &&
                    graph.sessionManager.state.value == SessionState.Locked
            }.getOrDefault(false)
            if (!locked) Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        assertThat(locked).isTrue()
        // Profile-menu Lock only locks the session; biometric quick-unlock
        // stays armed (distinct from System sign-out, which forgets).
        assertThat(runBlocking { graph.lastUserId() }).isEqualTo(userId)
    }

    @Test
    fun unlockedSessionWithMissingUserRowFailsClosedToLogin() {
        val graph = awaitRoutingGraph()
        runBlocking {
            graph.init()
            seedCompletedCompany(graph)
        }
        graph.sessionManager.unlock("ghost-" + System.nanoTime())
        composeRule.activityRule.scenario.recreate()

        val deadlineNanos = System.nanoTime() + ROUTING_TIMEOUT_NANOS
        var locked = false
        var lastObserved = "never polled"
        while (System.nanoTime() < deadlineNanos && !locked) {
            // Pump the compose frame clock: under the v1 compose rule
            // recomposition (and the gate's LaunchedEffect) only
            // advances when idle is explicitly awaited, unlike the
            // waitUntil-based polls in the other tests.
            runCatching { composeRule.waitForIdle() }
            locked = runCatching {
                val startState = currentActivity().currentStartState
                val session = graph.sessionManager.state.value
                lastObserved = "startState=$startState session=$session"
                startState == AppStartState.Login && session == SessionState.Locked
            }.getOrDefault(false)
            if (!locked) Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        com.google.common.truth.Truth.assertWithMessage(
            "missing-user session must lock to Login; last: $lastObserved",
        ).that(locked).isTrue()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(DASHBOARD_PLACEHOLDER_TEXT)
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
    }

    // The scenario's current activity: after recreate() the compose
    // rule's activity can still describe the destroyed instance,
    // whose start-state flow is frozen, so polls go through the
    // scenario every iteration. The graph itself is retained across
    // recreation, so session assertions use the captured reference.
    private fun currentActivity(): MainActivity {
        val ref = AtomicReference<MainActivity?>()
        composeRule.activityRule.scenario.onActivity { ref.set(it) }
        return ref.get() ?: throw IllegalStateException("MainActivity not launched")
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + ROUTING_TIMEOUT_NANOS
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = currentActivity()
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return currentActivity().appGraph!!
            Thread.sleep(POLL_INTERVAL_MILLIS)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private fun awaitDashboardDisplayed() {
        // M18 Task 8: production wires the real dashboard host, so
        // the landing signal is the dashboard greeting subline (web
        // copy, rendered on every dashboard state) and the former
        // placeholder copy must never appear.
        composeRule.waitUntil(timeoutMillis = ROUTING_TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithText(DASHBOARD_GREETING_SUBLINE)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(DASHBOARD_GREETING_SUBLINE).assertIsDisplayed()
        composeRule.onAllNodesWithText(DASHBOARD_PLACEHOLDER_TEXT)
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
    }

    private companion object {
        const val DASHBOARD_PLACEHOLDER_TEXT =
            "Today's totals, low-stock alerts and recent activity will appear here."
        const val DASHBOARD_GREETING_SUBLINE = "Here is your live inventory status."
        const val POLL_INTERVAL_MILLIS = 100L
        val ROUTING_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(15)
        val ROUTING_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(15)
    }
}

/**
 * Task 3 deep-link gate: an inventor opening shoppi://settings must
 * land on Dashboard with Settings never rendered. The admin control
 * class below proves the same intent really routes when the role
 * allows it, so the inventor result cannot pass by the deep link
 * being ignored.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityInventorSettingsDeepLinkTest {

    @get:Rule
    val composeRule = deepLinkRule(SETTINGS_URI)

    @Test
    fun inventorSettingsDeepLinkLandsOnDashboardWithoutSettings() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "inventor", displayName = "Deep Inventor")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        // M18 Task 8: the gated redirect lands on the real dashboard
        // host (greeting subline), never the retired placeholder.
        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithText(DASHBOARD_GREETING_SUBLINE)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(DASHBOARD_GREETING_SUBLINE).assertIsDisplayed()
        composeRule.onAllNodesWithText(DASHBOARD_PLACEHOLDER_TEXT)
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
        composeRule.onAllNodesWithText(SETTINGS_PLACEHOLDER_TEXT)
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
        composeRule.onAllNodesWithText("Settings")
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val SETTINGS_URI = "shoppi://settings"
        const val DASHBOARD_PLACEHOLDER_TEXT =
            "Today's totals, low-stock alerts and recent activity will appear here."
        const val DASHBOARD_GREETING_SUBLINE = "Here is your live inventory status."
        const val SETTINGS_PLACEHOLDER_TEXT =
            "Company settings, users and preferences will be managed here."
    }
}

/** Positive control for the inventor deep-link test above. */
@RunWith(AndroidJUnit4::class)
class MainActivityAdminSettingsDeepLinkTest {

    @get:Rule
    val composeRule = deepLinkRule(SETTINGS_URI)

    @Test
    fun adminSettingsDeepLinkShowsSettings() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Deep Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        // Real settings screen (Plan 06 Task 7): the Shop Owner tab
        // renders seeded from the stored company instead of the
        // former placeholder text. The preview sits below the fold
        // in the scrollable form, so it is asserted to exist while
        // the visible heading/fields are asserted displayed.
        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithText("Shop Owner & Seller Profile")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Shop Owner & Seller Profile").assertIsDisplayed()
        composeRule.onNodeWithTag("storeNameField").assertIsDisplayed()
        composeRule.onNodeWithTag("sellerPreviewName").assertExists()
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val SETTINGS_URI = "shoppi://settings"
    }
}

/**
 * Finding 2 positive control, updated for Task 12: the inventor
 * holds CREATE_ITEM, so the legacy shoppi://new-item deep link
 * lands on the Stock Catalog destination with the create form
 * open on the blank preset picker (NewItemPlaceholder retired).
 * The deny branch (a role without CREATE_ITEM) cannot occur with
 * the current Role enum and is pinned at unit level in
 * ShellDestinationsTest instead of faked here.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityInventorNewItemDeepLinkTest {

    @get:Rule
    val composeRule = deepLinkRule(NEW_ITEM_URI)

    @Test
    fun inventorNewItemDeepLinkOpensBlankPresetPicker() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "inventor", displayName = "Item Inventor")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("presetPickerSearch")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("What are you adding?").assertIsDisplayed()
        composeRule.onAllNodesWithText(NEW_ITEM_PLACEHOLDER_TEXT)
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
    }

    // C9 fix round 2 (device, DEFERRED under the no-phone override):
    // observable effect pins, not the internal delivery flag. The form
    // is first dismissed through its REAL back-press affordance: a
    // semantics click on the bottom bar would bypass the modal sheet
    // and leave formOpen=true, which saveState/restoreState would then
    // legitimately restore after recreate (not a seed replay).
    @Test
    fun rotationDoesNotReplayConsumedNewItemSeed() {
        val (graph, userId) = seedC9User()
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()
        awaitFormPicker()

        dismissFormSheet()
        // Navigate away only after dismissal: the saved state for the
        // Catalog entry now holds formOpen=false, so restoreState on
        // return cannot reopen the form. This pins the saved/dismissed
        // state path in addition to seed consumption.
        awaitShellChrome()
        // Disambiguate the clickable bottom-bar Dashboard tab from the
        // top-bar title and the off-screen closed-drawer entry (all carry
        // the same text in the merged semantics tree).
        composeRule.onAllNodesWithText("Dashboard")
            .filter(hasClickAction())
            .onFirst()
            .performClick()
        composeRule.waitForIdle()

        composeRule.activityRule.scenario.recreate()
        awaitShellChrome()
        composeRule.onNodeWithText("Stock").performClick()
        assertPickerDoesNotAppear()
    }

    @Test
    fun lockUnlockWithoutRecreateDoesNotReplayConsumedNewItemSeed() {
        val (graph, userId) = seedC9User()
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()
        awaitFormPicker()

        dismissFormSheet()
        awaitShellChrome()
        // Same disambiguation as the rotation test above: the clickable
        // bottom-bar Dashboard tab, not the top-bar title/drawer entry.
        composeRule.onAllNodesWithText("Dashboard")
            .filter(hasClickAction())
            .onFirst()
            .performClick()
        composeRule.waitForIdle()

        // Plain lock -> unlock: no Activity.recreate(), so only the
        // activity-scoped one-shot holder can prevent a replay.
        graph.sessionManager.lock()
        awaitStartState(AppStartState.Login)
        graph.sessionManager.unlock(userId)
        awaitShellChrome()
        composeRule.onNodeWithText("Stock").performClick()
        assertPickerDoesNotAppear()
    }

    private fun seedC9User(): Pair<AppGraph, String> {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "C9 Deep Link")
        }
        return graph to userId
    }

    private fun awaitFormPicker() {
        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("presetPickerSearch").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun dismissFormSheet() {
        // Real dismiss affordance: ModalBottomSheet registers with the
        // Activity's OnBackPressedDispatcher (PredictiveBackHandler ->
        // BackHandler), not the Compose focus-tree key path. Dispatch
        // back through the Activity, as LedgersNavHostTest does.
        composeRule.activityRule.scenario.onActivity {
            it.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("itemFormSheet").fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag("presetPickerSearch")
                    .fetchSemanticsNodes().isEmpty()
        }
    }

    private fun assertPickerDoesNotAppear() {
        // Positive load-complete marker: the catalog counts header is
        // rendered only after visibleCount resolves from the DB/Paging
        // load, so we are not asserting during a loading placeholder.
        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("catalogCountsText")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // waitForIdle does not track IO-backed form loads. Give a real
        // replay a generous bounded window to reach the picker before
        // asserting absence; a timeout means "did not appear".
        val replayed = runCatching {
            composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(8)) {
                composeRule.onAllNodesWithTag("presetPickerSearch")
                    .fetchSemanticsNodes().isNotEmpty()
            }
        }.isSuccess
        assertThat(replayed).isFalse()
        assertThat(composeRule.onAllNodesWithTag("itemFormSheet")
            .fetchSemanticsNodes()).isEmpty()
    }

    private fun awaitShellChrome() {
        // Bottom bar renders only after the shell's async role load;
        // waiting for it removes the assert-vs-load race.
        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithText("Stock").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitStartState(expected: AppStartState) {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            var current: AppStartState? = null
            composeRule.activityRule.scenario.onActivity { current = it.currentStartState }
            if (current == expected) return
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach $expected within 15s")
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val NEW_ITEM_URI = "shoppi://new-item"
        const val NEW_ITEM_PLACEHOLDER_TEXT =
            "Creating a new stock item arrives with Stock Catalog. No item has been created."
        // referenced above only as the retired-copy absence pin
    }
}

/**
 * Task 7 (Plan 06): the shell Settings destination renders the real
 * settings screen. Admin deep link opens the Shop Owner tab seeded
 * from the stored company, and sign-out from the System section both
 * lands on Login and forgets the remembered (biometric) user.
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySettingsWiringTest {

    @get:Rule
    val composeRule = deepLinkRule(SETTINGS_URI)

    @Test
    fun adminSettingsOpensShopOwnerTabWithSeededCompany() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedSettingsCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Settings Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithText("Shop Owner & Seller Profile")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Shop Owner & Seller Profile").assertIsDisplayed()
        composeRule.onNodeWithTag("storeNameField").assertIsDisplayed()
        composeRule.onNodeWithTag("sellerPreviewName").assertExists()
        composeRule.onNodeWithText("SETTINGS TEST COMPANY").assertExists()
    }

    @Test
    fun signOutFromSystemSectionLandsOnLoginAndClearsLastUser() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedSettingsCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Signout Admin")
        }
        runBlocking { graph.rememberUserId(userId) }
        assertThat(runBlocking { graph.lastUserId() }).isEqualTo(userId)
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithText("Shop Owner & Seller Profile")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The System tab sits past the fold in the scrollable tab row
        // at phone width; scroll it into view before clicking.
        composeRule.onAllNodesWithText("System").onFirst().performScrollTo()
        composeRule.onAllNodesWithText("System").onFirst().performClick()
        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("signOutButton")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // T7's Shoppi Cloud block pushes Sign Out below the fold at phone
        // width. Existence alone does not make the node clickable (zero
        // bounds); scroll it into view before clicking, as the System-section
        // module test does (UsersSystemSectionTest:277).
        composeRule.onNodeWithTag("signOutButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithText("Sign out")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Sign out").performClick()

        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        var signedOut = false
        while (System.nanoTime() < deadlineNanos && !signedOut) {
            runCatching { composeRule.waitForIdle() }
            signedOut = runCatching {
                composeRule.activity.currentStartState == AppStartState.Login &&
                    graph.sessionManager.state.value == SessionState.Locked &&
                    runBlocking { graph.lastUserId() } == null
            }.getOrDefault(false)
            if (!signedOut) Thread.sleep(100L)
        }
        assertThat(signedOut).isTrue()
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val SETTINGS_URI = "shoppi://settings"
    }
}

/** Task 7 tab deep link: shoppi://settings?tab=users lands on Users. */
@RunWith(AndroidJUnit4::class)
class MainActivitySettingsUsersTabDeepLinkTest {

    @get:Rule
    val composeRule = deepLinkRule(SETTINGS_USERS_URI)

    @Test
    fun adminSettingsUsersTabDeepLinkLandsOnUsers() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedSettingsCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Tab Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("usersSearchField")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("usersSearchField").assertIsDisplayed()
        composeRule.onNodeWithText("Store Team & Roles", substring = true).assertIsDisplayed()
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val SETTINGS_USERS_URI = "shoppi://settings?tab=users"
    }
}

/** Task 7 tab deep link fallback: an unknown tab lands on Shop Owner. */
@RunWith(AndroidJUnit4::class)
class MainActivitySettingsInvalidTabDeepLinkTest {

    @get:Rule
    val composeRule = deepLinkRule(SETTINGS_INVALID_TAB_URI)

    @Test
    fun adminSettingsInvalidTabDeepLinkLandsOnShopOwner() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedSettingsCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Invalid Tab Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithText("Shop Owner & Seller Profile")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Shop Owner & Seller Profile").assertIsDisplayed()
        composeRule.onNodeWithTag("sellerPreviewName").assertExists()
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val SETTINGS_INVALID_TAB_URI = "shoppi://settings?tab=bogus"
    }
}

/**
 * Task 12 deep link: shoppi://stock-catalog?newItem=true&preset=
 * <key> opens the catalog with the create form on the preselected
 * preset's details step (web parity for the dashboard quick-add).
 */
@RunWith(AndroidJUnit4::class)
class MainActivityCatalogPresetDeepLinkTest {

    @get:Rule
    val composeRule = deepLinkRule(PRESET_URI)

    @Test
    fun adminCatalogPresetDeepLinkOpensPreselectedForm() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Preset Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("nameField")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Add Television").assertIsDisplayed()
        composeRule.onNodeWithTag("nameField").assertIsDisplayed()
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val PRESET_URI = "shoppi://stock-catalog?newItem=true&preset=television"
    }
}

/**
 * Task 12 deep link: an unknown preset key opens the blank picker
 * (no crash, no details for an unresolved preset).
 */
@RunWith(AndroidJUnit4::class)
class MainActivityCatalogUnknownPresetDeepLinkTest {

    @get:Rule
    val composeRule = deepLinkRule(UNKNOWN_PRESET_URI)

    @Test
    fun adminCatalogUnknownPresetDeepLinkOpensBlankPicker() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedUser(graph, companyId, role = "admin", displayName = "Unknown Preset Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("presetPickerSearch")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("What are you adding?").assertIsDisplayed()
        composeRule.onAllNodesWithTag("nameField")
            .fetchSemanticsNodes().isEmpty().let { assertThat(it).isTrue() }
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val UNKNOWN_PRESET_URI = "shoppi://stock-catalog?newItem=true&preset=no_such_preset_xyz"
    }
}

/**
 * Task 12 deep link: shoppi://stock-catalog?item=<id> opens the
 * catalog with that item's detail showing (internal detail state,
 * the same path as a row tap).
 */
@RunWith(AndroidJUnit4::class)
class MainActivityCatalogItemDeepLinkTest {

    @get:Rule
    val composeRule = deepLinkRule(ITEM_URI)

    @Test
    fun adminCatalogItemDeepLinkOpensItemDetail() {
        val graph = awaitRoutingGraph()
        val userId = runBlocking {
            graph.init()
            val companyId = seedCompletedCompany(graph)
            seedCatalogItem(graph, companyId)
            seedUser(graph, companyId, role = "admin", displayName = "Item Link Admin")
        }
        graph.sessionManager.unlock(userId)
        composeRule.activityRule.scenario.recreate()

        composeRule.waitUntil(timeoutMillis = TimeUnit.SECONDS.toMillis(15)) {
            composeRule.onAllNodesWithTag("detailItemName-item-deep-link-1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("detailItemName-item-deep-link-1").assertIsDisplayed()
        composeRule.onNodeWithText("Deep Link TV").assertIsDisplayed()
    }

    private suspend fun seedCatalogItem(graph: AppGraph, companyId: String) {
        val now = System.currentTimeMillis()
        // Idempotent across reruns on the shared device database
        // (seedCompletedCompany reuses the first live company).
        if (graph.categoryDao.getById("cat-deep-link") != null &&
            graph.databaseProvider.database().stockItemDao().getById("item-deep-link-1") != null
        ) {
            return
        }
        if (graph.categoryDao.getById("cat-deep-link") == null) {
            graph.categoryDao.insert(
                CategoryEntity(
                id = "cat-deep-link",
                companyId = companyId,
                name = "Televisions",
                slug = "televisions",
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                    deletedAt = null,
                ),
            )
        }
        if (graph.databaseProvider.database().stockItemDao().getById("item-deep-link-1") == null) {
            graph.databaseProvider.database().stockItemDao().insert(
            StockItemEntity(
                id = "item-deep-link-1",
                companyId = companyId,
                sku = "SKU-DEEP-LINK",
                barcode = "8901234567890",
                barcodeKey = "8901234567890",
                name = "Deep Link TV",
                brand = "LG",
                modelNo = "DLTV1",
                categoryId = "cat-deep-link",
                sourceName = "Deep Link TV",
                hsnSac = "8528",
                gstRateBp = 1800L,
                unit = "Nos",
                currentStockMilli = 5_000L,
                reorderPointMilli = 1_000L,
                costPricePaise = 1_800_000L,
                sellingPricePaise = 2_199_900L,
                supplierId = null,
                status = "active",
                isStockTracked = true,
                attributesJson = "{}",
                presetKey = "television",
                modelNoNotApplicable = false,
                needsReview = false,
                    tallyGuid = null,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                ),
            )
        }
    }

    private fun awaitRoutingGraph(): AppGraph {
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadlineNanos) {
            val routed = runCatching {
                val activity = composeRule.activity
                activity.appGraph != null && activity.currentStartState != AppStartState.Loading
            }.getOrDefault(false)
            if (routed) return composeRule.activity.appGraph!!
            Thread.sleep(100L)
        }
        throw AssertionError("MainActivity did not reach a routing state within timeout")
    }

    private companion object {
        const val ITEM_URI = "shoppi://stock-catalog?item=item-deep-link-1"
    }
}
private fun deepLinkRule(
    uri: String,
): AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity> {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setClassName(
        "com.shoppi.app",
        MainActivity::class.java.name,
    )
    val rule = ActivityScenarioRule<MainActivity>(intent)
    return AndroidComposeTestRule(rule) { scenarioRule ->
        var activity: MainActivity? = null
        scenarioRule.scenario.onActivity { activity = it }
        activity ?: throw IllegalStateException("MainActivity is not currently launched")
    }
}

/**
 * Ensures a live company with onboarding completed exists in the
 * activity graph database and returns its id. Idempotent across
 * tests sharing the on-device database: an already-completed first
 * live company is reused as-is.
 */
internal suspend fun seedCompletedCompany(graph: AppGraph): String {
    val now = System.currentTimeMillis()
    val existing = graph.companyDao.getFirstLiveCompany()
    if (existing != null && existing.onboardingCompletedAt != null) return existing.id
    if (existing != null) {
        graph.companyDao.update(
            existing.copy(
                onboardingCompletedAt = now,
                updatedAt = now,
                rowVersion = existing.rowVersion + 1,
            ),
        )
        return existing.id
    }
    val companyId = "company-test-" + System.nanoTime()
    graph.companyDao.insert(
        CompanyEntity(
            id = companyId,
            name = "Shell Test Company",
            gstin = null,
            phone = null,
            email = null,
            addressLine1 = null,
            addressLine2 = null,
            city = null,
            state = null,
            stateCode = null,
            pincode = null,
            invoicePrefix = "INV",
            bankName = null,
            bankAccountHolder = null,
            bankAccountNumber = null,
            bankBranch = null,
            bankIfsc = null,
            shopType = null,
            onboardingCompletedAt = now,
            cloudCompanyId = null,
            createdAt = now,
            updatedAt = now,
            rowVersion = 1,
            deletedAt = null,
        ),
    )
    return companyId
}

/** Seeds (or renames) the shared completed company with a known name. */
private suspend fun seedSettingsCompany(graph: AppGraph): String {
    val companyId = seedCompletedCompany(graph)
    val existing = graph.companyDao.getFirstLiveCompany()
        ?: throw IllegalStateException("seeded company missing")
    val now = System.currentTimeMillis()
    graph.companyDao.update(
        existing.copy(
            name = "Settings Test Company",
            updatedAt = now,
            rowVersion = existing.rowVersion + 1,
        ),
    )
    return companyId
}

private suspend fun seedUser(
    graph: AppGraph,
    companyId: String,
    role: String,
    displayName: String,
): String {
    val now = System.currentTimeMillis()
    val suffix = System.nanoTime()
    val userId = "user-test-$suffix"
    graph.localUserDao.insert(
        LocalUserEntity(
            id = userId,
            companyId = companyId,
            username = "user$suffix",
            email = "user$suffix@test.local",
            displayName = displayName,
            role = role,
            passwordHash = "unused",
            passwordSalt = "unused",
            passwordParams = "unused",
            isActive = true,
            failedAttempts = 0,
            lockedUntil = null,
            lastLoginAt = null,
            createdAt = now,
            updatedAt = now,
            rowVersion = 1,
            deletedAt = null,
        ),
    )
    return userId
}
