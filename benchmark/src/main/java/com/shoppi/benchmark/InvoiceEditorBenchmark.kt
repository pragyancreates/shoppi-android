package com.shoppi.benchmark

import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Open-invoice-editor journey on the external (release-like) app process.
 *
 * Starts from the dashboard after UI-driven login; opens the Invoice
 * tab then taps "New invoice" and waits for the editor. State setup is
 * UI-driven; no in-process seeding. Numbers are evidence only (Dv3).
 */
@RunWith(AndroidJUnit4::class)
class InvoiceEditorBenchmark {
    init {
        // Work around trace processor HTTP keep-alive hang seen on the physical device.
        System.setProperty("http.keepAlive", "false")
    }

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun openInvoiceEditor() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        BenchAppDriver.ensureSeeded(device)

        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = 5,
            setupBlock = {
                pressHome()
                killProcess()
                startActivityAndWait()
                BenchAppDriver.loginIfNeeded(device)
            },
        ) {
            check(device.clickText("Invoice", 5_000)) { "Invoice tab not found" }
            check(device.waitText("New invoice", 5_000)) { "Invoices list not opened" }
            check(device.clickText("New invoice", 5_000)) { "New invoice button not found" }
            check(device.waitText("Save invoice", 5_000)) { "Invoice editor not opened" }
        }
    }
}
