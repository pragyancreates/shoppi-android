package com.shoppi.benchmark

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.shoppi.benchmark.BenchAppDriver.requireText
import com.shoppi.benchmark.BenchAppDriver.requireVisible
import com.shoppi.benchmark.BenchAppDriver.tapText
import com.shoppi.benchmark.BenchAppDriver.visible
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/** Non-macro selector diagnostics; run either test independently without Perfetto. */
@RunWith(AndroidJUnit4::class)
class WorkloadSelectorDiagnostics {
    @Test
    fun catalogPagingSelector() {
        val device = setupSmokePath()
        Log.i(TAG, "journey=catalog-paging stage=setup-complete")

        val selector = By.text(
            Pattern.compile("Bench TV (?:040[1-9]|04[1-9][0-9]|0[5-9][0-9]{2}|1[0-9]{3}|2000)"),
        ).pkg(BenchAppDriver.PACKAGE)
        val deadline = SystemClock.uptimeMillis() + 90_000
        val x = device.displayWidth / 2
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                if (device.visible(selector) != null) {
                    check(SystemClock.uptimeMillis() <= deadline)
                    device.requireText(
                        "Product Catalog",
                        (deadline - SystemClock.uptimeMillis()).coerceAtLeast(1),
                    )
                    Log.i(TAG, "journey=catalog-paging result=content-visible elapsedMs=${90_000 - (deadline - SystemClock.uptimeMillis())}")
                    return
                }
            } catch (_: StaleObjectException) {
                // Retry only while the diagnostic deadline remains.
            }
            check(SystemClock.uptimeMillis() < deadline) { "Catalog paging selector deadline expired" }
            check(device.swipe(x, device.displayHeight * 4 / 5, x, device.displayHeight / 4, 8))
        }
        error("Catalog paging selector deadline expired")
    }

    @Test
    fun invoiceDescriptionSelectorAndSuggestion() {
        val device = setupSmokePath()
        Log.i(TAG, "journey=invoice-typing stage=setup-complete")
        openInvoiceEditorWithStages(device, "invoice-typing")
        val field = firstLineDescription(device)
        field.text = "Bench TV 0001"
        device.requireVisible(BenchAppDriver.text("Bench TV 0001 · BMODEL-0001"), 30_000)
        Log.i(TAG, "journey=invoice-typing result=suggestion-visible")
    }

    @Test
    fun invoiceDescriptionSelectorAfterCatalogReady() {
        val device = setupSmokePath()
        Log.i(TAG, "journey=invoice-typing-ready stage=setup-complete")
        openInvoiceEditorWithStages(device, "invoice-typing-ready")

        val readinessStart = SystemClock.uptimeMillis()
        // The Compose testTag is not exported as an Android resource ID
        // (testTagsAsResourceId is not enabled), so select the real enabled
        // button semantics rather than guessing a By.res mapping.
        val addFromCatalog = BenchAppDriver.text("Add from catalog").enabled(true)
        val catalogButton = revealWithin(
            device,
            addFromCatalog,
            readinessStart + 30_000,
            "catalog-button",
        )
        check(catalogButton.isEnabled) { "Catalog button was visible but disabled" }
        catalogButton.click()
        val catalogSearch = BenchAppDriver.text("Search items")
        val readinessDeadline = SystemClock.uptimeMillis() + 30_000
        var catalogReady = false
        while (SystemClock.uptimeMillis() < readinessDeadline) {
            catalogReady = device.visible(catalogSearch)?.isEnabled == true
            if (catalogReady) break
            SystemClock.sleep(100)
        }
        Log.i(
            TAG,
            "journey=invoice-typing-ready catalogReady=$catalogReady " +
                "waitMs=${SystemClock.uptimeMillis() - readinessStart}",
        )
        check(catalogReady) { "Invoice catalog readiness deadline expired" }
        device.pressBack()
        device.requireText("Line 1", 15_000)

        val field = firstLineDescription(device)
        val expected = "Bench TV 0001"
        field.text = expected
        val retained = field.text == expected
        val suggestionStart = SystemClock.uptimeMillis()
        val suggestionDeadline = suggestionStart + 30_000
        val suggestionSelector = BenchAppDriver.text("Bench TV 0001 · BMODEL-0001")
        var suggestion = false
        while (SystemClock.uptimeMillis() < suggestionDeadline) {
            suggestion = device.visible(suggestionSelector) != null
            if (suggestion) break
            SystemClock.sleep(100)
        }
        Log.i(
            TAG,
            "journey=invoice-typing-ready inputRetained=$retained suggestionVisible=$suggestion " +
                "suggestionWaitMs=${SystemClock.uptimeMillis() - suggestionStart}",
        )
        check(retained && suggestion) { "Invoice suggestion endpoint not verified" }
    }

    private fun setupSmokePath(): UiDevice {
        val device = BenchAppDriver.device()
        val fixture = BenchAppDriver.Fixture.BASELINE
        BenchAppDriver.prepare(device, fixture)
        BenchAppDriver.prepare(device, fixture)
        val started = device.executeShellCommand(
            "am start -S -n ${BenchAppDriver.PACKAGE}/com.shoppi.app.MainActivity",
        )
        check(!started.contains("Error") && !started.contains("Exception")) { "App launch failed" }
        BenchAppDriver.login(device)
        BenchAppDriver.openCatalog(device)
        device.requireText("Product Catalog")
        device.requireText("Bench TV 0001")
        return device
    }

    private fun firstLineDescription(device: UiDevice): UiObject2 {
        val heading = BenchAppDriver.text("Line 1")
        val editable = By.clazz("android.widget.EditText").pkg(BenchAppDriver.PACKAGE)
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                val bottom = device.visible(heading)?.visibleBounds?.bottom
                if (bottom != null) {
                    device.findObjects(editable)
                        .filter { !it.visibleBounds.isEmpty && it.visibleBounds.top >= bottom }
                        .minByOrNull { it.visibleBounds.top }?.let {
                            Log.i(TAG, "journey=invoice-typing selector=description-visible")
                            return it
                        }
                }
            } catch (_: StaleObjectException) {
                // A recycled node is not evidence; retry within the deadline.
            }
            check(SystemClock.uptimeMillis() < deadline) { "Invoice description selector deadline expired" }
            val x = device.displayWidth / 2
            check(device.swipe(x, device.displayHeight * 2 / 3, x, device.displayHeight / 2, 48))
        }
        error("Invoice description selector deadline expired")
    }

    private fun openInvoiceEditorWithStages(device: UiDevice, journey: String) {
        var start = SystemClock.uptimeMillis()
        Log.i(TAG, "journey=$journey stage=navigate-start")
        BenchAppDriver.navigate(device, "Create Invoice", "Invoice")
        Log.i(TAG, "journey=$journey stage=navigate-done elapsedMs=${SystemClock.uptimeMillis() - start}")

        start = SystemClock.uptimeMillis()
        Log.i(TAG, "journey=$journey stage=new-invoice-tap-start")
        device.tapText("New invoice")
        Log.i(TAG, "journey=$journey stage=new-invoice-tap-done elapsedMs=${SystemClock.uptimeMillis() - start}")

        start = SystemClock.uptimeMillis()
        Log.i(TAG, "journey=$journey stage=save-invoice-wait-start")
        device.requireText("Save invoice", 30_000)
        Log.i(TAG, "journey=$journey stage=save-invoice-wait-done elapsedMs=${SystemClock.uptimeMillis() - start}")
    }

    private fun revealWithin(
        device: UiDevice,
        selector: androidx.test.uiautomator.BySelector,
        deadline: Long,
        stage: String,
    ): UiObject2 {
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                device.visible(selector)?.let { return it }
            } catch (_: StaleObjectException) {
                // Re-resolve after Compose recycles the semantics node.
            }
            val scrollable = device.findObjects(
                By.scrollable(true).pkg(BenchAppDriver.PACKAGE),
            ).firstOrNull { !it.visibleBounds.isEmpty }
            if (scrollable == null) {
                check(SystemClock.uptimeMillis() < deadline) {
                    "No visible invoice scroll container before deadline"
                }
                SystemClock.sleep(100)
                continue
            }
            // Keep the gesture inside the actual compact invoice ScrollView;
            // the fixed bottom bar and system areas are not part of its content.
            val bounds = scrollable.visibleBounds
            val x = bounds.centerX()
            val top = bounds.top + bounds.height() / 5
            val bottom = bounds.bottom - bounds.height() / 5
            check(device.swipe(x, bottom, x, top, 32))
        }
        Log.i(TAG, "journey=invoice-typing-ready stage=$stage result=not-visible")
        error("Invoice editor control was not visible before deadline")
    }

    private companion object {
        const val TAG = "ShoppiSelectorDiag"
    }
}
