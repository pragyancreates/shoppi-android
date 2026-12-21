package com.shoppi.benchmark

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Searchable
import androidx.test.uiautomator.SearchCondition
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.platform.app.InstrumentationRegistry
import com.shoppi.benchmark.BenchAppDriver.inspectUniqueVisibleEnabledField
import com.shoppi.benchmark.BenchAppDriver.requireText
import com.shoppi.benchmark.BenchAppDriver.requireVisible
import com.shoppi.benchmark.BenchAppDriver.swipeCatalog
import com.shoppi.benchmark.BenchAppDriver.tapText
import com.shoppi.benchmark.BenchAppDriver.visible
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class WorkloadBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()
    private val device = BenchAppDriver.device()
    private val baseline = BenchAppDriver.Fixture.BASELINE

    @Test
    fun coldLaunchAndUnlockToDashboard() {
        BenchAppDriver.prepare(device, baseline)
        var firstLaunch = true
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(StartupTimingMetric(), FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            startupMode = StartupMode.COLD,
            iterations = iterations(),
            setupBlock = {
                // Setup-only inter-launch pause retained for the device's
                // focus-loss behavior; it is outside the measured block.
                if (!firstLaunch) {
                    Log.i("ShoppiBenchmark", "checkpoint=cold-launch-setup action=inter-launch-pause durationMs=20000")
                    SystemClock.sleep(20_000)
                }
                firstLaunch = false
                Log.i("ShoppiBenchmark", "checkpoint=cold-launch-setup action=press-home")
                pressHome()
            },
        ) {
            recordLatency("cold-launch-unlock-dashboard-metrics") {
                startActivityAndWait()
                BenchAppDriver.login(device)
                device.requireText("Total SKUs")
                device.requireText("2000", 45_000)
            }
        }
    }

    @Test
    fun catalogSearch() = measureFrames(setup = { BenchAppDriver.openCatalog(device) }) {
        recordLatency("catalog-search-to-exact-match") {
            device.requireVisible(By.clazz("android.widget.EditText").pkg(BenchAppDriver.PACKAGE)).text = "BMODEL-1901"
            device.requireText("Bench TV 1901")
        }
    }

    @Test
    fun catalogBeyondTwentyPages() = measureFrames(setup = { BenchAppDriver.openCatalog(device) }) {
        // The fixture is sorted by zero-padded ordinal, with 20 items per page.
        val beyondPageTwenty = By.text(Pattern.compile("Bench TV (?:040[1-9]|04[1-9][0-9]|0[5-9][0-9]{2}|1[0-9]{3}|2000)"))
            .pkg(BenchAppDriver.PACKAGE)
        recordLatency("catalog-through-ordinal-401") {
            val deadline = SystemClock.uptimeMillis() + 90_000
            val x = device.displayWidth / 2
            while (SystemClock.uptimeMillis() < deadline) {
                try {
                    if (device.visible(beyondPageTwenty) != null) {
                        check(SystemClock.uptimeMillis() <= deadline) { "Selector resolved after deadline" }
                        device.requireText("Product Catalog", (deadline - SystemClock.uptimeMillis()).coerceAtLeast(1))
                        Log.i("ShoppiBenchmark", "selector=catalog-beyond-page-20 result=visible deadlineMs=90000")
                        return@recordLatency
                    }
                } catch (_: StaleObjectException) {
                    // Recycled rows cannot prove visibility. Retry within the same deadline.
                }
                if (SystemClock.uptimeMillis() >= deadline) {
                    failWithHierarchy("catalog-beyond-page-20", deadline, "Selector deadline expired")
                }
                check(device.swipe(x, device.displayHeight * 4 / 5, x, device.displayHeight / 4, 8))
            }
            failWithHierarchy("catalog-beyond-page-20", deadline, "No visible catalog item beyond ordinal 400")
        }
    }

    @Test
    fun insightsLoad() = measureFrames {
        recordLatency("insights-to-populated-order-count") {
            BenchAppDriver.navigate(device, "AI Insights")
            device.requireText("AI insights")
            // Wait for the forecast summary before sending motion events during loading.
            device.requireVisible(By.text(Pattern.compile("[0-9]+d")).pkg(BenchAppDriver.PACKAGE), 60_000)
            device.reveal(By.text(Pattern.compile("[0-9]+ orders?")).pkg(BenchAppDriver.PACKAGE), maxSwipes = 6)
        }
    }

    @Test
    fun invoiceLineTyping() {
        lateinit var field: UiObject2
        measureFrames(setup = {
            BenchAppDriver.openInvoiceEditor(device)
            field = firstLineDescription()
        }) {
            recordLatency("invoice-description-to-stock-suggestion") {
                field.text = "Bench TV 0001"
                device.reveal(BenchAppDriver.text("Bench TV 0001 · BMODEL-0001"), maxSwipes = 3)
            }
        }
    }

    private fun firstLineDescription(): UiObject2 {
        val description = By.res("benchmarkInvoiceFirstLineDescription")
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                val lookup = device.inspectUniqueVisibleEnabledField(description)
                if (lookup.rawIdCount > 1) {
                    Log.e(
                        "ShoppiBenchmark",
                        "selector=invoice-line-1-description result=duplicate-raw-id " +
                            "rawIdCount=${lookup.rawIdCount} enabledCount=${lookup.enabledCount} " +
                            "visibleEnabledCount=${lookup.visibleEnabledCount} " +
                            "fullyVisibleCount=${lookup.fullyVisibleCount} " +
                            "scrollableCount=${lookup.scrollableCount}",
                    )
                    error(
                        "Duplicate first-line description resource ID " +
                            "(rawIdCount=${lookup.rawIdCount})",
                    )
                }
                lookup.field?.let {
                    Log.i("ShoppiBenchmark", "selector=invoice-line-1-description result=visible deadlineMs=30000")
                    return it
                }
            } catch (_: StaleObjectException) {
                // Retry the exact resource ID; recycled nodes are not proof.
            }
            if (SystemClock.uptimeMillis() >= deadline) {
                failWithHierarchy("invoice-line-1-description", deadline, "Selector deadline expired")
            }
            val scrollables = device.findObjects(
                By.scrollable(true).pkg(BenchAppDriver.PACKAGE),
            ).filter { !it.visibleBounds.isEmpty }
            if (scrollables.size != 1) {
                SystemClock.sleep(100)
                continue
            }
            val scrollable = scrollables.single()
            val bounds = scrollable.visibleBounds
            val x = bounds.centerX()
            val top = bounds.top + bounds.height() * 2 / 5
            val bottom = bounds.bottom - bounds.height() * 2 / 5
            check(device.swipe(x, bottom, x, top, 32))
        }
        failWithHierarchy("invoice-line-1-description", deadline, "Missing first invoice description field")
    }

    private fun failWithHierarchy(selector: String, deadline: Long, reason: String): Nothing {
        val structure = sanitizedStructure()
        Log.e(
            "ShoppiBenchmark",
            "selector=$selector result=failure deadlineUptimeMs=$deadline nowUptimeMs=${SystemClock.uptimeMillis()} " +
                "package=${BenchAppDriver.PACKAGE} structure=$structure",
        )
        error("$reason (selector=$selector, deadlineUptimeMs=$deadline, package=${BenchAppDriver.PACKAGE})")
    }

    /**
     * Returns counts only. Never reads node text, descriptions, values, or exception messages.
     * Traversal is limited by both time and node count; uncertainty fails closed.
     */
    private fun sanitizedStructure(): String = runCatching {
        val deadline = SystemClock.uptimeMillis() + 300
        val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
            ?: return@runCatching "unavailable"
        if (root.packageName?.toString() != BenchAppDriver.PACKAGE) return@runCatching "unavailable"

        val pending = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        pending.add(root to 0)
        var nodes = 0
        var editable = 0
        var clickable = 0
        var maxDepth = 0
        while (pending.isNotEmpty() && nodes < 200 && SystemClock.uptimeMillis() < deadline) {
            val (node, depth) = pending.removeFirst()
            if (node.packageName?.toString() != BenchAppDriver.PACKAGE) continue
            nodes++
            editable += if (node.isEditable) 1 else 0
            clickable += if (node.isClickable) 1 else 0
            maxDepth = maxOf(maxDepth, depth)
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                if (child.packageName?.toString() == BenchAppDriver.PACKAGE) {
                    pending.add(child to depth + 1)
                }
            }
        }
        if (pending.isNotEmpty() || nodes == 0 || SystemClock.uptimeMillis() >= deadline) {
            "unavailable"
        } else {
            "nodes=$nodes editable=$editable clickable=$clickable depth=$maxDepth"
        }
    }.getOrDefault("unavailable")

    @Test
    fun csvValidationPreview() {
        lateinit var validate: UiObject2
        measureFrames(setup = {
            BenchAppDriver.openCatalog(device)
            device.tapText("Import")
            device.tapText("Choose CSV file")
            val fixtureFile = By.text("shoppi-b04-preview-v1.csv")
            if (device.visible(fixtureFile) == null) {
                device.requireVisible(By.desc("Show roots")).click()
                device.requireVisible(By.text("Downloads")).click()
            }
            device.requireVisible(fixtureFile).click()
            device.requireText("Map CSV columns to fields.")
            validate = device.reveal(BenchAppDriver.text("Validate").enabled(true))
        }) {
            recordLatency("csv-validation-to-preview-2000") {
                validate.click()
                waitVisible(BenchAppDriver.text("2000 valid"), 45_000)
            }
        }
    }

    @Test fun previewOnePage() = preview(1, "bench-po-0001")
    @Test fun previewTwentyPages() = preview(20, "bench-po-0002")
    @Test fun previewHundredPages() = preview(100, "bench-po-0003")

    @Test
    fun scannerSheetOpen() = measureFrames(setup = { BenchAppDriver.openCatalog(device) }) {
        recordLatency("scanner-sheet-controls") {
            waitVisible(By.desc("Scan barcode").pkg(BenchAppDriver.PACKAGE)).click()
            waitVisible(BenchAppDriver.text("Scan barcode"))
            waitVisible(BenchAppDriver.text("Photo"))
        }
    }

    private fun preview(pages: Int, id: String) {
        BenchAppDriver.prepare(device, baseline)
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            iterations = iterations(),
            setupBlock = {
                pressHome()
                killProcess()
                // Explicit component launch does not register this APK for the live app's links.
                startActivityAndWait(Intent(Intent.ACTION_VIEW, Uri.parse("shoppi://purchase-orders?po=$id"))
                    .setComponent(ComponentName(BenchAppDriver.PACKAGE, "com.shoppi.app.MainActivity")))
                BenchAppDriver.login(device, destination = "Purchase order details")
            },
        ) {
            recordLatency("purchase-order-preview-$pages-pages") {
                waitVisible(BenchAppDriver.text("Print")).click()
                waitVisible(BenchAppDriver.text("Close"))
                waitVisible(BenchAppDriver.text("BPO-DOC-$pages"))
                // Share is enabled only once the production document and page plan both exist.
                waitVisible(BenchAppDriver.text("Share").enabled(true), 45_000)
            }
        }
    }

    private fun measureFrames(setup: () -> Unit = {}, measure: () -> Unit) =
        benchmarkRule.measureScenario(device, baseline, listOf(FrameTimingMetric()), setup = { setup() }) { measure() }

    /** UiAutomator's bounded condition wait avoids explicit sleeps in measured journeys. */
    private fun waitVisible(selector: BySelector, timeoutMs: Long = BenchAppDriver.WAIT_MS): UiObject2 =
        device.wait(
            object : SearchCondition<UiObject2>() {
                override fun apply(searchable: Searchable): UiObject2? =
                    try {
                        searchable.findObjects(selector).firstOrNull { !it.visibleBounds.isEmpty }
                    } catch (_: StaleObjectException) {
                        null
                    }
            },
            timeoutMs,
        ) ?: error("Missing visible selector within ${timeoutMs}ms")

    private fun UiDevice.reveal(selector: BySelector, maxSwipes: Int = 12): UiObject2 {
        repeat(maxSwipes) {
            visible(selector)?.let { return it }
            swipeCatalog()
        }
        return requireVisible(selector)
    }
}
