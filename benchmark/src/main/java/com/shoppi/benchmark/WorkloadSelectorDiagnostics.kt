package com.shoppi.benchmark

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.shoppi.benchmark.BenchAppDriver.inspectUniqueVisibleEnabledField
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
    fun dashboardSettledContentSelectors() = diagnostic("dashboard", 45_000) {
        val device = setupSmokePath()
        val fixture = BenchAppDriver.Fixture.BASELINE
        BenchAppDriver.navigate(device, "Dashboard")
        val selectors = TabNavigationBenchmark().dashboardReadySelectors(fixture)
        val deadline = SystemClock.uptimeMillis() + 45_000
        var visible = emptyList<String>()
        while (SystemClock.uptimeMillis() < deadline) {
            visible = selectors.mapIndexedNotNull { index, selector ->
                try {
                    if (device.visible(selector) != null) {
                        listOf("count", "trend", "greeting", "label")[index]
                    } else {
                        null
                    }
                } catch (_: StaleObjectException) {
                    null
                }
            }
            if (visible.size == selectors.size) break
            SystemClock.sleep(100)
        }
        Log.i(
            TAG,
            "journey=dashboard-readiness selectors=count,trend,greeting,label " +
                "visible=${visible.joinToString(",")} elapsedMs=${45_000 - (deadline - SystemClock.uptimeMillis())}",
        )
        check(visible.size == selectors.size) {
            "Dashboard settled-content selectors not all visible before 45000ms: " +
                "visible=${visible.joinToString(",")} window=${device.currentPackageName}"
        }
    }

    /** Bounded, text-free failure hierarchy summary; never logs labels or values. */
    private fun sanitizedHierarchy(): String = runCatching {
        val deadline = SystemClock.uptimeMillis() + 300
        val root = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .uiAutomation.rootInActiveWindow ?: return@runCatching "unavailable"
        if (root.packageName?.toString() != BenchAppDriver.PACKAGE) return@runCatching "unavailable"
        val pending = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        pending.add(root to 0)
        var nodes = 0
        var editable = 0
        var clickable = 0
        var maxDepth = 0
        val tree = StringBuilder()
        while (pending.isNotEmpty() && nodes < 200 && SystemClock.uptimeMillis() < deadline) {
            val (node, depth) = pending.removeFirst()
            if (node.packageName?.toString() != BenchAppDriver.PACKAGE) continue
            nodes++
            if (nodes <= 80) {
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                tree.append("$depth:${if (node.isEditable) 'E' else if (node.isClickable) 'C' else 'N'}")
                    .append(bounds.toShortString()).append(';')
            }
            if (node.isEditable) editable++
            if (node.isClickable) clickable++
            maxDepth = maxOf(maxDepth, depth)
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child ->
                    if (child.packageName?.toString() == BenchAppDriver.PACKAGE) {
                        pending.add(child to depth + 1)
                    }
                }
            }
        }
        "nodes=$nodes editable=$editable clickable=$clickable depth=$maxDepth partial=${pending.isNotEmpty() || nodes > 80} tree=$tree"
    }.getOrDefault("unavailable")

    private inline fun diagnostic(journey: String, endpointMs: Long, block: () -> Unit) {
        Log.i(TAG, "journey=$journey endpointDeadlineMs=$endpointMs")
        try {
            block()
        } catch (failure: Throwable) {
            val evidence = "journey=$journey endpointDeadlineMs=$endpointMs hierarchy=${sanitizedHierarchy()}"
            Log.e(TAG, evidence)
            throw AssertionError(evidence, failure)
        }
    }

    @Test
    fun catalogPagingSelector() = diagnostic("catalog-paging", 90_000) {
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
                    return@diagnostic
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
    fun invoiceDescriptionSelectorAndSuggestion() = diagnostic("invoice-typing", 30_000) {
        val device = setupSmokePath()
        Log.i(TAG, "journey=invoice-typing stage=setup-complete")
        openInvoiceEditorWithStages(device, "invoice-typing")
        val field = firstLineDescription(device)
        field.text = "Bench TV 0001"
        device.requireVisible(BenchAppDriver.text("Bench TV 0001 · BMODEL-0001"), 30_000)
        Log.i(TAG, "journey=invoice-typing result=suggestion-visible")
    }

    @Test
    fun invoiceDescriptionSelectorAfterCatalogReady() = diagnostic("invoice-typing-ready", 30_000) {
        val device = setupSmokePath()
        Log.i(TAG, "journey=invoice-typing-ready stage=setup-complete")
        openInvoiceEditorWithStages(device, "invoice-typing-ready")

        val readinessStart = SystemClock.uptimeMillis()
        // The catalog button uses enabled text semantics; only the specific
        // description field gets a benchmark-only resource ID.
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
        val field = firstLineDescription(
            device,
            timeout = 30_000,
            initiallyTowardEarlierContent = true,
        )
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

    private fun firstLineDescription(
        device: UiDevice,
        timeout: Long = 30_000,
        initiallyTowardEarlierContent: Boolean = false,
    ): UiObject2 {
        val description = By.res("benchmarkInvoiceFirstLineDescription")
        val deadline = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                val lookup = device.inspectUniqueVisibleEnabledField(description)
                if (lookup.rawIdCount > 1) {
                    Log.e(
                        TAG,
                        "journey=invoice-typing selector=description result=duplicate-raw-id " +
                            "rawIdCount=${lookup.rawIdCount} enabledCount=${lookup.enabledCount} " +
                            "visibleEnabledCount=${lookup.visibleEnabledCount} " +
                            "fullyVisibleCount=${lookup.fullyVisibleCount} " +
                            "scrollableCount=${lookup.scrollableCount}",
                    )
                    error("Duplicate first-line description resource ID (rawIdCount=${lookup.rawIdCount})")
                }
                lookup.field?.let {
                    Log.i(TAG, "journey=invoice-typing selector=description-visible")
                    return it
                }
            } catch (_: StaleObjectException) {
                // Re-resolve the exact resource ID within the same deadline.
            }
            check(SystemClock.uptimeMillis() < deadline) {
                "Unique fully visible first-line description field deadline expired"
            }
            val field = device.visible(description)
            val towardEarlier = field?.let { it.visibleBounds.centerY() < device.displayHeight / 2 }
                ?: initiallyTowardEarlierContent
            swipeInvoiceScroll(device, deadline, towardEarlier)
        }
        error("Unique fully visible first-line description field deadline expired")
    }

    private fun swipeInvoiceScroll(
        device: UiDevice,
        deadline: Long,
        towardEarlierContent: Boolean = false,
    ) {
        val scrollables = device.findObjects(
            By.scrollable(true).pkg(BenchAppDriver.PACKAGE),
        ).filter { !it.visibleBounds.isEmpty }
        if (scrollables.size != 1) {
            check(SystemClock.uptimeMillis() < deadline) { "No visible invoice scroll container" }
            SystemClock.sleep(100)
            return
        }
        val scrollable = scrollables.single()
        val bounds = scrollable.visibleBounds
        val x = bounds.centerX()
        // Small increments reject partially clipped IDs and bring the tagged
        // description field fully inside the scroll viewport.
        val top = bounds.top + bounds.height() * 2 / 5
        val bottom = bounds.bottom - bounds.height() * 2 / 5
        check(
            if (towardEarlierContent) {
                device.swipe(x, top, x, bottom, 32)
            } else {
                device.swipe(x, bottom, x, top, 32)
            },
        )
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
            swipeInvoiceScroll(device, deadline)
        }
        Log.i(TAG, "journey=invoice-typing-ready stage=$stage result=not-visible")
        error("Invoice editor control was not visible before deadline")
    }

    private companion object {
        const val TAG = "ShoppiSelectorDiag"
    }
}
