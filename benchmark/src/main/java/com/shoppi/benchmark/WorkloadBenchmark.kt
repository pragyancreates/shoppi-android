package com.shoppi.benchmark

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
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
                // Let the previous dashboard finish background loading before Home.
                // The iQOO timed out dispatching focus loss between cold starts.
                if (!firstLaunch) SystemClock.sleep(20_000)
                firstLaunch = false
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
        val selector = By.text(Pattern.compile("Bench TV [0-9]{4}")).pkg(BenchAppDriver.PACKAGE)
        recordLatency("catalog-through-ordinal-401") {
            val deadline = SystemClock.uptimeMillis() + 90_000
            var lastVisible = 0
            // Page size is 20 and synthetic names sort numerically. A visible ordinal 401+
            // proves data from beyond the first 20 pages, not just that gestures were injected.
            while (lastVisible < 401 && SystemClock.uptimeMillis() < deadline) {
                // Fling through the list instead of dragging a few rows per gesture.
                val x = device.displayWidth / 2
                check(device.swipe(x, device.displayHeight * 4 / 5, x, device.displayHeight / 4, 8))
                SystemClock.sleep(350)
                lastVisible = maxOf(lastVisible, device.findObjects(selector)
                    .filter { !it.visibleBounds.isEmpty }
                    .maxOfOrNull { it.text.takeLast(4).toInt() } ?: 0)
            }
            check(lastVisible >= 401) { "Catalog stopped at visible item $lastVisible" }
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
    fun invoiceLineTyping() = measureFrames(setup = { BenchAppDriver.openInvoiceEditor(device) }) {
        val description = By.clazz("android.widget.EditText").pkg(BenchAppDriver.PACKAGE)
        val hint = By.copy(description).hint("Description")
        val label = By.copy(description).textContains("Description")
        val field = device.reveal(hint, alternative = label)
        recordLatency("invoice-description-to-stock-suggestion") {
            field.text = "Bench TV 0001"
            device.reveal(BenchAppDriver.text("Bench TV 0001 · BMODEL-0001"), maxSwipes = 3)
        }
    }

    @Test
    fun csvValidationPreview() = measureFrames(setup = {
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
    }) {
        val validate = device.reveal(BenchAppDriver.text("Validate").enabled(true))
        recordLatency("csv-validation-to-preview-2000") {
            validate.click()
            device.reveal(BenchAppDriver.text("2000 valid"), maxSwipes = 3)
        }
    }

    @Test fun previewOnePage() = preview(1, "bench-po-0001")
    @Test fun previewTwentyPages() = preview(20, "bench-po-0002")
    @Test fun previewHundredPages() = preview(100, "bench-po-0003")

    @Test
    fun scannerSheetOpen() = measureFrames(setup = { BenchAppDriver.openCatalog(device) }) {
        recordLatency("scanner-sheet-controls") {
            device.requireVisible(By.desc("Scan barcode").pkg(BenchAppDriver.PACKAGE)).click()
            device.requireText("Scan barcode")
            device.requireText("Photo")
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
                device.tapText("Print")
                device.requireText("Close")
                device.requireText("BPO-DOC-$pages")
                // Share is enabled only once the production document and page plan both exist.
                device.requireVisible(BenchAppDriver.text("Share").enabled(true), 45_000)
            }
        }
    }

    private fun measureFrames(setup: () -> Unit = {}, measure: () -> Unit) =
        benchmarkRule.measureScenario(device, baseline, listOf(FrameTimingMetric()), setup = { setup() }) { measure() }

    private fun UiDevice.reveal(selector: BySelector, maxSwipes: Int = 12, alternative: BySelector? = null): UiObject2 {
        repeat(maxSwipes) {
            visible(selector)?.let { return it }
            alternative?.let { visible(it) }?.let { return it }
            swipeCatalog()
            SystemClock.sleep(150)
        }
        return requireVisible(selector)
    }
}
