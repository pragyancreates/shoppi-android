package com.shoppi.benchmark

import android.os.Bundle
import android.os.SystemClock
import androidx.test.uiautomator.SearchCondition
import androidx.test.uiautomator.Searchable
import androidx.test.uiautomator.StaleObjectException
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import java.time.LocalDate

/** Drives the actual target UI. Only synthetic fixture preparation runs in the target process. */
internal object BenchAppDriver {
    const val PACKAGE = "com.shoppi.app.benchmark"
    const val LOGIN = "Welcome back"
    const val ONBOARDING = "Get started"
    const val DASHBOARD = "Here is your live inventory status."

    /** Visible invoice number of the newest POPULATED row (first invoice-list row). */
    const val POPULATED_NEWEST_INVOICE = "BINV-1000"
    const val WAIT_MS = 15_000L
    private const val FIXTURE_ACTIVITY = "com.shoppi.app.benchmark.BenchmarkFixtureActivity"
    private const val USERNAME = "benchowner"
    private const val PASSWORD = "BenchPass123"

    enum class Fixture(val counts: String) {
        SMOKE("8 items | 8 movements | 0 orders"),
        BASELINE("2000 items | 50000 movements | 500 orders"),
        ANALYTICS_OFF("2000 items | 50000 movements | 500 orders"),
        ITEMS_ISOLATION("2000 items | 2000 movements | 500 orders"),
        MOVEMENTS_ISOLATION("200 items | 50000 movements | 500 orders"),
        POPULATED("2000 items | 50000 movements | 500 orders | 1000 invoices"),
    }

    data class FieldLookup(
        val field: UiObject2?,
        val rawIdCount: Int,
        val enabledCount: Int,
        val visibleEnabledCount: Int,
        val fullyVisibleCount: Int,
        val scrollableCount: Int,
    )

    fun device(): UiDevice {
        Configurator.getInstance().waitForIdleTimeout = 500
        return UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    }

    fun prepare(device: UiDevice, fixture: Fixture) {
        val args = InstrumentationRegistry.getArguments()
        val anchor = LocalDate.parse(args.getString("benchmarkAnchor") ?: LocalDate.now().toString())
        val result = device.executeShellCommand(
            "am start -S -n $PACKAGE/$FIXTURE_ACTIVITY --es fixture ${fixture.name} --es anchor $anchor",
        )
        check(!result.contains("Error") && !result.contains("Exception")) { "Fixture launch: $result" }
        val status = device.requireVisible(By.textStartsWith("Benchmark fixture ").pkg(PACKAGE), 135_000)
        check(status.text == "Benchmark fixture ready: shoppi-b04-v1/${fixture.name}/$anchor | ${fixture.counts}") {
            status.text
        }
        Log.i("ShoppiBenchmark", status.text)
    }

    /**
     * [loginTimeoutMs] bounds only waiting for the login screen to
     * appear; untraced-setup callers raise it when first-launch
     * bootstrap work gates login. Default preserves harness behaviour.
     */
    fun login(device: UiDevice, destination: String = DASHBOARD, loginTimeoutMs: Long = WAIT_MS) {
        device.requireText(LOGIN, loginTimeoutMs)
        // On the iQOO the UiAutomator EditText lookup can block past the polling deadline.
        // Resolve the active app's editable nodes again after each Compose state change.
        device.fillLoginField(password = false, value = USERNAME)
        device.fillLoginField(password = true, value = PASSWORD)
        Log.i("ShoppiBenchmark", "Local login fields populated")
        device.tapText("Sign in")
        device.requireText(destination, 45_000)
    }

    private fun UiDevice.fillLoginField(password: Boolean, value: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = SystemClock.uptimeMillis() + WAIT_MS
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        Log.i("ShoppiBenchmark", "Looking for local login field (password=$password)")
        fun tryFill(): Boolean {
            val root = automation.rootInActiveWindow
            if (root != null && root.packageName?.toString() == PACKAGE) {
                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(root)
                val fields = mutableListOf<AccessibilityNodeInfo>()
                while (queue.isNotEmpty() && SystemClock.uptimeMillis() < deadline) {
                    val node = queue.removeFirst()
                    if (node.packageName?.toString() != PACKAGE) continue
                    if (node.isEditable && node.isVisibleToUser) fields.add(node)
                    for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
                }
                val field = fields.singleOrNull { it.isPassword == password }
                if (fields.size == 2 && field != null &&
                    field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                ) return true
            }
            return false
        }
        check(wait(object : SearchCondition<Boolean>() {
            override fun apply(searchable: Searchable) = tryFill()
        }, WAIT_MS) == true) { "Could not populate local login field (password=$password)" }
    }

    fun openCatalog(device: UiDevice) {
        navigate(device, "Stock Catalog", "Stock")
        device.requireText("Product Catalog")
        device.requireText("Bench TV 0001")
    }

    fun openInvoiceEditor(device: UiDevice) {
        navigate(device, "Create Invoice", "Invoice")
        device.tapText("New invoice")
        device.requireText("Save invoice")
    }

    fun navigate(device: UiDevice, full: String, compact: String = full) {
        val node = device.visible(text(compact)) ?: device.visible(text(full))
        if (node != null) {
            // Drawer labels are non-clickable Compose text. Use touch input at
            // the clickable row's center rather than its accessibility action.
            val row = node.parent ?: node
            val bounds = row.visibleBounds
            check(device.click(bounds.centerX(), bounds.centerY()))
            // The compact label is often a navigation destination. Wait for its
            // transition before callers assert destination content.
            device.waitForIdle(5_000)
            return
        }
        val menu = device.visible(By.desc("Open navigation menu").pkg(PACKAGE))
            ?: device.visible(By.desc("Expand sidebar").pkg(PACKAGE))
        if (menu != null) {
            menu.click()
            if (full == "Suppliers") {
                // The phone drawer scrolls independently of the Dashboard behind it.
                val drawer = By.pkg(PACKAGE).scrollable(true).hasDescendant(text("Overview"))
                device.wait(Until.findObject(drawer), WAIT_MS)
                    ?: error("Missing scrollable navigation drawer")
                device.waitForIdle(5_000)
                val area = device.requireVisible(drawer).visibleBounds
                for (attempt in 1..3) {
                    if (device.visible(text(full)) != null) break
                    check(!area.isEmpty)
                    check(device.swipe(area.centerX(), area.bottom - area.height() / 6,
                        area.centerX(), area.top + area.height() / 4, 90))
                    device.waitForIdle(5_000)
                    device.wait(Until.hasObject(text(full)), 1_500)
                }
            }
            // The Compose label appears during the slide. Require the enabled
            // row at the same bounds in consecutive observations before tapping.
            var previous: android.graphics.Rect? = null
            val bounds = device.wait(object : SearchCondition<android.graphics.Rect>() {
                override fun apply(searchable: Searchable): android.graphics.Rect? {
                    val current = try {
                        searchable.findObject(text(full))?.let { if (it.isClickable) it else it.parent }
                            ?.takeIf { it.isClickable && it.isEnabled }?.visibleBounds
                            ?.takeUnless { it.isEmpty }
                    } catch (_: StaleObjectException) {
                        null
                    }
                    val settled = current?.takeIf { it == previous }
                    previous = current
                    return settled
                }
            }, WAIT_MS) ?: error("Drawer row did not settle: $full")
            check(device.click(bounds.centerX(), bounds.centerY()))
            return
        }
        device.tapText(full)
    }

    fun text(label: String): BySelector = By.text(label).pkg(PACKAGE)

    fun UiDevice.visible(selector: BySelector): UiObject2? =
        findObjects(selector).firstOrNull { !it.visibleBounds.isEmpty }

    /** Count exact raw-ID matches and resolve only one enabled, fully visible field. */
    fun UiDevice.inspectUniqueVisibleEnabledField(
        selector: BySelector,
        scrollableSelector: BySelector = By.scrollable(true).pkg(PACKAGE),
    ): FieldLookup {
        val scrollables = findObjects(scrollableSelector).filter { !it.visibleBounds.isEmpty }
        val matches = findObjects(selector)
        val enabled = matches.filter { it.isEnabled }
        val visibleEnabled = enabled.filter { !it.visibleBounds.isEmpty }
        val fullyVisible = if (scrollables.size == 1) {
            val scrollBounds = scrollables.single().visibleBounds
            // A field clipped at the bottom can still have nonempty visibleBounds.
            // Reserve space for the first suggestion before typing, in setup.
            visibleEnabled.filter {
                val field = it.visibleBounds
                scrollBounds.contains(field) &&
                    scrollBounds.bottom - field.bottom >= scrollBounds.height() / 4
            }
        } else {
            emptyList()
        }
        return FieldLookup(
            field = fullyVisible.singleOrNull().takeIf { matches.size == 1 },
            rawIdCount = matches.size,
            enabledCount = enabled.size,
            visibleEnabledCount = visibleEnabled.size,
            fullyVisibleCount = fullyVisible.size,
            scrollableCount = scrollables.size,
        )
    }

    fun UiDevice.requireVisible(selector: BySelector, timeout: Long = WAIT_MS): UiObject2 {
        return wait(object : SearchCondition<UiObject2>() {
            override fun apply(searchable: Searchable): UiObject2? = try {
                searchable.findObjects(selector).firstOrNull { !it.visibleBounds.isEmpty }
            } catch (_: StaleObjectException) {
                null
            }
        }, timeout) ?: error("Missing visible $selector after ${timeout}ms (window=$currentPackageName)")
    }

    fun UiDevice.requireText(label: String, timeout: Long = WAIT_MS): UiObject2 =
        requireVisible(text(label), timeout)

    fun UiDevice.tapText(label: String) = requireText(label).click()

    fun UiDevice.swipeCatalog() {
        val w = displayWidth
        val h = displayHeight
        check(swipe((w * .6).toInt(), (h * .78).toInt(), (w * .6).toInt(), (h * .38).toInt(), 40))
    }
}
