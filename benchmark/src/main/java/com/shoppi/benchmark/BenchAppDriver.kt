package com.shoppi.benchmark

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/**
 * External UI driver for synthetic benchmark state (M21 T6).
 *
 * The benchmark APK is a separate process and cannot seed AppGraph
 * in-process, so every state change goes through the shipped UI via
 * UiAutomator (onboarding taps, login, catalog item creation).
 * Synthetic data only: BenchStore / benchowner / BenchPass123 and
 * "Bench TV 01..08" catalog items.
 */
internal object BenchAppDriver {
    const val PACKAGE = "com.shoppi.app"
    const val DASHBOARD_SUBTITLE = "Here is your live inventory status."
    private const val STORE_NAME = "BenchStore"
    private const val DISPLAY_NAME = "Bench Owner"
    private const val USERNAME = "benchowner"
    private const val EMAIL = "bench@example.com"
    private const val PASSWORD = "BenchPass123"
    private const val ITEM_COUNT = 8
    private const val ITEM_NAME_PREFIX = "Bench TV "
    private const val ITEM_MODEL_PREFIX = "BENCH"

    private const val WAIT_MS = 15_000L
    private const val LONG_WAIT_MS = 40_000L

    fun ensureSeeded(device: UiDevice) {
        launchToStart(device)
        if (device.hasText("Get started")) {
            completeOnboarding(device)
        }
        if (device.hasText("Welcome back")) {
            signIn(device)
        }
        awaitDashboard(device)
        ensureCatalogSeeded(device)
        returnToDashboard(device)
    }

    /** Force-stops then launches the app, waiting for onboarding/login/dashboard. */
    fun launchToStart(device: UiDevice) {
        device.executeShellCommand("am force-stop $PACKAGE")
        SystemClock.sleep(500)
        device.executeShellCommand("am start -W -n $PACKAGE/com.shoppi.app.MainActivity")
        device.waitForIdle(1000)
        val reached = device.waitForAny(
            listOf("Get started", "Welcome back", DASHBOARD_SUBTITLE),
            LONG_WAIT_MS,
        )
        check(reached != null) { "App start stuck; expected onboarding/login/dashboard" }
    }

    /** Logs in if the login screen is showing and waits for dashboard. */
    fun loginIfNeeded(device: UiDevice) {
        val state = device.waitForAny(
            listOf("Welcome back", DASHBOARD_SUBTITLE),
            LONG_WAIT_MS,
        )
        check(state != null) { "Neither login nor dashboard visible after start" }
        if (state == "Welcome back") {
            signIn(device)
        }
        awaitDashboard(device)
    }

    fun completeOnboarding(device: UiDevice) {
        check(device.clickText("Get started", WAIT_MS)) { "Get started not found" }
        check(device.waitText("Store details", WAIT_MS)) { "Store details step not reached" }

        device.typeInto(0, STORE_NAME)
        check(device.scrollToText("Save & continue", maxSwipes = 8)) {
            "Save & continue not reachable"
        }
        check(device.clickText("Save & continue", WAIT_MS)) { "Save & continue not found" }
        check(device.waitText("Your account", WAIT_MS)) { "Admin account step not reached" }

        device.typeInto(0, DISPLAY_NAME)
        device.typeInto(1, USERNAME)
        device.typeInto(2, EMAIL)
        device.typeInto(3, PASSWORD)
        device.typeInto(4, PASSWORD)
        check(device.clickText("Continue", WAIT_MS)) { "Admin Continue not found" }

        // Google Password Manager save prompt can appear after account creation.
        val accountNext = device.waitForAny(
            listOf("What do you sell?", "Not now", "Never"),
            LONG_WAIT_MS,
        )
        check(accountNext != null) { "Product types step or system prompt not reached" }
        if (accountNext != "What do you sell?") {
            dismissSystemPrompts(device)
        }
        check(device.waitText("What do you sell?", LONG_WAIT_MS)) { "Product types step not reached" }

        // Shop type defaults to MIXED (matching the web fallback); advance explicitly.
        check(device.clickText("Continue", WAIT_MS)) { "Product types Continue not found" }

        val reviewNext = device.waitForAny(
            listOf("Check your setup", "Not now", "Never"),
            LONG_WAIT_MS,
        )
        check(reviewNext != null) { "Review step or system prompt not reached" }
        if (reviewNext != "Check your setup") {
            dismissSystemPrompts(device)
        }
        check(device.waitText("Check your setup", LONG_WAIT_MS)) { "Review step not reached" }

        check(device.clickText("Finish setup", WAIT_MS)) { "Finish setup not found" }
        check(device.waitText("You are ready.", LONG_WAIT_MS)) { "Done step not reached" }
        check(device.clickText("Sign in", WAIT_MS)) { "Done Sign in not found" }
        check(device.waitText("Welcome back", LONG_WAIT_MS)) { "Login screen not reached" }
    }

    fun signIn(device: UiDevice) {
        check(device.waitText("Welcome back", WAIT_MS)) { "Login screen not visible" }
        device.typeInto(0, USERNAME)
        device.typeInto(1, PASSWORD)
        check(device.clickText("Sign in", WAIT_MS)) { "Login Sign in not found" }
        awaitDashboard(device)
    }

    fun awaitDashboard(device: UiDevice) {
        val deadline = SystemClock.uptimeMillis() + LONG_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (device.hasText(DASHBOARD_SUBTITLE)) return
            dismissSystemPrompts(device)
            SystemClock.sleep(300)
        }
        error("Dashboard not reached within $LONG_WAIT_MS ms")
    }

    fun ensureCatalogSeeded(device: UiDevice) {
        openCatalog(device)
        val existing = device.readCatalogItemCount()
        if (existing >= ITEM_COUNT) return
        for (i in 1..ITEM_COUNT) {
            createTelevisionItem(device, i)
        }
    }

    fun openCatalog(device: UiDevice) {
        if (!device.hasText("Product Catalog")) {
            check(device.clickText("Stock", WAIT_MS)) { "Stock tab not found" }
            check(device.waitText("Product Catalog", WAIT_MS)) { "Catalog not opened" }
        }
        device.waitForIdle(1000)
    }

    private fun createTelevisionItem(device: UiDevice, index: Int) {
        // Wait until the FAB is available again (snackbar after previous save).
        val fabFound = device.waitForDesc("New Item", 10_000)
        check(fabFound) { "New Item affordance not found before item $index" }
        val fab = device.findObject(By.desc("New Item"))
            ?: error("New Item affordance vanished")
        fab.click()

        check(device.waitText("What are you adding?", WAIT_MS)) { "Preset picker not shown" }
        check(device.clickText("Television", WAIT_MS)) { "Television preset not found" }
        check(device.waitText("Add Television", WAIT_MS)) { "Television form not shown" }

        val suffix = index.toString().padStart(2, '0')
        device.typeInto(0, "$ITEM_NAME_PREFIX$suffix")
        device.typeInto(2, "$ITEM_MODEL_PREFIX$suffix")

        check(device.scrollToText("Save item", maxSwipes = 8)) { "Save item not reachable" }
        check(device.clickText("Save item", WAIT_MS)) { "Save item not found" }

        // Sheet closes; list refreshes with the new row (snackbar may still show).
        val saved = device.waitForCondition(WAIT_MS) {
            !device.hasText("Add Television") && device.hasText("Product Catalog")
        }
        check(saved) { "Item form did not close after save $index" }
        device.waitForIdle(800)
    }

    fun returnToDashboard(device: UiDevice) {
        if (device.hasText(DASHBOARD_SUBTITLE)) return
        if (device.hasText("Product Catalog")) {
            check(device.clickText("Dashboard", WAIT_MS)) { "Dashboard tab not found" }
        } else {
            device.clickText("Dashboard", 3_000)
        }
        awaitDashboard(device)
    }
}

// ---- top-level UiDevice helpers ----

internal fun UiDevice.hasText(text: String): Boolean = hasObject(By.text(text))

internal fun UiDevice.waitText(text: String, timeout: Long): Boolean =
    wait(Until.hasObject(By.text(text)), timeout)

internal fun UiDevice.waitForDesc(desc: String, timeout: Long): Boolean =
    wait(Until.hasObject(By.desc(desc)), timeout)

internal fun UiDevice.waitForAny(texts: List<String>, timeout: Long): String? {
    val deadline = SystemClock.uptimeMillis() + timeout
    while (SystemClock.uptimeMillis() < deadline) {
        for (t in texts) if (hasText(t)) return t
        SystemClock.sleep(200)
    }
    return null
}

internal fun UiDevice.waitForCondition(timeout: Long, condition: () -> Boolean): Boolean {
    val deadline = SystemClock.uptimeMillis() + timeout
    while (SystemClock.uptimeMillis() < deadline) {
        if (condition()) return true
        SystemClock.sleep(200)
    }
    return false
}

internal fun UiDevice.clickText(text: String, timeout: Long): Boolean {
    if (!waitText(text, timeout)) return false
    val obj = findObject(By.text(text)) ?: return false
    obj.click()
    SystemClock.sleep(150)
    return true
}

internal fun dismissSystemPrompts(device: UiDevice) {
    for (label in listOf("Not now", "Never")) {
        val obj = device.findObject(By.text(label))
        if (obj != null) {
            obj.click()
            SystemClock.sleep(400)
        }
    }
}

internal fun UiDevice.typeInto(index: Int, value: String) {
    val edits: List<UiObject2> = findObjects(By.clazz("android.widget.EditText"))
    check(index in edits.indices) {
        "EditText index $index missing; found ${edits.size} fields"
    }
    val target = edits[index]
    target.click()
    SystemClock.sleep(200)
    val fresh = findObjects(By.clazz("android.widget.EditText")).getOrNull(index) ?: target
    fresh.setText(value)
    SystemClock.sleep(250)
    hideKeyboardIfShown(this)
}

private fun hideKeyboardIfShown(device: UiDevice) {
    val state = try {
        device.executeShellCommand("dumpsys input_method")
    } catch (e: Exception) {
        ""
    }
    if (state.contains("mInputShown=true")) {
        device.pressBack()
        SystemClock.sleep(350)
    }
}

internal fun UiDevice.scrollToText(
    text: String,
    maxSwipes: Int = 6,
    fromYFraction: Double = 0.78,
    toYFraction: Double = 0.30,
): Boolean {
    if (waitText(text, 400)) return true
    val w = displayWidth
    val h = displayHeight
    val fromY = (h * fromYFraction).toInt()
    val toY = (h * toYFraction).toInt()
    repeat(maxSwipes) {
        swipe(w / 2, fromY, w / 2, toY, 280)
        SystemClock.sleep(350)
        if (hasText(text)) return true
    }
    return false
}

internal fun UiDevice.readCatalogItemCount(): Int {
    val pattern = Pattern.compile("^(\\d+) items.*")
    val nodes = findObjects(By.text(pattern))
    val text = nodes.firstOrNull()?.text ?: return 0
    val matcher = pattern.matcher(text)
    return if (matcher.matches()) matcher.group(1)?.toIntOrNull() ?: 0 else 0
}
